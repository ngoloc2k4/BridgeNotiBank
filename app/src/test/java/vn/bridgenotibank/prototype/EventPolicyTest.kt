package vn.bridgenotibank.prototype

import org.junit.Assert.*
import org.junit.Test
import java.util.TimeZone

class EventPolicyTest {
    private val event = BridgeEvent("test-event-1234", "Sample bank", 150000, "VND", 0, "credit", 1)
    @Test fun vietnamRolloverDoesNotFollowDeviceTimezone() {
        val previous = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
            assertEquals("2026-11-25", DayPolicy.key(1795625999999L))
            assertEquals("2026-11-26", DayPolicy.key(1795626000000L))
        } finally { TimeZone.setDefault(previous) }
    }
    @Test fun pendingPopupExpiresAtCalendarRollover() {
        assertEquals(1L, DayPolicy.millisUntilNextDay(1795625999999L))
        assertEquals(86400000L, DayPolicy.millisUntilNextDay(1795626000000L))
    }
    @Test fun firstSeenReplayIsPresentedButAcknowledgedOrExpiredEventIsSuppressed() {
        val now = 1795625999999L
        assertTrue(EventReceiver.shouldPresent(DailyReceipts.State.NEW, now, now))
        assertTrue(EventReceiver.shouldPresent(DailyReceipts.State.PENDING, now, now))
        assertFalse(EventReceiver.shouldPresent(DailyReceipts.State.ACKNOWLEDGED, now, now))
        assertFalse(EventReceiver.shouldPresent(DailyReceipts.State.PENDING, now, now + 1))
    }
    @Test fun invalidOrAmbiguousTransactionCannotBeDisplayed() {
        assertTrue(event.isValid())
        assertFalse(event.copy(amountMinor = 0).isValid())
        assertFalse(event.copy(scale = 2).isValid())
        assertFalse(event.copy(direction = "unknown").isValid())
        assertFalse(event.copy(currency = "").isValid())
        assertFalse(event.copy(bankLabel = "OTP verification").isValid())
        assertFalse(event.copy(eventId = "bad").isValid())
    }
}
