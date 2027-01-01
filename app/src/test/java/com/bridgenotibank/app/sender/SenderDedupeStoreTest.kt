package com.bridgenotibank.app.sender

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bridgenotibank.app.inbox.InboxEvent
import com.bridgenotibank.app.inbox.InboxRepository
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
class SenderDedupeStoreTest {

    private lateinit var dbHelper: BridgeDatabaseHelper
    private lateinit var store: SenderDedupeStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("bridgenotibank.db")
        dbHelper = BridgeDatabaseHelper(context)
        store = SenderDedupeStore(dbHelper)
    }

    @After
    fun tearDown() {
        dbHelper.close()
    }

    private fun claim(
        sbnKey: String = "key-1",
        postTime: Long = 1_000L,
        amount: Long = 150_000L,
        memo: String = "BAN HANG",
        txId: String = "",
        nowMs: Long = 10_000L,
        contentFingerprint: String = ""
    ) = store.claim(
        sbnKey = sbnKey,
        postTime = postTime,
        packageName = "com.mbmobile",
        amountMinor = amount,
        memo = memo,
        txId = txId,
        nowMs = nowMs,
        contentFingerprint = contentFingerprint
    )

    @Test
    fun `repost same notification key and postTime is duplicate`() {
        val first = claim(txId = "MB12345678")
        assertTrue(first is DedupeClaim.New)

        val repost = claim(txId = "MB12345678", nowMs = 20_000L)
        assertTrue(repost is DedupeClaim.Duplicate)
        assertEquals(
            (first as DedupeClaim.New).eventId,
            (repost as DedupeClaim.Duplicate).eventId
        )
    }

    // Đợt 12: ngân hàng update tại chỗ một notification id cố định
    // (sbn.key + postTime giữ nguyên) — giao dịch mới khác tiền/mã GD
    // không bị lớp (a) nuốt; re-post y hệt vẫn bị chặn.
    @Test
    fun `updated notification with new transaction is not swallowed`() {
        val first = claim(txId = "MB11111111", amount = 150_000L)
        assertTrue(first is DedupeClaim.New)

        val second = claim(
            txId = "MB22222222", amount = 200_000L, memo = "BAN HANG 2",
            nowMs = 20_000L
        )
        assertTrue(second is DedupeClaim.New)
        assertNotEquals(
            (first as DedupeClaim.New).eventId,
            (second as DedupeClaim.New).eventId
        )

        val repost = claim(txId = "MB22222222", amount = 200_000L, memo = "BAN HANG 2", nowMs = 30_000L)
        assertTrue(repost is DedupeClaim.Duplicate)
    }

    @Test
    fun `same txId from another notification is duplicate forever`() {
        val first = claim(sbnKey = "key-1", txId = "MB12345678") as DedupeClaim.New
        assertTrue(first.eventId.startsWith("NT-"))
        assertEquals(
            SenderDedupeKeys.eventIdFor(SenderDedupeKeys.txKey("com.mbmobile", "MB12345678")),
            first.eventId
        )

        val later = claim(
            sbnKey = "key-2",
            postTime = 999_000L,
            txId = "mb12345678",
            nowMs = 10_000L + 24 * 60 * 60 * 1000L
        )
        assertTrue(later is DedupeClaim.Duplicate)
    }

    @Test
    fun `content hash blocks within five minutes only`() {
        val first = claim(sbnKey = "key-1", nowMs = 10_000L) as DedupeClaim.New

        val withinWindow = claim(
            sbnKey = "key-2",
            postTime = 2_000L,
            memo = "ban hang",
            nowMs = 10_000L + SenderDedupeKeys.CONTENT_WINDOW_MS - 1
        )
        assertTrue(withinWindow is DedupeClaim.Duplicate)

        // Giao dịch thật giống hệt sau cửa sổ: occurrence mới, eventId mới.
        val afterWindow = claim(
            sbnKey = "key-3",
            postTime = 3_000L,
            nowMs = 10_000L + SenderDedupeKeys.CONTENT_WINDOW_MS + 1
        ) as DedupeClaim.New
        assertEquals(2, afterWindow.occurrence)
        assertNotEquals(first.eventId, afterWindow.eventId)
        assertEquals(first.dedupeKey, afterWindow.dedupeKey)
    }

    @Test
    fun `different amount or memo is not duplicate`() {
        assertTrue(claim(sbnKey = "key-1") is DedupeClaim.New)
        assertTrue(
            claim(sbnKey = "key-2", postTime = 2_000L, amount = 200_000L) is DedupeClaim.New
        )
        assertTrue(
            claim(sbnKey = "key-3", postTime = 3_000L, memo = "DON KHAC") is DedupeClaim.New
        )
    }

    @Test
    fun `dedupe state survives new store instance`() {
        val first = claim(txId = "FT999888777") as DedupeClaim.New
        val reopened = SenderDedupeStore(dbHelper)
        val again = reopened.claim(
            sbnKey = "key-other",
            postTime = 5_000L,
            packageName = "com.mbmobile",
            amountMinor = 150_000L,
            memo = "BAN HANG",
            txId = "FT999888777",
            nowMs = 60_000L
        )
        assertTrue(again is DedupeClaim.Duplicate)
        assertEquals(first.eventId, (again as DedupeClaim.Duplicate).eventId)
    }

    // Đợt 8: memo mặc định + vân tay nội dung phân biệt giao dịch thật.
    @Test
    fun `same amount and default memo with different fingerprint both new`() {
        val memo = "Chuyển khoản thanh toán"
        val first = claim(
            sbnKey = "key-1", memo = memo, contentFingerprint = "fingerprint-a"
        ) as DedupeClaim.New

        // Cùng tiền, cùng memo mặc định, nội dung thông báo khác:
        // giao dịch thật thứ hai trong cửa sổ 5 phút không bị nuốt.
        val second = claim(
            sbnKey = "key-2", postTime = 2_000L, memo = memo,
            nowMs = 20_000L, contentFingerprint = "fingerprint-b"
        ) as DedupeClaim.New
        assertNotEquals(first.eventId, second.eventId)
        assertNotEquals(first.dedupeKey, second.dedupeKey)
    }

    @Test
    fun `same fingerprint is duplicate within window`() {
        val memo = "Chuyển khoản thanh toán"
        val first = claim(
            sbnKey = "key-1", memo = memo, contentFingerprint = "fingerprint-a"
        ) as DedupeClaim.New

        val repost = claim(
            sbnKey = "key-2", postTime = 2_000L, memo = memo,
            nowMs = 20_000L, contentFingerprint = "fingerprint-a"
        )
        assertTrue(repost is DedupeClaim.Duplicate)
        assertEquals(first.eventId, (repost as DedupeClaim.Duplicate).eventId)
    }

    // Đợt 9 [Cao]: persist lỗi -> rollback cả claim, xử lý lại được;
    // inbox/enqueue đã ghi trong transaction cũng rollback theo.
    @Test
    fun `claimAndPersist rolls back claim when persist throws`() {
        val inbox = InboxRepository(dbHelper)
        val queue = DeliveryQueueRepository(dbHelper)
        var eventIdSeen = ""
        try {
            store.claimAndPersist(
                sbnKey = "key-1", postTime = 1_000L, packageName = "com.mbmobile",
                amountMinor = 150_000L, memo = "BAN HANG", txId = "MB12345678",
                nowMs = 10_000L
            ) { eventId ->
                eventIdSeen = eventId
                inbox.persistEvent(
                    InboxEvent(
                        recipientId = "LOCAL", eventId = eventId, serverSequence = 10_000L,
                        senderId = "SENDER", sourcePackage = "com.mbmobile",
                        bankLabel = "MB Bank", amountMinor = 150_000L,
                        accountMasked = "***", memo = "BAN HANG",
                        observedAt = 10_000L, acceptedAt = 10_000L, persistedAt = 10_000L
                    )
                )
                for (item in DeliveryFanOut.itemsFor(
                    eventId, 10_000L, "MB Bank", 150_000L, "BAN HANG",
                    "MB12345678", 10_000L, "com.mbmobile",
                    ntfyDeviceIds = listOf("device-1"), telegramEnabled = true
                )) queue.enqueue(item)
                throw IllegalStateException("enqueue lỗi giả lập")
            }
            fail("persist ném lỗi thì claimAndPersist phải ném tiếp")
        } catch (expected: IllegalStateException) {
            // đúng kỳ vọng
        }
        assertTrue(eventIdSeen.isNotEmpty())
        // Không còn dấu vết: inbox trống, hàng đợi trống.
        assertEquals(0, inbox.countEvents("LOCAL"))
        assertEquals(0, queue.countByStatus(DeliveryStatus.PENDING))
        // Claim đã rollback: cùng thông báo xử lý lại là New, không Duplicate.
        val retry = claim(txId = "MB12345678", nowMs = 20_000L)
        assertTrue(retry is DedupeClaim.New)
        assertEquals(eventIdSeen, (retry as DedupeClaim.New).eventId)
    }

    // Đợt 9: persist thành công -> claim + inbox + enqueue commit cùng lúc.
    @Test
    fun `claimAndPersist commits claim inbox and queue together`() {
        val inbox = InboxRepository(dbHelper)
        val queue = DeliveryQueueRepository(dbHelper)
        val result = store.claimAndPersist(
            sbnKey = "key-1", postTime = 1_000L, packageName = "com.mbmobile",
            amountMinor = 150_000L, memo = "BAN HANG", txId = "MB12345678",
            nowMs = 10_000L
        ) { eventId ->
            inbox.persistEvent(
                InboxEvent(
                    recipientId = "LOCAL", eventId = eventId, serverSequence = 10_000L,
                    senderId = "SENDER", sourcePackage = "com.mbmobile",
                    bankLabel = "MB Bank", amountMinor = 150_000L,
                    accountMasked = "***", memo = "BAN HANG",
                    observedAt = 10_000L, acceptedAt = 10_000L, persistedAt = 10_000L
                )
            )
            for (item in DeliveryFanOut.itemsFor(
                eventId, 10_000L, "MB Bank", 150_000L, "BAN HANG",
                "MB12345678", 10_000L, "com.mbmobile",
                ntfyDeviceIds = listOf("device-1"), telegramEnabled = true
            )) queue.enqueue(item)
        }
        assertTrue(result is DedupeClaim.New)
        assertEquals(1, inbox.countEvents("LOCAL"))
        assertEquals(2, queue.countByStatus(DeliveryStatus.PENDING))
        // Re-post sau commit vẫn là Duplicate như cũ.
        val repost = claim(txId = "MB12345678", nowMs = 20_000L)
        assertTrue(repost is DedupeClaim.Duplicate)
    }

    // Đợt 9: prune chỉ xóa khóa notif: cũ, giữ tx:/content:.
    @Test
    fun `pruneNotificationKeys keeps tx and content keys`() {
        claim(txId = "MB12345678", nowMs = 10_000L)
        val pruned = store.pruneNotificationKeys(cutoffMs = 20_000L)
        assertEquals(1, pruned)
        // Mã GD vẫn chặn vĩnh viễn sau prune.
        val again = claim(
            sbnKey = "key-2", postTime = 2_000L, txId = "MB12345678", nowMs = 30_000L
        )
        assertTrue(again is DedupeClaim.Duplicate)
        // Khóa notif: mới chưa quá cutoff thì không bị prune.
        assertEquals(0, store.pruneNotificationKeys(cutoffMs = 25_000L))
    }
}
