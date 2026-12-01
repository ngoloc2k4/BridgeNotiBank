package com.bridgenotibank.app.receiver

import android.content.Context
import android.speech.tts.TextToSpeech
import com.bridgenotibank.app.mode.AppMode
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Text-to-speech player specifically for Receiver Mode.
 * Ticket 14: Optional Vietnamese speech synthesis with immediate generational cutoff on mode change.
 * Note: POS Mode MUST NEVER initialize or invoke this class (Ticket 15).
 */
class ReceiverTtsPlayer(context: Context) : TextToSpeech.OnInitListener {

    private val isReady = AtomicBoolean(false)
    private val currentModeGeneration = AtomicLong(0L)
    private val utteranceCounter = AtomicLong(0L)
    private var tts: TextToSpeech? = null

    init {
        tts = TextToSpeech(context.applicationContext, this)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale("vi", "VN"))
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                // Fallback to default locale if Vietnamese voice pack is not installed
                tts?.language = Locale.getDefault()
            }
            isReady.set(true)
        }
    }

    fun updateModeGeneration(gen: Long) {
        currentModeGeneration.set(gen)
        stop()
    }

    /**
     * Speaks incoming credit event if Receiver mode is still active and generation matches.
     */
    fun speakCredit(
        bankLabel: String,
        formattedAmount: String,
        generation: Long,
        modeProvider: () -> AppMode
    ): Boolean {
        if (!isReady.get() || modeProvider() != AppMode.RECEIVER) {
            return false
        }
        if (generation != currentModeGeneration.get()) {
            return false
        }

        val speechText = "Đã nhận $formattedAmount từ $bankLabel"
        val utteranceId = "credit-$generation-${System.currentTimeMillis()}-${utteranceCounter.incrementAndGet()}"

        val code = tts?.speak(
            speechText,
            TextToSpeech.QUEUE_ADD,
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
