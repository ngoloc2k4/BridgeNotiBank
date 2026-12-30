package com.bridgenotibank.app.sender

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bridgenotibank.app.storage.BridgeDatabaseHelper
import com.bridgenotibank.app.sync.TelegramClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DeliveryQueueTest {

    private lateinit var dbHelper: BridgeDatabaseHelper
    private lateinit var repo: DeliveryQueueRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteDatabase("bridgenotibank.db")
        dbHelper = BridgeDatabaseHelper(context)
        repo = DeliveryQueueRepository(dbHelper)
    }

    @After
    fun tearDown() {
        dbHelper.close()
    }

    private fun item(
        eventId: String = "NT-1",
        channel: DeliveryChannel = DeliveryChannel.NTFY,
        createdAt: Long = 1_000_000L
    ) = DeliveryItem(
        eventId = eventId,
        channel = channel,
        createdAt = createdAt,
        bankLabel = "MB Bank",
        amountMinor = 150_000L,
        memo = "BAN HANG",
        txId = "MB123",
        timestampMs = createdAt,
        sourcePackage = "com.mbmobile"
    )

    private fun flusher(
        ntfy: ChannelSender = ChannelSender { DeliveryResult.Success },
        telegram: ChannelSender = ChannelSender { DeliveryResult.Success }
    ) = DeliveryFlusher(
        repo,
        mapOf(DeliveryChannel.NTFY to ntfy, DeliveryChannel.TELEGRAM to telegram)
    )

    @Test
    fun `enqueue per channel and duplicate enqueue ignored`() {
        assertTrue(repo.enqueue(item(channel = DeliveryChannel.NTFY)))
        assertTrue(repo.enqueue(item(channel = DeliveryChannel.TELEGRAM)))
        assertFalse(repo.enqueue(item(channel = DeliveryChannel.NTFY)))
        assertEquals(2, repo.countByStatus(DeliveryStatus.PENDING))
        assertEquals(1, repo.countByChannelStatus(DeliveryChannel.NTFY, DeliveryStatus.PENDING))
    }

    @Test
    fun `flush sends only due items`() {
        repo.enqueue(item(eventId = "NT-due", createdAt = 1_000L))
        repo.enqueue(item(eventId = "NT-later", createdAt = 1_000L))
        repo.markRetry("NT-later", DeliveryChannel.NTFY, 1, nextAttemptAt = 500_000L, error = "x")

        val summary = flusher().flush(nowMs = 2_000L)

        assertEquals(1, summary.sent)
        assertEquals(DeliveryStatus.SENT, repo.find("NT-due", DeliveryChannel.NTFY)?.status)
        assertEquals(DeliveryStatus.PENDING, repo.find("NT-later", DeliveryChannel.NTFY)?.status)
        assertEquals(500_000L, repo.earliestNextAttemptAt())
    }

    @Test
    fun `retryable failure follows single schedule`() {
        val created = 1_000_000L
        repo.enqueue(item(createdAt = created))
        val failing = ChannelSender { DeliveryResult.Retryable("mất mạng") }

        flusher(ntfy = failing).flush(nowMs = created)
        var row = repo.find("NT-1", DeliveryChannel.NTFY)!!
        assertEquals(DeliveryStatus.PENDING, row.status)
        assertEquals(1, row.attempts)
        assertEquals(created + 30_000L, row.nextAttemptAt)

        flusher(ntfy = failing).flush(nowMs = created + 30_000L)
        row = repo.find("NT-1", DeliveryChannel.NTFY)!!
        assertEquals(2, row.attempts)
        assertEquals(created + 30_000L + 60_000L, row.nextAttemptAt)
    }

    @Test
    fun `failed after thirty minute window`() {
        val created = 1_000_000L
        repo.enqueue(item(createdAt = created))
        val failing = ChannelSender { DeliveryResult.Retryable("mất mạng") }

        // Thử ở 29:50: lần hẹn tiếp theo (+30s) vượt cửa sổ -> FAILED ngay.
        val summary = flusher(ntfy = failing).flush(nowMs = created + 29 * 60_000L + 50_000L)

        assertEquals(1, summary.failed)
        assertEquals(DeliveryStatus.FAILED, repo.find("NT-1", DeliveryChannel.NTFY)?.status)
    }

    @Test
    fun `overdue pending expires without sending`() {
        val created = 1_000_000L
        repo.enqueue(item(createdAt = created))
        var sends = 0
        val counting = ChannelSender { sends++; DeliveryResult.Success }

        val summary = flusher(ntfy = counting).flush(nowMs = created + 31 * 60_000L)

        assertEquals(0, sends)
        assertEquals(1, summary.failed)
        assertEquals(1, repo.countByChannelStatus(DeliveryChannel.NTFY, DeliveryStatus.FAILED))
    }

    @Test
    fun `permanent failure fails immediately`() {
        repo.enqueue(item(channel = DeliveryChannel.TELEGRAM))
        val permanent = ChannelSender { DeliveryResult.Permanent("Telegram API lỗi (HTTP 401)") }

        val summary = flusher(telegram = permanent).flush(nowMs = 1_000_000L)

        assertEquals(1, summary.failed)
        val row = repo.find("NT-1", DeliveryChannel.TELEGRAM)!!
        assertEquals(DeliveryStatus.FAILED, row.status)
        assertEquals(1, row.attempts)
    }

    @Test
    fun `telegram 429 retry_after wins over default delay`() {
        val created = 1_000_000L
        repo.enqueue(item(channel = DeliveryChannel.TELEGRAM, createdAt = created))
        val limited = ChannelSender {
            DeliveryResult.Retryable("Telegram API lỗi (HTTP 429)", retryAfterMs = 5 * 60_000L)
        }

        flusher(telegram = limited).flush(nowMs = created)

        val row = repo.find("NT-1", DeliveryChannel.TELEGRAM)!!
        assertEquals(DeliveryStatus.PENDING, row.status)
        assertEquals(created + 5 * 60_000L, row.nextAttemptAt)
    }

    @Test
    fun `http classification per channel`() {
        assertTrue(
            DeliveryRetryPolicy.classifyHttp(DeliveryChannel.TELEGRAM, 401, "x")
                is DeliveryResult.Permanent
        )
        assertTrue(
            DeliveryRetryPolicy.classifyHttp(DeliveryChannel.TELEGRAM, 429, "x", 60_000L)
                is DeliveryResult.Retryable
        )
        assertTrue(
            DeliveryRetryPolicy.classifyHttp(DeliveryChannel.TELEGRAM, 500, "x")
                is DeliveryResult.Retryable
        )
        assertTrue(
            DeliveryRetryPolicy.classifyHttp(DeliveryChannel.NTFY, 403, "x")
                is DeliveryResult.Permanent
        )
        assertTrue(
            DeliveryRetryPolicy.classifyHttp(DeliveryChannel.NTFY, 429, "x")
                is DeliveryResult.Retryable
        )
        assertTrue(
            DeliveryRetryPolicy.classifyHttp(DeliveryChannel.NTFY, 503, "x")
                is DeliveryResult.Retryable
        )
    }

    @Test
    fun `telegram retry_after parsed from body`() {
        val body = """{"ok":false,"error_code":429,"description":"Too Many Requests","parameters":{"retry_after":17}}"""
        assertEquals(17_000L, TelegramClient.parseRetryAfterMs(body))
        assertNull(TelegramClient.parseRetryAfterMs("""{"ok":false}"""))
    }

    @Test
    fun `success after retry marks sent with same eventId`() {
        val created = 1_000_000L
        repo.enqueue(item(createdAt = created))
        var calls = 0
        val seenEventIds = mutableListOf<String>()
        val flaky = ChannelSender { queued ->
            calls++
            seenEventIds.add(queued.eventId)
            if (calls == 1) DeliveryResult.Retryable("mất mạng") else DeliveryResult.Success
        }

        flusher(ntfy = flaky).flush(nowMs = created)
        flusher(ntfy = flaky).flush(nowMs = created + 30_000L)

        assertEquals(listOf("NT-1", "NT-1"), seenEventIds)
        val row = repo.find("NT-1", DeliveryChannel.NTFY)!!
        assertEquals(DeliveryStatus.SENT, row.status)
        assertEquals(2, row.attempts)
    }
}
