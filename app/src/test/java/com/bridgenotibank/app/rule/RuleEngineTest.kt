package com.bridgenotibank.app.rule

import org.junit.Assert.*
import org.junit.Test

/**
 * Unit tests cho RuleEngine với fixtures TPBank, VCB, BIDV.
 * Ticket 09 – Rule Engine.
 */
class RuleEngineTest {

    // ---- Rule Fixtures -------------------------------------------------------

    private val tpBankRule = ParsedRule(
        id = 1L,
        packageName = "com.tpbank.mb.android",
        bankLabel = "TPBank",
        // Hỗ trợ cả Java (?<amount>...) và Python (?P<amount>...) nhờ normalizer
        regexPattern = """[+]?(?<amount>[\d.,]+)\s*(?:VN[Dđ]|đ)""",
        memoGroup = null,
        memoEnabled = false,
        currency = "VND",
        scale = 0
    )

    private val vcbRule = ParsedRule(
        id = 2L,
        packageName = "com.VCB",
        bankLabel = "VietcomBank",
        // Kiểm tra Python-style (?P<name>...) xem có được tự động chuẩn hóa không
        regexPattern = """So du[:\s]+(?P<amount>[\d.,]+)\s*VND(?:\.\s*ND:\s*(?P<memo>[^.]+))?""",
        memoGroup = 2,
        memoEnabled = true,
        currency = "VND",
        scale = 0
    )

    private val bidvRule = ParsedRule(
        id = 3L,
        packageName = "com.bidv.smart",
        bankLabel = "BIDV",
        // Pattern dạng "2000000 VND"
        regexPattern = """(?<amount>\d+)\s+VND""",
        memoGroup = null,
        memoEnabled = false,
        currency = "VND",
        scale = 0
    )

    private val allRules = listOf(tpBankRule, vcbRule, bidvRule)

    // ---- Tests ---------------------------------------------------------------

    @Test
    fun `match TPBank notification dấu phẩy ngăn cách`() {
        val result = RuleEngine.match(
            packageName = "com.tpbank.mb.android",
            rawText = "GD: +1,500,000 VND vao TK 123456.",
            rules = listOf(tpBankRule)
        )
        assertNotNull("Phải khớp được thông báo TPBank", result)
        assertEquals(1_500_000L, result!!.amountMinor)
        assertEquals("TPBank", result.rule.bankLabel)
    }

    @Test
    fun `match TPBank dấu chấm ngăn cách kiểu VN`() {
        val result = RuleEngine.match(
            packageName = "com.tpbank.mb.android",
            rawText = "Nhan +2.000.000 VND",
            rules = listOf(tpBankRule)
        )
        assertNotNull(result)
        assertEquals(2_000_000L, result!!.amountMinor)
    }

    @Test
    fun `match VCB với memo capture và Python named group syntax`() {
        val result = RuleEngine.match(
            packageName = "com.VCB",
            rawText = "So du: 5,000,000 VND. ND: Chuyen tien luong",
            rules = listOf(vcbRule)
        )
        assertNotNull("Phải khớp VCB", result)
        assertEquals(5_000_000L, result!!.amountMinor)
        assertEquals("Chuyen tien luong", result.memo)
    }

    @Test
    fun `match BIDV không có dấu ngăn cách`() {
        val result = RuleEngine.match(
            packageName = "com.bidv.smart",
            rawText = "So tien: 3000000 VND da duoc ghi co",
            rules = listOf(bidvRule)
        )
        assertNotNull("Phải khớp BIDV", result)
        assertEquals(3_000_000L, result!!.amountMinor)
    }

    @Test
    fun `trả null nếu packageName không khớp rule nào`() {
        val result = RuleEngine.match(
            packageName = "com.unknown.bank",
            rawText = "+1,500,000 VND",
            rules = allRules
        )
        assertNull("Package không được phép phải trả null", result)
    }

    @Test
    fun `trả null nếu text không match pattern`() {
        val result = RuleEngine.match(
            packageName = "com.tpbank.mb.android",
            rawText = "Thong bao OTP cua ban la 123456",
            rules = listOf(tpBankRule)
        )
        assertNull("Text không chứa số tiền VNĐ phải trả null", result)
    }

    @Test
    fun `bỏ qua rule disabled`() {
        val disabledRule = tpBankRule.copy(enabled = false)
        val result = RuleEngine.match(
            packageName = "com.tpbank.mb.android",
            rawText = "+1,500,000 VND",
            rules = listOf(disabledRule)
        )
        assertNull("Rule disabled không được match", result)
    }

    @Test
    fun `nhiều rules – chỉ rule đầu tiên khớp được trả về`() {
        val r1 = tpBankRule.copy(id = 10L, bankLabel = "First")
        val r2 = tpBankRule.copy(id = 11L, bankLabel = "Second")
        val result = RuleEngine.match(
            packageName = "com.tpbank.mb.android",
            rawText = "+1,500,000 VND",
            rules = listOf(r1, r2)
        )
        assertNotNull(result)
        assertEquals("First", result!!.rule.bankLabel)
    }

    @Test
    fun `parseAmountMinor xử lý dấu chấm VN`() {
        assertEquals(1_500_000L, RuleEngine.parseAmountMinor("1.500.000", 0))
    }

    @Test
    fun `parseAmountMinor xử lý dấu phẩy`() {
        assertEquals(1_500_000L, RuleEngine.parseAmountMinor("1,500,000", 0))
    }

    @Test
    fun `parseAmountMinor xử lý scale 2`() {
        assertEquals(1250L, RuleEngine.parseAmountMinor("12.50", 2))
        assertEquals(125000L, RuleEngine.parseAmountMinor("1,250.00", 2))
    }

    @Test
    fun `parseAmountMinor trả null cho chuỗi không hợp lệ`() {
        assertNull(RuleEngine.parseAmountMinor("abc", 0))
    }

    @Test
    fun `parseAmountMinor trả null cho số âm hoặc 0`() {
        assertNull(RuleEngine.parseAmountMinor("0", 0))
        assertNull(RuleEngine.parseAmountMinor("-1000", 0))
    }

    @Test
    fun `findNamedGroupIndex xác định đúng vị trí index tương thích API 24`() {
        val pattern1 = """[+]?(?<amount>[\d.,]+)\s*(?:VN[Dđ]|đ)"""
        assertEquals(1, RuleEngine.findNamedGroupIndex(pattern1, "amount"))

        val pattern2 = """So du[:\s]+(?P<amount>[\d.,]+)\s*VND(?:\.\s*ND:\s*(?P<memo>[^.]+))?"""
        assertEquals(1, RuleEngine.findNamedGroupIndex(pattern2, "amount"))
        assertEquals(2, RuleEngine.findNamedGroupIndex(pattern2, "memo"))
        assertEquals(-1, RuleEngine.findNamedGroupIndex(pattern2, "unknown"))
    }
}
