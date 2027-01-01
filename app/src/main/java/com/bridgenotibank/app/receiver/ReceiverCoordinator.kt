package com.bridgenotibank.app.receiver

import com.bridgenotibank.app.audio.TingTingAudioPlayer
import com.bridgenotibank.app.inbox.InboxAlertPolicy
import com.bridgenotibank.app.inbox.InboxEvent
import com.bridgenotibank.app.inbox.InboxRepository
import com.bridgenotibank.app.mode.AppMode
import com.bridgenotibank.app.storage.BridgeDatabaseHelper

sealed class ReceiverEventResult {
    data class Alerted(val eventId: String, val audioPlayed: Boolean, val ttsSpoken: Boolean) : ReceiverEventResult()
    data class Silenced(val eventId: String, val reason: SilenceReason) : ReceiverEventResult()
    data class Duplicate(val eventId: String) : ReceiverEventResult()
}

enum class SilenceReason {
    QUIET_HOURS,
    LATE_EVENT
}

/**
 * End-to-end coordinator for Receiver Mode event processing.
 * Ticket 14: Deduplication, durable inbox commit, cursor advancement,
 * per-weekday quiet hours, 5-minute late-event cutoff, audio & optional TTS.
 */
class ReceiverCoordinator(
    private val inboxRepo: InboxRepository,
    private val quietHoursScheduler: QuietHoursScheduler,
    private val dbHelper: BridgeDatabaseHelper,
    private val audioPlayer: TingTingAudioPlayer,
    // Đợt 24: provider thay vì chụp giá trị lúc tạo. Service tạo ở POS
    // thì ttsPlayer lúc đó null; POS nhận tin tạo player sau, đổi sang
    // Receiver coordinator vẫn giữ null cũ -> TTS chết lặng tới khi
    // service restart. Provider lấy player hiện tại mỗi giao dịch.
    private val ttsPlayerProvider: () -> ReceiverTtsPlayer? = { null },
    private val modeProvider: () -> AppMode = { AppMode.RECEIVER },
    // Đợt 26: poster trả Boolean thật — thông báo bị Android bỏ lặng
    // (thiếu POST_NOTIFICATIONS/kênh tắt) không tính là đã alert.
    private val notificationPoster: ((InboxEvent) -> Boolean)? = null,
    private val silentNotificationPoster: ((InboxEvent) -> Boolean)? = null,
    // Đợt 18: heads-up im lặng khi TingTing/TTS đã là nguồn tiếng.
    private val headsUpSilentNotificationPoster: ((InboxEvent) -> Boolean)? = null
) {

    companion object {
        const val LATE_EVENT_CUTOFF_MS: Long = 5 * 60 * 1000L // 5 minutes
    }

    /**
     * Handles incoming transaction event from the ntfy stream.
     * Guaranteed durable commit before alerting and ACK.
     */
    // Đợt 25: synchronized để live + replay chạy song song không
    // cùng thấy "chưa alerted" rồi chuông đôi; alert xong mới đánh
    // dấu alerted_at nên crash giữa persist và alert còn replay
    // alert lại thay vì Duplicate mất chuông vĩnh viễn.
    @Synchronized
    fun processEvent(
        event: InboxEvent,
        nowMs: Long = System.currentTimeMillis(),
        // Đợt 15: giờ đã sửa lệch theo server ntfy, chỉ dùng để phân
        // loại tin muộn. Quiet hours/lưu trữ vẫn theo đồng hồ máy nhận
        // ([nowMs]) vì lịch im lặng là giờ tường người dùng đặt.
        lateCheckNowMs: Long = nowMs
    ): ReceiverEventResult {
        // 1. Durable SQLite commit
        val isNew = inboxRepo.persistEvent(event, nowMs)
        // Đợt 25: không insert được chưa chắc là Duplicate — dòng cũ
        // chưa alerted (crash giữa persist và alert) phải alert lại
        // bằng dữ liệu đã lưu; đã alerted/tombstone mới Duplicate.
        // Đợt 26: lỗi đọc DB thoáng qua không được nuốt thành
        // DUPLICATE_UNKNOWN rồi tiến cursor mất chuông — ném ra để
        // service không tiến cursor, replay thử lại (dead-letter
        // sau số lần thử tối đa nếu lỗi vĩnh viễn).
        val existing = if (isNew) null else
            inboxRepo.getEventById(event.recipientId, event.eventId)
        val decision = InboxAlertPolicy.decide(
            isNew = isNew,
            existingRowPresent = existing != null,
            existingAlertedAt = existing?.alertedAt,
            tombstoned = !isNew && existing == null &&
                inboxRepo.isTombstoned(event.recipientId, event.eventId)
        )
        if (InboxAlertPolicy.isDuplicate(decision)) {
            return ReceiverEventResult.Duplicate(event.eventId)
        }
        val alertEvent = existing ?: event

        // 2. Advance sequence cursor (đợt 14: lỗi ở bước phụ sau persist
        // không được ném ra ngoài, nếu không replay thành Duplicate và
        // mất chuông của tin đã lưu)
        runCatching {
            if (alertEvent.serverSequence > inboxRepo.getCursor(alertEvent.recipientId)) {
                inboxRepo.advanceCursor(alertEvent.recipientId, alertEvent.serverSequence, nowMs)
            }
        }

        // 3. Evaluate 5-minute late cutoff. Đợt 26: dòng chưa
        // alerted mà tới kịp lúc đầu được miễn cutoff trong trần
        // 30 phút; tin tới muộn thật vẫn im lặng.
        val timelyReAlert = InboxAlertPolicy.isTimelyReAlert(
            decision, alertEvent.observedAt, alertEvent.persistedAt, lateCheckNowMs
        )
        val ageMs = lateCheckNowMs - alertEvent.observedAt
        if (ageMs > LATE_EVENT_CUTOFF_MS && !timelyReAlert) {
            runCatching { silentNotificationPoster?.invoke(alertEvent) }
            // Đợt 25: đã quyết định im lặng = đã xử lý alert, đánh dấu
            // để replay sau không thông báo im lặng lặp lại.
            runCatching {
                inboxRepo.markAlerted(alertEvent.recipientId, alertEvent.eventId, nowMs)
            }
            return ReceiverEventResult.Silenced(alertEvent.eventId, SilenceReason.LATE_EVENT)
        }

        // 4. Evaluate Quiet Hours (đợt 14: fail-open — lỗi đọc lịch im
        // lặng thì vẫn chuông, không câm lặng/mất chuông vì lỗi phụ)
        if (runCatching { quietHoursScheduler.isQuietNow(AppMode.RECEIVER, nowMs) }.getOrDefault(false)) {
            runCatching { silentNotificationPoster?.invoke(alertEvent) }
            // Đợt 26: alert lại tin tới kịp mà đang giờ yên thì giữ
            // chưa alerted để sweep sau giờ yên chuông (trong trần
            // 30 phút), không đánh dấu im lặng vĩnh viễn.
            if (!timelyReAlert) {
                runCatching {
                    inboxRepo.markAlerted(alertEvent.recipientId, alertEvent.eventId, nowMs)
                }
            }
            return ReceiverEventResult.Silenced(alertEvent.eventId, SilenceReason.QUIET_HOURS)
        }

        // 5. Post notification FIRST so audio/TTS errors never block the alert bar.
        // Đợt 18: TingTing/TTS bật thì notification im lặng (vẫn heads-up).
        val tingEnabled = runCatching { dbHelper.isTingTingEnabled(AppMode.RECEIVER) }.getOrDefault(true)
        val ttsEnabled = runCatching { dbHelper.isReceiverTtsEnabled() }.getOrDefault(false)
        var notificationOk = false
        runCatching {
            notificationOk = if ((tingEnabled || ttsEnabled) &&
                headsUpSilentNotificationPoster != null
            ) {
                headsUpSilentNotificationPoster.invoke(alertEvent)
            } else if (notificationPoster != null) {
                notificationPoster.invoke(alertEvent)
            } else {
                false
            }
        }

        var audioPlayed = false
        if (tingEnabled) {
            audioPlayed = runCatching {
                audioPlayer.playForMode(
                    mode = AppMode.RECEIVER,
                    enabledForMode = true,
                    useAlarmStream = runCatching { dbHelper.isUseAlarmAudio() }.getOrDefault(false)
                )
            }.getOrDefault(false)
        }

        var ttsSpoken = false
        val player = runCatching { ttsPlayerProvider() }.getOrNull()
        if (ttsEnabled && player != null) {
            ttsSpoken = runCatching {
                // Đợt 13: mẫu câu custom + song ngữ trong player.
                player.speakCredit(
                    bankLabel = alertEvent.bankLabel,
                    amountMinor = alertEvent.amountMinor,
                    memo = alertEvent.memo,
                    timeMs = alertEvent.observedAt,
                    modeProvider = modeProvider,
                    useAlarmStream = runCatching { dbHelper.isUseAlarmAudio() }.getOrDefault(false)
                )
            }.getOrDefault(false)
        }

        // Đợt 25: chỉ đánh dấu alerted sau khi alert thật sự phát.
        // Mọi kênh đều lỗi thì để chưa alerted cho replay thử lại.
        val anyConfigured = notificationPoster != null ||
            headsUpSilentNotificationPoster != null || tingEnabled ||
            (ttsEnabled && player != null)
        if (InboxAlertPolicy.shouldMarkAlerted(
                anyChannelSucceeded = notificationOk || audioPlayed || ttsSpoken,
                anyChannelConfigured = anyConfigured
            )
        ) {
            runCatching {
                inboxRepo.markAlerted(alertEvent.recipientId, alertEvent.eventId, nowMs)
            }
        }

        return ReceiverEventResult.Alerted(
            eventId = alertEvent.eventId,
            audioPlayed = audioPlayed,
            ttsSpoken = ttsSpoken
        )
    }
}
