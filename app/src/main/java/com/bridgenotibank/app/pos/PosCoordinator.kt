package com.bridgenotibank.app.pos

import com.bridgenotibank.app.audio.TingTingAudioPlayer
import com.bridgenotibank.app.inbox.InboxAlertPolicy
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
 * theo ngày, cutoff sự kiện muộn 5 phút. Đợt 26: TTS số tiền đọc ngay
 * trong coordinator từ dòng đã lưu và tính vào alerted_at (trước đây
 * service đọc từ payload replay sau Alerted, ngoài dấu alerted).
 */
class PosCoordinator(
    private val inboxRepo: InboxRepository,
    private val quietHoursScheduler: QuietHoursScheduler,
    private val dbHelper: BridgeDatabaseHelper,
    private val audioPlayer: TingTingAudioPlayer,
    private val overlayController: PosOverlayController? = null,
    // Đợt 26: poster trả Boolean thật — thông báo bị Android bỏ lặng
    // (thiếu POST_NOTIFICATIONS/kênh tắt) không được tính là đã alert.
    private val notificationFallback: ((InboxEvent) -> Boolean)? = null,
    private val silentNotificationFallback: ((InboxEvent) -> Boolean)? = null,
    // Đợt 18: bản heads-up im lặng khi TingTing/TTS đã là nguồn tiếng,
    // tránh chuông hệ thống + TingTing kêu đôi mỗi giao dịch.
    private val headsUpSilentNotificationFallback: ((InboxEvent) -> Boolean)? = null,
    // Đợt 26: đọc TTS từ dòng đã lưu, kết quả tính vào markAlerted.
    private val ttsSpeaker: ((InboxEvent) -> Boolean)? = null,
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
    // Đợt 25: synchronized + alerted_at như ReceiverCoordinator —
    // crash giữa persist và alert thì replay alert lại, không mất
    // chuông; live/replay song song không chuông đôi.
    @Synchronized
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
        // Đợt 25: dòng cũ chưa alerted phải alert lại; đã alerted
        // hoặc còn tombstone (dòng đã prune khỏi 50) mới Duplicate.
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
            return PosEventResult.Duplicate(event.eventId)
        }
        val alertEvent = existing ?: event

        // 2. Strict 50-event bounded history pruning (đợt 14: lỗi bước phụ
        // sau persist không ném ra ngoài, tránh replay Duplicate mất chuông).
        // Đợt 25: chỉ prune khi dòng mới; alert lại dòng cũ không prune
        // để không tự xóa dòng sắp đánh dấu alerted.
        if (isNew) {
            runCatching {
                inboxRepo.pruneToHistoryLimit(alertEvent.recipientId, HISTORY_LIMIT, nowMs)
            }
        }

        // 3. Advance sequence cursor
        runCatching {
            if (alertEvent.serverSequence > inboxRepo.getCursor(alertEvent.recipientId)) {
                inboxRepo.advanceCursor(alertEvent.recipientId, alertEvent.serverSequence, nowMs)
            }
        }

        // 4. Check 5-minute late-event cutoff. Đợt 26: dòng chưa
        // alerted mà tới kịp lúc đầu (crash/kênh lỗi) được miễn
        // cutoff trong trần 30 phút — replay/sweep sau 10 phút vẫn
        // chuông; tin tới muộn thật vẫn im lặng.
        val timelyReAlert = InboxAlertPolicy.isTimelyReAlert(
            decision, alertEvent.observedAt, alertEvent.persistedAt, lateCheckNowMs
        )
        val ageMs = lateCheckNowMs - alertEvent.observedAt
        if (ageMs > LATE_EVENT_CUTOFF_MS && !timelyReAlert) {
            runCatching { silentNotificationFallback?.invoke(alertEvent) }
            // Đợt 25: đã quyết định im lặng = đã xử lý, đánh dấu alerted.
            runCatching {
                inboxRepo.markAlerted(alertEvent.recipientId, alertEvent.eventId, nowMs)
            }
            return PosEventResult.Silenced(alertEvent.eventId, PosSilenceReason.LATE_EVENT)
        }

        // 5. Check Quiet Hours (đợt 14: fail-open — lỗi đọc lịch thì vẫn chuông)
        if (runCatching { quietHoursScheduler.isQuietNow(AppMode.POS, nowMs) }.getOrDefault(false)) {
            runCatching { silentNotificationFallback?.invoke(alertEvent) }
            // Đợt 26: alert lại tin tới kịp mà đang giờ yên thì giữ
            // chưa alerted để sweep sau giờ yên chuông (trong trần
            // 30 phút), không đánh dấu im lặng vĩnh viễn. Tin mới
            // trong giờ yên vẫn đánh dấu như cũ.
            if (!timelyReAlert) {
                runCatching {
                    inboxRepo.markAlerted(alertEvent.recipientId, alertEvent.eventId, nowMs)
                }
            }
            return PosEventResult.Silenced(alertEvent.eventId, PosSilenceReason.QUIET_HOURS)
        }

        // 6. Post notification FIRST so audio/overlay errors never block the alert bar.
        // Đợt 18: TingTing/TTS bật thì notification phải im lặng (vẫn
        // heads-up) — một nguồn tiếng duy nhất, không chuông đôi.
        val tingEnabled = runCatching { dbHelper.isTingTingEnabled(AppMode.POS) }.getOrDefault(true)
        val ttsEnabled = runCatching { dbHelper.isReceiverTtsEnabled() }.getOrDefault(false)
        var notificationOk = false
        runCatching {
            notificationOk = if ((tingEnabled || ttsEnabled) &&
                headsUpSilentNotificationFallback != null
            ) {
                headsUpSilentNotificationFallback.invoke(alertEvent)
            } else if (notificationFallback != null) {
                notificationFallback.invoke(alertEvent)
            } else {
                false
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
                controller.showOrReplaceBanner(alertEvent)
                bannerShown = true
            }
        }

        // Đợt 26: TTS đọc từ dòng đã lưu ngay trong coordinator.
        var ttsSpoken = false
        val speaker = ttsSpeaker
        if (ttsEnabled && speaker != null) {
            ttsSpoken = runCatching { speaker.invoke(alertEvent) }
                .getOrDefault(false)
        }

        // Đợt 25/26: đánh dấu alerted sau khi alert phát; mọi kênh
        // (kể cả TTS) đều lỗi/bị bỏ lặng thì để chưa alerted cho
        // sweep/replay thử lại.
        val anyConfigured = notificationFallback != null ||
            headsUpSilentNotificationFallback != null || tingEnabled ||
            bannerShown || (ttsEnabled && ttsSpeaker != null)
        if (InboxAlertPolicy.shouldMarkAlerted(
                anyChannelSucceeded = notificationOk || audioPlayed ||
                    bannerShown || ttsSpoken,
                anyChannelConfigured = anyConfigured
            )
        ) {
            runCatching {
                inboxRepo.markAlerted(alertEvent.recipientId, alertEvent.eventId, nowMs)
            }
        }

        return PosEventResult.Alerted(
            eventId = alertEvent.eventId,
            audioPlayed = audioPlayed,
            bannerShown = bannerShown
        )
    }
}
