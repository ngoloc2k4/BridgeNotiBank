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
    data class Entry(
        val text: String,
        val useAlarmStream: Boolean,
        val enqueuedAtMs: Long,
        /** Đợt 13: ngôn ngữ của câu (song ngữ đọc nối tiếp từng câu). */
        val languageTag: String = "vi-VN"
    )

    private val entries = ArrayDeque<Entry>()

    @Synchronized
    fun offer(text: String, useAlarmStream: Boolean, nowMs: Long, languageTag: String = "vi-VN") {
        // Đợt 26: sweep alert lại có thể gọi TTS nhiều lần khi
        // engine chưa sẵn sàng — cùng câu đang chờ thì không xếp
        // trùng, tránh đọc một giao dịch nhiều lần.
        if (entries.any { it.text == text && it.languageTag == languageTag }) return
        entries.addLast(Entry(text, useAlarmStream, nowMs, languageTag))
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
// Đợt 24: open để test coordinator lấy player qua provider.
open class ReceiverTtsPlayer(context: Context) : TextToSpeech.OnInitListener {

    private val appContext = context.applicationContext
    private val isReady = AtomicBoolean(false)
    private val audioFocus = com.bridgenotibank.app.audio.AudioFocusController(appContext)
    private val activeUtterances = AtomicInteger(0)
    private val utteranceCounter = AtomicLong(0L)
    private val pendingQueue = TtsPendingQueue()
    private val lastInitAttemptMs = AtomicLong(0L)
    @Volatile
    private var tts: TextToSpeech? = null

    // Đợt 13: song ngữ đọc nối tiếp từng câu, chuyển locale trước mỗi
    // câu, câu sau chỉ đọc khi câu trước xong.
    private data class QueuedSegment(
        val segment: com.bridgenotibank.app.audio.TtsSpeechPlan.Segment,
        val useAlarmStream: Boolean
    )
    private val segmentQueue = ArrayDeque<QueuedSegment>()
    private val segmentSpeaking = AtomicBoolean(false)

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
            val config = com.bridgenotibank.app.AppConfigStore(appContext)
            tts?.setSpeechRate(config.ttsSpeechRate)
            tts?.setPitch(config.ttsPitch)
            isReady.set(true)

            tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) = onUtteranceFinished()
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) = onUtteranceFinished()
                override fun onError(utteranceId: String?, errorCode: Int) = onUtteranceFinished()
            })
            // Đợt 9: chỉ đọc câu còn trong TTL, câu cũ bỏ hẳn.
            synchronized(segmentQueue) {
                for (entry in pendingQueue.drain(System.currentTimeMillis())) {
                    segmentQueue.addLast(
                        QueuedSegment(
                            com.bridgenotibank.app.audio.TtsSpeechPlan.Segment(
                                entry.text, entry.languageTag
                            ),
                            entry.useAlarmStream
                        )
                    )
                }
            }
            pumpSegments()
        } else {
            // Đợt 9: ERROR không chết hẳn — câu chờ giữ trong cap/TTL,
            // giao dịch mới sẽ kích hoạt maybeReinit có throttle.
            isReady.set(false)
        }
    }

    /**
     * Speaks incoming credit event if Receiver mode is still active and generation matches.
     * Đợt 13: mẫu câu custom + song ngữ theo cài đặt, như phía Sender.
     */
    open fun speakCredit(
        bankLabel: String,
        amountMinor: Long,
        memo: String? = null,
        timeMs: Long = System.currentTimeMillis(),
        modeProvider: () -> AppMode,
        useAlarmStream: Boolean = false
    ): Boolean {
        if (modeProvider() != AppMode.RECEIVER) return false
        return speakDirect(bankLabel, amountMinor, memo, timeMs, useAlarmStream)
    }

    /**
     * Đọc trực tiếp khi giao dịch đã xác nhận (Receiver/POS, service đã
     * kiểm tra mode). Trả true chỉ khi câu đã đưa vào engine; engine
     * chưa sẵn sàng thì xếp hàng (cap/TTL) + kích hoạt re-init throttle
     * và trả false (đợt 9). Đợt 13: đọc theo kế hoạch custom/song ngữ.
     */
    fun speakDirect(
        bankLabel: String,
        amountMinor: Long,
        memo: String? = null,
        timeMs: Long = System.currentTimeMillis(),
        useAlarmStream: Boolean = false
    ): Boolean {
        val settings = com.bridgenotibank.app.AppConfigStore(appContext).ttsSpeechSettings()
        val segments = com.bridgenotibank.app.audio.TtsSpeechPlan.plan(
            settings, amountMinor, bankLabel, memo, timeMs
        )
        if (!isReady.get() || tts == null) {
            val now = System.currentTimeMillis()
            for (segment in segments) {
                pendingQueue.offer(segment.text, useAlarmStream, now, segment.languageTag)
            }
            maybeReinit()
            return false
        }
        synchronized(segmentQueue) {
            for (segment in segments) segmentQueue.addLast(QueuedSegment(segment, useAlarmStream))
        }
        pumpSegments()
        return true
    }

    private fun pumpSegments() {
        if (!segmentSpeaking.compareAndSet(false, true)) return
        while (true) {
            val next = synchronized(segmentQueue) {
                if (segmentQueue.isEmpty()) null else segmentQueue.removeFirst()
            }
            if (next == null) {
                segmentSpeaking.set(false)
                val hasMore = synchronized(segmentQueue) { segmentQueue.isNotEmpty() }
                if (hasMore) {
                    pumpSegments()
                } else if (activeUtterances.get() <= 0) {
                    audioFocus.abandon()
                }
                return
            }
            if (speakSegmentNow(next)) return
        }
    }

    /** Trả true nếu câu đã vào engine và cần chờ onDone. */
    private fun speakSegmentNow(queued: QueuedSegment): Boolean {
        val engine = tts ?: return false
        val langResult = engine.setLanguage(Locale.forLanguageTag(queued.segment.languageTag))
        if (langResult == TextToSpeech.LANG_MISSING_DATA ||
            langResult == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            // Thiếu dữ liệu ngôn ngữ này: bỏ câu này, đọc phần còn lại.
            android.util.Log.w(
                "ReceiverTtsPlayer",
                "Thiếu dữ liệu giọng ${queued.segment.languageTag}, bỏ câu này"
            )
            return false
        }
        val config = com.bridgenotibank.app.AppConfigStore(appContext)
        engine.setSpeechRate(config.ttsSpeechRate)
        engine.setPitch(config.ttsPitch)
        val streamType = if (queued.useAlarmStream) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC
        val usage = if (queued.useAlarmStream) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA
        audioFocus.request(queued.useAlarmStream)
        activeUtterances.incrementAndGet()
        engine.setAudioAttributes(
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
        val code = engine.speak(queued.segment.text, TextToSpeech.QUEUE_ADD, params, utteranceId)
        if (code != TextToSpeech.SUCCESS) {
            onUtteranceFinished()
            pendingQueue.offer(
                queued.segment.text, queued.useAlarmStream,
                System.currentTimeMillis(), queued.segment.languageTag
            )
            isReady.set(false)
            maybeReinit()
            return false
        }
        return true
    }

    private fun onUtteranceFinished() {
        if (activeUtterances.decrementAndGet() <= 0) {
            activeUtterances.set(0)
        }
        segmentSpeaking.set(false)
        pumpSegments()
    }

    fun stop() {
        runCatching { tts?.stop() }
        synchronized(segmentQueue) { segmentQueue.clear() }
        segmentSpeaking.set(false)
        pendingQueue.clear()
        activeUtterances.set(0)
        audioFocus.abandon()
    }

    fun shutdown() {
        audioFocus.abandon()
        isReady.set(false)
        synchronized(segmentQueue) { segmentQueue.clear() }
        segmentSpeaking.set(false)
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
