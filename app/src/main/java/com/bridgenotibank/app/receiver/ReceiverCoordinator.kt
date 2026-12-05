package com.bridgenotibank.app.receiver

import com.bridgenotibank.app.Phase0AmountFormatter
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
    private val ttsPlayer: ReceiverTtsPlayer? = null,
    private val modeProvider: () -> AppMode = { AppMode.RECEIVER },
    private val modeGenerationProvider: () -> Long = { 1L },
    private val notificationPoster: ((InboxEvent) -> Unit)? = null,
    private val silentNotificationPoster: ((InboxEvent) -> Unit)? = null
) {

    companion object {
        const val LATE_EVENT_CUTOFF_MS: Long = 5 * 60 * 1000L // 5 minutes
    }

    /**
     * Handles incoming transaction event from FCM or Cursor sync.
     * Guaranteed durable commit before alerting and ACK.
     */
    fun processEvent(
        event: InboxEvent,
        nowMs: Long = System.currentTimeMillis()
    ): ReceiverEventResult {
        // 1. Durable SQLite commit
        val isNew = inboxRepo.persistEvent(event, nowMs)
        if (!isNew) {
            return ReceiverEventResult.Duplicate(event.eventId)
        }

        // 2. Advance sequence cursor
        if (event.serverSequence > inboxRepo.getCursor(event.recipientId)) {
            inboxRepo.advanceCursor(event.recipientId, event.serverSequence, nowMs)
        }

        // 3. Evaluate 5-minute late cutoff
        val ageMs = nowMs - event.observedAt
        if (ageMs > LATE_EVENT_CUTOFF_MS) {
            runCatching { silentNotificationPoster?.invoke(event) }
            return ReceiverEventResult.Silenced(event.eventId, SilenceReason.LATE_EVENT)
        }

        // 4. Evaluate Quiet Hours
        if (quietHoursScheduler.isQuietNow(AppMode.RECEIVER, nowMs)) {
            runCatching { silentNotificationPoster?.invoke(event) }
            return ReceiverEventResult.Silenced(event.eventId, SilenceReason.QUIET_HOURS)
        }

        // 5. Post notification FIRST so audio/TTS errors never block the alert bar
        runCatching { notificationPoster?.invoke(event) }

        var audioPlayed = false
        if (dbHelper.isTingTingEnabled(AppMode.RECEIVER)) {
            audioPlayed = runCatching {
                audioPlayer.playForMode(
                    mode = AppMode.RECEIVER,
                    enabledForMode = true,
                    useAlarmStream = dbHelper.isUseAlarmAudio()
                )
            }.getOrDefault(false)
        }

        var ttsSpoken = false
        val player = ttsPlayer
        if (dbHelper.isReceiverTtsEnabled() && player != null) {
            ttsSpoken = runCatching {
                val spokenOrFormatted = if (event.currency.equals("VND", ignoreCase = true) && event.scale == 0) {
                    com.bridgenotibank.app.audio.VietnameseCurrencySpeller.toSpokenWords(event.amountMinor)
                } else {
                    Phase0AmountFormatter.formatCredit(
                        event.amountMinor.toString(),
                        event.currency,
                        event.scale
                    )
                }
                player.speakCredit(
                    bankLabel = event.bankLabel,
                    formattedAmount = spokenOrFormatted,
                    generation = modeGenerationProvider(),
                    modeProvider = modeProvider,
                    useAlarmStream = dbHelper.isUseAlarmAudio()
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
