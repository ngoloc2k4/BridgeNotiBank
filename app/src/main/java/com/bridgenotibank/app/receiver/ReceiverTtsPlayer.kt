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
 * Hàng đợi câu chờ TTS khởi tạo (đợt 9): tối đa [MAX_PENDING] câu,
 * câu chờ quá [TTL_MS] bị bỏ khi drain. Trước đây hàng đợi không giới
 * hạn/không TTL: engine lỗi kéo dài thì giao dịch dồn lại, engine sống
 * lại đọc một tràng số tiền cũ gây hiểu nhầm là tiền vừa vào. Khi đầy,
 * bỏ câu CŨ nhất — câu mới nhất là giao dịch gần nhất, đáng đọc nhất.
 * Thuần Kotlin + đồng hồ truyền vào để test không cần Android.
 */
class TtsPendingQueue(
    private val maxPending: Int = MAX_PENDING,
    private val ttlMs: Long = TTL_MS
) {
    data class Entry(val text: String, val useAlarmStream: Boolean, val enqueuedAtMs: Long)

    private val entries = ArrayDeque<Entry>()

    @Synchronized
    fun offer(text: String, useAlarmStream: Boolean, nowMs: Long) {
        entries.addLast(Entry(text, useAlarmStream, nowMs))
        while (entries.size > maxPending) entries.removeFirst()
    }

    /** Lấy mọi câu còn hạn (tuổi <= TTL), xóa hàng đợi. Câu quá hạn bị bỏ. */
    @Synchronized
    fun drain(nowMs: Long): List<Entry> {
        val fresh = entries.filter { nowMs - it.enqueuedAtMs <= ttlMs }
        entries.clear()
        return fresh
    }

    @Synchronized
    fun clear() = entries.clear()

    @Synchronized
    fun size(): Int = entries.size

    companion object {
        const val MAX_PENDING: Int = 3
        const val TTL_MS: Long = 60_000L
    }
}

/**
 * Text-to-speech cho Receiver và POS (đợt 4: doc khớp hành vi thật — POS
 * đọc số tiền qua speakDirect khi ttsEnabled, không còn quy định Ticket 15
 * cấm TTS ở POS). Mode được kiểm tra ở coordinator/service trước khi gọi.
 *
 * Đợt 9: hàng đợi chờ có cap/TTL ([TtsPendingQueue]); onInit ERROR
 * không còn chết hẳn — giao dịch mới kích hoạt re-init có throttle
 * [REINIT_THROTTLE_MS]; speakDirect trả false khi câu chỉ được xếp
 * hàng (chưa đọc) để caller không báo "đã đọc" sai.
 */
class ReceiverTtsPlayer(context: Context) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private val isReady = AtomicBoolean(false)
    private val audioFocus = com.bridgenotibank.app.audio.AudioFocusController(appContext)
    private val activeUtterances = AtomicInteger(0)
    private val utteranceCounter = AtomicLong(0L)
    private val pendingQueue = TtsPendingQueue()
    private val lastInitAttemptMs = AtomicLong(0L)
    @Volatile
    private var tts: TextToSpeech? = null

    init {
        initEngine()
    }

    private fun initEngine() {
        lastInitAttemptMs.set(System.currentTimeMillis())
        runCatching {
            tts = if (com.bridgenotibank.app.audio.AppTtsPlayer.isGoogleTtsInstalled(appContext)) {
                TextToSpeech(appContext, this, com.bridgenotibank.app.audio.AppTtsPlayer.GOOGLE_TTS_PACKAGE)
            } else {
                TextToSpeech(appContext, this)
            }
        }.onFailure {
            isReady.set(false)
        }
    }

    /**
     * Đợt 9: thử khởi tạo lại engine khi chưa sẵn sàng, tối đa một lần
     * mỗi [REINIT_THROTTLE_MS] để engine lỗi cứng không bị tạo lại liên
     * tục theo từng giao dịch.
     */
    private fun maybeReinit(nowMs: Long = System.currentTimeMillis()) {
        if (isReady.get()) return
        val last = lastInitAttemptMs.get()
        if (nowMs - last < REINIT_THROTTLE_MS) return
        if (!lastInitAttemptMs.compareAndSet(last, nowMs)) return
        runCatching { tts?.shutdown() }
        tts = null
        initEngine()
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
            // Đợt 9: chỉ đọc câu còn trong TTL, câu cũ bỏ hẳn.
            for (entry in pendingQueue.drain(System.currentTimeMillis())) {
                speakInternal(entry.text, entry.useAlarmStream)
            }
        } else {
            // Đợt 9: ERROR không chết hẳn — câu chờ giữ trong cap/TTL,
            // giao dịch mới sẽ kích hoạt maybeReinit có throttle.
            isReady.set(false)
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

    /**
     * Đọc trực tiếp khi giao dịch đã xác nhận (Receiver/POS, service đã
     * kiểm tra mode). Trả true chỉ khi câu đã đưa vào engine; engine
     * chưa sẵn sàng thì xếp hàng (cap/TTL) + kích hoạt re-init throttle
     * và trả false (đợt 9).
     */
    fun speakDirect(
        bankLabel: String,
        formattedAmount: String,
        useAlarmStream: Boolean = false
    ): Boolean {
        val speechText = "Đã nhận $formattedAmount từ $bankLabel"
        if (!isReady.get() || tts == null) {
            pendingQueue.offer(speechText, useAlarmStream, System.currentTimeMillis())
            maybeReinit()
            return false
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
            pendingQueue.offer(speechText, useAlarmStream, System.currentTimeMillis())
            isReady.set(false)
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
        /** Đợt 9: giãn cách tối thiểu giữa hai lần thử khởi tạo lại engine. */
        const val REINIT_THROTTLE_MS: Long = 30_000L
    }
}
