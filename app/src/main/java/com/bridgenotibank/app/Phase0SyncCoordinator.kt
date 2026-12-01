package com.bridgenotibank.app

interface Phase0InboxStore {
    fun getCursor(): Long
    fun advanceCursor(sequence: Long)
    fun persistEvent(
        event: Phase0Event,
        fcmReceivedAt: Long?,
        dbPersistedAt: Long
    ): Boolean

    fun markPopupShown(eventId: String, popupShownAt: Long)
    fun markAckSent(eventId: String, ackSentAt: Long)
}

interface Phase0Transport {
    fun syncSince(cursor: Long): SyncResponse
    fun sendAck(telemetry: Phase0AckTelemetry): Boolean
}

interface Phase0AlertSink {
    fun showEventAlert(event: Phase0Event): Long
}

class Phase0SyncCoordinator(
    private val deviceId: String,
    private val store: Phase0InboxStore,
    private val transport: Phase0Transport,
    private val alertSink: Phase0AlertSink,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        const val LATE_EVENT_CUTOFF_MS: Long = 5 * 60_000L
    }

    fun handleFcmMessage(data: Map<String, String>, fcmReceivedAt: Long = clock()): Int {
        return when (val msg = Phase0PayloadParser.parseFcmData(data)) {
            is FcmProbeMessage.VariantA -> {
                val persistedAt = clock()
                val inserted = store.persistEvent(msg.event, fcmReceivedAt, persistedAt)
                if (msg.event.serverSequence > store.getCursor()) {
                    store.advanceCursor(msg.event.serverSequence)
                }
                if (inserted) {
                    notifyAndAck(msg.event, fcmReceivedAt, persistedAt)
                    1
                } else {
                    0
                }
            }

            is FcmProbeMessage.VariantB -> {
                syncCatchUp(fcmReceivedAt = fcmReceivedAt)
            }

            null -> 0
        }
    }

    fun syncCatchUp(fcmReceivedAt: Long? = null): Int {
        var newCount = 0
        var pages = 0
        while (pages < 20) {
            pages++
            val currentCursor = store.getCursor()
            val response = try {
                transport.syncSince(currentCursor)
            } catch (_: Exception) {
                break
            }
            for (event in response.events) {
                try {
                    val persistedAt = clock()
                    val inserted = store.persistEvent(event, fcmReceivedAt, persistedAt)
                    if (inserted) {
                        newCount++
                        notifyAndAck(event, fcmReceivedAt, persistedAt)
                    }
                } catch (_: Exception) {
                    // Continue processing remaining events in page
                }
            }
            if (response.nextCursor > currentCursor) {
                store.advanceCursor(response.nextCursor)
            }
            if (!response.hasMore || response.nextCursor <= currentCursor) {
                break
            }
        }
        return newCount
    }

    private fun notifyAndAck(event: Phase0Event, fcmReceivedAt: Long?, persistedAt: Long) {
        val ageMs = clock() - event.observedAt
        val popupShownAt: Long? = if (ageMs <= LATE_EVENT_CUTOFF_MS) {
            try {
                val shown = alertSink.showEventAlert(event)
                store.markPopupShown(event.eventId, shown)
                shown
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        val ackSentAt = clock()
        val ok = transport.sendAck(
            Phase0AckTelemetry(
                deviceId = deviceId,
                eventId = event.eventId,
                fcmReceivedAt = fcmReceivedAt,
                dbPersistedAt = persistedAt,
                popupShownAt = popupShownAt,
                ackSentAt = ackSentAt
            )
        )
        if (ok) {
            store.markAckSent(event.eventId, ackSentAt)
        }
    }
}
