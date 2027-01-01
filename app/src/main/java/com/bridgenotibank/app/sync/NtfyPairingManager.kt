package com.bridgenotibank.app.sync

import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.bridgenotibank.app.crypto.Base64Compat
import com.bridgenotibank.app.crypto.CryptoHelper
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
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
    // Đợt 7: HELLO lặp kích hoạt gửi lại GRANT/REJECT đã lưu, nhưng
    // không dày hơn mức này để tránh spam khi nhiều HELLO dồn dập.
    private const val REPLY_RESEND_THROTTLE_MS = 5_000L
    // Đợt 7: client retry ACK khi publish lỗi (giãn cách giữa các lần).
    private val ACK_RETRY_DELAYS_MS = longArrayOf(0L, 2_000L, 5_000L)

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

        // Đợt 7: GRANT/REJECT đã gửi được lưu theo nonce trong phiên.
        // Mất mạng đúng lúc bấm Chấp nhận/Từ chối thì HELLO lặp của máy
        // phụ (15s/lần) kích hoạt gửi lại đúng message cũ (throttle
        // ~5s), không provision/cấp khóa mới. Chỉ publishExecutor đơn
        // luồng chạm lastSentAtMs nên không cần khóa thêm.
        class StoredReply(val topic: String, val message: String) {
            var lastSentAtMs: Long = 0L
        }
        val storedGrants = ConcurrentHashMap<String, StoredReply>()
        val storedRejects = ConcurrentHashMap<String, StoredReply>()
        // Đợt 21: khóa riêng đã cấp theo nonce (chỉ trong phiên, bộ nhớ)
        // để kiểm HMAC của ACK — chỉ máy phụ giải mã được GRANT mới ký
        // được ACK đúng. ACK sai/thiếu HMAC bị bỏ qua, không tiêu hao
        // lượt ACK của nonce.
        val grantedDeviceKeys = ConcurrentHashMap<String, ByteArray>()
        // Đợt 23: cảnh báo máy bản cũ throttle 1 lần/10s cho cả phiên
        // (cả kênh mã lẫn kênh legacy), HELLO legacy spam không flood
        // main thread/log hay đè trạng thái ghép đang hiển thị.
        val lastLegacyWarnAtMs = java.util.concurrent.atomic.AtomicLong(0L)
        fun warnLegacyThrottled() {
            val now = System.currentTimeMillis()
            val last = lastLegacyWarnAtMs.get()
            if (!PairingReconnectPolicy.shouldWarnLegacy(last, now)) return
            if (!lastLegacyWarnAtMs.compareAndSet(last, now)) return
            mainHandler.post {
                if (!isCancelled.get()) onLegacyDeviceDetected()
            }
        }

        /** Publish một reply đã lưu; chỉ gọi trên publishExecutor. */
        fun publishStoredReplyNow(
            store: ConcurrentHashMap<String, StoredReply>,
            nonce: String,
            label: String,
            deviceName: String?,
            reportErrorToSender: Boolean
        ) {
            val reply = store[nonce] ?: run {
                Log.w(TAG, "$label resend requested but nothing stored for nonce")
                return
            }
            val now = System.currentTimeMillis()
            if (now - reply.lastSentAtMs < REPLY_RESEND_THROTTLE_MS) return
            reply.lastSentAtMs = now
            val result = NtfyClient.publish(
                baseUrl = baseUrl,
                topic = reply.topic,
                message = reply.message,
                noCache = true,
                firebase = false
            )
            result.onSuccess {
                Log.i(TAG, "$label sent for ${deviceName ?: "device"}")
            }.onFailure { error ->
                // Giữ nguyên bản đã lưu: HELLO lặp sau sẽ gửi lại.
                Log.w(TAG, "$label publish failed, will resend on next HELLO: ${error.message}")
                if (reportErrorToSender) {
                    mainHandler.post {
                        if (!isCancelled.get()) {
                            onError(
                                "Chưa gửi được khóa cho ${deviceName ?: "máy phụ"} " +
                                    "(mạng lỗi: ${error.message}). Đừng đóng phiên: " +
                                    "máy phụ gửi lại yêu cầu là khóa tự được gửi lại."
                            )
                        }
                    }
                }
            }
        }

        fun publishStoredReplyAsync(
            store: ConcurrentHashMap<String, StoredReply>,
            nonce: String,
            label: String,
            deviceName: String?,
            reportErrorToSender: Boolean
        ) {
            if (isCancelled.get()) return
            // Phiên có thể bị hủy ngay sau kiểm tra trên, executor đã
            // shutdown thì bỏ qua thay vì ném RejectedExecutionException.
            runCatching {
                publishExecutor.execute {
                    publishStoredReplyNow(store, nonce, label, deviceName, reportErrorToSender)
                }
            }
        }

        /**
         * Lưu REJECT rồi gửi (throttle áp dụng cả lần đầu lẫn gửi lại).
         * Đợt 21: REJECT ký HMAC bằng khóa phiên ghép (mã 8 ký tự:
         * PBKDF2; QR: HKDF bí mật QR) để máy phụ phân biệt REJECT thật
         * với REJECT giả giết phiên. Dựng message trên publishExecutor
         * vì PBKDF2 nặng, không chặn UI/stream; chỉ dẫn khóa lần đầu,
         * gửi lại dùng đúng message đã lưu.
         */
        fun sendRejectThrottled(
            nonce: String,
            topic: String,
            reason: String,
            deviceId: String,
            method: PairingMethod
        ) {
            if (topic.isBlank() || isCancelled.get()) return
            runCatching {
                publishExecutor.execute {
                    if (!storedRejects.containsKey(nonce)) {
                        val sessionGrantKey = when (method) {
                            PairingMethod.QR ->
                                CryptoHelper.deriveQrGrantKey(qrSecret, nonce)
                            PairingMethod.CODE ->
                                CryptoHelper.derivePairKey(pairingCode, nonce)
                        }
                        storedRejects.putIfAbsent(
                            nonce,
                            StoredReply(
                                topic,
                                PairingProtocol.rejectMessage(
                                    nonce, reason,
                                    PairingAuth.rejectHmacHex(
                                        sessionGrantKey, nonce, deviceId, reason
                                    )
                                )
                            )
                        )
                    }
                    // REJECT publish lỗi chỉ ghi log; HELLO lặp sẽ gửi lại.
                    publishStoredReplyNow(storedRejects, nonce, "REJECT", null, false)
                }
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
                // Giữ lại gate đã approve để rollback đúng gate nếu
                // provision/Keystore lỗi (đợt 7).
                val qrRequest = qrGate.approve(nonce, now)
                val gate: PairingGate
                val request: PairingRequest?
                if (qrRequest != null) {
                    gate = qrGate
                    request = qrRequest
                } else {
                    gate = codeGate
                    request = codeGate.approve(nonce, now)
                }
                if (request == null) {
                    false
                } else {
                    // Cấp khóa riêng + publish chạy nền, không chặn UI.
                    publishExecutor.execute {
                        var grantStored = false
                        try {
                            val granted = provisionDevice(request)
                            if (granted == null) {
                                // Đợt 7: Keystore lỗi thì rollback lượt
                                // cấp (QR không bị tiêu hao) và hiện lại
                                // yêu cầu để Lộc bấm Chấp nhận lại. KHÔNG
                                // gửi REJECT: máy phụ vẫn đang chờ, gửi
                                // REJECT sẽ giết phiên của nó oan.
                                gate.rollbackGrant(request.nonce, System.currentTimeMillis())
                                Log.w(
                                    TAG,
                                    "Provision failed for ${request.deviceId}, " +
                                        "grant rolled back, request pending again"
                                )
                                mainHandler.post {
                                    if (!isCancelled.get()) {
                                        onError(
                                            "Không cấp được khóa cho ${request.deviceName}: " +
                                                "Keystore lỗi, chưa lưu được khóa riêng. " +
                                                "Yêu cầu hiện lại, hãy bấm Chấp nhận lại."
                                        )
                                        if (System.currentTimeMillis() < sessionExpiresAtMs) {
                                            onPairingRequest(request)
                                        }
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
                            // Lưu cipher trước khi publish: publish lỗi
                            // hay mất mạng thì HELLO lặp gửi lại đúng
                            // cipher này, không cấp khóa mới (đợt 7).
                            // Đợt 21: giữ khóa riêng đã cấp để kiểm HMAC
                            // ACK của đúng máy này (chỉ trong phiên).
                            grantedDeviceKeys[request.nonce] =
                                Base64Compat.decode(granted.aesKeyBase64)
                            storedGrants[request.nonce] = StoredReply(
                                request.replyTopic,
                                PairingProtocol.grantMessage(cipher)
                            )
                            grantStored = true
                            publishStoredReplyNow(
                                storedGrants, request.nonce,
                                "GRANT v4 (${request.method})",
                                request.deviceName, reportErrorToSender = true
                            )
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to provision/send GRANT", e)
                            if (!grantStored) {
                                // Chưa có GRANT nào được lưu: rollback như
                                // provision lỗi, hiện lại yêu cầu. Đã lưu
                                // GRANT thì giữ nguyên để HELLO lặp gửi lại.
                                grantedDeviceKeys.remove(request.nonce)
                                gate.rollbackGrant(request.nonce, System.currentTimeMillis())
                            }
                            mainHandler.post {
                                if (!isCancelled.get()) {
                                    onError(
                                        if (grantStored) {
                                            "Gửi khóa cho ${request.deviceName} gặp lỗi: " +
                                                "${e.message}. Đừng đóng phiên, máy phụ " +
                                                "gửi lại yêu cầu là khóa tự được gửi lại."
                                        } else {
                                            "Cấp khóa thất bại: ${e.message}. " +
                                                "Yêu cầu hiện lại, hãy bấm Chấp nhận lại."
                                        }
                                    )
                                    if (!grantStored &&
                                        System.currentTimeMillis() < sessionExpiresAtMs
                                    ) {
                                        onPairingRequest(request)
                                    }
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
                    sendRejectThrottled(
                        request.nonce, request.replyTopic, "REJECTED_BY_SENDER",
                        request.deviceId, request.method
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
                PairingGate.HelloDecision.ALREADY_GRANTED -> {
                    // Đợt 7: máy phụ chưa nhận được GRANT nên mới HELLO
                    // lặp — gửi lại đúng cipher đã lưu (throttle ~5s),
                    // không provision/cấp khóa mới.
                    if (request != null) {
                        publishStoredReplyAsync(
                            storedGrants, request.nonce,
                            "GRANT v4 (${request.method})",
                            request.deviceName, reportErrorToSender = true
                        )
                    }
                }
                PairingGate.HelloDecision.REJECTED_BEFORE -> {
                    // Đợt 7: REJECT lần đầu có thể đã mất, gửi lại để
                    // máy phụ biết ngay thay vì chờ hết timeout.
                    if (request != null) {
                        sendRejectThrottled(
                            request.nonce, request.replyTopic, "REJECTED_BY_SENDER",
                            request.deviceId, request.method
                        )
                    }
                }
                PairingGate.HelloDecision.SESSION_USED -> {
                    // QR đã cấp cho máy khác: báo rõ cho máy đang xin.
                    sendRejectThrottled(
                        nonce, replyTopic, "QR_ALREADY_USED", deviceId, method
                    )
                }
                else -> Unit
            }
        }

        fun handleAck(gate: PairingGate, content: String) {
            // Đợt 21: chỉ nhận ACK ký HMAC bằng khóa riêng đã cấp cho
            // đúng nonce/deviceId. ACK giả, thiếu hoặc sai HMAC bị bỏ
            // qua TRƯỚC khi tiêu hao lượt ACK, nên ACK thật vẫn tới được
            // và máy chính không báo ghép thành công giả.
            val (nonce, hmacHex) = PairingProtocol.parseAck(content) ?: run {
                Log.w(TAG, "ACK without HMAC ignored (old/forged format)")
                return
            }
            val pendingRequest = gate.grantedRequest(nonce) ?: return
            val deviceKey = grantedDeviceKeys[nonce] ?: run {
                Log.w(TAG, "ACK for nonce without stored device key, ignored")
                return
            }
            if (!PairingAuth.verifyAck(deviceKey, nonce, pendingRequest.deviceId, hmacHex)) {
                Log.w(TAG, "ACK HMAC mismatch for ${pendingRequest.deviceId}, ignored")
                return
            }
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
                var backoffMs = PairingReconnectPolicy.HOST_INITIAL_BACKOFF_MS
                while (!isCancelled.get()) {
                    val streamStartedAtMs = System.currentTimeMillis()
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
                        // Đợt 23: stream đóng êm cũng phải xét backoff —
                        // server/proxy đóng tức thì lặp lại mà nối lại
                        // ngay là vòng lặp nóng suốt phiên 10 phút.
                        // Stream sống đủ lâu mới đóng thì nối lại ngay.
                        if (!isCancelled.get()) {
                            val (delayMs, nextBackoffMs) =
                                PairingReconnectPolicy.hostReconnectDelay(
                                    System.currentTimeMillis() - streamStartedAtMs,
                                    backoffMs
                                )
                            backoffMs = nextBackoffMs
                            if (delayMs > 0L) Thread.sleep(delayMs)
                        }
                    } catch (e: Exception) {
                        if (!isCancelled.get()) {
                            Log.w(TAG, "$name stream error, retrying in ${backoffMs}ms: ${e.message}")
                            try {
                                Thread.sleep(backoffMs)
                            } catch (_: InterruptedException) {
                                break
                            }
                            backoffMs = PairingReconnectPolicy.hostReconnectDelay(
                                0L, backoffMs
                            ).second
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
                        content.startsWith(PairingProtocol.PREFIX_ACK_V4) ->
                            handleAck(qrGate, content)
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
                        content.startsWith(PairingProtocol.PREFIX_ACK_V4) ->
                            handleAck(codeGate, content)
                        PairingProtocol.isLegacyHello(content) -> {
                            Log.w(TAG, "Legacy pairing HELLO on code topic, not granting")
                            warnLegacyThrottled()
                        }
                    }
                    true
                }

                // Kênh legacy (trước đợt 3): chỉ phát hiện máy bản cũ.
                streamLoop("NtfyLegacyPairingThread", { legacyTopic }) { content ->
                    if (PairingProtocol.isLegacyHello(content)) {
                        Log.w(TAG, "Legacy pairing HELLO detected, not granting")
                        warnLegacyThrottled()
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
     * riêng của chính máy này, gửi ACK v4. GRANT bản cũ không xác thực
     * được nên chỉ cảnh báo một lần rồi chờ tiếp (đợt 23), không nhận
     * khóa kênh chung và không để tin giả giết phiên.
     *
     * Đợt 23: [persistGrant] lưu khóa/kênh đồng bộ TRƯỚC khi gửi ACK;
     * lưu thất bại thì không ACK, không báo thành công — máy chính
     * không báo ghép thành công giả vào topic không ai nghe. Stream
     * rớt trong lúc chờ Chấp nhận thì nối lại (backoff), watchdog
     * timeout mới báo lỗi cuối.
     */
    fun performClientHandshake(
        baseUrl: String = NtfyClient.DEFAULT_SERVER_URL,
        method: ClientPairingMethod,
        deviceId: String,
        deviceName: String,
        onStatus: (statusMessage: String) -> Unit,
        persistGrant: (channelTopic: String, aesKeyBase64: String, serverUrl: String) -> Boolean,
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
                                "Chấp nhận cho thiết bị này. Nếu ghép bằng mã 8 ký tự, " +
                                "hãy kiểm tra lại mã đã nhập đúng chưa, rồi thử lại."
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

            // Dẫn khóa GRANT một lần (PBKDF2 cho mã 8 ký tự khá nặng,
            // không lặp lại cho mỗi GRANT của máy khác trên cùng topic).
            val grantKey = when (method) {
                is ClientPairingMethod.Qr -> CryptoHelper.deriveQrGrantKey(
                    method.payload.secret, nonce
                )
                is ClientPairingMethod.Code -> CryptoHelper.derivePairKey(
                    CryptoHelper.normalizePairingCode(method.pairingCode),
                    nonce
                )
            }

            // Đợt 23: stream rớt (lỗi mạng thoáng qua hay server đóng
            // êm) trong lúc chờ Chấp nhận không giết phiên nữa: nối lại
            // với backoff tới khi hoàn thành/hủy/hết watchdog timeout.
            // Trước đây một lần rớt là failOnce, hoặc đóng êm thì chờ
            // mù hết 5 phút dù HELLO vẫn gửi.
            var clientBackoffMs = PairingReconnectPolicy.CLIENT_INITIAL_BACKOFF_MS
            var legacyGrantWarned = false
            while (!hasCompleted.get() && !isCancelled.get()) {
                val streamStartedAtMs = System.currentTimeMillis()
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
                            // Đợt 7: ghép bằng mã 8 ký tự thì nhiều máy
                            // chung một topic và GRANT không gắn nonce —
                            // GRANT của máy khác sẽ không giải mã được
                            // bằng khóa của máy này. Bỏ qua chờ tiếp,
                            // không kết thúc phiên; chỉ GRANT giải mã
                            // được mới là của máy này.
                            val plainJson = try {
                                CryptoHelper.decrypt(cipher, grantKey)
                            } catch (e: Exception) {
                                Log.w(
                                    TAG,
                                    "GRANT v4 not decryptable for this device " +
                                        "(likely another device's GRANT), ignoring: ${e.message}"
                                )
                                return@subscribeJsonStream true
                            }
                            mainHandler.post {
                                onStatus("Máy chính đã chấp nhận. Đang giải mã khóa riêng...")
                            }
                            try {
                                val obj = JSONObject(plainJson)
                                // Đợt 15: validate GRANT thuần TRƯỚC khi
                                // ACK/lưu/báo thành công. GRANT hỏng
                                // (protocol >4, topic/khóa/serverUrl
                                // rỗng/sai, mã máy không khớp) thì báo
                                // lỗi rõ, không ACK, không lưu, không
                                // báo thành công giả.
                                val validated = GrantValidator.validate(
                                    protocolVersion = obj.optInt("protocolVersion", 0),
                                    channelTopic = obj.optString("channelTopic"),
                                    aesKeyBase64 = obj.optString("aesKey"),
                                    serverUrl = obj.optString("serverUrl"),
                                    grantDeviceId = obj.optString("deviceId"),
                                    expectedDeviceId = deviceId,
                                    fallbackServerUrl = effectiveBaseUrl
                                )
                                if (validated is GrantValidator.Result.Error) {
                                    Log.w(TAG, "GRANT v4 rejected by validation")
                                    failOnce(validated.message)
                                    return@subscribeJsonStream false
                                }
                                val grant = (validated as GrantValidator.Result.Ok).grant
                                val channelTopic = grant.channelTopic
                                val aesKeyBase64 = grant.aesKeyBase64
                                val srvUrl = grant.serverUrl
                                // Đợt 23: lưu khóa/kênh TRƯỚC khi ACK.
                                // Lưu fail (Keystore) mà vẫn ACK thì máy
                                // chính báo thành công + gửi vào topic
                                // không ai nghe, hai máy lệch trạng thái.
                                val persisted = runCatching {
                                    persistGrant(channelTopic, aesKeyBase64, srvUrl)
                                }.getOrDefault(false)
                                if (!persisted) {
                                    Log.w(TAG, "GRANT persist failed, not sending ACK")
                                    failOnce(
                                        "Máy chính đã chấp nhận nhưng máy này không lưu được " +
                                            "khóa riêng (Keystore lỗi) nên chưa ghép được và " +
                                            "chưa xác nhận với máy chính. Hãy thử ghép lại, " +
                                            "khóa chưa được lưu dạng thường."
                                    )
                                    return@subscribeJsonStream false
                                }
                                // Đợt 7: ACK kiểm Result + retry giãn
                                // cách trên thread nền, không chặn stream
                                // hay onSuccess. Host chỉ nhận ACK đầu
                                // tiên mỗi nonce nên retry không báo
                                // trùng; mất hết các lần thì Sender chỉ
                                // thiếu thông báo đã ghép, khóa vẫn dùng
                                // được và GRANT gửi lại không cần nữa.
                                val ackThread = Thread({
                                    for (delayMs in ACK_RETRY_DELAYS_MS) {
                                        try {
                                            if (delayMs > 0) Thread.sleep(delayMs)
                                        } catch (_: InterruptedException) {
                                            break
                                        }
                                        val ackResult = NtfyClient.publish(
                                            baseUrl = effectiveBaseUrl,
                                            topic = pairTopic,
                                            // Đợt 21: ký ACK bằng khóa riêng
                                            // vừa nhận trong GRANT.
                                            message = PairingProtocol.ackMessage(
                                                nonce,
                                                PairingAuth.ackHmacHex(
                                                    Base64Compat.decode(aesKeyBase64),
                                                    nonce, deviceId
                                                )
                                            ),
                                            noCache = true,
                                            firebase = false
                                        )
                                        if (ackResult.isSuccess) {
                                            Log.i(TAG, "ACK v4 sent")
                                            break
                                        }
                                        Log.w(
                                            TAG,
                                            "ACK v4 publish failed, retrying: " +
                                                ackResult.exceptionOrNull()?.message
                                        )
                                    }
                                }, "NtfyClientAckSender")
                                ackThread.isDaemon = true
                                threads.add(ackThread)
                                ackThread.start()
                                if (hasCompleted.compareAndSet(false, true)) {
                                    mainHandler.post {
                                        onSuccess(channelTopic, aesKeyBase64, srvUrl)
                                    }
                                }
                            } catch (e: Exception) {
                                // Giải mã được nhưng thiếu field/hỏng:
                                // đây đúng là GRANT của máy này mà nội
                                // dung sai, báo lỗi thay vì chờ timeout.
                                Log.e(TAG, "GRANT v4 payload malformed", e)
                                failOnce(
                                    "Khóa máy chính gửi bị thiếu thông tin. Hãy tạo phiên " +
                                        "ghép mới trên máy chính rồi thử lại: ${e.message}"
                                )
                            }
                            false
                        }
                        content.startsWith(PairingProtocol.PREFIX_REJECT_V4) -> {
                            // Đợt 21: chỉ tin REJECT ký HMAC bằng khóa
                            // phiên ghép (dẫn từ mã 8 ký tự/bí mật QR).
                            // REJECT giả/thiếu HMAC bị bỏ qua, chờ tiếp
                            // thay vì chết phiên oan.
                            val parsedReject = PairingProtocol.parseReject(content)
                            if (parsedReject == null) {
                                Log.w(TAG, "REJECT without HMAC ignored")
                                true
                            } else if (parsedReject.first != nonce) {
                                true
                            } else if (!PairingAuth.verifyReject(
                                    grantKey, nonce, deviceId,
                                    parsedReject.second, parsedReject.third
                                )
                            ) {
                                Log.w(TAG, "REJECT HMAC mismatch, ignored")
                                true
                            } else {
                                val reason = parsedReject.second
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
                            }
                        }
                        PairingProtocol.isLegacyGrant(content) -> {
                            // Đợt 23: GRANT không v4 không xác thực
                            // được — ai biết topic ghép cũng giả được
                            // để giết phiên (như REJECT/ACK trước đợt
                            // 21). Chỉ cảnh báo một lần rồi chờ tiếp;
                            // máy chính bản cũ thật thì người dùng tự
                            // Hủy và cập nhật máy chính.
                            if (!legacyGrantWarned) {
                                legacyGrantWarned = true
                                Log.w(TAG, "Legacy GRANT ignored, still waiting for GRANT v4")
                                mainHandler.post {
                                    if (!hasCompleted.get() && !isCancelled.get()) {
                                        onStatus(
                                            "Phát hiện khóa ghép bản cũ (không xác thực được) nên " +
                                                "đã bỏ qua, vẫn đang chờ máy chính. Nếu máy chính " +
                                                "đang dùng bản cũ, hãy Hủy, cập nhật máy chính lên " +
                                                "bản mới nhất rồi ghép lại."
                                        )
                                    }
                                }
                            }
                            true
                        }
                        else -> true
                    }
                }
                } catch (e: Exception) {
                    if (!hasCompleted.get() && !isCancelled.get()) {
                        Log.w(TAG, "Client pairing stream dropped, will reconnect: ${e.message}")
                    }
                }
                if (hasCompleted.get() || isCancelled.get()) break
                mainHandler.post {
                    if (!hasCompleted.get() && !isCancelled.get()) {
                        onStatus(
                            "Mất kết nối tới kênh ghép đôi, đang thử lại... " +
                                "Hãy giữ phiên ghép trên máy chính và bấm Chấp nhận cho thiết bị này."
                        )
                    }
                }
                try {
                    Thread.sleep(clientBackoffMs)
                } catch (_: InterruptedException) {
                    break
                }
                // Stream sống lâu rồi mới rớt thì backoff về mức đầu.
                clientBackoffMs =
                    if (System.currentTimeMillis() - streamStartedAtMs >= 30_000L) {
                        PairingReconnectPolicy.CLIENT_INITIAL_BACKOFF_MS
                    } else {
                        PairingReconnectPolicy.nextClientBackoff(clientBackoffMs)
                    }
            }
        }, "NtfyClientPairingThread")
        clientThread.isDaemon = true
        threads.add(clientThread)
        clientThread.start()

        return handle
    }
}
