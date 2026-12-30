package com.bridgenotibank.app.sync

import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.bridgenotibank.app.crypto.CryptoHelper
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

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

    /** Lộc bấm Chấp nhận trên máy Sender: cấp khóa cho đúng nonce này. */
    fun approvePairing(nonce: String): Boolean =
        !cancelled.get() && onApprove(nonce)

    /** Lộc bấm Từ chối: không cấp gì cho nonce này. */
    fun rejectPairing(nonce: String): Boolean =
        !cancelled.get() && onReject(nonce)
}

/**
 * Ghép đôi ntfy giao thức v3 (đợt 3).
 *
 * Máy Sender mở phiên 10 phút với mã 8 ký tự. Máy phụ gửi
 * HELLO:v3:{nonce,deviceId,deviceName}; HELLO chỉ tạo yêu cầu chờ,
 * khóa chỉ được cấp (GRANT:v3) sau khi Lộc bấm Chấp nhận trên máy Sender.
 * KDF là PBKDF2-HMAC-SHA256. Máy bản cũ (HELLO không v3, topic cũ) được
 * phát hiện qua kênh legacy để báo cập nhật, không bao giờ được cấp khóa.
 */
object NtfyPairingManager {
    private const val TAG = "NtfyPairingManager"
    const val SESSION_DURATION_MS = 10 * 60 * 1000L
    private const val CLIENT_TIMEOUT_MS = 5 * 60 * 1000L
    private const val HELLO_RESEND_MS = 15_000L

