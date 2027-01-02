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

    // Đợt 13: song ngữ đọc nối tiếp từng câu, chuyển locale trước mỗi
    // câu và chỉ đọc câu sau khi câu trước xong (onDone), để tiếng Anh
    // không bị đọc bằng giọng Việt hay ngược lại.
    private data class QueuedSegment(val segment: TtsSpeechPlan.Segment, val useAlarmStream: Boolean)
    private val segmentQueue = ArrayDeque<QueuedSegment>()
    private val segmentSpeaking = AtomicBoolean(false)
    @Volatile private var viSupported = false
    @Volatile private var enSupported = false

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

            viSupported = isVietnamese
            val enAvail = tts?.isLanguageAvailable(Locale.US) ?: TextToSpeech.LANG_NOT_SUPPORTED
            enSupported = enAvail >= TextToSpeech.LANG_AVAILABLE
            if (!viSupported || !enSupported) {
                val missing = listOfNotNull(
                    if (viSupported) null else "tiếng Việt",
                    if (enSupported) null else "tiếng Anh"
                ).joinToString(", ")
                statusDescription = "Thiếu dữ liệu giọng $missing trên máy; phần còn lại vẫn đọc"
            }
            val config = com.bridgenotibank.app.AppConfigStore(appContext)
            speechRate = config.ttsSpeechRate
            tts?.setSpeechRate(speechRate)
            tts?.setPitch(config.ttsPitch)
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
            synchronized(segmentQueue) {
                for (entry in pendingQueue.drain(System.currentTimeMillis())) {
                    segmentQueue.addLast(
                        QueuedSegment(
                            TtsSpeechPlan.Segment(entry.text, entry.languageTag),
                            entry.useAlarmStream
                        )
                    )
                }
            }
            pumpSegments()
        } else {
            // Đợt 10: ERROR không chết hẳn — câu chờ giữ trong cap/TTL,
            // giao dịch mới kích hoạt maybeReinit có throttle.
            isReady.set(false)
            statusDescription = "Không thể khởi động TextToSpeech trên máy (Mã lỗi: $status)"
            onReadyCallback?.invoke(false, statusDescription)
        }
    }

    fun isReady(): Boolean = isReady.get()

    /**
     * Ngôn ngữ engine thật sự có dữ liệu giọng trên máy; engine chưa
     * sẵn sàng thì trả danh sách dự phòng để UI vẫn chọn được.
     */
    fun availableLanguageTags(): List<String> {
        val engine = tts
        if (!isReady.get() || engine == null) {
            return TtsSpeechPlan.FALLBACK_LANGUAGE_TAGS
        }
        val tags = runCatching {
            engine.availableLanguages
                .filter {
                    engine.isLanguageAvailable(it) >=
                        TextToSpeech.LANG_AVAILABLE
                }
                .map { it.toLanguageTag() }
                .distinct()
                .sorted()
        }.getOrDefault(emptyList())
        return tags.ifEmpty { TtsSpeechPlan.FALLBACK_LANGUAGE_TAGS }
    }

    /** Đợt 27: hàng đợi đọc có đang bận không — giả lập không chen/evict câu thật. */
    fun isBusy(): Boolean =
        synchronized(segmentQueue) { segmentQueue.isNotEmpty() } ||
            pendingQueue.size() > 0

    fun isVietnameseSupported(): Boolean = isVietnamese

    /** Đợt 13: engine có dữ liệu giọng tiếng Anh không (cho UI cài đặt). */
    fun isEnglishSupported(): Boolean = enSupported

    fun getStatusDescription(): String = statusDescription

    /**
     * Speaks formatted payment receipt.
     * Example: "Đã nhận hai trăm năm mươi nghìn đồng từ MB Bank"
     */
    fun speakCreditPayment(
        amount: Long,
        bankLabel: String,
        useAlarmStream: Boolean = false,
        memo: String? = null,
        timeMs: Long = System.currentTimeMillis()
    ): Boolean {
        // Đợt 13: mẫu câu custom + chế độ ngôn ngữ/song ngữ đã chọn.
        val settings = com.bridgenotibank.app.AppConfigStore(appContext).ttsSpeechSettings()
        val segments = TtsSpeechPlan.plan(settings, amount, bankLabel, memo, timeMs)
        return speakSegments(segments, useAlarmStream)
    }

    /**
     * Đợt 13: đọc các câu theo thứ tự, mỗi câu đúng locale của nó.
     * Engine chưa sẵn sàng thì xếp hàng chờ (cap/TTL) như trước.
     */
    fun speakSegments(segments: List<TtsSpeechPlan.Segment>, useAlarmStream: Boolean = false): Boolean {
        if (shutDown.get() || segments.isEmpty()) return false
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
                // Câu mới có thể vừa vào hàng giữa lúc kiểm tra: thử lại.
                val hasMore = synchronized(segmentQueue) { segmentQueue.isNotEmpty() }
                if (hasMore) {
                    pumpSegments()
                } else if (activeUtterances.get() <= 0) {
                    audioFocus.abandon()
                }
                return
            }
            if (speakSegmentNow(next)) return // chờ onDone/onError đọc tiếp
            // Câu bị bỏ (thiếu dữ liệu ngôn ngữ/engine lỗi đã xếp lại):
            // tiếp tục câu sau, không câm cả kế hoạch.
        }
    }

    /** Trả true nếu câu đã vào engine và cần chờ onDone. */
    private fun speakSegmentNow(queued: QueuedSegment): Boolean {
        val engine = tts ?: return false
        val locale = Locale.forLanguageTag(queued.segment.languageTag)
        val langResult = engine.setLanguage(locale)
        if (langResult == TextToSpeech.LANG_MISSING_DATA ||
            langResult == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            // Thiếu dữ liệu ngôn ngữ này: bỏ câu này, đọc phần còn lại.
            Log.w(TAG, "Thiếu dữ liệu giọng ${queued.segment.languageTag}, bỏ câu này")
            statusDescription = "Thiếu dữ liệu giọng ${queued.segment.languageTag} trên máy; phần còn lại vẫn đọc"
            return false
        }
        val config = com.bridgenotibank.app.AppConfigStore(appContext)
        speechRate = config.ttsSpeechRate
        engine.setSpeechRate(speechRate)
        engine.setPitch(config.ttsPitch)
        val streamType = if (queued.useAlarmStream) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC
        val usage = if (queued.useAlarmStream) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA
        engine.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        audioFocus.request(queued.useAlarmStream)
        activeUtterances.incrementAndGet()
        val utteranceId = "tts-${System.currentTimeMillis()}-${utteranceCounter.incrementAndGet()}"
        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, streamType)
        }
        val code = engine.speak(queued.segment.text, TextToSpeech.QUEUE_ADD, params, utteranceId)
        if (code != TextToSpeech.SUCCESS) {
            onUtteranceFinished()
            Log.w(TAG, "TTS speak failed with code=$code, re-initializing engine")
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

    fun setSpeechRate(rate: Float) {
        speechRate = rate.coerceIn(0.8f, 1.3f)
        if (isReady.get()) {
            tts?.setSpeechRate(speechRate)
        }
    }

    fun speakText(text: String, useAlarmStream: Boolean = false): Boolean =
        speakSegments(listOf(TtsSpeechPlan.Segment(text, "vi-VN")), useAlarmStream)

    private fun onUtteranceFinished() {
        if (activeUtterances.decrementAndGet() <= 0) {
            activeUtterances.set(0)
        }
        // Đợt 13: câu xong thì đọc câu tiếp theo trong kế hoạch song ngữ.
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
        shutDown.set(true)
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
