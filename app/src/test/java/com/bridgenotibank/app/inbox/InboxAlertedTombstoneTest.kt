package com.bridgenotibank.app.inbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bridgenotibank.app.storage.BridgeDatabaseHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Đợt 25: alerted_at + tombstone trong SQLite thật (Robolectric).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class InboxAlertedTombstoneTest {

    private lateinit var context: Context
    private lateinit var dbHelper: BridgeDatabaseHelper
    private lateinit var repo: InboxRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dbHelper = BridgeDatabaseHelper(context)
        repo = InboxRepository(dbHelper)
    }

    @After
    fun tearDown() {
        dbHelper.close()
    }

    private fun event(
        seq: Long,
        recipient: String = "device-1",
        observedAt: Long = 1_700_000_000_000L
    ) = InboxEvent(
        recipientId = recipient,
        eventId = "evt-$seq",
        serverSequence = seq,
        senderId = "sender-1",
        sourcePackage = "com.tpbank",
        bankLabel = "TPBank",
        amountMinor = 100_000L,
        accountMasked = "***1234",
        observedAt = observedAt,
        acceptedAt = observedAt,
        persistedAt = observedAt
    )

    @Test
    fun `persisted event starts unalerted and markAlerted stamps once`() {
        assertTrue(repo.persistEvent(event(1)))
        assertNull(repo.getEventById("device-1", "evt-1")?.alertedAt)
        assertTrue(repo.markAlerted("device-1", "evt-1", 1_700_000_005_000L))
        assertEquals(1_700_000_005_000L, repo.getEventById("device-1", "evt-1")?.alertedAt)
        assertFalse(repo.markAlerted("device-1", "evt-1", 1_700_000_009_000L))
        assertEquals(1_700_000_005_000L, repo.getEventById("device-1", "evt-1")?.alertedAt)
    }

    @Test
    fun `unalerted row stays unalerted across database reopen`() {
        // Crash giữa persist và alert: mở lại DB không được backfill
        // alerted_at cho dòng mới, nếu không replay mất chuông.
        assertTrue(repo.persistEvent(event(1)))
        dbHelper.close()
        dbHelper = BridgeDatabaseHelper(context)
        repo = InboxRepository(dbHelper)
        assertNull(repo.getEventById("device-1", "evt-1")?.alertedAt)
    }

    @Test
    fun `migration backfills legacy rows as already alerted`() {
        // Giả lập bản cũ chưa có cột alerted_at, có sẵn một dòng:
        // dựng lại bảng inbox theo schema cũ (SQLite test không hỗ
        // trợ DROP COLUMN).
        val db = dbHelper.writableDatabase
        db.execSQL("DROP TABLE inbox")
        db.execSQL(
            "CREATE TABLE inbox (" +
                " recipient_id TEXT NOT NULL, event_id TEXT NOT NULL," +
                " server_sequence INTEGER NOT NULL, sender_id TEXT NOT NULL," +
                " source_package TEXT NOT NULL, bank_label TEXT NOT NULL," +
                " direction TEXT NOT NULL CHECK (direction = 'credit')," +
                " amount_minor INTEGER NOT NULL CHECK (amount_minor > 0)," +
                " currency TEXT NOT NULL, scale INTEGER NOT NULL," +
                " account_masked TEXT NOT NULL, memo TEXT," +
                " observed_at INTEGER NOT NULL, accepted_at INTEGER NOT NULL," +
                " persisted_at INTEGER NOT NULL, acked_at INTEGER," +
                " PRIMARY KEY (recipient_id, event_id))"
        )
        db.execSQL(
            "INSERT INTO inbox (recipient_id, event_id, server_sequence, sender_id," +
                " source_package, bank_label, direction, amount_minor, currency, scale," +
                " account_masked, memo, observed_at, accepted_at, persisted_at, acked_at)" +
                " VALUES ('device-1', 'legacy-1', 1, 'sender-1', 'com.tpbank', 'TPBank'," +
                " 'credit', 100000, 'VND', 0, '***1234', NULL, 1700000000000," +
                " 1700000000000, 1700000001000, NULL)"
        )
        dbHelper.close()
        dbHelper = BridgeDatabaseHelper(context)
        repo = InboxRepository(dbHelper)
        val migrated = repo.getEventById("device-1", "legacy-1")
        assertNotNull(migrated)
        assertEquals(1_700_000_001_000L, migrated?.alertedAt)
    }

    @Test
    fun `pos prune tombstones alerted rows and replay cannot reinsert`() {
        for (seq in 1L..55L) {
            assertTrue(repo.persistEvent(event(seq)))
            assertTrue(repo.markAlerted("device-1", "evt-$seq", 1_700_000_000_000L + seq))
        }
        val deleted = repo.pruneToHistoryLimit("device-1", 50, 1_700_000_100_000L)
        assertEquals(5, deleted)
        assertEquals(50, repo.countEvents("device-1"))
        assertTrue(repo.isTombstoned("device-1", "evt-1"))
        // Replay tin cũ hơn 50 dòng: không insert lại, không thông báo lại.
        assertFalse(repo.persistEvent(event(1)))
        assertEquals(50, repo.countEvents("device-1"))
    }

    @Test
    fun `pos prune does not tombstone unalerted rows`() {
        for (seq in 1L..55L) {
            assertTrue(repo.persistEvent(event(seq)))
            if (seq > 1L) {
                assertTrue(repo.markAlerted("device-1", "evt-$seq", 1_700_000_000_000L + seq))
            }
        }
        repo.pruneToHistoryLimit("device-1", 50, 1_700_000_100_000L)
        assertFalse(repo.isTombstoned("device-1", "evt-1"))
        // Replay còn insert lại được để alert một lần.
        assertTrue(repo.persistEvent(event(1)))
        // Alert xong mà dòng lại bị prune: markAlerted ghi tombstone.
        repo.pruneToHistoryLimit("device-1", 50, 1_700_000_200_000L)
        assertNull(repo.getEventById("device-1", "evt-1"))
        assertTrue(repo.markAlerted("device-1", "evt-1", 1_700_000_300_000L))
        assertTrue(repo.isTombstoned("device-1", "evt-1"))
        assertFalse(repo.persistEvent(event(1)))
    }

    @Test
    fun `pruneOlderThan tombstones alerted rows only`() {
        val old = 1_600_000_000_000L
        assertTrue(repo.persistEvent(event(1, observedAt = old)))
        assertTrue(repo.markAlerted("device-1", "evt-1", old + 1000L))
        assertTrue(repo.persistEvent(event(2, observedAt = old)))
        val deleted = repo.pruneOlderThan(old + 10_000L, old + 20_000L)
        assertEquals(2, deleted)
        assertTrue(repo.isTombstoned("device-1", "evt-1"))
        assertFalse(repo.isTombstoned("device-1", "evt-2"))
    }

    @Test
    fun `tombstones prune by age and per recipient cap`() {
        val now = 1_700_000_000_000L
        for (seq in 1L..10L) {
            assertTrue(repo.persistEvent(event(seq)))
            assertTrue(repo.markAlerted("device-1", "evt-$seq", now + seq))
        }
        repo.pruneToHistoryLimit("device-1", 0 + 1, now + 1000L)
        // 9 tombstone, trần 5 -> còn 5 mới nhất.
        repo.pruneTombstones(TombstonePolicy.cutoffMs(now + 1000L), maxPerRecipient = 5)
        assertFalse(repo.isTombstoned("device-1", "evt-1"))
        assertTrue(repo.isTombstoned("device-1", "evt-9"))
        // Quá 30 ngày: tombstone hết hạn.
        repo.pruneTombstones(TombstonePolicy.cutoffMs(now + 1000L + TombstonePolicy.RETENTION_MS + 1L))
        assertFalse(repo.isTombstoned("device-1", "evt-9"))
    }
}
