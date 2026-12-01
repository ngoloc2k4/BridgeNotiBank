package com.bridgenotibank.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VietnameseCurrencySpellerTest {

    @Test
    fun testZeroAndNegativeAmounts() {
        assertEquals("không đồng", VietnameseCurrencySpeller.toSpokenWords(0L))
        assertEquals("không đồng", VietnameseCurrencySpeller.toSpokenWords(-1000L))
    }

    @Test
    fun testTypicalMerchantAmounts() {
        // 50,000 VND
        val s50k = VietnameseCurrencySpeller.toSpokenWords(50_000L)
        assertEquals("năm mươi nghìn đồng", s50k)

        // 120,000 VND
        val s120k = VietnameseCurrencySpeller.toSpokenWords(120_000L)
        assertEquals("một trăm hai mươi nghìn đồng", s120k)

        // 250,000 VND
        val s250k = VietnameseCurrencySpeller.toSpokenWords(250_000L)
        assertEquals("hai trăm năm mươi nghìn đồng", s250k)

        // 350,000 VND
        val s350k = VietnameseCurrencySpeller.toSpokenWords(350_000L)
        assertEquals("ba trăm năm mươi nghìn đồng", s350k)

        // 760,000 VND
        val s760k = VietnameseCurrencySpeller.toSpokenWords(760_000L)
        assertEquals("bảy trăm sáu mươi nghìn đồng", s760k)
    }

    @Test
    fun testMillionAmounts() {
        // 1,500,000 VND
        val s1m5 = VietnameseCurrencySpeller.toSpokenWords(1_500_000L)
        assertEquals("một triệu năm trăm nghìn đồng", s1m5)

        // 15,650,000 VND
        val s15m650k = VietnameseCurrencySpeller.toSpokenWords(15_650_000L)
        assertEquals("mười lăm triệu sáu trăm năm mươi nghìn đồng", s15m650k)
    }

    @Test
    fun testSpecialVietnameseNumbers() {
        // 21,000 -> hai mươi mốt nghìn đồng
        val s21k = VietnameseCurrencySpeller.toSpokenWords(21_000L)
        assertTrue(s21k.contains("mốt") && s21k.endsWith("đồng"))

        // 25,000 -> hai mươi lăm nghìn đồng
        val s25k = VietnameseCurrencySpeller.toSpokenWords(25_000L)
        assertTrue(s25k.contains("lăm") && s25k.endsWith("đồng"))

        // 24,000 -> hai mươi tư nghìn đồng
        val s24k = VietnameseCurrencySpeller.toSpokenWords(24_000L)
        assertTrue(s24k.contains("tư") && s24k.endsWith("đồng"))
    }

    @Test
    fun testQuadrillionAndAboveDoesNotTruncate() {
        val oneQuadrillion = 1_000_000_000_000_000L
        assertEquals("một triệu tỷ đồng", VietnameseCurrencySpeller.toSpokenWords(oneQuadrillion))
    }
}
