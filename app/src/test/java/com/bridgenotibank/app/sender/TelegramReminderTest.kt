package com.bridgenotibank.app.sender

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Đợt 11: tin Telegram trùng/nhắc lại trên máy Sender chỉ đọc lại giao
 * dịch cũ, không cộng thêm. Logic thuần, không mạng thật.
 */
class TelegramReminderTest {

    private val now = 1_800_000_000_000L

    private fun candidate(
        eventId: String = "evt-1",
        amount: Long = 500_000L,
        memo: String? = "CHUYEN TIEN AN TRUA",
        bank: String = "MB Bank",
        observedAt: Long = now - 60_000L
    ) = TelegramReminder.Candidate(eventId, amount, memo, bank, observedAt)

    private fun telegramText(eventId: String = "evt-1", amount: String = "500.000"): String =
        "🔔 BIẾN ĐỘNG SỐ DƯ (+$amount)\n" +
            "🏦 Ngân hàng: MB Bank\n" +
            "Số tiền: +$amount đ\n" +
            "📝 Nội dung: CHUYEN TIEN AN TRUA" +
            TelegramReminder.refLineFor(eventId)

    @Test
    fun `telegram packages recognized, bank packages are not telegram`() {
        assertTrue(TelegramReminder.isTelegramPackage("org.telegram.messenger"))
        assertTrue(TelegramReminder.isTelegramPackage("org.telegram.plus"))
        assertTrue(TelegramReminder.isTelegramPackage("org.thunderdog.challegram"))
        // Giao dịch ngân hàng thật, kể cả cùng số tiền, vẫn đi đường cũ.
        assertFalse(TelegramReminder.isTelegramPackage("com.mbmobile"))
        assertFalse(TelegramReminder.isTelegramPackage("vn.com.techcombank.bb.app"))
    }

    @Test
    fun `ref code is stable per event and extractable from message`() {
        assertEquals(TelegramReminder.refCodeFor("evt-1"), TelegramReminder.refCodeFor("evt-1"))
        assertTrue(TelegramReminder.refCodeFor("evt-1") != TelegramReminder.refCodeFor("evt-2"))
        assertEquals(
            TelegramReminder.refCodeFor("evt-1"),
            TelegramReminder.extractRefCode(telegramText())
        )
        assertNull(TelegramReminder.extractRefCode("tin nhắn thường không có mã"))
    }

    @Test
    fun `duplicate telegram with ref code replays old transaction only`() {
        val decision = TelegramReminder.decide(
            text = telegramText(),
            candidates = listOf(candidate(), candidate(eventId = "evt-2", amount = 700_000L)),
            nowMs = now,
            quietHours = false,
            rateLimiter = ReminderRateLimiter()
        )
        assertTrue(decision is TelegramReminder.Decision.Replay)
        assertEquals("evt-1", (decision as TelegramReminder.Decision.Replay).candidate.eventId)
        assertEquals(500_000L, decision.candidate.amountMinor)
    }

    @Test
    fun `repeated reposts do not replay in a burst, later reminder replays again`() {
        val limiter = ReminderRateLimiter()
        val candidates = listOf(candidate())
        fun decideAt(at: Long) = TelegramReminder.decide(
            telegramText(), candidates, at, quietHours = false, rateLimiter = limiter
        )
        assertTrue(decideAt(now) is TelegramReminder.Decision.Replay)
        // Telegram đăng lại liên tục trong thời gian ngắn: không đọc dồn dập.
        assertTrue(decideAt(now + 30_000L) is TelegramReminder.Decision.Suppress)
        assertTrue(decideAt(now + 60_000L) is TelegramReminder.Decision.Suppress)
        // Hết khoảng cách tối thiểu: nhắc lại thì đọc lại.
        assertTrue(
            decideAt(now + TelegramReminder.MIN_REPLAY_INTERVAL_MS + 1) is
                TelegramReminder.Decision.Replay
        )
    }

