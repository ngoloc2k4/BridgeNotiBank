package vn.bridgenotibank.prototype
import org.junit.Assert.*
import org.junit.Test

class BankParserTest {
    private val incoming = BankRule("com.example.bank", "Demo bank", "(?:Nhận|Credit): ([0-9,.]+) VND", "VND", 0, "credit")
    @Test fun amountIsNotBalanceAndIdenticalAmountsRemainIndependent() {
        val text = "Nhận: 150,000 VND. Số dư: 2,000,000 VND"
        assertEquals(150000L, BankParser.parse(incoming, text))
        assertEquals(150000L, BankParser.parse(incoming, text))
        assertNull(BankParser.parse(incoming, "Nhận: 1,23 VND"))
        assertNull(BankParser.parse(incoming, "Nhận: 100 VND; Nhận: 200 VND"))
        assertNull(BankParser.parse(incoming, "Số dư: 2,000,000 VND"))
    }
    @Test fun otpAndMixedNotificationsFailClosedBeforeParsing() {
        for (unsafe in listOf("OTP 123456", "Mã xác thực 123456", "Your code is 123456", "Use 123456 to approve this payment", "security code 123456", "mật khẩu", "verification", "login", "one-time code")) {
            assertTrue(BankParser.sensitive(unsafe))
            assertNull(BankParser.parse(incoming, "Nhận: 150,000 VND $unsafe"))
        }
    }
    @Test fun transactionReferenceIsNotMistakenForAuthenticationCode() {
        assertFalse(BankParser.sensitive("Mã giao dịch 987654; nhận 150,000 VND"))
        assertFalse(BankParser.sensitive("Payment approved: received 150,000 VND"))
    }
    @Test fun explicitCurrencyScaleAndSeparators() {
        val usd = incoming.copy(pattern = "Debit: ([0-9,.]+) USD", currency = "USD", scale = 2, direction = "debit")
        assertEquals(123456L, BankParser.parse(usd, "Debit: 1,234.56 USD"))
        assertNull(BankParser.parse(usd, "Debit: 1,234.567 USD"))
        assertEquals(123456L, BankParser.parse(usd.copy(grouping = ".", decimal = ","), "Debit: 1.234,56 USD"))
        assertNull(BankParser.parse(incoming, "Nhận: 0 VND"))
        assertNull(BankParser.parse(incoming, "Nhận: 9999999999999999 VND"))
    }
    @Test fun untrustedRegexHasBoundedSyntaxAndInput() {
        assertNull(BankParser.parse(incoming.copy(pattern = "(?<=credit)(.*)"), "credit100"))
        assertNull(BankParser.parse(incoming.copy(pattern = "(.+)\\1"), "100100"))
        assertNull(BankParser.parse(incoming, "x".repeat(8193)))
        assertNull(BankParser.parse(incoming.copy(pattern = "(x)(y)"), "xy"))
    }
    @Test fun allSixModeTransitionsInvalidateLateCallbacks() {
        for (from in Mode.entries) for (to in Mode.entries) if (from != to) {
            val policy = ModeEpoch(from); val epoch = policy.generation
            assertTrue(policy.accepts(epoch, from)); policy.switch(to)
            assertFalse(policy.accepts(epoch, from)); assertFalse(policy.accepts(epoch, to))
            assertTrue(policy.accepts(policy.generation, to))
        }
    }
}
