package com.bridgenotibank.app.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeLockPolicyTest {
    @Test fun timeoutIsBounded() {
        assertEquals(3 * 60 * 1000L, WakeLockPolicy.TIMEOUT_MS)
        assertTrue(WakeLockPolicy.RENEW_AFTER_MS < WakeLockPolicy.TIMEOUT_MS)
    }
    @Test fun renewOnlyWhenDue() {
        assertTrue(WakeLockPolicy.shouldRenew(0L, 1_000L))
        assertFalse(WakeLockPolicy.shouldRenew(1_000L, 1_000L + WakeLockPolicy.RENEW_AFTER_MS - 1))
        assertTrue(WakeLockPolicy.shouldRenew(1_000L, 1_000L + WakeLockPolicy.RENEW_AFTER_MS))
    }
}
