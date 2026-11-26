package com.bridgenotibank.app

import org.junit.Assert.assertEquals
import org.junit.Test

class Phase0AmountFormatterTest {
    @Test
    fun `formats VND scale 0 and decimal scale 2 without floating point`() {
        assertEquals("+150,000 VND", Phase0AmountFormatter.formatCredit("150000", "VND", 0))
        assertEquals("+1,250,000 VND", Phase0AmountFormatter.formatCredit("1250000", "VND", 0))
        assertEquals("+12.50 USD", Phase0AmountFormatter.formatCredit("1250", "USD", 2))
        assertEquals("+0.05 USD", Phase0AmountFormatter.formatCredit("5", "USD", 2))
    }
}
