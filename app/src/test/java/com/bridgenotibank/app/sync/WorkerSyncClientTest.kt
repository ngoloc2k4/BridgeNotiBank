package com.bridgenotibank.app.sync

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkerSyncClientTest {

    @Test
    fun `parseSyncResponse filters debit and zero-amount rows and parses valid credits`() {
        val raw = """
            {
              "success": true,
              "cursor": 5,
              "events": [
                {
                  "eventId": "evt-1",
                  "serverSequence": 4,
                  "senderId": "owner-1",
                  "sourcePackage": "com.VCB",
                  "bankLabel": "Vietcombank",
                  "direction": "credit",
                  "amountMinor": 150000,
                  "currency": "VND",
                  "scale": 0,
                  "accountMasked": "***1234",
                  "memo": "Cafe",
                  "observedAt": 1700000001000,
                  "acceptedAt": 1700000001050
                },
                {
                  "eventId": "evt-debit",
                  "serverSequence": 5,
                  "direction": "debit",
                  "amountMinor": 50000
                },
                {
                  "eventId": "evt-zero",
                  "serverSequence": 6,
                  "direction": "credit",
                  "amountMinor": 0
                }
              ]
            }
        """.trimIndent()

        val (cursor, events) = WorkerSyncClient.parseSyncResponse(raw, 0L, "recv-1")
        assertEquals(5L, cursor)
        assertEquals(1, events.size)
        assertEquals("evt-1", events[0].eventId)
        assertEquals(150_000L, events[0].amountMinor)
        assertEquals("recv-1", events[0].recipientId)
    }
}
