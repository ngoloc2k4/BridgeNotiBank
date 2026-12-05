package com.bridgenotibank.app.receiver

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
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

    private val appContext = context.applicationContext
    private val isReady = AtomicBoolean(false)
    private val currentModeGeneration = AtomicLong(1L)
    private val utteranceCounter = AtomicLong(0L)
    private val pendingQueue = ArrayDeque<Triple<String, Long, Boolean>>()
    private var tts: TextToSpeech? = null

    init {
        initEngine()
    }

    private fun initEngine() {
        runCatching {
            tts = if (com.bridgenotibank.app.audio.AppTtsPlayer.isGoogleTtsInstalled(appContext)) {
                TextToSpeech(appContext, this, com.bridgenotibank.app.audio.AppTtsPlayer.GOOGLE_TTS_PACKAGE)
            } else {
                TextToSpeech(appContext, this)
            }
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale("vi", "VN"))
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                val genericResult = tts?.setLanguage(Locale("vi"))
                if (genericResult == TextToSpeech.LANG_MISSING_DATA || genericResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.language = Locale.getDefault()
                }
            }
            tts?.setSpeechRate(com.bridgenotibank.app.AppConfigStore(appContext).ttsSpeechRate)
            isReady.set(true)

            val toDrain: List<Triple<String, Long, Boolean>>
            synchronized(pendingQueue) {
                toDrain = pendingQueue.toList()
                pendingQueue.clear()
            }
            for ((speechText, gen, useAlarm) in toDrain) {
                if (gen == currentModeGeneration.get()) {
                    speakInternal(speechText, gen, useAlarm)
                }
            }
        }
    }

    fun updateModeGeneration(gen: Long) {
        currentModeGeneration.set(gen)
        synchronized(pendingQueue) { pendingQueue.clear() }
        stop()
    }

    /**
     * Speaks incoming credit event if Receiver mode is still active and generation matches.
     */
    fun speakCredit(
        bankLabel: String,
        formattedAmount: String,
        generation: Long,
        modeProvider: () -> AppMode,
        useAlarmStream: Boolean = false
    ): Boolean {
        if (modeProvider() != AppMode.RECEIVER || generation != currentModeGeneration.get()) {
            return false
        }

        val speechText = "Đã nhận $formattedAmount từ $bankLabel"
        if (!isReady.get() || tts == null) {
            synchronized(pendingQueue) {
                pendingQueue.addLast(Triple(speechText, generation, useAlarmStream))
            }
            return true
        }
        return speakInternal(speechText, generation, useAlarmStream)
    }

    /**
     * Direct TTS invocation when an incoming transaction alert is confirmed,
     * independent of notification bar or mode restrictions.
     */
    fun speakDirect(
        bankLabel: String,
        formattedAmount: String,
        useAlarmStream: Boolean = false
    ): Boolean {
        val gen = currentModeGeneration.get()
        val speechText = "Đã nhận $formattedAmount từ $bankLabel"
        if (!isReady.get() || tts == null) {
            synchronized(pendingQueue) {
                pendingQueue.addLast(Triple(speechText, gen, useAlarmStream))
            }
            return true
        }
        return speakInternal(speechText, gen, useAlarmStream)
    }

    private fun speakInternal(speechText: String, generation: Long, useAlarmStream: Boolean): Boolean {
        tts?.setSpeechRate(com.bridgenotibank.app.AppConfigStore(appContext).ttsSpeechRate)
        val streamType = if (useAlarmStream) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC
        val usage = if (useAlarmStream) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA
        runCatching {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            @Suppress("DEPRECATION")
            am?.requestAudioFocus(null, streamType, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        }
        tts?.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, streamType)
        }
        val utteranceId = "credit-$generation-${System.currentTimeMillis()}-${utteranceCounter.incrementAndGet()}"
        val code = tts?.speak(
            speechText,
            TextToSpeech.QUEUE_ADD,
            params,
            utteranceId
        )
        if (code != TextToSpeech.SUCCESS) {
            synchronized(pendingQueue) {
                pendingQueue.addLast(Triple(speechText, generation, useAlarmStream))
            }
            isReady.set(false)
            runCatching { tts?.shutdown() }
            initEngine()
            return false
        }
        return true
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
