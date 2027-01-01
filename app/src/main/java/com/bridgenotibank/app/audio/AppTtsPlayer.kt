package com.bridgenotibank.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.util.Log
import com.bridgenotibank.app.receiver.TtsPendingQueue
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Global Android Text-To-Speech engine for announcing incoming bank transactions.
 * Configured with Vietnamese voice support, audio attributes, and queueing while engine initializes.
 *
 * Đợt 10: ngang ReceiverTtsPlayer (đợt 9) — hàng đợi chờ dùng chung
 * [TtsPendingQueue] (tối đa 3 câu, TTL 60 giây, bỏ câu cũ nhất khi đầy)
 * thay ArrayDeque không giới hạn; onInit ERROR không chết hẳn, giao
 * dịch mới kích hoạt re-init có throttle [REINIT_THROTTLE_MS];
 * speakText trả false khi câu chỉ xếp hàng. Trước đây engine lỗi kéo
 * dài thì câu dồn vô hạn rồi đọc một tràng số tiền cũ, và init lỗi
 * một lần là Sender câm hẳn tới khi service khởi tạo lại.
 */
class AppTtsPlayer(
    context: Context,
    private val onReadyCallback: ((Boolean, String) -> Unit)? = null
) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private val isReady = AtomicBoolean(false)
    private var isVietnamese = false
    private var tts: TextToSpeech? = null
    private val pendingQueue = TtsPendingQueue()
    private val lastInitAttemptMs = AtomicLong(0L)
    private val shutDown = AtomicBoolean(false)
    private val utteranceCounter = java.util.concurrent.atomic.AtomicLong(0L)
    private var speechRate = 1.0f
    private var statusDescription = "Đang khởi tạo TTS..."
    private val audioFocus = AudioFocusController(appContext)
    private val activeUtterances = java.util.concurrent.atomic.AtomicInteger(0)

    init {
        initEngine()
    }

    private fun initEngine() {
        lastInitAttemptMs.set(System.currentTimeMillis())
        try {
            tts = if (isGoogleTtsInstalled(appContext)) {
                TextToSpeech(appContext, this, GOOGLE_TTS_PACKAGE)
            } else {
                TextToSpeech(appContext, this)
            }
        } catch (e: Exception) {
            statusDescription = "Lỗi khởi tạo TTS: ${e.message}"
            Log.e(TAG, "Failed to instantiate TextToSpeech", e)
        }
    }

    /**
     * Đợt 10: thử khởi tạo lại engine khi chưa sẵn sàng, tối đa một
     * lần mỗi [REINIT_THROTTLE_MS]. Sau shutdown không hồi sinh.
     */
    private fun maybeReinit(nowMs: Long = System.currentTimeMillis()) {
        if (isReady.get() || shutDown.get()) return
        val last = lastInitAttemptMs.get()
        if (nowMs - last < REINIT_THROTTLE_MS) return
        if (!lastInitAttemptMs.compareAndSet(last, nowMs)) return
        runCatching { tts?.shutdown() }
        tts = null
        initEngine()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val audioAttrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            tts?.setAudioAttributes(audioAttrs)

            val viLocale = Locale("vi", "VN")
            val viGeneric = Locale("vi")
            val availVn = tts?.isLanguageAvailable(viLocale) ?: TextToSpeech.LANG_NOT_SUPPORTED
            val availVi = tts?.isLanguageAvailable(viGeneric) ?: TextToSpeech.LANG_NOT_SUPPORTED

            if (availVn >= TextToSpeech.LANG_AVAILABLE) {
                tts?.setLanguage(viLocale)
                isVietnamese = true
                statusDescription = "Giọng đọc tiếng Việt (vi-VN) sẵn sàng"
            } else if (availVi >= TextToSpeech.LANG_AVAILABLE) {
                tts?.setLanguage(viGeneric)
                isVietnamese = true
                statusDescription = "Giọng đọc tiếng Việt (vi) sẵn sàng"
            } else {
                val directTry = tts?.setLanguage(viLocale) ?: TextToSpeech.LANG_NOT_SUPPORTED
                if (directTry >= TextToSpeech.LANG_AVAILABLE) {
                    isVietnamese = true
                    statusDescription = "Giọng đọc tiếng Việt (vi-VN) sẵn sàng"
                } else {
                    val defLocale = Locale.getDefault()
                    tts?.setLanguage(defLocale)
                    isVietnamese = false
                    statusDescription = "Giọng đọc mặc định máy (${defLocale.language})"
                }
            }

            speechRate = com.bridgenotibank.app.AppConfigStore(appContext).ttsSpeechRate
            tts?.setSpeechRate(speechRate)
            tts?.setPitch(1.0f)
            tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) = onUtteranceFinished()
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    Log.w(TAG, "TTS utterance error: $utteranceId")
                    onUtteranceFinished()
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    Log.w(TAG, "TTS utterance error: $utteranceId code=$errorCode")
                    onUtteranceFinished()
                }
            })
            isReady.set(true)
            onReadyCallback?.invoke(true, statusDescription)

            // Đợt 10: chỉ đọc câu còn trong TTL, câu cũ bỏ hẳn.
            for (entry in pendingQueue.drain(System.currentTimeMillis())) {
                speakText(entry.text, entry.useAlarmStream)
            }
        } else {
            // Đợt 10: ERROR không chết hẳn — câu chờ giữ trong cap/TTL,
            // giao dịch mới kích hoạt maybeReinit có throttle.
            isReady.set(false)
            statusDescription = "Không thể khởi động TextToSpeech trên máy (Mã lỗi: $status)"
            onReadyCallback?.invoke(false, statusDescription)
        }
    }

    fun isReady(): Boolean = isReady.get()

    fun isVietnameseSupported(): Boolean = isVietnamese

    fun getStatusDescription(): String = statusDescription

    /**
     * Speaks formatted payment receipt.
     * Example: "Đã nhận hai trăm năm mươi nghìn đồng từ MB Bank"
     */
    fun speakCreditPayment(amount: Long, bankLabel: String, useAlarmStream: Boolean = false): Boolean {
        val spokenWords = VietnameseCurrencySpeller.toSpokenWords(amount)
        val cleanBank = bankLabel.trim()
        val speechText = "Đã nhận $spokenWords từ $cleanBank"
        return speakText(speechText, useAlarmStream)
    }

    fun setSpeechRate(rate: Float) {
        speechRate = rate.coerceIn(0.8f, 1.3f)
        if (isReady.get()) {
            tts?.setSpeechRate(speechRate)
        }
    }

    fun speakText(text: String, useAlarmStream: Boolean = false): Boolean {
        if (shutDown.get()) return false
        if (!isReady.get() || tts == null) {
            pendingQueue.offer(text, useAlarmStream, System.currentTimeMillis())
            maybeReinit()
            return false
        }

        speechRate = com.bridgenotibank.app.AppConfigStore(appContext).ttsSpeechRate
        tts?.setSpeechRate(speechRate)

        val streamType = if (useAlarmStream) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC
        val usage = if (useAlarmStream) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA
        tts?.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )

        audioFocus.request(useAlarmStream)
        activeUtterances.incrementAndGet()
        val utteranceId = "tts-${System.currentTimeMillis()}-${utteranceCounter.incrementAndGet()}"
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, streamType)
        }

        val code = tts?.speak(
            text,
            TextToSpeech.QUEUE_ADD,
            params,
            utteranceId
        )
        if (code != TextToSpeech.SUCCESS) {
            onUtteranceFinished()
            Log.w(TAG, "TTS speak failed with code=$code, re-initializing engine")
            pendingQueue.offer(text, useAlarmStream, System.currentTimeMillis())
            isReady.set(false)
            // Đợt 10: re-init qua maybeReinit có throttle thay vì tạo
            // engine mới ngay mỗi lần speak lỗi.
            maybeReinit()
            return false
        }
        return true
    }

    private fun onUtteranceFinished() {
        if (activeUtterances.decrementAndGet() <= 0) {
            activeUtterances.set(0)
            audioFocus.abandon()
        }
    }

    fun stop() {
        runCatching { tts?.stop() }
        pendingQueue.clear()
        activeUtterances.set(0)
        audioFocus.abandon()
    }

    fun shutdown() {
        shutDown.set(true)
        audioFocus.abandon()
        isReady.set(false)
        pendingQueue.clear()
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }

    companion object {
        private const val TAG = "AppTtsPlayer"

        /** Đợt 10: giãn cách tối thiểu giữa hai lần thử khởi tạo lại engine. */
        const val REINIT_THROTTLE_MS: Long = 30_000L
        const val GOOGLE_TTS_PACKAGE = "com.google.android.tts"

        fun isGoogleTtsInstalled(context: Context): Boolean {
            return try {
                context.packageManager.getPackageInfo(GOOGLE_TTS_PACKAGE, 0)
                true
            } catch (_: Exception) {
                false
            }
        }
    }
}
