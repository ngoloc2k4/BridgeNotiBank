package com.bridgenotibank.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase0PayloadParserTest {

    @Test
    fun `parses Variant A minimal event payload`() {
        val msg = Phase0PayloadParser.parseFcmData(
            mapOf(
                "variant" to "A",
                "eventId" to "evt-100",
                "bankLabel" to "TPBank",
                "amountMinor" to "150000",
                "currency" to "VND",
                "scale" to "0",
                "accountMasked" to "***1234",
                "observedAt" to "1700000001000",
                "serverAcceptedAt" to "1700000001010",
                "serverSequence" to "7"
            )
        )
        assertTrue(msg is FcmProbeMessage.VariantA)
        val evt = (msg as FcmProbeMessage.VariantA).event
        assertEquals("evt-100", evt.eventId)
        assertEquals("credit", evt.direction)
        assertEquals("150000", evt.amountMinor)
        assertEquals(7L, evt.serverSequence)
    }

    @Test
    fun `parses Variant B signal-only hintSequence`() {
        val msg = Phase0PayloadParser.parseFcmData(
            mapOf(
                "variant" to "B",
                "hintSequence" to "42"
            )
        )
        assertTrue(msg is FcmProbeMessage.VariantB)
        assertEquals(42L, (msg as FcmProbeMessage.VariantB).hintSequence)
    }

    @Test
    fun `rejects non-numeric amountMinor or missing fields`() {
        assertNull(
            Phase0PayloadParser.parseFcmData(
                mapOf(
                    "variant" to "A",
                    "eventId" to "evt-bad",
                    "bankLabel" to "TPBank",
                    "amountMinor" to "-5000",
                    "observedAt" to "1700000001000",
                    "serverSequence" to "1"
                )
            )
        )
        assertNull(Phase0PayloadParser.parseFcmData(mapOf("variant" to "B", "hintSequence" to "0")))
        assertNull(
            Phase0PayloadParser.parseFcmData(
                mapOf(
                    "variant" to "A",
                    "eventId" to "evt-zero",
                    "bankLabel" to "TPBank",
                    "direction" to "credit",
                    "amountMinor" to "0",
                    "observedAt" to "1700000001000",
                    "serverSequence" to "2"
                )
            )
        )
        assertNull(
            Phase0PayloadParser.parseFcmData(
                mapOf(
                    "variant" to "A",
                    "eventId" to "evt-debit",
                    "bankLabel" to "TPBank",
                    "direction" to "debit",
                    "amountMinor" to "50000",
                    "observedAt" to "1700000001000",
                    "serverSequence" to "3"
                )
            )
        )
    }

    @Test
    fun `parses sync response and filters out non-credit rows`() {
        val raw = """
            {
              "cursor": 0,
              "nextCursor": 2,
              "latestSequence": 2,
              "hasMore": false,
              "events": [
                {
                  "serverSequence": 1,
                  "eventId": "evt-1",
                  "variant": "B",
                  "bankLabel": "VCB",
                  "direction": "credit",
                  "amountMinor": "250000",
                  "currency": "VND",
                  "scale": 0,
                  "accountMasked": "***9999",
                  "observedAt": 1700000001000,
                  "serverAcceptedAt": 1700000001020
                },
                {
                  "serverSequence": 2,
                  "eventId": "evt-2",
                  "variant": "B",
                  "bankLabel": "VCB",
                  "direction": "debit",
                  "amountMinor": "50000",
                  "observedAt": 1700000002000,
                  "serverAcceptedAt": 1700000002020
                }
              ]
            }
        """.trimIndent()

        val resp = Phase0PayloadParser.parseSyncResponse(raw)
        assertEquals(2L, resp.nextCursor)
        assertEquals(1, resp.events.size)
        assertEquals("evt-1", resp.events[0].eventId)
        assertNotNull(resp.events[0].amountMinor)
    }
}
