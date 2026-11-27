package com.bridgenotibank.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Global Android Text-To-Speech engine for announcing incoming bank transactions.
 * Configured with Vietnamese voice support, audio attributes, and queueing while engine initializes.
 */
class AppTtsPlayer(
    context: Context,
    private val onReadyCallback: ((Boolean, String) -> Unit)? = null
) : TextToSpeech.OnInitListener {

    private val isReady = AtomicBoolean(false)
    private var isVietnamese = false
    private var tts: TextToSpeech? = null
    private var pendingSpeech: String? = null
    private var statusDescription = "Đang khởi tạo TTS..."

    init {
        try {
            tts = TextToSpeech(context.applicationContext, this)
        } catch (e: Exception) {
            statusDescription = "Lỗi khởi tạo TTS: ${e.message}"
            Log.e(TAG, "Failed to instantiate TextToSpeech", e)
        }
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
                val defLocale = Locale.getDefault()
                tts?.setLanguage(defLocale)
                isVietnamese = false
                statusDescription = "Giọng đọc mặc định máy (${defLocale.language})"
            }

            tts?.setSpeechRate(1.02f)
            tts?.setPitch(1.0f)
            isReady.set(true)
            onReadyCallback?.invoke(true, statusDescription)

            // Auto-speak any pending transaction announcement requested before init finished
            pendingSpeech?.let { text ->
                speakText(text)
                pendingSpeech = null
            }
        } else {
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
    fun speakCreditPayment(amount: Long, bankLabel: String): Boolean {
        val spokenWords = VietnameseCurrencySpeller.toSpokenWords(amount)
        val cleanBank = bankLabel.trim()
        val speechText = "Đã nhận $spokenWords từ $cleanBank"
        return speakText(speechText)
    }

    fun speakText(text: String): Boolean {
        if (!isReady.get() || tts == null) {
            // Queue speech so it will be voiced immediately when TTS engine finishes initializing
            pendingSpeech = text
            return true
        }

        val utteranceId = "tts-${System.currentTimeMillis()}"
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }

        val code = tts?.speak(
            text,
            TextToSpeech.QUEUE_FLUSH,
            params,
            utteranceId
        )
        return code == TextToSpeech.SUCCESS
    }

    fun stop() {
        runCatching { tts?.stop() }
    }

    fun shutdown() {
        isReady.set(false)
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }

    companion object {
        private const val TAG = "AppTtsPlayer"
    }
}
