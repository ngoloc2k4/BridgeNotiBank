package com.bridgenotibank.app.inbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Đợt 25: quyết định replay/alerted + trần tombstone (logic thuần). */
class InboxAlertPolicyTest {

    @Test
    fun `new event alerts`() {
        assertEquals(
            InboxAlertPolicy.ReplayDecision.ALERT_NEW,
            InboxAlertPolicy.decide(true, false, null, false)
        )
    }

    @Test
    fun `existing unalerted row re-alerts instead of duplicate`() {
        val decision = InboxAlertPolicy.decide(false, true, null, false)
        assertEquals(InboxAlertPolicy.ReplayDecision.RE_ALERT_UNALERTED, decision)
        assertFalse(InboxAlertPolicy.isDuplicate(decision))
    }

    @Test
    fun `existing alerted row is silent duplicate`() {
        val decision = InboxAlertPolicy.decide(false, true, 123L, false)
        assertEquals(InboxAlertPolicy.ReplayDecision.DUPLICATE_ALERTED, decision)
        assertTrue(InboxAlertPolicy.isDuplicate(decision))
    }

    @Test
    fun `pruned row with tombstone is silent duplicate`() {
        val decision = InboxAlertPolicy.decide(false, false, null, true)
        assertEquals(InboxAlertPolicy.ReplayDecision.DUPLICATE_TOMBSTONED, decision)
        assertTrue(InboxAlertPolicy.isDuplicate(decision))
    }

    @Test
    fun `unknown non-insert is safe duplicate`() {
        assertEquals(
            InboxAlertPolicy.ReplayDecision.DUPLICATE_UNKNOWN,
            InboxAlertPolicy.decide(false, false, null, false)
        )
    }

    @Test
    fun `mark alerted only when a channel fired or none configured`() {
        assertTrue(InboxAlertPolicy.shouldMarkAlerted(true, true))
        assertFalse(InboxAlertPolicy.shouldMarkAlerted(false, true))
        assertTrue(InboxAlertPolicy.shouldMarkAlerted(false, false))
    }

    @Test
    fun `tombstone cutoff is 30 days and excess respects cap`() {
        val now = 1_700_000_000_000L
        assertEquals(now - TombstonePolicy.RETENTION_MS, TombstonePolicy.cutoffMs(now))
        assertEquals(0, TombstonePolicy.excessCount(5000))
        assertEquals(3, TombstonePolicy.excessCount(5003))
        assertEquals(0, TombstonePolicy.excessCount(10, 0))
    }
}
