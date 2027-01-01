package com.bridgenotibank.app.sender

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
}
