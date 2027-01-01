package com.bridgenotibank.app.pos

import com.bridgenotibank.app.audio.TingTingAudioPlayer
import com.bridgenotibank.app.inbox.InboxEvent
import com.bridgenotibank.app.inbox.InboxRepository
import com.bridgenotibank.app.mode.AppMode
import com.bridgenotibank.app.receiver.QuietHoursScheduler
import com.bridgenotibank.app.storage.BridgeDatabaseHelper

sealed class PosEventResult {
    data class Alerted(val eventId: String, val audioPlayed: Boolean, val bannerShown: Boolean) : PosEventResult()
    data class Silenced(val eventId: String, val reason: PosSilenceReason) : PosEventResult()
    data class Duplicate(val eventId: String) : PosEventResult()
}

enum class PosSilenceReason {
    QUIET_HOURS,
    LATE_EVENT
}

/**
 * Coordinator POS: inbox giới hạn 50 sự kiện, chuông TingTing, quiet hours
 * theo ngày, cutoff sự kiện muộn 5 phút. TTS số tiền do NtfyReceiverService
 * đọc sau khi Alerted nếu ttsEnabled (đợt 4: doc khớp hành vi thật).
 */
class PosCoordinator(
    private val inboxRepo: InboxRepository,
    private val quietHoursScheduler: QuietHoursScheduler,
    private val dbHelper: BridgeDatabaseHelper,
    private val audioPlayer: TingTingAudioPlayer,
    private val overlayController: PosOverlayController? = null,
    private val notificationFallback: ((InboxEvent) -> Unit)? = null,
    private val silentNotificationFallback: ((InboxEvent) -> Unit)? = null,
    // Đợt 18: bản heads-up im lặng khi TingTing/TTS đã là nguồn tiếng,
    // tránh chuông hệ thống + TingTing kêu đôi mỗi giao dịch.
    private val headsUpSilentNotificationFallback: ((InboxEvent) -> Unit)? = null,
    // Đợt 24: tắt "Cửa Sổ Nổi" thì banner Tier-1 POS cũng phải tắt.
    // Trước đây coordinator không biết overlayEnabled nên banner vẫn
    // hiện mỗi giao dịch dù người dùng đã tắt cửa sổ nổi.
    private val overlayEnabledProvider: () -> Boolean = { true }
) {
    companion object {
        const val HISTORY_LIMIT = 50
        const val LATE_EVENT_CUTOFF_MS = 5 * 60 * 1000L // 5 minutes
    }

    /** Xử lý sự kiện POS; TTS nằm ở service, không nằm trong coordinator này. */
    fun processEvent(
        event: InboxEvent,
        nowMs: Long = System.currentTimeMillis(),
        // Đợt 15: giờ đã sửa lệch theo server ntfy, chỉ dùng để phân
        // loại tin muộn. Quiet hours/lưu trữ vẫn theo đồng hồ máy nhận
        // ([nowMs]) vì lịch im lặng là giờ tường người dùng đặt.
        lateCheckNowMs: Long = nowMs
    ): PosEventResult {
        // 1. Durable SQLite commit
        val isNew = inboxRepo.persistEvent(event, nowMs)
        if (!isNew) {
            return PosEventResult.Duplicate(event.eventId)
        }

        // 2. Strict 50-event bounded history pruning (đợt 14: lỗi bước phụ
        // sau persist không ném ra ngoài, tránh replay Duplicate mất chuông)
        runCatching { inboxRepo.pruneToHistoryLimit(event.recipientId, HISTORY_LIMIT) }

        // 3. Advance sequence cursor
        runCatching {
            if (event.serverSequence > inboxRepo.getCursor(event.recipientId)) {
                inboxRepo.advanceCursor(event.recipientId, event.serverSequence, nowMs)
            }
        }

        // 4. Check 5-minute late-event cutoff
        val ageMs = lateCheckNowMs - event.observedAt
        if (ageMs > LATE_EVENT_CUTOFF_MS) {
            runCatching { silentNotificationFallback?.invoke(event) }
            return PosEventResult.Silenced(event.eventId, PosSilenceReason.LATE_EVENT)
        }

        // 5. Check Quiet Hours (đợt 14: fail-open — lỗi đọc lịch thì vẫn chuông)
        if (runCatching { quietHoursScheduler.isQuietNow(AppMode.POS, nowMs) }.getOrDefault(false)) {
            runCatching { silentNotificationFallback?.invoke(event) }
            return PosEventResult.Silenced(event.eventId, PosSilenceReason.QUIET_HOURS)
        }

        // 6. Post notification FIRST so audio/overlay errors never block the alert bar.
        // Đợt 18: TingTing/TTS bật thì notification phải im lặng (vẫn
        // heads-up) — một nguồn tiếng duy nhất, không chuông đôi.
        val tingEnabled = runCatching { dbHelper.isTingTingEnabled(AppMode.POS) }.getOrDefault(true)
        val ttsEnabled = runCatching { dbHelper.isReceiverTtsEnabled() }.getOrDefault(false)
        runCatching {
            if ((tingEnabled || ttsEnabled) && headsUpSilentNotificationFallback != null) {
                headsUpSilentNotificationFallback.invoke(event)
            } else {
                notificationFallback?.invoke(event)
            }
        }

        var audioPlayed = false
        if (tingEnabled) {
            audioPlayed = runCatching {
                audioPlayer.playForMode(
                    mode = AppMode.POS,
                    enabledForMode = true,
                    useAlarmStream = runCatching { dbHelper.isUseAlarmAudio() }.getOrDefault(false)
                )
            }.getOrDefault(false)
        }

        var bannerShown = false
        val controller = overlayController
        val overlayEnabled = runCatching { overlayEnabledProvider() }.getOrDefault(true)
        if (overlayEnabled && controller != null && controller.canDrawOverlays()) {
            runCatching {
                controller.showOrReplaceBanner(event)
                bannerShown = true
            }
        }

        return PosEventResult.Alerted(
            eventId = event.eventId,
            audioPlayed = audioPlayed,
            bannerShown = bannerShown
        )
    }
}
