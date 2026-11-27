package com.bridgenotibank.app.audio

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Global Android Text-To-Speech engine for announcing incoming bank transactions.
 */
class AppTtsPlayer(context: Context) : TextToSpeech.OnInitListener {

    private val isReady = AtomicBoolean(false)
    private var tts: TextToSpeech? = null

    init {
        tts = TextToSpeech(context.applicationContext, this)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale("vi", "VN"))
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.language = Locale.getDefault()
            }
            tts?.setSpeechRate(1.05f)
            isReady.set(true)
        }
    }

    fun isReady(): Boolean = isReady.get()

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
        if (!isReady.get() || tts == null) return false
        val utteranceId = "tts-${System.currentTimeMillis()}"
        val code = tts?.speak(
            text,
            TextToSpeech.QUEUE_FLUSH,
            null,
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
}
