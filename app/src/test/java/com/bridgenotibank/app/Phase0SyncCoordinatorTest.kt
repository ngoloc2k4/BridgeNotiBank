package com.bridgenotibank.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Phase0SyncCoordinatorTest {

    private class FakeInboxStore : Phase0InboxStore {
        private var currentCursor: Long = 0L
        val events = LinkedHashMap<String, Phase0Event>()
        val popupShown = HashMap<String, Long>()
        val ackSent = HashMap<String, Long>()

        override fun getCursor(): Long = currentCursor

        override fun advanceCursor(sequence: Long) {
            if (sequence > currentCursor) currentCursor = sequence
        }

        override fun persistEvent(event: Phase0Event, fcmReceivedAt: Long?, dbPersistedAt: Long): Boolean {
            if (events.containsKey(event.eventId)) return false
            events[event.eventId] = event
            return true
        }

        override fun markPopupShown(eventId: String, popupShownAt: Long) {
            popupShown[eventId] = popupShownAt
        }

        override fun markAckSent(eventId: String, ackSentAt: Long) {
            ackSent[eventId] = ackSentAt
        }
    }

    @Test
    fun `Variant A persists idempotently, triggers alert, and sends ACK telemetry`() {
        var now = 1700000005000L
        val store = FakeInboxStore()
        val acks = mutableListOf<Phase0AckTelemetry>()
        val shownEvents = mutableListOf<String>()

        val coordinator = Phase0SyncCoordinator(
            deviceId = "pos-android7-01",
            store = store,
            transport = object : Phase0Transport {
                override fun syncSince(cursor: Long): SyncResponse = error("Not expected in Variant A")
                override fun sendAck(telemetry: Phase0AckTelemetry): Boolean {
                    acks.add(telemetry)
                    return true
                }
            },
            alertSink = object : Phase0AlertSink {
                override fun showEventAlert(event: Phase0Event): Long {
                    shownEvents.add(event.eventId)
                    return now + 15
                }
            },
            clock = { now }
        )

        val payload = mapOf(
            "variant" to "A",
            "eventId" to "evt-a1",
            "bankLabel" to "TPBank",
            "amountMinor" to "150000",
            "observedAt" to "1700000004900",
            "serverAcceptedAt" to "1700000004920",
            "serverSequence" to "1"
        )

        assertEquals(1, coordinator.handleFcmMessage(payload, fcmReceivedAt = 1700000004980L))
        // Duplicate FCM delivery must not re-alert or re-ACK
        assertEquals(0, coordinator.handleFcmMessage(payload, fcmReceivedAt = 1700000005100L))

        assertEquals(1, store.events.size)
        assertEquals(1L, store.getCursor())
        assertEquals(listOf("evt-a1"), shownEvents)
        assertEquals(1, acks.size)
        assertEquals(1700000004980L, acks[0].fcmReceivedAt)
        assertEquals(1700000005015L, acks[0].popupShownAt)
    }

    @Test
    fun `Variant B wakes on hintSequence, syncs paginated cursor, and skips alert for events older than 5 minutes`() {
        val now = 1700001000000L
        val store = FakeInboxStore()
        val acks = mutableListOf<Phase0AckTelemetry>()
        val shownEvents = mutableListOf<String>()

        val staleEvent = Phase0Event(
            serverSequence = 1L,
            eventId = "evt-old",
            variant = "B",
            bankLabel = "TPBank",
            direction = "credit",
            amountMinor = "100000",
            currency = "VND",
            scale = 0,
            accountMasked = "***1234",
            observedAt = now - (6 * 60_000L), // 6 minutes old -> exceeds 5m cutoff
            serverAcceptedAt = now - (6 * 60_000L)
        )
        val freshEvent = Phase0Event(
            serverSequence = 2L,
            eventId = "evt-fresh",
            variant = "B",
            bankLabel = "VCB",
            direction = "credit",
            amountMinor = "200000",
            currency = "VND",
            scale = 0,
            accountMasked = "***5678",
            observedAt = now - 2_000L, // 2 seconds old -> fresh
            serverAcceptedAt = now - 2_000L
        )

        val coordinator = Phase0SyncCoordinator(
            deviceId = "pos-android7-01",
            store = store,
            transport = object : Phase0Transport {
                override fun syncSince(cursor: Long): SyncResponse = when (cursor) {
                    0L -> SyncResponse(0L, 1L, 2L, true, listOf(staleEvent))
                    1L -> SyncResponse(1L, 2L, 2L, false, listOf(freshEvent))
                    else -> SyncResponse(cursor, cursor, 2L, false, emptyList())
                }

                override fun sendAck(telemetry: Phase0AckTelemetry): Boolean {
                    acks.add(telemetry)
                    return true
                }
            },
            alertSink = object : Phase0AlertSink {
                override fun showEventAlert(event: Phase0Event): Long {
                    shownEvents.add(event.eventId)
                    return now + 10
                }
            },
            clock = { now }
        )

        val synced = coordinator.handleFcmMessage(
            mapOf("variant" to "B", "hintSequence" to "2"),
            fcmReceivedAt = now - 50
        )

        assertEquals(2, synced)
        assertEquals(2, store.events.size)
        assertEquals(2L, store.getCursor())
        // Stale event is saved and ACKed, but NOT alerted
        assertEquals(listOf("evt-fresh"), shownEvents)
        assertEquals(2, acks.size)
        assertNull(acks.first { it.eventId == "evt-old" }.popupShownAt)
        assertEquals(now + 10, acks.first { it.eventId == "evt-fresh" }.popupShownAt)
    }
}
