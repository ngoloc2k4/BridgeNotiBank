package com.bridgenotibank.app.receiver

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import com.bridgenotibank.app.mode.AppMode
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Text-to-speech cho Receiver và POS (đợt 4: doc khớp hành vi thật — POS
 * đọc số tiền qua speakDirect khi ttsEnabled, không còn quy định Ticket 15
 * cấm TTS ở POS). Mode được kiểm tra ở coordinator/service trước khi gọi.
 */
class ReceiverTtsPlayer(context: Context) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private val isReady = AtomicBoolean(false)
    private val audioFocus = com.bridgenotibank.app.audio.AudioFocusController(appContext)
    private val activeUtterances = AtomicInteger(0)
    private val utteranceCounter = AtomicLong(0L)
    private val pendingQueue = ArrayDeque<Pair<String, Boolean>>()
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

            tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) = onUtteranceFinished()
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = onUtteranceFinished()
                override fun onError(utteranceId: String?, errorCode: Int) = onUtteranceFinished()
            })
            val toDrain: List<Pair<String, Boolean>>
            synchronized(pendingQueue) {
                toDrain = pendingQueue.toList()
                pendingQueue.clear()
            }
            for ((speechText, useAlarm) in toDrain) {
                speakInternal(speechText, useAlarm)
            }
        }
    }

    /**
     * Speaks incoming credit event if Receiver mode is still active and generation matches.
     */
    fun speakCredit(
        bankLabel: String,
        formattedAmount: String,
        modeProvider: () -> AppMode,
        useAlarmStream: Boolean = false
    ): Boolean {
        if (modeProvider() != AppMode.RECEIVER) return false
        return speakDirect(bankLabel, formattedAmount, useAlarmStream)
    }

    /** Đọc trực tiếp khi giao dịch đã xác nhận (Receiver/POS, service đã kiểm tra mode). */
    fun speakDirect(
        bankLabel: String,
        formattedAmount: String,
        useAlarmStream: Boolean = false
    ): Boolean {
        val speechText = "Đã nhận $formattedAmount từ $bankLabel"
        if (!isReady.get() || tts == null) {
            synchronized(pendingQueue) {
                pendingQueue.addLast(speechText to useAlarmStream)
            }
            return true
        }
        return speakInternal(speechText, useAlarmStream)
    }

    private fun speakInternal(speechText: String, useAlarmStream: Boolean): Boolean {
        tts?.setSpeechRate(com.bridgenotibank.app.AppConfigStore(appContext).ttsSpeechRate)
        val streamType = if (useAlarmStream) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC
        val usage = if (useAlarmStream) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA
        audioFocus.request(useAlarmStream)
        activeUtterances.incrementAndGet()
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
        val utteranceId = "credit-${System.currentTimeMillis()}-${utteranceCounter.incrementAndGet()}"
        val code = tts?.speak(
            speechText,
            TextToSpeech.QUEUE_ADD,
            params,
            utteranceId
        )
        if (code != TextToSpeech.SUCCESS) {
            onUtteranceFinished()
            synchronized(pendingQueue) {
                pendingQueue.addLast(speechText to useAlarmStream)
            }
            isReady.set(false)
            runCatching { tts?.shutdown() }
            initEngine()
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
        activeUtterances.set(0)
        audioFocus.abandon()
    }

    fun shutdown() {
        audioFocus.abandon()
        isReady.set(false)
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
    }
}
