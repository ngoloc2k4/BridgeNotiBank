package com.bridgenotibank.app.sync

import android.os.CountDownTimer
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.bridgenotibank.app.crypto.Base64Compat
import com.bridgenotibank.app.crypto.CryptoHelper
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class PairingSessionHandle(
    private val onCancel: () -> Unit
) {
    private val cancelled = AtomicBoolean(false)

    val isCancelled: Boolean
        get() = cancelled.get()

    fun cancel() {
        if (cancelled.compareAndSet(false, true)) {
            onCancel()
        }
    }
}

object NtfyPairingManager {
    private const val TAG = "NtfyPairingManager"
    const val SESSION_DURATION_MS = 10 * 60 * 1000L // 10 minutes

    /**
     * Starts Host Pairing session on Sender device (Máy chính).
     * 1. Generates 6-digit OTP and derives pairTopic.
     * 2. Subscribes to ntfy pairTopic stream.
     * 3. Listens for HELLO:<nonce>, generates session pairKey, and responds with GRANT:<cipher>.
     * 4. Listens for ACK:<nonce> to acknowledge paired receivers.
     * 5. Runs 10-minute countdown timer with tick callbacks.
     */
    fun startHostSession(
        baseUrl: String = NtfyClient.DEFAULT_SERVER_URL,
        channelTopic: String,
        aesKeyBase64: String,
        onOtpReady: (otp6: String, pairTopic: String) -> Unit,
        onTick: (secondsRemaining: Long) -> Unit,
        onDevicePaired: (deviceNonce: String, totalPaired: Int) -> Unit,
        onError: (errorMessage: String) -> Unit,
        onSessionExpired: () -> Unit
    ): PairingSessionHandle {
        val mainHandler = Handler(Looper.getMainLooper())
        val isCancelled = AtomicBoolean(false)
        val pairedDevices = ConcurrentHashMap.newKeySet<String>()

        val otp6 = CryptoHelper.generateOtp6()
        val pairTopic = CryptoHelper.derivePairTopic(otp6)

        var countDownTimer: CountDownTimer? = null
        var listenerThread: Thread? = null

        val handle = PairingSessionHandle {
            isCancelled.set(true)
            try {
                listenerThread?.interrupt()
            } catch (_: Exception) {}
            mainHandler.post {
                try {
                    countDownTimer?.cancel()
                } catch (_: Exception) {}
            }
        }

        // Notify UI with generated OTP
        mainHandler.post {
            onOtpReady(otp6, pairTopic)
        }

        // Start 10-minute countdown timer on UI thread
        mainHandler.post {
            countDownTimer = object : CountDownTimer(SESSION_DURATION_MS, 1000L) {
                override fun onTick(millisUntilFinished: Long) {
                    if (!isCancelled.get()) {
                        onTick(millisUntilFinished / 1000)
                    }
                }

                override fun onFinish() {
                    if (!isCancelled.get()) {
                        isCancelled.set(true)
                        onSessionExpired()
                    }
                }
            }.start()
        }

        // Background thread for stream subscription
        listenerThread = Thread({
            val payloadJson = JSONObject().apply {
                put("channelTopic", channelTopic)
                put("aesKey", aesKeyBase64)
                put("serverUrl", baseUrl)
            }.toString()

            while (!isCancelled.get()) {
                try {
                    NtfyClient.subscribeJsonStream(
                        baseUrl = baseUrl,
                        topic = pairTopic,
                        isCancelled = { isCancelled.get() }
                    ) { msg ->
                        if (isCancelled.get()) return@subscribeJsonStream false

                        val content = msg.message?.trim() ?: ""

                        if (content.startsWith("HELLO:")) {
                            val nonce = content.removePrefix("HELLO:").trim()
                            if (nonce.isNotBlank()) {
                                Log.i(TAG, "Received HELLO from nonce: $nonce. Granting credentials...")
                                val pairKey = CryptoHelper.derivePairKey(otp6, nonce)
                                val cipher = CryptoHelper.encrypt(payloadJson, pairKey)
                                NtfyClient.publish(
                                    baseUrl = baseUrl,
                                    topic = pairTopic,
                                    message = "GRANT:$cipher",
                                    noCache = true,
                                    firebase = false
                                )
                            }
                        } else if (content.startsWith("ACK:")) {
                            val nonce = content.removePrefix("ACK:").trim()
                            if (nonce.isNotBlank()) {
                                pairedDevices.add(nonce)
                                Log.i(TAG, "Received ACK from device nonce: $nonce (Total: ${pairedDevices.size})")
                                mainHandler.post {
                                    if (!isCancelled.get()) {
                                        onDevicePaired(nonce, pairedDevices.size)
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
        listenerThread?.isDaemon = true
        listenerThread?.start()

        return handle
    }

    /**
     * Performs Client Handshake on Receiver / POS device (Máy phụ).
     * 1. Takes 6-digit OTP entered by user and derives pairTopic.
     * 2. Generates random 16-char nonce.
     * 3. Subscribes to pairTopic and sends HELLO:<nonce>.
     * 4. Receives GRANT:<cipher>, decrypts with derived pairKey.
     * 5. Sends ACK:<nonce>, parses channel credentials, and finishes.
     */
    fun performClientHandshake(
        baseUrl: String = NtfyClient.DEFAULT_SERVER_URL,
        otp6: String,
        onStatus: (statusMessage: String) -> Unit,
        onSuccess: (channelTopic: String, aesKeyBase64: String, serverUrl: String) -> Unit,
        onError: (errorMessage: String) -> Unit
    ): PairingSessionHandle {
        val mainHandler = Handler(Looper.getMainLooper())
        val isCancelled = AtomicBoolean(false)
        val cleanOtp = otp6.trim()
        val pairTopic = CryptoHelper.derivePairTopic(cleanOtp)
        val nonce = CryptoHelper.generateRandomNonce(16)
        val hasCompleted = AtomicBoolean(false)

        var clientThread: Thread? = null
        var watchdogThread: Thread? = null
        var helloSenderThread: Thread? = null

        val handle = PairingSessionHandle {
            isCancelled.set(true)
            try {
                clientThread?.interrupt()
                watchdogThread?.interrupt()
                helloSenderThread?.interrupt()
            } catch (_: Exception) {}
        }

        clientThread = Thread({
            mainHandler.post {
                onStatus("Đang kết nối tới kênh ghép nối...")
            }

            // Timeout watchdog (60 seconds)
            watchdogThread = Thread({
                try {
                    Thread.sleep(60_000L)
                    if (!hasCompleted.get() && !isCancelled.get()) {
                        isCancelled.set(true)
                        mainHandler.post {
                            onError("Hết thời gian chờ (60s). Vui lòng đảm bảo máy chính đang mở mã ghép nối và thử lại.")
                        }
                    }
                } catch (_: InterruptedException) {}
            }, "NtfyClientTimeoutWatchdog")
            watchdogThread?.isDaemon = true
            watchdogThread?.start()

            // Routine to send HELLO with retries until GRANT received or cancelled
            helloSenderThread = Thread({
                var attempts = 0
                while (!hasCompleted.get() && !isCancelled.get() && attempts < 8) {
                    attempts++
                    try {
                        Thread.sleep(1200L)
                        if (!hasCompleted.get() && !isCancelled.get()) {
                            Log.d(TAG, "Sending HELLO:$nonce attempt $attempts")
                            NtfyClient.publish(
                                baseUrl = baseUrl,
                                topic = pairTopic,
                                message = "HELLO:$nonce",
                                noCache = true,
                                firebase = false
                            )
                        }
                    } catch (_: Exception) {}
                }
            }, "NtfyClientHelloSender")
            helloSenderThread?.isDaemon = true
            helloSenderThread?.start()

            try {
                NtfyClient.subscribeJsonStream(
                    baseUrl = baseUrl,
                    topic = pairTopic,
                    isCancelled = { isCancelled.get() || hasCompleted.get() }
                ) { msg ->
                    if (isCancelled.get() || hasCompleted.get()) return@subscribeJsonStream false

                    val content = msg.message?.trim() ?: ""

                    if (content.startsWith("GRANT:")) {
                        val cipher = content.removePrefix("GRANT:").trim()
                        mainHandler.post {
                            onStatus("Đã nhận phản hồi từ máy chính. Đang giải mã khóa bảo mật...")
                        }

                        try {
                            val pairKey = CryptoHelper.derivePairKey(cleanOtp, nonce)
                            val plainJson = CryptoHelper.decrypt(cipher, pairKey)
                            val obj = JSONObject(plainJson)
                            val channelTopic = obj.getString("channelTopic")
                            val aesKeyBase64 = obj.getString("aesKey")
                            val srvUrl = obj.optString("serverUrl", baseUrl)

                            // Send ACK
                            NtfyClient.publish(
                                baseUrl = baseUrl,
                                topic = pairTopic,
                                message = "ACK:$nonce",
                                noCache = true,
                                firebase = false
                            )

                            if (hasCompleted.compareAndSet(false, true)) {
                                mainHandler.post {
                                    onSuccess(channelTopic, aesKeyBase64, srvUrl)
                                }
                            }
                            return@subscribeJsonStream false // Exit stream immediately
                        } catch (e: Exception) {
                            Log.e(TAG, "Failed to decrypt GRANT payload", e)
                            if (hasCompleted.compareAndSet(false, true)) {
                                mainHandler.post {
                                    onError("Giải mã khóa thất bại. Vui lòng kiểm tra lại mã 6 số: ${e.message}")
                                }
                            }
                            return@subscribeJsonStream false
                        }
                    }
                    true
                }
            } catch (e: Exception) {
                if (!hasCompleted.get() && !isCancelled.get()) {
                    Log.e(TAG, "Client pairing stream failed", e)
                    if (hasCompleted.compareAndSet(false, true)) {
                        mainHandler.post {
                            onError("Lỗi kết nối tới ntfy: ${e.localizedMessage ?: e.message}")
                        }
                    }
                }
            }
        }, "NtfyClientPairingThread")
        clientThread?.isDaemon = true
        clientThread?.start()

        return handle
    }
}
