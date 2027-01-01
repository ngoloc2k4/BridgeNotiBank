package com.bridgenotibank.app.receiver

import com.bridgenotibank.app.audio.TingTingAudioPlayer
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
    private val notificationPoster: ((InboxEvent) -> Unit)? = null,
    private val silentNotificationPoster: ((InboxEvent) -> Unit)? = null,
    // Đợt 18: heads-up im lặng khi TingTing/TTS đã là nguồn tiếng.
    private val headsUpSilentNotificationPoster: ((InboxEvent) -> Unit)? = null
) {

    companion object {
        const val LATE_EVENT_CUTOFF_MS: Long = 5 * 60 * 1000L // 5 minutes
    }

    /**
     * Handles incoming transaction event from the ntfy stream.
     * Guaranteed durable commit before alerting and ACK.
     */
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
        if (!isNew) {
            return ReceiverEventResult.Duplicate(event.eventId)
        }

        // 2. Advance sequence cursor (đợt 14: lỗi ở bước phụ sau persist
        // không được ném ra ngoài, nếu không replay thành Duplicate và
        // mất chuông của tin đã lưu)
        runCatching {
            if (event.serverSequence > inboxRepo.getCursor(event.recipientId)) {
                inboxRepo.advanceCursor(event.recipientId, event.serverSequence, nowMs)
            }
        }

        // 3. Evaluate 5-minute late cutoff
        val ageMs = lateCheckNowMs - event.observedAt
        if (ageMs > LATE_EVENT_CUTOFF_MS) {
            runCatching { silentNotificationPoster?.invoke(event) }
            return ReceiverEventResult.Silenced(event.eventId, SilenceReason.LATE_EVENT)
        }

        // 4. Evaluate Quiet Hours (đợt 14: fail-open — lỗi đọc lịch im
        // lặng thì vẫn chuông, không câm lặng/mất chuông vì lỗi phụ)
        if (runCatching { quietHoursScheduler.isQuietNow(AppMode.RECEIVER, nowMs) }.getOrDefault(false)) {
            runCatching { silentNotificationPoster?.invoke(event) }
            return ReceiverEventResult.Silenced(event.eventId, SilenceReason.QUIET_HOURS)
        }

        // 5. Post notification FIRST so audio/TTS errors never block the alert bar.
        // Đợt 18: TingTing/TTS bật thì notification im lặng (vẫn heads-up).
        val tingEnabled = runCatching { dbHelper.isTingTingEnabled(AppMode.RECEIVER) }.getOrDefault(true)
        val ttsEnabled = runCatching { dbHelper.isReceiverTtsEnabled() }.getOrDefault(false)
        runCatching {
            if ((tingEnabled || ttsEnabled) && headsUpSilentNotificationPoster != null) {
                headsUpSilentNotificationPoster.invoke(event)
            } else {
                notificationPoster?.invoke(event)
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
                    bankLabel = event.bankLabel,
                    amountMinor = event.amountMinor,
                    memo = event.memo,
                    timeMs = event.observedAt,
                    modeProvider = modeProvider,
                    useAlarmStream = runCatching { dbHelper.isUseAlarmAudio() }.getOrDefault(false)
                )
            }.getOrDefault(false)
        }

        return ReceiverEventResult.Alerted(
            eventId = event.eventId,
            audioPlayed = audioPlayed,
            ttsSpoken = ttsSpoken
        )
    }
}
