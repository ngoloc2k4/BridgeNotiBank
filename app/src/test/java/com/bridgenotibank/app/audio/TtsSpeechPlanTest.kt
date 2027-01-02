package com.bridgenotibank.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Đợt 13: custom TTS + song ngữ Việt/Anh. */
class TtsSpeechPlanTest {

    @Test
    fun `doc so tien tieng Anh`() {
        assertEquals("zero dong", EnglishCurrencySpeller.toSpokenWords(0))
        assertEquals("five hundred thousand dong", EnglishCurrencySpeller.toSpokenWords(500_000))
        assertEquals(
            "one million two hundred thousand dong",
            EnglishCurrencySpeller.toSpokenWords(1_200_000)
        )
        assertEquals(
            "twenty-one thousand five hundred dong",
            EnglishCurrencySpeller.toSpokenWords(21_500)
        )
        assertEquals(
            "two billion dong",
            EnglishCurrencySpeller.toSpokenWords(2_000_000_000)
        )
    }

    @Test
    fun `doc so tien tieng Viet van dung`() {
        assertEquals(
            "năm trăm nghìn đồng",
            VietnameseCurrencySpeller.toSpokenWords(500_000)
        )
    }

    @Test
    fun `mac dinh chi tieng Viet nhu hanh vi cu`() {
        val plan = TtsSpeechPlan.plan(
            TtsSpeechPlan.Settings(), 500_000, "MB Bank"
        )
        assertEquals(1, plan.size)
        assertEquals("vi-VN", plan[0].languageTag)
        assertEquals("Đã nhận năm trăm nghìn đồng từ MB Bank", plan[0].text)
    }

    @Test
    fun `song ngu Viet roi Anh dung thu tu va locale`() {
        val plan = TtsSpeechPlan.plan(
            TtsSpeechPlan.Settings.fromMode(TtsLanguageMode.VI_THEN_EN, TtsSpeechPlan.DEFAULT_TEMPLATE_VI, TtsSpeechPlan.DEFAULT_TEMPLATE_EN),
            500_000, "MB Bank"
        )
        assertEquals(listOf("vi-VN", "en-US"), plan.map { it.languageTag })
        assertEquals("Received five hundred thousand dong from MB Bank", plan[1].text)
    }

    @Test
    fun `song ngu Anh roi Viet`() {
        val plan = TtsSpeechPlan.plan(
            TtsSpeechPlan.Settings.fromMode(TtsLanguageMode.EN_THEN_VI, TtsSpeechPlan.DEFAULT_TEMPLATE_VI, TtsSpeechPlan.DEFAULT_TEMPLATE_EN),
            500_000, "MB Bank"
        )
        assertEquals(listOf("en-US", "vi-VN"), plan.map { it.languageTag })
    }

    @Test
    fun `mau custom voi du bien`() {
        val settings = TtsSpeechPlan.Settings(
            firstLanguageTag = "en-US",
            templateFirst = "{bank}: plus {amount} dong at {time}. Note: {memo}"
        )
        val plan = TtsSpeechPlan.plan(
            settings, 500_000, "MB Bank", memo = "coffee",
            timeMs = 1_700_000_000_000L
        )
        assertEquals(1, plan.size)
        assertEquals(true, plan[0].text.startsWith("MB Bank: plus 500,000 dong at "))
        assertEquals(true, plan[0].text.endsWith(". Note: coffee"))
    }

    @Test
    fun `mau sai bien hoac thieu so tien dung mac dinh khong cam`() {
        assertNotNull(TtsSpeechPlan.validateTemplate("Đã nhận {foo}"))
        assertNotNull(TtsSpeechPlan.validateTemplate("Đã nhận tiền từ {bank}"))
        assertNull(TtsSpeechPlan.validateTemplate("Nhận {amount} từ {bank}"))
        val plan = TtsSpeechPlan.plan(
            TtsSpeechPlan.Settings(templateFirst = "Đã nhận {foo}"),
            500_000, "MB Bank"
        )
        assertEquals("Đã nhận năm trăm nghìn đồng từ MB Bank", plan[0].text)
    }

    @Test
    fun `memo trong khong de lai dau cau thua`() {
        val settings = TtsSpeechPlan.Settings(
            templateFirst = "Đã nhận {amount_words} từ {bank}. Nội dung: {memo}."
        )
        val plan = TtsSpeechPlan.plan(settings, 500_000, "MB Bank", memo = null)
        assertEquals(
            "Đã nhận năm trăm nghìn đồng từ MB Bank. Nội dung.",
            plan[0].text
        )
    }

    @Test
    fun `cap Viet Han va Han Viet theo thu tu chon`() {
        val viKo = TtsSpeechPlan.plan(
            TtsSpeechPlan.Settings(
                firstLanguageTag = "vi-VN",
                secondLanguageTag = "ko-KR",
                templateSecond = TtsSpeechPlan.defaultTemplateFor("ko-KR")
            ), 500_000, "MB Bank"
        )
        assertEquals(listOf("vi-VN", "ko-KR"), viKo.map { it.languageTag })
        assertEquals("500,000 VND, MB Bank", viKo[1].text)
        val koEn = TtsSpeechPlan.plan(
            TtsSpeechPlan.Settings(
                firstLanguageTag = "ko-KR",
                secondLanguageTag = "en-US",
                templateFirst = "{amount} VND {bank}",
                templateSecond = TtsSpeechPlan.DEFAULT_TEMPLATE_EN
            ), 500_000, "MB Bank"
        )
        assertEquals(listOf("ko-KR", "en-US"), koEn.map { it.languageTag })
    }

    @Test
    fun `ngon ngu hai tat va trung ngon ngu chi doc mot lan`() {
        assertEquals(1, TtsSpeechPlan.plan(
            TtsSpeechPlan.Settings(firstLanguageTag = "ko-KR"),
            1000, "MB"
        ).size)
        assertEquals(1, TtsSpeechPlan.plan(
            TtsSpeechPlan.Settings(
                firstLanguageTag = "ko-KR", secondLanguageTag = "ko-KR"
            ), 1000, "MB"
        ).size)
    }
}
