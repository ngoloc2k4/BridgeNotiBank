package com.bridgenotibank.app.pos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PosOverlayNotificationIdTest {
    @Test fun stableForSameEvent() {
        assertEquals(
            PosOverlayController.notificationIdForEvent("NT-abc123"),
            PosOverlayController.notificationIdForEvent("NT-abc123")
        )
    }
    @Test fun differsForDifferentEventsAndStaysPositive() {
        assertNotEquals(
            PosOverlayController.notificationIdForEvent("NT-abc123"),
            PosOverlayController.notificationIdForEvent("NT-xyz789")
        )
        assertTrue(PosOverlayController.notificationIdForEvent("") >= 10_000)
    }
}
