package com.bridgenotibank.app.inbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bridgenotibank.app.storage.BridgeDatabaseHelper
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class InboxRepositoryTest {

    private lateinit var dbHelper: BridgeDatabaseHelper
    private lateinit var repo: InboxRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        dbHelper = BridgeDatabaseHelper(context)
        repo = InboxRepository(dbHelper)
    }

    @After
    fun tearDown() {
        dbHelper.close()
    }

    private fun createEvent(
        seq: Long,
        eventId: String = "evt-$seq",
        amount: Long = 100_000L,
        recipient: String = "device-1",
        memo: String? = "Thanh toan hoa don",
        observedAt: Long = 1700000000000L
    ) = InboxEvent(
        recipientId = recipient,
        eventId = eventId,
        serverSequence = seq,
        senderId = "sender-1",
        sourcePackage = "com.tpbank",
        bankLabel = "TPBank",
        direction = "credit",
        amountMinor = amount,
        currency = "VND",
        scale = 0,
        accountMasked = "***1234",
        memo = memo,
        observedAt = observedAt,
        acceptedAt = observedAt,
        persistedAt = observedAt
    )

    @Test
    fun `persistEvent inserts new event and returns true`() {
        val ev = createEvent(1)
        val inserted = repo.persistEvent(ev)
        assertTrue(inserted)
        assertEquals(1, repo.countEvents("device-1"))
    }

    @Test
    fun `persistEvent ignores duplicate eventId and returns false`() {
        val ev = createEvent(1)
        assertTrue(repo.persistEvent(ev))
        assertFalse("Duplicate submission must return false", repo.persistEvent(ev))
        assertEquals(1, repo.countEvents("device-1"))
    }

    @Test
    fun `advanceCursor and getCursor work monotonically`() {
        assertEquals(0L, repo.getCursor("device-1"))
        repo.advanceCursor("device-1", 5L)
        assertEquals(5L, repo.getCursor("device-1"))

        // Smaller sequence does not roll back cursor
        repo.advanceCursor("device-1", 3L)
        assertEquals(5L, repo.getCursor("device-1"))

        repo.advanceCursor("device-1", 10L)
        assertEquals(10L, repo.getCursor("device-1"))
    }

    @Test
    fun `markAckSent updates acked_at timestamp`() {
        val ev = createEvent(1)
        repo.persistEvent(ev)
        assertNull(repo.getEventById("device-1", "evt-1")?.ackedAt)

        val ackTime = 1700000005000L
        val ok = repo.markAckSent("device-1", "evt-1", ackTime)
        assertTrue(ok)

        val updated = repo.getEventById("device-1", "evt-1")
        assertEquals(ackTime, updated?.ackedAt)
    }

    @Test
    fun `getEvents returns list ordered by server_sequence DESC`() {
        repo.persistEvent(createEvent(1))
        repo.persistEvent(createEvent(2))
        repo.persistEvent(createEvent(3))

        val list = repo.getEvents("device-1", limit = 10)
        assertEquals(3, list.size)
        assertEquals(3L, list[0].serverSequence)
        assertEquals(2L, list[1].serverSequence)
        assertEquals(1L, list[2].serverSequence)
    }

    @Test
    fun `getEvents with query filters correctly`() {
        repo.persistEvent(createEvent(1, memo = "Tien cafe"))
        repo.persistEvent(createEvent(2, memo = "Tien an trua"))
        repo.persistEvent(createEvent(3, memo = "Mua banh my"))

        val filtered = repo.getEvents("device-1", limit = 10, query = "trua")
        assertEquals(1, filtered.size)
        assertEquals(2L, filtered[0].serverSequence)
    }

    @Test
    fun `pruneToHistoryLimit strictly bounds history to 50 items while keeping latest`() {
        // Insert 65 events
        for (i in 1..65) {
            repo.persistEvent(createEvent(i.toLong(), eventId = "ev-$i"))
        }
        assertEquals(65, repo.countEvents("device-1"))

        val pruned = repo.pruneToHistoryLimit("device-1", maxEntries = 50)
        assertEquals(15, pruned)
        assertEquals(50, repo.countEvents("device-1"))

        // Verify remaining events are 16..65 (the latest 50)
        val remaining = repo.getEvents("device-1", limit = 100)
        assertEquals(50, remaining.size)
        assertEquals(65L, remaining.first().serverSequence)
        assertEquals(16L, remaining.last().serverSequence)
    }

    @Test
    fun `deleteBySenderId removes only demo events and preserves real events`() {
        repo.persistEvent(createEvent(1, eventId = "real-1"))
        repo.persistEvent(createEvent(2, eventId = "demo-1").copy(senderId = "DEMO-STATION"))

        val deleted = repo.deleteBySenderId("DEMO-STATION")
        assertEquals(1, deleted)

        val remaining = repo.getEvents("device-1", limit = 10)
        assertEquals(1, remaining.size)
        assertEquals("real-1", remaining[0].eventId)
    }

    @Test
    fun `pruneOlderThan deletes events older than cutoff and keeps recent ones`() {
        val oldEvent = createEvent(1, eventId = "old-1").copy(observedAt = 1_000_000L)
        val newEvent = createEvent(2, eventId = "new-1").copy(observedAt = 5_000_000L)
        repo.persistEvent(oldEvent)
        repo.persistEvent(newEvent)

        val pruned = repo.pruneOlderThan(3_000_000L)
        assertEquals(1, pruned)

        val remaining = repo.getEvents("device-1", limit = 10)
        assertEquals(1, remaining.size)
        assertEquals("new-1", remaining[0].eventId)
    }

    @Test
    fun `countForwardedSince counts beyond UI cap and excludes demo`() {
        val start = 1700000000000L
        for (i in 1..250) {
            repo.persistEvent(createEvent(i.toLong(), observedAt = start + i), start + i)
        }
        repo.persistEvent(
            createEvent(999, eventId = "demo-1", observedAt = start + 999)
                .copy(senderId = "DEMO-STATION", sourcePackage = "com.bank.demo"),
            start + 999
        )
        repo.persistEvent(createEvent(1000, eventId = "old-1", observedAt = start - 1), start)
        // Đợt 18: tin mẫu TEST- (dòng cũ sender thật) không tính tiền thật.
        repo.persistEvent(
            createEvent(1001, eventId = "TEST-abc123", observedAt = start + 1001),
            start + 1001
        )
        assertEquals(250, repo.countForwardedSince(start))
    }

    @Test
    fun `inbox prune policy keeps 30 days and runs at most daily`() {
        val now = 1700000000000L
        assertEquals(now - 30L * 24 * 60 * 60 * 1000, InboxPrunePolicy.cutoffMs(now))
        assertTrue(InboxPrunePolicy.isDue(0L, now))
        assertFalse(InboxPrunePolicy.isDue(now, now + 60_000L))
        assertTrue(InboxPrunePolicy.isDue(now, now + InboxPrunePolicy.INTERVAL_MS))
    }

    // Đợt 17: server_sequence phía nhận chỉ tới giây (msg.time*1000)
    // nên nhiều GD cùng giây bị hòa; prune POS phải giữ GD persist
    // mới nhất, không xóa tùy tiện theo thứ tự SQLite trả.
    @Test
    fun `prune keeps newest persisted among same server sequence`() {
        val seq = 1700000000000L
        repo.persistEvent(createEvent(seq, eventId = "cu").copy(persistedAt = seq + 100))
        repo.persistEvent(createEvent(seq, eventId = "moi").copy(persistedAt = seq + 900))
        repo.persistEvent(createEvent(seq, eventId = "giua").copy(persistedAt = seq + 500))
        assertEquals(
            listOf("moi", "giua", "cu"),
            repo.getEvents("device-1", limit = 10).map { it.eventId }
        )
        assertEquals(2, repo.pruneToHistoryLimit("device-1", maxEntries = 1))
        assertEquals(listOf("moi"), repo.getEvents("device-1", limit = 10).map { it.eventId })
    }

    // Đợt 17: đồng hồ nhảy xa không xóa sạch lịch sử trong một lần.
    @Test
    fun `inbox prune cutoff guards wall clock jump`() {
        val day = 24L * 60 * 60 * 1000
        val last = 1700000000000L
        // Nhảy +1 năm: cutoff chỉ tiến tối đa 45 ngày từ lần prune trước.
        assertEquals(
            last + 45 * day - 30 * day,
            InboxPrunePolicy.cutoffMs(last, last + 365 * day)
        )
        // Nhảy bình thường / chưa prune lần nào: như cũ.
        assertEquals(last + 2 * day - 30 * day, InboxPrunePolicy.cutoffMs(last, last + 2 * day))
        assertEquals(last - 30 * day, InboxPrunePolicy.cutoffMs(0L, last))
        // Giờ lùi: không prune thêm gì ngoài mốc lần trước.
        assertEquals(last - 30 * day, InboxPrunePolicy.cutoffMs(last, last - 10 * day))
    }

    // Đợt 18: phân loại tin mẫu + mốc prune lưu đã chặn nhảy giờ.
    @Test
    fun `test event policy and trusted prune anchor`() {
        assertTrue(TestEventPolicy.isTestEvent("TEST-abc123"))
        assertFalse(TestEventPolicy.isTestEvent("evt-1"))
        assertEquals("DEMO-STATION", TestEventPolicy.senderIdFor("TEST-abc123"))
        assertEquals("SENDER-NTFY", TestEventPolicy.senderIdFor("evt-1"))
        val day = 24L * 60 * 60 * 1000
        val last = 1700000000000L
        // Nhảy +1 năm: mốc lưu chỉ tiến 45 ngày, giờ đúng lại prune tiếp được.
        assertEquals(last + 45 * day, InboxPrunePolicy.trustedNowMs(last, last + 365 * day))
        assertTrue(InboxPrunePolicy.isDue(last + 45 * day, last + 46 * day))
    }
}
