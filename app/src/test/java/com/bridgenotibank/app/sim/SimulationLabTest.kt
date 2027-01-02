package com.bridgenotibank.app.sim

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bridgenotibank.app.inbox.InboxEvent
import com.bridgenotibank.app.inbox.InboxRepository
import com.bridgenotibank.app.inbox.TestEventPolicy
import com.bridgenotibank.app.sender.DedupeClaim
import com.bridgenotibank.app.sender.SenderDedupeStore
import com.bridgenotibank.app.storage.BridgeDatabaseHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Đợt 27: chứng minh cách ly của khu vực test giả lập — giả lập
 * không tạo hàng đợi gửi, không đổi tổng/lịch sử thật, không ghi
 * khóa chống trùng thật, xóa dữ liệu giả lập sạch, và parser giả
 * lập hiểu đúng các mẫu tiền về/tiền ra/OTP/khuyến mãi.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SimulationLabTest {

    private lateinit var dbHelper: BridgeDatabaseHelper
    private lateinit var repo: InboxRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("bridgenotibank.db")
        dbHelper = BridgeDatabaseHelper(context)
        repo = InboxRepository(dbHelper)
        SimulationSessionStore.shared.clear()
    }

    @After
    fun tearDown() {
        SimulationSessionStore.shared.clear()
        dbHelper.close()
    }

    private fun simEvent(
        scenario: SimulationScenario = SimulationScenario.CREDIT,
        simKey: String = SimulationPolicy.newSimulationId(),
        amount: Long = 500_000L,
        alerted: Boolean = true,
        memo: String = "TIEN HANG"
    ) = SimulationEvent(
        simId = SimulationPolicy.newSimulationId(),
        simKey = simKey,
        scenario = scenario,
        bankLabel = "MB Bank",
        amountMinor = amount,
        memo = memo,
        createdAtMs = 1_700_000_000_000L,
        alerted = alerted,
        note = "test"
    )

    private fun realEvent(eventId: String, amount: Long, observedAt: Long) = InboxEvent(
        recipientId = "device-1",
        eventId = eventId,
        serverSequence = observedAt,
        senderId = "SENDER-NTFY",
        sourcePackage = "com.mbmobile",
        bankLabel = "MB Bank",
        amountMinor = amount,
        accountMasked = "***1234",
        memo = "TIEN HANG",
        observedAt = observedAt,
        acceptedAt = observedAt,
        persistedAt = observedAt,
        alertedAt = observedAt
    )

    private fun tableCount(table: String): Int =
        dbHelper.readableDatabase.rawQuery("SELECT COUNT(*) FROM $table", null)
            .use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    @Test
    fun `simulation writes nothing to real tables`() {
        val now = System.currentTimeMillis()
        repo.persistEvent(realEvent("evt-real-1", 300_000L, now))
        val tables = listOf(
            "inbox", "delivery_queue", "sender_dedupe", "cursor",
            "inbox_tombstones", "raw_notifications", "paired_devices"
        )
        val before = tables.associateWith { tableCount(it) }
        val totalsBefore = repo.sumForwardedSince(now - 60_000L)

        val store = SimulationSessionStore.shared
        store.record(simEvent())
        store.record(simEvent(scenario = SimulationScenario.SECOND_CREDIT))
        store.record(
            simEvent(scenario = SimulationScenario.REMINDER, alerted = false)
        )
        SimulationParserCheck.evaluate("MB Bank: +500.000 VND. ND: TIEN HANG")

        for (table in tables) {
            assertEquals("bảng $table bị giả lập chạm vào", before[table], tableCount(table))
        }
        val totalsAfter = repo.sumForwardedSince(now - 60_000L)
        assertEquals(totalsBefore.totalMinor, totalsAfter.totalMinor)
        assertEquals(totalsBefore.count, totalsAfter.count)
        assertEquals(1, repo.getRecentEvents(10, realOnly = true).size)
    }

    @Test
    fun `simulation identical to upcoming real transaction does not block it`() {
        // Giả lập đúng số tiền + memo của giao dịch thật sắp tới.
        SimulationSessionStore.shared.record(simEvent(amount = 150_000L, memo = "BAN HANG"))

        val claim = SenderDedupeStore(dbHelper).claim(
            sbnKey = "key-real-1",
            postTime = 1_000L,
            packageName = "com.mbmobile",
            amountMinor = 150_000L,
            memo = "BAN HANG",
            txId = "",
            nowMs = 10_000L,
            contentFingerprint = ""
        )
        assertTrue("giao dịch thật bị giả lập chặn là trùng", claim is DedupeClaim.New)
    }

    @Test
    fun `duplicate repost blocked inside simulation only`() {
        val store = SimulationSessionStore()
        val key = SimulationPolicy.newSimulationId()
        val first = store.record(simEvent(simKey = key))
        assertTrue(first is SimulationOutcome.Recorded)

        val repost = store.record(
            simEvent(scenario = SimulationScenario.DUPLICATE_REPOST, simKey = key)
        )
        assertTrue(repost is SimulationOutcome.DuplicateBlocked)
        assertEquals(1, store.size())

        // Giao dịch thứ hai khóa mới vẫn qua.
        val second = store.record(simEvent(scenario = SimulationScenario.SECOND_CREDIT))
        assertTrue(second is SimulationOutcome.Recorded)
        assertEquals(2, store.size())
    }

    @Test
    fun `clear simulation session leaves nothing behind`() {
        val store = SimulationSessionStore()
        store.record(simEvent())
        store.record(simEvent(scenario = SimulationScenario.SECOND_CREDIT))
        assertEquals(2, store.clear())
        assertEquals(0, store.size())
        assertTrue(store.list().isEmpty())
        // Sau khi xóa, cùng khóa đăng lại được như phiên mới.
        val key = SimulationPolicy.newSimulationId()
        store.record(simEvent(simKey = key))
        store.clear()
        assertTrue(
            store.record(
                simEvent(scenario = SimulationScenario.DUPLICATE_REPOST, simKey = key)
            ) is SimulationOutcome.Recorded
        )
    }

    @Test
    fun `invalid simulation amount records nothing`() {
        val store = SimulationSessionStore()
        assertTrue(store.record(simEvent(amount = 0L)) is SimulationOutcome.Invalid)
        assertTrue(
            store.record(simEvent(amount = SimulationPolicy.MAX_SIM_AMOUNT_MINOR + 1))
                is SimulationOutcome.Invalid
        )
        assertEquals(0, store.size())
    }

    @Test
    fun `legacy demo rows excluded from real history and totals and deletable`() {
        val now = System.currentTimeMillis()
        repo.persistEvent(realEvent("evt-real-1", 300_000L, now))
        // Dòng mẫu cũ kiểu các bản trước: demo local + tin mẫu TEST-.
        repo.persistEvent(
            realEvent("TX-OLDDEMO", 250_000L, now).copy(
                senderId = "DEMO-STATION", sourcePackage = "com.bank.demo"
            )
        )
        repo.persistEvent(
            realEvent("TEST-OLD123", 50_000L, now).copy(senderId = "DEMO-STATION")
        )
        repo.persistEvent(
            realEvent("SIM-OLD123", 70_000L, now).copy(
                senderId = "SIM-STATION", sourcePackage = "com.bank.simulation"
            )
        )

        val realOnly = repo.getRecentEvents(10, realOnly = true)
        assertEquals(1, realOnly.size)
        assertEquals("evt-real-1", realOnly[0].eventId)
        val totals = repo.sumForwardedSince(now - 60_000L)
        assertEquals(300_000L, totals.totalMinor)
        assertEquals(1, totals.count)
        assertEquals(1, repo.countForwardedSince(now - 60_000L))
        assertEquals(3, repo.countTestEvents())

        assertEquals(3, repo.deleteTestEvents())
        assertEquals(0, repo.countTestEvents())
        assertEquals(1, repo.getRecentEvents(10).size)
        assertEquals(300_000L, repo.sumForwardedSince(now - 60_000L).totalMinor)
    }

    @Test
    fun `export and count exclude legacy demo rows`() {
        val now = System.currentTimeMillis()
        repo.persistEvent(realEvent("evt-real-1", 300_000L, now))
        repeat(3) { i ->
            repo.persistEvent(
                realEvent("TEST-OLD$i", 50_000L, now + i).copy(senderId = "DEMO-STATION")
            )
        }
        val exported = repo.exportRealEvents()
        assertEquals(1, exported.size)
        assertEquals("evt-real-1", exported[0].eventId)
        assertEquals(1, repo.countEvents("device-1"))
    }

    @Test
    fun `generated raw sample cleanup keeps real raw notifications`() {
        dbHelper.insertRawNotification(
            packageName = "com.mbmobile", bankLabel = "MB Bank",
            title = "Biến động số dư",
            text = "TK 123456789 +250,000VND vao 12:30. ND: Khach chuyen tien mua hang. GD 883921",
            bigText = "", postTime = 1_000L
        )
        dbHelper.insertRawNotification(
            packageName = "com.mbmobile", bankLabel = "MB Bank",
            title = "Biến động số dư",
            text = "TK 999 +700,000VND vao 09:00. ND: TIEN THAT",
            bigText = "", postTime = 2_000L
        )
        assertEquals(1, dbHelper.deleteGeneratedRawSamples())
        val remaining = dbHelper.getRawNotifications("com.mbmobile", 10)
        assertEquals(1, remaining.size)
        assertTrue(remaining[0].text.contains("TIEN THAT"))
    }

    @Test
    fun `simulation identity recognised as not real data`() {
        val event = simEvent()
        val display = event.toDisplayEvent()
        assertTrue(SimulationPolicy.isSimulationId(display.eventId))
        assertTrue(
            TestEventPolicy.isTestRow(
                display.eventId, display.senderId, display.sourcePackage
            )
        )
    }

    @Test
    fun `channel test message carries label hashtag and test flag`() {
        val fields = TestChannelMessage.ntfyPayload("MB Bank", 50_000L, "Kiem tra duong truyen")
        assertTrue(fields.eventId.startsWith("TEST-"))
        assertTrue(fields.test)
        assertEquals("[Test]", fields.label)
        assertEquals("#Test", fields.hashtag)
        assertTrue(fields.memo.startsWith("[Test]"))
        assertTrue(fields.memo.endsWith("#Test"))
        assertTrue(TestChannelMessage.isTestPayload(fields.eventId, fields.test))
        // Cờ test một mình cũng đủ nhận diện, kể cả eventId lạ.
        assertTrue(TestChannelMessage.isTestPayload("evt-la", true))
        // Tin thật: không cờ, eventId thường -> không phải tin test.
        assertTrue(!TestChannelMessage.isTestPayload("evt-real-1", false))

        val telegram = TestChannelMessage.telegramText(
            "MB Bank", "50.000 đ", "Kiem tra", "12:00:00 02/01/2027"
        )
        assertTrue(telegram.startsWith("[Test]"))
        assertTrue(telegram.contains("#Test"))
        assertTrue(TestChannelMessage.isLabeledTestText(telegram))
    }

    @Test
    fun `telegram test reminder never replays real transaction`() {
        val now = System.currentTimeMillis()
        val candidate = com.bridgenotibank.app.sender.TelegramReminder.Candidate(
            eventId = "evt-real-1",
            amountMinor = 50_000L,
            memo = "Kiem tra duong truyen",
            bankLabel = "MB Bank",
            observedAt = now
        )
        // Tin test trùng số tiền + memo + cả mã nhắc của giao dịch
        // thật vẫn phải bị bỏ qua, không đọc lại giao dịch thật.
        val testText = TestChannelMessage.telegramText(
            "MB Bank", "50.000 đ", "Kiem tra duong truyen", "12:00"
        ) + com.bridgenotibank.app.sender.TelegramReminder.refLineFor("evt-real-1")
        assertEquals(
            null,
            com.bridgenotibank.app.sender.TelegramReminder.match(
                testText, listOf(candidate), now
            )
        )
        // Tin nhắc thật (không nhãn test) vẫn khớp như cũ.
        val realText = "+50.000 đ từ MB Bank\nKiem tra duong truyen" +
            com.bridgenotibank.app.sender.TelegramReminder.refLineFor("evt-real-1")
        assertEquals(
            candidate,
            com.bridgenotibank.app.sender.TelegramReminder.match(
                realText, listOf(candidate), now
            )
        )
    }

    @Test
    fun `parser check understands credit`() {
        val verdict = SimulationParserCheck.evaluate(
            "MB Bank: +500.000 VND. ND: TIEN HANG BAN 4. So du: 5.000.000 VND",
            packageName = "com.mbmobile"
        )
        assertTrue(verdict is SimulationParserCheck.Verdict.Credit)
        verdict as SimulationParserCheck.Verdict.Credit
        assertEquals(500_000L, verdict.amountMinor)
        assertEquals("MB Bank", verdict.bankLabel)
    }

    @Test
    fun `parser check ignores debit and promo`() {
        val debit = SimulationParserCheck.evaluate(
            "MB Bank: -200.000 VND chuyen di. ND: TRA TIEN PHONG. So du: 4.800.000 VND",
            packageName = "com.mbmobile"
        )
        assertTrue(debit is SimulationParserCheck.Verdict.Ignored)

        val promo = SimulationParserCheck.evaluate(
            "Nhan ngay +500.000 VND khi mo the tin dung MB Bank",
            packageName = "com.mbmobile"
        )
        assertTrue(promo is SimulationParserCheck.Verdict.Ignored)
    }

    @Test
    fun `parser check blocks otp at the gate`() {
        val verdict = SimulationParserCheck.evaluate(
            "Ma OTP cua ban la 482913. Khong chia se ma nay cho bat ky ai.",
            packageName = "com.mbmobile"
        )
        assertTrue(verdict is SimulationParserCheck.Verdict.BlockedByOtpGate)
    }
}