    fun startHostSession(
        baseUrl: String = NtfyClient.DEFAULT_SERVER_URL,
        channelTopic: String,
        aesKeyBase64: String,
        onOtpReady: (pairingCode: String, pairTopic: String) -> Unit,
        onTick: (secondsRemaining: Long) -> Unit,
        onPairingRequest: (request: PairingRequest) -> Unit,
        onDevicePaired: (request: PairingRequest, totalPaired: Int) -> Unit,
        onLegacyDeviceDetected: () -> Unit,
        onError: (errorMessage: String) -> Unit,
        onSessionExpired: () -> Unit
    ): PairingSessionHandle {
        val mainHandler = Handler(Looper.getMainLooper())
        val isCancelled = AtomicBoolean(false)
        val sessionExpiresAtMs = System.currentTimeMillis() + SESSION_DURATION_MS
        val gate = PairingGate(sessionExpiresAtMs)
        val publishExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "NtfyPairingPublish").apply { isDaemon = true }
        }
        val pairingCode = CryptoHelper.generatePairingCode(8)

        var countDownTimer: CountDownTimer? = null
        val streamThreads = mutableListOf<Thread>()
        val pairTopicRef = java.util.concurrent.atomic.AtomicReference("")

        fun publishAsync(topic: String, message: String) {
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
                gate.expire()
                streamThreads.forEach { runCatching { it.interrupt() } }
                publishExecutor.shutdownNow()
                mainHandler.post { runCatching { countDownTimer?.cancel() } }
            },
            onApprove = { nonce ->
                val request = gate.approve(nonce, System.currentTimeMillis())
                if (request == null) {
                    false
                } else {
                    // PBKDF2 + publish chạy nền, không chặn UI.
                    publishExecutor.execute {
                        try {
                            val payloadJson = JSONObject().apply {
                                put("channelTopic", channelTopic)
                                put("aesKey", aesKeyBase64)
                                put("serverUrl", baseUrl)
                                put("protocolVersion", CryptoHelper.PAIRING_PROTOCOL_VERSION)
                            }.toString()
                            val pairKey = CryptoHelper.derivePairKey(pairingCode, request.nonce)
                            val cipher = CryptoHelper.encrypt(payloadJson, pairKey)
                            NtfyClient.publish(
                                baseUrl = baseUrl,
                                topic = pairTopicRef.get(),
                                message = PairingProtocol.grantMessage(cipher),
                                noCache = true,
                                firebase = false
                            )
                            Log.i(TAG, "GRANT v3 sent after approval for device ${request.deviceId}")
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
                val request = gate.reject(nonce)
                if (request == null) {
                    false
                } else {
                    publishAsync(
                        pairTopicRef.get(),
                        PairingProtocol.rejectMessage(request.nonce, "REJECTED_BY_SENDER")
                    )
                    true
                }
            }
        )

        // PBKDF2 suy topic chạy nền để không chặn UI.
        val setupThread = Thread({
            try {
                val pairTopic = CryptoHelper.derivePairTopic(pairingCode)
                pairTopicRef.set(pairTopic)
                val legacyTopic = CryptoHelper.deriveLegacyPairTopic(pairingCode)
                if (isCancelled.get()) return@Thread

                mainHandler.post {
                    if (isCancelled.get()) return@post
                    onOtpReady(pairingCode, pairTopic)
                    countDownTimer = object : CountDownTimer(SESSION_DURATION_MS, 1000L) {
                        override fun onTick(millisUntilFinished: Long) {
                            if (!isCancelled.get()) onTick(millisUntilFinished / 1000)
                        }

                        override fun onFinish() {
                            if (!isCancelled.get()) {
                                isCancelled.set(true)
                                gate.expire()
                                onSessionExpired()
                            }
                        }
                    }.start()
                }

                // Kênh v3: HELLO tạo yêu cầu chờ, ACK xác nhận đã nhận khóa.
                val hostThread = Thread({
                    while (!isCancelled.get()) {
                        try {
                            NtfyClient.subscribeJsonStream(
                                baseUrl = baseUrl,
                                topic = pairTopicRef.get(),
                                isCancelled = { isCancelled.get() }
                            ) { msg ->
                                if (isCancelled.get()) return@subscribeJsonStream false
                                val content = msg.message?.trim() ?: ""
                                val hello = PairingProtocol.parseHelloV3(content)
                                when {
                                    hello != null -> {
                                        val (nonce, deviceId, deviceName) = hello
                                        val (decision, request) = gate.onHello(
                                            nonce, deviceId, deviceName,
                                            System.currentTimeMillis()
                                        )
                                        Log.i(TAG, "HELLO v3 from $deviceId -> $decision")
                                        if (decision == PairingGate.HelloDecision.PENDING_NEW &&
                                            request != null
                                        ) {
                                            mainHandler.post {
                                                if (!isCancelled.get()) onPairingRequest(request)
                                            }
                                        }
                                    }
                                    content.startsWith(PairingProtocol.PREFIX_ACK_V3) -> {
                                        val nonce = content
                                            .removePrefix(PairingProtocol.PREFIX_ACK_V3).trim()
                                        val request = gate.onAck(nonce)
                                        if (request != null) {
                                            val total = gate.grantedCount()
                                            mainHandler.post {
                                                if (!isCancelled.get()) {
                                                    onDevicePaired(request, total)
                                                }
                                            }
                                        }
                                    }
                                }
                                true
                            }
                        } catch (e: Exception) {
                            if (!isCancelled.get()) {
                                Log.w(TAG, "Host stream error, retrying in 2s: ${e.message}")
                                try {
                                    Thread.sleep(2000L)
                                } catch (_: InterruptedException) {
                                    break
                                }
                            }
                        }
                    }
                }, "NtfyHostPairingThread")
                hostThread.isDaemon = true
                streamThreads.add(hostThread)
                hostThread.start()

                // Kênh legacy: chỉ phát hiện máy bản cũ để báo cập nhật.
                val legacyThread = Thread({
                    val seenLegacyNonces = HashSet<String>()
                    while (!isCancelled.get()) {
                        try {
                            NtfyClient.subscribeJsonStream(
                                baseUrl = baseUrl,
                                topic = legacyTopic,
                                isCancelled = { isCancelled.get() }
                            ) { msg ->
                                if (isCancelled.get()) return@subscribeJsonStream false
                                val content = msg.message?.trim() ?: ""
                                if (PairingProtocol.isLegacyHello(content)) {
                                    val nonce = content.removePrefix("HELLO:").trim()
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
                            if (!isCancelled.get()) {
                                try {
                                    Thread.sleep(2000L)
                                } catch (_: InterruptedException) {
                                    break
                                }
                            }
                        }
                    }
                }, "NtfyLegacyPairingThread")
                legacyThread.isDaemon = true
                streamThreads.add(legacyThread)
                legacyThread.start()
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

    /**
     * Máy phụ xin ghép: gửi HELLO v3 kèm tên/id thiết bị, chờ Lộc bấm
     * Chấp nhận trên máy Sender (tối đa 5 phút), nhận GRANT v3, gửi ACK v3.
     */
    fun performClientHandshake(
        baseUrl: String = NtfyClient.DEFAULT_SERVER_URL,
        pairingCode: String,
        deviceId: String,
        deviceName: String,
        onStatus: (statusMessage: String) -> Unit,
        onSuccess: (channelTopic: String, aesKeyBase64: String, serverUrl: String) -> Unit,
        onError: (errorMessage: String) -> Unit
    ): PairingSessionHandle {
        val mainHandler = Handler(Looper.getMainLooper())
        val isCancelled = AtomicBoolean(false)
        val cleanCode = CryptoHelper.normalizePairingCode(pairingCode)
        val nonce = CryptoHelper.generateRandomNonce(16)
        val hasCompleted = AtomicBoolean(false)
        val threads = mutableListOf<Thread>()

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
            // PBKDF2 suy topic chạy trong thread nền này.
            val pairTopic = CryptoHelper.derivePairTopic(cleanCode)

            val watchdogThread = Thread({
                try {
                    Thread.sleep(CLIENT_TIMEOUT_MS)
                    if (!hasCompleted.get() && !isCancelled.get()) {
                        failOnce(
                            "Hết thời gian chờ chấp nhận (5 phút). Hãy đảm bảo máy chính " +
                                "đang mở mã ghép nối, đã cập nhật bản mới nhất và bấm " +
                                "Chấp nhận cho thiết bị này, rồi thử lại."
                        )
                    }
                } catch (_: InterruptedException) {}
            }, "NtfyClientTimeoutWatchdog")
            watchdogThread.isDaemon = true
            threads.add(watchdogThread)
            watchdogThread.start()

            val helloSenderThread = Thread({
                var first = true
                while (!hasCompleted.get() && !isCancelled.get()) {
                    try {
                        Thread.sleep(if (first) 1200L else HELLO_RESEND_MS)
                        first = false
                        if (!hasCompleted.get() && !isCancelled.get()) {
                            NtfyClient.publish(
                                baseUrl = baseUrl,
                                topic = pairTopic,
                                message = PairingProtocol.helloMessage(nonce, deviceId, deviceName),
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
                    baseUrl = baseUrl,
                    topic = pairTopic,
                    isCancelled = { isCancelled.get() || hasCompleted.get() }
                ) { msg ->
                    if (isCancelled.get() || hasCompleted.get()) {
                        return@subscribeJsonStream false
                    }
                    val content = msg.message?.trim() ?: ""
                    when {
                        content.startsWith(PairingProtocol.PREFIX_GRANT_V3) -> {
                            val cipher = content
                                .removePrefix(PairingProtocol.PREFIX_GRANT_V3).trim()
                            mainHandler.post {
                                onStatus("Máy chính đã chấp nhận. Đang giải mã khóa bảo mật...")
                            }
                            try {
                                val pairKey = CryptoHelper.derivePairKey(cleanCode, nonce)
                                val plainJson = CryptoHelper.decrypt(cipher, pairKey)
                                val obj = JSONObject(plainJson)
                                val channelTopic = obj.getString("channelTopic")
                                val aesKeyBase64 = obj.getString("aesKey")
                                val srvUrl = obj.optString("serverUrl", baseUrl)
                                NtfyClient.publish(
                                    baseUrl = baseUrl,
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
                                Log.e(TAG, "Failed to decrypt GRANT v3 payload", e)
                                failOnce(
                                    "Giải mã khóa thất bại. Vui lòng kiểm tra lại mã " +
                                        "ghép nối 8 ký tự: ${e.message}"
                                )
                            }
                            false
                        }
                        content.startsWith(PairingProtocol.PREFIX_REJECT_V3) -> {
                            val rest = content.removePrefix(PairingProtocol.PREFIX_REJECT_V3)
                            val rejectNonce = rest.substringBefore(":").trim()
                            if (rejectNonce == nonce) {
                                failOnce(
                                    "Máy chính đã từ chối yêu cầu ghép đôi này. " +
                                        "Hãy tạo mã mới và thử lại nếu đây là thiết bị của bạn."
                                )
                                false
                            } else {
                                true
                            }
                        }
                        content.startsWith("GRANT:") -> {
                            // GRANT không v3 = máy chính bản cũ.
                            failOnce(
                                "Máy chính đang dùng bản cũ chưa hỗ trợ ghép đôi an toàn. " +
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
