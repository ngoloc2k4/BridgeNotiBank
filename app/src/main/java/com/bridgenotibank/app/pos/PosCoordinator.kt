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
 * Hardened Coordinator for POS Mode on low-RAM Android 7+ terminals.
 * Ticket 15: Strictly bounded 50-event Inbox history, zero TTS initialization,
 * Ting Ting chime (USAGE_ALARM option), per-weekday quiet hours and 5-min late cutoff.
 */
class PosCoordinator(
    private val inboxRepo: InboxRepository,
    private val quietHoursScheduler: QuietHoursScheduler,
    private val dbHelper: BridgeDatabaseHelper,
    private val audioPlayer: TingTingAudioPlayer,
    private val overlayController: PosOverlayController? = null,
    private val notificationFallback: ((InboxEvent) -> Unit)? = null,
    private val silentNotificationFallback: ((InboxEvent) -> Unit)? = null
) {
    companion object {
        const val HISTORY_LIMIT = 50
        const val LATE_EVENT_CUTOFF_MS = 5 * 60 * 1000L // 5 minutes
    }

    /**
     * Processes an incoming event in POS mode with strictly bounded memory footprint.
     * ZERO TTS calls are made here or anywhere in POS lifecycle.
     */
    fun processEvent(
        event: InboxEvent,
        nowMs: Long = System.currentTimeMillis()
    ): PosEventResult {
        // 1. Durable SQLite commit
        val isNew = inboxRepo.persistEvent(event, nowMs)
        if (!isNew) {
            return PosEventResult.Duplicate(event.eventId)
        }

        // 2. Strict 50-event bounded history pruning
        inboxRepo.pruneToHistoryLimit(event.recipientId, HISTORY_LIMIT)

        // 3. Advance sequence cursor
        if (event.serverSequence > inboxRepo.getCursor(event.recipientId)) {
            inboxRepo.advanceCursor(event.recipientId, event.serverSequence, nowMs)
        }

        // 4. Check 5-minute late-event cutoff
        val ageMs = nowMs - event.observedAt
        if (ageMs > LATE_EVENT_CUTOFF_MS) {
            runCatching { silentNotificationFallback?.invoke(event) }
            return PosEventResult.Silenced(event.eventId, PosSilenceReason.LATE_EVENT)
        }

        // 5. Check Quiet Hours
        if (quietHoursScheduler.isQuietNow(AppMode.POS, nowMs)) {
            runCatching { silentNotificationFallback?.invoke(event) }
            return PosEventResult.Silenced(event.eventId, PosSilenceReason.QUIET_HOURS)
        }

        // 6. Post notification FIRST so audio/overlay errors never block the alert bar
        runCatching { notificationFallback?.invoke(event) }

        var audioPlayed = false
        if (dbHelper.isTingTingEnabled(AppMode.POS)) {
            audioPlayed = runCatching {
                audioPlayer.playForMode(
                    mode = AppMode.POS,
                    enabledForMode = true,
                    useAlarmStream = dbHelper.isUseAlarmAudio()
                )
            }.getOrDefault(false)
        }

        var bannerShown = false
        val controller = overlayController
        if (controller != null && controller.canDrawOverlays()) {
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