    @Test
    fun `quiet hours suppress replay and do not consume the first reminder`() {
        val limiter = ReminderRateLimiter()
        val candidates = listOf(candidate())
        val quiet = TelegramReminder.decide(
            telegramText(), candidates, now, quietHours = true, rateLimiter = limiter
        )
        assertTrue(quiet is TelegramReminder.Decision.Suppress)
        // Hết giờ im lặng, lần nhắc tiếp theo vẫn đọc ngay.
        val after = TelegramReminder.decide(
            telegramText(), candidates, now + 60_000L, quietHours = false, rateLimiter = limiter
        )
        assertTrue(after is TelegramReminder.Decision.Replay)
    }

    @Test
    fun `unmatched telegram message is ignored silently`() {
        val decision = TelegramReminder.decide(
            text = "Bạn có tin nhắn mới từ nhóm gia đình",
            candidates = listOf(candidate()),
            nowMs = now,
            quietHours = false,
            rateLimiter = ReminderRateLimiter()
        )
        assertTrue(decision is TelegramReminder.Decision.Suppress)
    }

    @Test
    fun `unknown ref code does not fall back to amount matching`() {
        // Mã nhắc của giao dịch không còn trong inbox: không đoán theo
        // số tiền, tránh đọc nhầm giao dịch khác cùng số tiền.
        val decision = TelegramReminder.decide(
            text = telegramText(eventId = "evt-khong-ton-tai"),
            candidates = listOf(candidate()),
            nowMs = now,
            quietHours = false,
            rateLimiter = ReminderRateLimiter()
        )
        assertTrue(decision is TelegramReminder.Decision.Suppress)
    }

    @Test
    fun `legacy message without ref code matches unique amount and memo`() {
        val legacyText = "🔔 BIẾN ĐỘNG SỐ DƯ (+500.000)\n" +
            "Số tiền: +500.000 đ\n" +
            "📝 Nội dung: CHUYEN TIEN AN TRUA"
        val matched = TelegramReminder.match(
            legacyText,
            listOf(candidate(), candidate(eventId = "evt-2", amount = 700_000L, memo = "KHAC")),
            now
        )
        assertEquals("evt-1", matched?.eventId)
    }

    @Test
    fun `legacy message matching two transactions is ambiguous and ignored`() {
        val legacyText = "Số tiền: +500.000 đ\n📝 Nội dung: CHUYEN TIEN AN TRUA"
        val matched = TelegramReminder.match(
            legacyText,
            listOf(candidate(), candidate(eventId = "evt-2")),
            now
        )
        assertNull(matched)
    }

    @Test
    fun `legacy fallback ignores transactions older than the window`() {
        val legacyText = "Số tiền: +500.000 đ\n📝 Nội dung: CHUYEN TIEN AN TRUA"
        val old = candidate(observedAt = now - TelegramReminder.FALLBACK_WINDOW_MS - 1)
        assertNull(TelegramReminder.match(legacyText, listOf(old), now))
    }

    @Test
    fun `legacy fallback requires memo or bank, amount alone is not enough`() {
        val legacyText = "Ai đó nhắc +500.000 trong nhóm chat"
        val other = candidate(memo = "NOI DUNG KHAC HAN", bank = "Vietcombank")
        assertNull(TelegramReminder.match(legacyText, listOf(other), now))
    }

    @Test
    fun `template test message never replays a real transaction`() {
        val testText = "Số tiền: +500.000 đ\nNgân hàng: MB Bank\n" +
            "Nội dung: BAN 12 TO PHO DAC BIET (TEST)"
        assertNull(TelegramReminder.match(testText, listOf(candidate()), now))
    }

    @Test
    fun `amount extraction ignores tx ids and times`() {
        val amounts = TelegramReminder.extractAmounts(
            "Mã GD: 123456789 lúc 18:43:17, Số tiền: +1.250.000 đ"
        )
        assertEquals(setOf(1_250_000L), amounts)
    }
}
