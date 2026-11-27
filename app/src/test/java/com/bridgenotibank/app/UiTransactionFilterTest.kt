package com.bridgenotibank.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.DecimalFormat

class UiTransactionFilterTest {

    private val sampleList = listOf(
        UiTransaction("TX1", "MB Bank", 350_000L, "18:32:05", "Vừa xong", "BAN 12 TO PHO DAC BIET"),
        UiTransaction("TX2", "Vietcombank", 120_000L, "18:15:20", "17 phút trước", "BAN 04 2 CA PHE SUA"),
        UiTransaction("TX3", "Techcombank", 760_000L, "17:50:11", "42 phút trước", "HOA DON BAN 09"),
        UiTransaction("TX4", "ACB", 250_000L, "17:22:04", "1 giờ trước", "ORDER 102 COM GA")
    )

    @Test
    fun testFilterByBankCaseInsensitive() {
        val query = "vietcom"
        val filtered = sampleList.filter {
            it.bank.lowercase().contains(query) ||
            it.memo.lowercase().contains(query) ||
            it.amount.toString().contains(query)
        }
        assertEquals(1, filtered.size)
        assertEquals("Vietcombank", filtered[0].bank)
    }

    @Test
    fun testFilterSubstringMatchesMultiple() {
        val query = "combank"
        val filtered = sampleList.filter {
            it.bank.lowercase().contains(query) ||
            it.memo.lowercase().contains(query) ||
            it.amount.toString().contains(query)
        }
        assertEquals(2, filtered.size)
        assertTrue(filtered.any { it.bank == "Vietcombank" })
        assertTrue(filtered.any { it.bank == "Techcombank" })
    }

    @Test
    fun testFilterByAmount() {
        val query = "120000"
        val filtered = sampleList.filter {
            it.bank.lowercase().contains(query) ||
            it.memo.lowercase().contains(query) ||
            it.amount.toString().contains(query)
        }
        assertEquals(1, filtered.size)
        assertEquals("Vietcombank", filtered[0].bank)
    }

    @Test
    fun testFilterByMemoWord() {
        val query = "pho"
        val filtered = sampleList.filter {
            it.bank.lowercase().contains(query) ||
            it.memo.lowercase().contains(query) ||
            it.amount.toString().contains(query)
        }
        assertEquals(1, filtered.size)
        assertEquals("TX1", filtered[0].id)
    }

    @Test
    fun testVndDecimalFormat() {
        val format = DecimalFormat("#,###")
        val formatted = format.format(350000L) + " đ"
        assertTrue(formatted.contains("350") && formatted.endsWith(" đ"))
    }
}
