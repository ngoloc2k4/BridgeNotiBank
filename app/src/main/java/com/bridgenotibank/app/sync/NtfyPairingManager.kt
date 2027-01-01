package com.bridgenotibank.app.sync

import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.bridgenotibank.app.crypto.CryptoHelper
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class PairingSessionHandle(
    private val onCancel: () -> Unit,
    private val onApprove: (nonce: String) -> Boolean = { false },
    private val onReject: (nonce: String) -> Boolean = { false }
) {
    private val cancelled = AtomicBoolean(false)

    val isCancelled: Boolean
        get() = cancelled.get()

    fun cancel() {
        if (cancelled.compareAndSet(false, true)) {
            onCancel()
        }
    }

    /** Lộc bấm Chấp nhận trên máy Sender: cấp khóa riêng cho đúng nonce này. */
    fun approvePairing(nonce: String): Boolean =
        !cancelled.get() && onApprove(nonce)

    /** Lộc bấm Từ chối: không cấp gì cho nonce này. */
    fun rejectPairing(nonce: String): Boolean =
        !cancelled.get() && onReject(nonce)
}

/**
 * Ghép đôi ntfy giao thức v4 (đợt 5): QR + khóa riêng từng thiết bị,
 * mã 8 ký tự giữ làm đường dự phòng.
 *
 * Máy Sender mở một phiên 10 phút gồm cả hai đường:
 * - QR chứa bí mật ngẫu nhiên 256-bit + topic ghép riêng + hạn dùng;
 *   HELLO/GRANT mã hóa bằng khóa HKDF từ bí mật QR. Mỗi phiên QR chỉ
 *   cấp cho một máy, đã dùng thì không dùng lại được.
 * - Mã 8 ký tự như đợt 3/4 (PBKDF2), ghép được nhiều máy trong phiên.
 *
 * Cả hai đường đều phải được Lộc bấm Chấp nhận trên máy Sender mới cấp
 * khóa, và mỗi máy được cấp topic + khóa AES riêng của chính máy đó qua
 * [provisionDevice] (lưu sổ trước khi gửi GRANT). Máy bản cũ (HELLO v3/
 * không phiên bản) được phát hiện để báo cập nhật, không bao giờ cấp khóa.
 */
object NtfyPairingManager {
    private const val TAG = "NtfyPairingManager"
    const val SESSION_DURATION_MS = 10 * 60 * 1000L
    private const val CLIENT_TIMEOUT_MS = 5 * 60 * 1000L
    private const val HELLO_RESEND_MS = 15_000L

