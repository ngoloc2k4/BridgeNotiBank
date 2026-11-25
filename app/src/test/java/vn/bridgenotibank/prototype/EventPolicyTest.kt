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
            assertEquals("1970-01-01", DayPolicy.key(61_199_999))
            assertEquals("1970-01-02", DayPolicy.key(61_200_000))
        } finally { TimeZone.setDefault(previous) }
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
