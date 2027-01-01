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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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

        // Đợt 12: thử ở 29:50 fail -> còn một lần thử cuối đúng deadline
        // 30:00 (kẹp lịch), chưa FAILED.
        var summary = flusher(ntfy = failing).flush(nowMs = created + 29 * 60_000L + 50_000L)
        assertEquals(0, summary.failed)
        var row = repo.find("NT-1", DeliveryChannel.NTFY)!!
        assertEquals(DeliveryStatus.PENDING, row.status)
        assertEquals(created + DeliveryRetryPolicy.WINDOW_MS, row.nextAttemptAt)

        // Thử cuối ở đúng 30:00 vẫn fail -> FAILED, không hẹn vòng lặp.
        summary = flusher(ntfy = failing).flush(nowMs = created + DeliveryRetryPolicy.WINDOW_MS)
        assertEquals(1, summary.failed)
        row = repo.find("NT-1", DeliveryChannel.NTFY)!!
        assertEquals(DeliveryStatus.FAILED, row.status)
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
    fun `flush retry schedule counts from send finish not flush start`() {
        // Đợt 10: gửi mất 20 giây rồi lỗi — hẹn lại phải tính từ lúc
        // gửi xong, không phải từ lúc bắt đầu flush (hẹn ở quá khứ
        // làm mất backoff, thử lại ngay).
        val created = 1_000_000L
        repo.enqueue(item(createdAt = created))
        var fakeNow = created
        val slowFailing = ChannelSender {
            fakeNow += 20_000L
            DeliveryResult.Retryable("mất mạng")
        }

        flusher(ntfy = slowFailing).flush(nowMs = created, clock = { fakeNow })

        val row = repo.find("NT-1", DeliveryChannel.NTFY)!!
        assertEquals(created + 20_000L + 30_000L, row.nextAttemptAt)
    }

    @Test
    fun `flush does not send item that expires mid flush`() {
        // Đợt 10: dòng thứ hai hết cửa sổ 30 phút trong lúc dòng đầu
        // đang gửi — giờ tươi ở vòng sau phải chặn nó thành FAILED,
        // không gửi tin cũ quá hạn.
        val created = 1_000_000L
        repo.enqueue(item(eventId = "NT-first", createdAt = created))
        repo.enqueue(item(eventId = "NT-second", createdAt = created))
        repo.markRetry("NT-second", DeliveryChannel.NTFY, 1, nextAttemptAt = created + 1_000L, error = "x")
        var fakeNow = created + 1_000L
        var sends = 0
        val slowSender = ChannelSender {
            sends++
            fakeNow += 31 * 60_000L
            DeliveryResult.Success
        }

        val summary = flusher(ntfy = slowSender).flush(nowMs = created + 1_000L, clock = { fakeNow })

        assertEquals(1, sends)
        assertEquals(1, summary.sent)
        assertEquals(1, summary.failed)
        assertEquals(DeliveryStatus.FAILED, repo.find("NT-second", DeliveryChannel.NTFY)?.status)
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

    // ------------------------------------------------------------------
    // Đợt 5: fan-out ntfy theo từng thiết bị.
    // ------------------------------------------------------------------

    private fun fanOutItems(
        eventId: String = "NT-fan",
        createdAt: Long = 1_000_000L,
        deviceIds: List<String> = listOf("pos-1", "pos-2"),
        telegram: Boolean = true
    ) = DeliveryFanOut.itemsFor(
        eventId = eventId,
        createdAt = createdAt,
        bankLabel = "MB Bank",
        amountMinor = 150_000L,
        memo = "BAN HANG",
        txId = "MB123",
        timestampMs = createdAt,
        sourcePackage = "com.mbmobile",
        ntfyDeviceIds = deviceIds,
        telegramEnabled = telegram
    )

    @Test
    fun `fan out creates one ntfy row per device plus one telegram row`() {
        val items = fanOutItems(deviceIds = listOf("pos-1", "pos-2", "pos-1", " "))
        assertEquals(3, items.size)
        assertEquals(
            listOf("pos-1", "pos-2"),
            items.filter { it.channel == DeliveryChannel.NTFY }.map { it.deviceId }
        )
        assertEquals(
            listOf(""),
            items.filter { it.channel == DeliveryChannel.TELEGRAM }.map { it.deviceId }
        )
        // Không có máy nào ghép thì chỉ còn Telegram.
        assertEquals(1, fanOutItems(deviceIds = emptyList()).size)
        assertEquals(0, fanOutItems(deviceIds = emptyList(), telegram = false).size)
    }

    @Test
    fun `one device failing does not block other device or telegram`() {
        val created = 1_000_000L
        fanOutItems(createdAt = created).forEach { repo.enqueue(it) }
        assertEquals(3, repo.countByStatus(DeliveryStatus.PENDING))
        // Enqueue lại cùng giao dịch bị bỏ qua từng dòng.
        fanOutItems(createdAt = created).forEach { assertFalse(repo.enqueue(it)) }

        val ntfySender = ChannelSender { item ->
            if (item.deviceId == "pos-1") {
                DeliveryResult.Retryable("máy pos-1 mất mạng")
            } else {
                DeliveryResult.Success
            }
        }
        val summary = flusher(ntfy = ntfySender).flush(nowMs = created)

        assertEquals(2, summary.sent)
        assertEquals(1, summary.retried)
        assertEquals(
            DeliveryStatus.PENDING,
            repo.find("NT-fan", DeliveryChannel.NTFY, "pos-1")?.status
        )
        assertEquals(
            DeliveryStatus.SENT,
            repo.find("NT-fan", DeliveryChannel.NTFY, "pos-2")?.status
        )
        assertEquals(
            DeliveryStatus.SENT,
            repo.find("NT-fan", DeliveryChannel.TELEGRAM)?.status
        )

        // pos-1 thử lại theo lịch riêng và thành công, không gửi lại pos-2.
        val sentDevices = mutableListOf<String>()
        val okSender = ChannelSender { item ->
            sentDevices.add(item.deviceId)
            DeliveryResult.Success
        }
        flusher(ntfy = okSender).flush(nowMs = created + 30_000L)
        assertEquals(listOf("pos-1"), sentDevices)
        assertEquals(
            DeliveryStatus.SENT,
            repo.find("NT-fan", DeliveryChannel.NTFY, "pos-1")?.status
        )
    }

    @Test
    fun `revoking a device cancels only its pending rows`() {
        val created = 1_000_000L
        fanOutItems(createdAt = created).forEach { repo.enqueue(it) }

        assertEquals(1, repo.cancelPendingForDevice("pos-1"))

        val cancelled = repo.find("NT-fan", DeliveryChannel.NTFY, "pos-1")!!
        assertEquals(DeliveryStatus.FAILED, cancelled.status)
        assertTrue(cancelled.lastError!!.contains("thu hồi"))
        assertEquals(
            DeliveryStatus.PENDING,
            repo.find("NT-fan", DeliveryChannel.NTFY, "pos-2")?.status
        )
        assertEquals(
            DeliveryStatus.PENDING,
            repo.find("NT-fan", DeliveryChannel.TELEGRAM)?.status
        )
    }

    @Test
    fun `failed state is tracked per device`() {
        val created = 1_000_000L
        fanOutItems(createdAt = created, telegram = false).forEach { repo.enqueue(it) }
        val sender = ChannelSender { item ->
            if (item.deviceId == "pos-2") {
                DeliveryResult.Permanent("Thiết bị đã bị thu hồi")
            } else {
                DeliveryResult.Success
            }
        }
        flusher(ntfy = sender).flush(nowMs = created)
        assertEquals(1, repo.countByChannelStatus(DeliveryChannel.NTFY, DeliveryStatus.FAILED))
        assertEquals(1, repo.countByChannelStatus(DeliveryChannel.NTFY, DeliveryStatus.SENT))
    }

    // ------------------------------------------------------------------
    // Đợt 6: retention hàng đợi (SENT 7 ngày, FAILED 30 ngày).
    // ------------------------------------------------------------------

    @Test
    fun `prune terminal removes old sent and failed but never pending`() {
        val dayMs = 24L * 60 * 60 * 1000
        val now = 100L * dayMs

        fun seed(eventId: String, ageDays: Long, status: DeliveryStatus) {
            repo.enqueue(item(eventId = eventId, createdAt = now - ageDays * dayMs))
            when (status) {
                DeliveryStatus.SENT ->
                    repo.markSent(eventId, DeliveryChannel.NTFY, attempts = 1)
                DeliveryStatus.FAILED ->
                    repo.markFailed(eventId, DeliveryChannel.NTFY, attempts = 1, error = "x")
                DeliveryStatus.PENDING -> Unit
            }
        }

        seed("sent-old", ageDays = 8, status = DeliveryStatus.SENT)
        seed("sent-new", ageDays = 6, status = DeliveryStatus.SENT)
        seed("failed-29d", ageDays = 29, status = DeliveryStatus.FAILED)
        seed("failed-31d", ageDays = 31, status = DeliveryStatus.FAILED)
        // PENDING rất cũ không bị prune này xóa (expireOverdue xử lý riêng).
        seed("pending-old", ageDays = 60, status = DeliveryStatus.PENDING)

        assertEquals(2, repo.pruneTerminal(now))

        assertNull(repo.find("sent-old", DeliveryChannel.NTFY))
        assertNotNull(repo.find("sent-new", DeliveryChannel.NTFY))
        assertNotNull(repo.find("failed-29d", DeliveryChannel.NTFY))
        assertNull(repo.find("failed-31d", DeliveryChannel.NTFY))
        assertEquals(
            DeliveryStatus.PENDING,
            repo.find("pending-old", DeliveryChannel.NTFY)?.status
        )

        // Prune lại ngay không xóa thêm gì.
        assertEquals(0, repo.pruneTerminal(now))
    }

    // ------------------------------------------------------------------
    // Đợt 8: lease claim chống gửi trùng khi flush chồng nhau.
    // ------------------------------------------------------------------

    @Test
    fun `claim leases row until lease expires`() {
        val created = 1_000_000L
        repo.enqueue(item(createdAt = created))

        val claimed = repo.claimNextDue(created)
        assertNotNull(claimed)
        assertEquals(created + 120_000L, claimed!!.nextAttemptAt)
        assertEquals(created + 120_000L, repo.find("NT-1", DeliveryChannel.NTFY)?.nextAttemptAt)

        // Đang trong lease: claim nữa cùng thời điểm không lấy được.
        assertNull(repo.claimNextDue(created))
        assertNull(repo.claimNextDue(created + 119_999L))

        // Lease hết hạn (worker cũ chết giữa chừng): claim lại được.
        val reclaimed = repo.claimNextDue(created + 120_000L)
        assertNotNull(reclaimed)
        assertEquals("NT-1", reclaimed!!.eventId)
        assertEquals(created + 240_000L, reclaimed.nextAttemptAt)
    }

    @Test
    fun `concurrent flush sends exactly once`() {
        val created = 1_000_000L
        repo.enqueue(item(channel = DeliveryChannel.TELEGRAM, createdAt = created))

        val sends = AtomicInteger(0)
        val senderEntered = CountDownLatch(1)
        val releaseSender = CountDownLatch(1)
        val blocking = ChannelSender {
            sends.incrementAndGet()
            senderEntered.countDown()
            // Worker cũ bị REPLACE hủy nhưng HTTP đang block vẫn chạy tiếp.
            releaseSender.await(10, TimeUnit.SECONDS)
            DeliveryResult.Success
        }

        var firstSummary: DeliveryFlusher.Summary? = null
        val first = Thread { firstSummary = flusher(telegram = blocking).flush(nowMs = created) }
        first.start()
        assertTrue(senderEntered.await(10, TimeUnit.SECONDS))

        // Flush thứ hai chồng lên trong lúc sender đầu đang block:
        // dòng đã bị lease nên không gửi trùng, flush xong ngay.
        var secondSummary: DeliveryFlusher.Summary? = null
        val second = Thread { secondSummary = flusher(telegram = blocking).flush(nowMs = created) }
        second.start()
        second.join(10_000L)
        assertFalse(second.isAlive)
        assertEquals(1, sends.get())
        assertEquals(0, secondSummary!!.sent)

        releaseSender.countDown()
        first.join(10_000L)
        assertFalse(first.isAlive)
        assertEquals(1, sends.get())
        assertEquals(1, firstSummary!!.sent)
        assertEquals(DeliveryStatus.SENT, repo.find("NT-1", DeliveryChannel.TELEGRAM)?.status)
    }

    // Đợt 12: cửa sổ retry phải đủ 30 phút thật — lịch mặc định cộng
    // dồn tới phút 15,5 rồi hẹn 15 phút nữa vượt deadline; trước đây
    // dòng FAILED ngay ở phút ~15,5. Nay kẹp về đúng deadline.
    @Test
    fun `retry window clamps last attempt to deadline`() {
        val created = 1_000_000L
        val item = item(createdAt = created).copy(attempts = 6)
        val at155 = created + 15 * 60_000L + 30_000L
        assertEquals(
            created + DeliveryRetryPolicy.WINDOW_MS,
            DeliveryRetryPolicy.nextAttemptAt(item, at155)
        )
        // Đã qua deadline thì FAILED như cũ.
        assertNull(
            DeliveryRetryPolicy.nextAttemptAt(
                item, created + DeliveryRetryPolicy.WINDOW_MS + 1L
            )
        )
        // retryAfter của server (429) quá deadline: không kẹp sớm hơn
        // lệnh server, FAILED như cũ.
        assertNull(
            DeliveryRetryPolicy.nextAttemptAt(item, at155, retryAfterMs = 20 * 60_000L)
        )
        // retryAfter ngắn hơn lịch mặc định không đổi lịch.
        assertEquals(
            created + 25 * 60_000L,
            DeliveryRetryPolicy.nextAttemptAt(
                item, created + 10 * 60_000L, retryAfterMs = 60_000L
            )
        )
    }

    @Test
    fun `mark does not overwrite terminal state`() {
        val created = 1_000_000L
        fanOutItems(createdAt = created).forEach { repo.enqueue(it) }
        // Thu hồi thiết bị trong lúc đang gửi: dòng chốt FAILED.
        assertEquals(1, repo.cancelPendingForDevice("pos-1"))

        // Sender báo thành công muộn không được ghi đè FAILED thành SENT.
        repo.markSent("NT-fan", DeliveryChannel.NTFY, attempts = 1, deviceId = "pos-1")
        repo.markRetry(
            "NT-fan", DeliveryChannel.NTFY, attempts = 1,
            nextAttemptAt = created + 30_000L, error = "x", deviceId = "pos-1"
        )
        assertEquals(
            DeliveryStatus.FAILED,
            repo.find("NT-fan", DeliveryChannel.NTFY, "pos-1")?.status
        )
    }

    // Đợt 15 mục 8: kênh bật mà không đích -> FAILED hiển lý do.
    @Test
    fun `ntfy bat chua ghep may nao tao dong FAILED hien ly do`() {
        val items = DeliveryFanOut.itemsFor(
            eventId = "NT-nodest", createdAt = 1_000_000L, bankLabel = "MB Bank",
            amountMinor = 150_000L, memo = "BAN HANG", txId = "MB123",
            timestampMs = 1_000_000L, sourcePackage = "com.mbmobile",
            ntfyDeviceIds = emptyList(), telegramEnabled = false,
            ntfyChannelEnabled = true, telegramChannelEnabled = false
        )
        assertEquals(1, items.size)
        assertEquals(DeliveryStatus.FAILED, items[0].status)
        assertEquals(DeliveryFanOut.ERROR_NO_NTFY_DESTINATION, items[0].lastError)
        // Ghi thẳng FAILED vào DB, worker không claim gửi dòng này.
        assertTrue(repo.enqueue(items[0]))
        val row = repo.find("NT-nodest", DeliveryChannel.NTFY)!!
        assertEquals(DeliveryStatus.FAILED, row.status)
        assertEquals(DeliveryFanOut.ERROR_NO_NTFY_DESTINATION, row.lastError)
        assertNull(repo.claimNextDue(2_000_000L))
        assertEquals(1, repo.countByChannelStatus(DeliveryChannel.NTFY, DeliveryStatus.FAILED))
    }

    @Test
    fun `telegram bat thieu token tao FAILED ca hai thieu hai dong`() {
        val items = DeliveryFanOut.itemsFor(
            eventId = "NT-nodest2", createdAt = 1_000_000L, bankLabel = "MB Bank",
            amountMinor = 150_000L, memo = null, txId = "",
            timestampMs = 1_000_000L, sourcePackage = "com.mbmobile",
            ntfyDeviceIds = emptyList(), telegramEnabled = false,
            ntfyChannelEnabled = true, telegramChannelEnabled = true
        )
        assertEquals(2, items.size)
        assertTrue(items.all { it.status == DeliveryStatus.FAILED })
        assertEquals(
            DeliveryFanOut.ERROR_NO_TELEGRAM_DESTINATION,
            items.first { it.channel == DeliveryChannel.TELEGRAM }.lastError
        )
    }

    @Test
    fun `kenh tat han khong tao dong FAILED va co dich thi gui binh thuong`() {
        // Cả hai kênh tắt: chủ ý tắt, không dòng nào.
        assertEquals(
            0,
            DeliveryFanOut.itemsFor(
                eventId = "NT-off", createdAt = 1_000_000L, bankLabel = "MB",
                amountMinor = 1L, memo = null, txId = "", timestampMs = 1_000_000L,
                sourcePackage = "com.mbmobile", ntfyDeviceIds = emptyList(),
                telegramEnabled = false
            ).size
        )
        // Có máy ghép + Telegram sẵn sàng: chỉ dòng PENDING như cũ.
        val ok = DeliveryFanOut.itemsFor(
            eventId = "NT-ok", createdAt = 1_000_000L, bankLabel = "MB",
            amountMinor = 1L, memo = null, txId = "", timestampMs = 1_000_000L,
            sourcePackage = "com.mbmobile", ntfyDeviceIds = listOf("pos-1"),
            telegramEnabled = true, ntfyChannelEnabled = true,
            telegramChannelEnabled = true
        )
        assertEquals(2, ok.size)
        assertTrue(ok.all { it.status == DeliveryStatus.PENDING && it.lastError == null })
    }


    // Đợt 16: expireOverdue không đánh FAILED dòng đang lease gửi dở.
    @Test
    fun `expire overdue skips leased row then expires after lease`() {
        val created = 1_000_000L
        repo.enqueue(item(createdAt = created))
        val deadline = created + DeliveryRetryPolicy.WINDOW_MS
        val claimed = repo.claimNextDue(deadline - 1_000L)
        assertNotNull(claimed)
        assertEquals(0, repo.expireOverdue(deadline + 1_000L))
        assertEquals(
            DeliveryStatus.PENDING,
            repo.find("NT-1", DeliveryChannel.NTFY)?.status
        )
        repo.markSent("NT-1", DeliveryChannel.NTFY, attempts = 1)
        assertEquals(
            DeliveryStatus.SENT,
            repo.find("NT-1", DeliveryChannel.NTFY)?.status
        )
        repo.enqueue(item(eventId = "NT-2", createdAt = created))
        repo.claimNextDue(deadline - 1_000L)
        val afterLease = deadline - 1_000L + DeliveryQueueRepository.CLAIM_LEASE_MS
        assertEquals(1, repo.expireOverdue(afterLease))
        assertEquals(
            DeliveryStatus.FAILED,
            repo.find("NT-2", DeliveryChannel.NTFY)?.status
        )
    }

}