    fun startHostSession(
        baseUrl: String = NtfyClient.DEFAULT_SERVER_URL,
        senderName: String,
        provisionDevice: (request: PairingRequest) -> GrantedCredentials?,
        onCodeReady: (pairingCode: String, qrPayload: String, expiresAtMs: Long) -> Unit,
        onTick: (secondsRemaining: Long) -> Unit,
        onPairingRequest: (request: PairingRequest) -> Unit,
        onDevicePaired: (request: PairingRequest, totalPaired: Int) -> Unit,
        onLegacyDeviceDetected: () -> Unit,
        onError: (errorMessage: String) -> Unit,
        onSessionExpired: () -> Unit,
        onQrConsumed: () -> Unit = {}
    ): PairingSessionHandle {
        val mainHandler = Handler(Looper.getMainLooper())
        val isCancelled = AtomicBoolean(false)
        val sessionExpiresAtMs = System.currentTimeMillis() + SESSION_DURATION_MS
        // Hai gate riêng: QR một phiên một máy, mã 8 ký tự nhiều máy.
        val qrGate = PairingGate(sessionExpiresAtMs, maxGrants = 1)
        val codeGate = PairingGate(sessionExpiresAtMs)
        val publishExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "NtfyPairingPublish").apply { isDaemon = true }
        }
        val pairingCode = CryptoHelper.generatePairingCode(8)
        val qrSecret = CryptoHelper.generateQrSecret()
        val qrPairTopic = CryptoHelper.generateQrPairTopic()
        val codePairTopicRef = AtomicReference("")

        var countDownTimer: CountDownTimer? = null
        val streamThreads = mutableListOf<Thread>()

        fun publishAsync(topic: String, message: String) {
            if (topic.isBlank()) return
            publishExecutor.execute {
                NtfyClient.publish(
                    baseUrl = baseUrl,
                    topic = topic,
                    message = message,
                    noCache = true,
                    firebase = false
                )
            }
        }

        val handle = PairingSessionHandle(
            onCancel = {
                isCancelled.set(true)
                qrGate.expire()
                codeGate.expire()
                streamThreads.forEach { runCatching { it.interrupt() } }
                publishExecutor.shutdownNow()
                mainHandler.post { runCatching { countDownTimer?.cancel() } }
            },
            onApprove = { nonce ->
                val now = System.currentTimeMillis()
                val request = qrGate.approve(nonce, now) ?: codeGate.approve(nonce, now)
                if (request == null) {
                    false
                } else {
                    // Cấp khóa riêng + publish chạy nền, không chặn UI.
                    publishExecutor.execute {
                        try {
                            val granted = provisionDevice(request)
                            if (granted == null) {
                                // Keystore lỗi: fail-closed, không gửi GRANT.
                                publishAsync(
                                    request.replyTopic,
                                    PairingProtocol.rejectMessage(
                                        request.nonce, "KEYSTORE_ERROR"
                                    )
                                )
                                mainHandler.post {
                                    if (!isCancelled.get()) {
                                        onError(
                                            "Không cấp được khóa cho ${request.deviceName}: " +
                                                "Keystore lỗi, chưa lưu được khóa riêng. Hãy thử lại."
                                        )
                                    }
                                }
                                return@execute
                            }
                            val payloadJson = JSONObject().apply {
                                put("channelTopic", granted.channelTopic)
                                put("aesKey", granted.aesKeyBase64)
                                put("serverUrl", baseUrl)
                                put("protocolVersion", CryptoHelper.PAIRING_PROTOCOL_VERSION)
                                put("deviceId", request.deviceId)
                            }.toString()
                            val grantKey = when (request.method) {
                                PairingMethod.QR ->
                                    CryptoHelper.deriveQrGrantKey(qrSecret, request.nonce)
                                PairingMethod.CODE ->
                                    CryptoHelper.derivePairKey(pairingCode, request.nonce)
                            }
                            val cipher = CryptoHelper.encrypt(payloadJson, grantKey)
                            NtfyClient.publish(
                                baseUrl = baseUrl,
                                topic = request.replyTopic,
                                message = PairingProtocol.grantMessage(cipher),
                                noCache = true,
                                firebase = false
                            )
                            Log.i(
                                TAG,
                                "GRANT v4 (${request.method}) sent after approval " +
                                    "for device ${request.deviceId}"
                            )
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to send GRANT", e)
                            mainHandler.post {
                                if (!isCancelled.get()) {
                                    onError("Cấp khóa thất bại: ${e.message}")
                                }
                            }
                        }
                    }
                    true
                }
            },
            onReject = { nonce ->
                val request = qrGate.reject(nonce) ?: codeGate.reject(nonce)
                if (request == null) {
                    false
                } else {
                    publishAsync(
                        request.replyTopic,
                        PairingProtocol.rejectMessage(request.nonce, "REJECTED_BY_SENDER")
                    )
                    true
                }
            }
        )

        fun handleHello(
            gate: PairingGate,
            nonce: String,
            deviceId: String,
            deviceName: String,
            method: PairingMethod,
            replyTopic: String
        ) {
            val (decision, request) = gate.onHello(
                nonce, deviceId, deviceName,
                System.currentTimeMillis(), method, replyTopic
            )
            Log.i(TAG, "HELLO v4 $method from $deviceId -> $decision")
            when (decision) {
                PairingGate.HelloDecision.PENDING_NEW -> {
                    if (request != null) {
                        mainHandler.post {
                            if (!isCancelled.get()) onPairingRequest(request)
                        }
                    }
                }
                PairingGate.HelloDecision.SESSION_USED -> {
                    // QR đã cấp cho máy khác: báo rõ cho máy đang xin.
                    publishAsync(
                        replyTopic,
                        PairingProtocol.rejectMessage(nonce, "QR_ALREADY_USED")
                    )
                }
                else -> Unit
            }
        }

        fun handleAck(gate: PairingGate, nonce: String) {
            val request = gate.onAck(nonce) ?: return
            val total = qrGate.grantedCount() + codeGate.grantedCount()
            val qrJustConsumed = request.method == PairingMethod.QR && qrGate.isConsumed()
            mainHandler.post {
                if (!isCancelled.get()) {
                    onDevicePaired(request, total)
                    if (qrJustConsumed) onQrConsumed()
                }
            }
        }

        fun streamLoop(name: String, topic: () -> String, onMessage: (String) -> Boolean) {
            val thread = Thread({
                while (!isCancelled.get()) {
                    try {
                        val currentTopic = topic()
                        if (currentTopic.isBlank()) {
                            Thread.sleep(200L)
                            continue
                        }
                        NtfyClient.subscribeJsonStream(
                            baseUrl = baseUrl,
                            topic = currentTopic,
                            isCancelled = { isCancelled.get() }
                        ) { msg ->
                            if (isCancelled.get()) {
                                false
                            } else {
                                onMessage(msg.message?.trim() ?: "")
                            }
                        }
                    } catch (e: Exception) {
                        if (!isCancelled.get()) {
                            Log.w(TAG, "$name stream error, retrying in 2s: ${e.message}")
                            try {
                                Thread.sleep(2000L)
                            } catch (_: InterruptedException) {
                                break
                            }
                        }
                    }
                }
            }, name)
            thread.isDaemon = true
            streamThreads.add(thread)
            thread.start()
        }

        // PBKDF2 suy topic mã chạy nền để không chặn UI; QR sẵn sàng ngay.
        val setupThread = Thread({
            try {
                val qrPayload = QrPairingPayload(
                    serverUrl = baseUrl,
                    pairTopic = qrPairTopic,
                    secret = qrSecret,
                    expiresAtMs = sessionExpiresAtMs,
                    senderName = senderName
                ).encode()
                val codePairTopic = CryptoHelper.derivePairTopic(pairingCode)
                codePairTopicRef.set(codePairTopic)
                val legacyTopic = CryptoHelper.deriveLegacyPairTopic(pairingCode)
                if (isCancelled.get()) return@Thread

                mainHandler.post {
                    if (isCancelled.get()) return@post
                    onCodeReady(pairingCode, qrPayload, sessionExpiresAtMs)
                    countDownTimer = object : CountDownTimer(SESSION_DURATION_MS, 1000L) {
                        override fun onTick(millisUntilFinished: Long) {
                            if (!isCancelled.get()) onTick(millisUntilFinished / 1000)
                        }

                        override fun onFinish() {
                            if (!isCancelled.get()) {
                                isCancelled.set(true)
                                qrGate.expire()
                                codeGate.expire()
                                onSessionExpired()
                            }
                        }
                    }.start()
                }

                // Kênh QR: HELLO mã hóa HKDF, ACK xác nhận đã nhận khóa.
                streamLoop("NtfyHostQrPairingThread", { qrPairTopic }) { content ->
                    val qrHello = PairingProtocol.parseQrHello(content)
                    when {
                        qrHello != null -> {
                            val (nonce, cipher) = qrHello
                            val plain = runCatching {
                                CryptoHelper.decrypt(
                                    cipher,
                                    CryptoHelper.deriveQrHelloKey(qrSecret, nonce)
                                )
                            }.getOrNull()
                            val parsed = plain?.let { PairingProtocol.parseHelloJson(it) }
                            if (parsed != null && parsed.first == nonce) {
                                handleHello(
                                    qrGate, parsed.first, parsed.second, parsed.third,
                                    PairingMethod.QR, qrPairTopic
                                )
                            } else {
                                Log.w(TAG, "QR HELLO decrypt/parse failed, ignored")
                            }
                        }
                        content.startsWith(PairingProtocol.PREFIX_ACK_V4) -> {
                            handleAck(
                                qrGate,
                                content.removePrefix(PairingProtocol.PREFIX_ACK_V4).trim()
                            )
                        }
                    }
                    true
                }

                // Kênh mã 8 ký tự: HELLO v4 tạo yêu cầu chờ; HELLO v3/cũ
                // trên cùng topic chỉ báo cập nhật, không cấp khóa.
                streamLoop("NtfyHostCodePairingThread", { codePairTopicRef.get() }) { content ->
                    val hello = PairingProtocol.parseHelloV4(content)
                    when {
                        hello != null -> handleHello(
                            codeGate, hello.first, hello.second, hello.third,
                            PairingMethod.CODE, codePairTopicRef.get()
                        )
                        content.startsWith(PairingProtocol.PREFIX_ACK_V4) -> handleAck(
                            codeGate,
                            content.removePrefix(PairingProtocol.PREFIX_ACK_V4).trim()
                        )
                        PairingProtocol.isLegacyHello(content) -> {
                            Log.w(TAG, "Legacy pairing HELLO on code topic, not granting")
                            mainHandler.post {
                                if (!isCancelled.get()) onLegacyDeviceDetected()
                            }
                        }
                    }
                    true
                }

                // Kênh legacy (trước đợt 3): chỉ phát hiện máy bản cũ.
                val seenLegacyNonces = HashSet<String>()
                streamLoop("NtfyLegacyPairingThread", { legacyTopic }) { content ->
                    if (PairingProtocol.isLegacyHello(content)) {
                        val nonce = content.substringAfter("HELLO:").trim()
                        if (nonce.isNotBlank() && seenLegacyNonces.add(nonce)) {
                            Log.w(TAG, "Legacy pairing HELLO detected, not granting")
                            mainHandler.post {
                                if (!isCancelled.get()) onLegacyDeviceDetected()
                            }
                        }
                    }
                    true
                }
            } catch (e: Exception) {
                Log.e(TAG, "Pairing session setup failed", e)
                mainHandler.post {
                    if (!isCancelled.get()) onError("Mở phiên ghép đôi thất bại: ${e.message}")
                }
            }
        }, "NtfyPairingSetupThread")
        setupThread.isDaemon = true
        streamThreads.add(setupThread)
        setupThread.start()

        return handle
    }

    /** Cách máy phụ xin ghép: quét QR v4 hoặc nhập mã 8 ký tự. */
    sealed class ClientPairingMethod {
        data class Qr(val payload: QrPairingPayload) : ClientPairingMethod()
        data class Code(val pairingCode: String) : ClientPairingMethod()
    }

    /**
     * Máy phụ xin ghép v4: gửi HELLO (QR: mã hóa HKDF; mã: PBKDF2 cho
     * GRANT), chờ Lộc bấm Chấp nhận trên máy Sender (tối đa 5 phút, QR
     * còn bị chặn bởi hạn dùng của QR), nhận GRANT v4 chứa topic/khóa
     * riêng của chính máy này, gửi ACK v4. GRANT bản cũ -> báo cập nhật
     * máy chính, không nhận khóa kênh chung.
     */
    fun performClientHandshake(
        baseUrl: String = NtfyClient.DEFAULT_SERVER_URL,
        method: ClientPairingMethod,
        deviceId: String,
        deviceName: String,
        onStatus: (statusMessage: String) -> Unit,
        onSuccess: (channelTopic: String, aesKeyBase64: String, serverUrl: String) -> Unit,
        onError: (errorMessage: String) -> Unit
    ): PairingSessionHandle {
        val mainHandler = Handler(Looper.getMainLooper())
        val isCancelled = AtomicBoolean(false)
        val nonce = CryptoHelper.generateRandomNonce(16)
        val hasCompleted = AtomicBoolean(false)
        val threads = mutableListOf<Thread>()

        val effectiveBaseUrl = when (method) {
            is ClientPairingMethod.Qr -> method.payload.serverUrl
            is ClientPairingMethod.Code -> baseUrl
        }

        fun failOnce(message: String) {
            if (hasCompleted.compareAndSet(false, true)) {
                isCancelled.set(true)
                mainHandler.post { onError(message) }
            }
        }

        val handle = PairingSessionHandle(onCancel = {
            isCancelled.set(true)
            threads.forEach { runCatching { it.interrupt() } }
        })

        val clientThread = Thread({
            mainHandler.post { onStatus("Đang kết nối tới kênh ghép nối...") }
            // PBKDF2 suy topic mã chạy trong thread nền này; QR có sẵn topic.
            val pairTopic = when (method) {
                is ClientPairingMethod.Qr -> method.payload.pairTopic
                is ClientPairingMethod.Code -> CryptoHelper.derivePairTopic(
                    CryptoHelper.normalizePairingCode(method.pairingCode)
                )
            }
            val timeoutMs = when (method) {
                is ClientPairingMethod.Qr -> minOf(
                    CLIENT_TIMEOUT_MS,
                    (method.payload.expiresAtMs - System.currentTimeMillis())
                        .coerceAtLeast(0L)
                )
                is ClientPairingMethod.Code -> CLIENT_TIMEOUT_MS
            }
            if (timeoutMs <= 0L) {
                failOnce(
                    "Mã QR đã hết hạn. Hãy bấm tạo mã mới trên máy chính rồi quét lại."
                )
                return@Thread
            }

            val watchdogThread = Thread({
                try {
                    Thread.sleep(timeoutMs)
                    if (!hasCompleted.get() && !isCancelled.get()) {
                        failOnce(
                            "Hết thời gian chờ chấp nhận. Hãy đảm bảo máy chính " +
                                "đang mở phiên ghép đôi, đã cập nhật bản mới nhất và bấm " +
                                "Chấp nhận cho thiết bị này, rồi thử lại."
                        )
                    }
                } catch (_: InterruptedException) {}
            }, "NtfyClientTimeoutWatchdog")
            watchdogThread.isDaemon = true
            threads.add(watchdogThread)
            watchdogThread.start()

            fun helloMessage(): String = when (method) {
                is ClientPairingMethod.Qr -> {
                    val json = JSONObject().apply {
                        put("nonce", nonce)
                        put("deviceId", deviceId)
                        put("deviceName", deviceName)
                    }.toString()
                    val cipher = CryptoHelper.encrypt(
                        json,
                        CryptoHelper.deriveQrHelloKey(method.payload.secret, nonce)
                    )
                    PairingProtocol.qrHelloMessage(nonce, cipher)
                }
                is ClientPairingMethod.Code ->
                    PairingProtocol.helloMessage(nonce, deviceId, deviceName)
            }

            val helloSenderThread = Thread({
                var first = true
                while (!hasCompleted.get() && !isCancelled.get()) {
                    try {
                        Thread.sleep(if (first) 1200L else HELLO_RESEND_MS)
                        first = false
                        if (!hasCompleted.get() && !isCancelled.get()) {
                            NtfyClient.publish(
                                baseUrl = effectiveBaseUrl,
                                topic = pairTopic,
                                message = helloMessage(),
                                noCache = true,
                                firebase = false
                            )
                            mainHandler.post {
                                if (!hasCompleted.get() && !isCancelled.get()) {
                                    onStatus(
                                        "Đã gửi yêu cầu ghép đôi. Hãy bấm Chấp nhận " +
                                            "trên máy chính (Sender)..."
                                    )
                                }
                            }
                        }
                    } catch (_: InterruptedException) {
                        break
                    } catch (_: Exception) {}
                }
            }, "NtfyClientHelloSender")
            helloSenderThread.isDaemon = true
            threads.add(helloSenderThread)
            helloSenderThread.start()

            try {
                NtfyClient.subscribeJsonStream(
                    baseUrl = effectiveBaseUrl,
                    topic = pairTopic,
                    isCancelled = { isCancelled.get() || hasCompleted.get() }
                ) { msg ->
                    if (isCancelled.get() || hasCompleted.get()) {
                        return@subscribeJsonStream false
                    }
                    val content = msg.message?.trim() ?: ""
                    when {
                        content.startsWith(PairingProtocol.PREFIX_GRANT_V4) -> {
                            val cipher = content
                                .removePrefix(PairingProtocol.PREFIX_GRANT_V4).trim()
                            mainHandler.post {
                                onStatus("Máy chính đã chấp nhận. Đang giải mã khóa riêng...")
                            }
                            try {
                                val grantKey = when (method) {
                                    is ClientPairingMethod.Qr -> CryptoHelper.deriveQrGrantKey(
                                        method.payload.secret, nonce
                                    )
                                    is ClientPairingMethod.Code -> CryptoHelper.derivePairKey(
                                        CryptoHelper.normalizePairingCode(method.pairingCode),
                                        nonce
                                    )
                                }
                                val plainJson = CryptoHelper.decrypt(cipher, grantKey)
                                val obj = JSONObject(plainJson)
                                val protocolVersion = obj.optInt("protocolVersion", 0)
                                if (protocolVersion < CryptoHelper.PAIRING_PROTOCOL_VERSION) {
                                    failOnce(
                                        "Máy chính đang dùng bản cũ chưa có khóa riêng từng máy. " +
                                            "Hãy cập nhật app trên máy chính lên bản mới nhất rồi ghép lại."
                                    )
                                    return@subscribeJsonStream false
                                }
                                val channelTopic = obj.getString("channelTopic")
                                val aesKeyBase64 = obj.getString("aesKey")
                                val srvUrl = obj.optString("serverUrl", effectiveBaseUrl)
                                NtfyClient.publish(
                                    baseUrl = effectiveBaseUrl,
                                    topic = pairTopic,
                                    message = PairingProtocol.ackMessage(nonce),
                                    noCache = true,
                                    firebase = false
                                )
                                if (hasCompleted.compareAndSet(false, true)) {
                                    mainHandler.post {
                                        onSuccess(channelTopic, aesKeyBase64, srvUrl)
                                    }
                                }
                            } catch (e: Exception) {
                                Log.e(TAG, "Failed to decrypt GRANT v4 payload", e)
                                failOnce(
                                    "Giải mã khóa thất bại. Hãy tạo phiên ghép mới trên " +
                                        "máy chính rồi thử lại: ${e.message}"
                                )
                            }
                            false
                        }
                        content.startsWith(PairingProtocol.PREFIX_REJECT_V4) -> {
                            val rest = content.removePrefix(PairingProtocol.PREFIX_REJECT_V4)
                            val rejectNonce = rest.substringBefore(":").trim()
                            val reason = rest.substringAfter(":", "").trim()
                            if (rejectNonce == nonce) {
                                failOnce(
                                    when (reason) {
                                        "QR_ALREADY_USED" ->
                                            "Mã QR này đã dùng cho một máy khác rồi. " +
                                                "Hãy mở phiên ghép mới trên máy chính để lấy QR mới."
                                        "KEYSTORE_ERROR" ->
                                            "Máy chính không lưu được khóa riêng (Keystore lỗi). " +
                                                "Hãy thử ghép lại."
                                        else ->
                                            "Máy chính đã từ chối yêu cầu ghép đôi này. " +
                                                "Hãy tạo phiên mới và thử lại nếu đây là thiết bị của bạn."
                                    }
                                )
                                false
                            } else {
                                true
                            }
                        }
                        PairingProtocol.isLegacyGrant(content) -> {
                            // GRANT không v4 = máy chính bản cũ, kênh dùng chung.
                            failOnce(
                                "Máy chính đang dùng bản cũ chưa hỗ trợ khóa riêng từng máy. " +
                                    "Hãy cập nhật app trên máy chính lên bản mới nhất rồi ghép lại."
                            )
                            false
                        }
                        else -> true
                    }
                }
            } catch (e: Exception) {
                if (!hasCompleted.get() && !isCancelled.get()) {
                    Log.e(TAG, "Client pairing stream failed", e)
                    failOnce("Lỗi kết nối tới ntfy: ${e.localizedMessage ?: e.message}")
                }
            }
        }, "NtfyClientPairingThread")
        clientThread.isDaemon = true
        threads.add(clientThread)
        clientThread.start()

        return handle
    }
}
