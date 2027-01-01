package com.bridgenotibank.app.inbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bridgenotibank.app.audio.TingTingAudioPlayer
import com.bridgenotibank.app.mode.AppMode
import com.bridgenotibank.app.pos.PosCoordinator
import com.bridgenotibank.app.pos.PosEventResult
import com.bridgenotibank.app.pos.PosSilenceReason
import com.bridgenotibank.app.receiver.QuietHoursInterval
import com.bridgenotibank.app.receiver.QuietHoursScheduler
import com.bridgenotibank.app.receiver.ReceiverCoordinator
import com.bridgenotibank.app.receiver.ReceiverEventResult
import com.bridgenotibank.app.receiver.TtsPendingQueue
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
import java.util.Calendar

/**
 * Đợt 26: tổng hôm nay SQL, sweep dòng chưa alerted, poster
 * silent-drop không đánh dấu, re-alert tới kịp miễn late/quiet,
 * TTS POS trong coordinator, xóa lịch sử để lại tombstone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class Dot26AlertReliabilityTest {

    private lateinit var dbHelper: BridgeDatabaseHelper
    private lateinit var repo: InboxRepository
    private lateinit var quietHours: QuietHoursScheduler

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        dbHelper = BridgeDatabaseHelper(context)
        repo = InboxRepository(dbHelper)
        quietHours = QuietHoursScheduler(dbHelper)
        dbHelper.setTingTingEnabled(AppMode.POS, false)
        dbHelper.setTingTingEnabled(AppMode.RECEIVER, false)
        dbHelper.setReceiverTtsEnabled(false)
    }

    @After
    fun tearDown() {
        dbHelper.close()
    }

    private fun event(
        seq: Long,
        recipient: String = "device-1",
        observedAt: Long = BASE,
        persistedAt: Long = observedAt,
        amountMinor: Long = 100_000L
    ) = InboxEvent(
        recipientId = recipient,
        eventId = "evt-$seq",
        serverSequence = seq,
        senderId = "sender-1",
        sourcePackage = "com.tpbank",
        bankLabel = "TPBank",
        amountMinor = amountMinor,
        accountMasked = "***1234",
        observedAt = observedAt,
        acceptedAt = persistedAt,
        persistedAt = persistedAt
    )

    private fun posCoordinator(
        poster: (InboxEvent) -> Boolean,
        ttsSpeaker: ((InboxEvent) -> Boolean)? = null
    ) = PosCoordinator(
        inboxRepo = repo,
        quietHoursScheduler = quietHours,
        dbHelper = dbHelper,
        audioPlayer = TingTingAudioPlayer(),
        notificationFallback = poster,
        silentNotificationFallback = { true },
        headsUpSilentNotificationFallback = poster,
        ttsSpeaker = ttsSpeaker
    )

    @Test
    fun `sumForwardedSince only today beyond 100 rows and excludes demo`() {
        val startOfToday = BASE
        // Hôm qua: không cộng.
        repo.persistEvent(event(1, observedAt = startOfToday - 1, amountMinor = 999_000L))
        // Hôm nay 150 giao dịch (vượt cap nạp UI 100).
        for (i in 1..150) {
            repo.persistEvent(
                event(100L + i, observedAt = startOfToday + i, amountMinor = 1_000L)
            )
        }
        // Demo/test hôm nay: không cộng.
        repo.persistEvent(
            event(999, observedAt = startOfToday + 999, amountMinor = 555_000L)
                .copy(senderId = "DEMO-STATION", sourcePackage = "com.bank.demo")
        )
        repo.persistEvent(
            event(1000, observedAt = startOfToday + 1000, amountMinor = 444_000L)
                .copy(eventId = "TEST-abc")
        )
        val totals = repo.sumForwardedSince(startOfToday)
        assertEquals(150, totals.count)
        assertEquals(150_000L, totals.totalMinor)
    }

    @Test
    fun `silent drop poster does not mark and sweep alerts exactly once`() {
        var posterOk = false
        var postCount = 0
        val coordinator = posCoordinator(poster = { postCount++; posterOk })
        val ev = event(1)
        val first = coordinator.processEvent(ev, nowMs = BASE + 1_000L)
        assertTrue(first is PosEventResult.Alerted)
        // Mọi kênh lỗi/bị bỏ lặng: chưa đánh dấu alerted.
        assertNull(repo.getEventById("device-1", "evt-1")?.alertedAt)

        // Sweep sau khi kênh hồi phục: alert lại đúng một lần.
        posterOk = true
        val processed = UnalertedSweepPolicy.sweep(repo, BASE + 60_000L) { stored ->
            coordinator.processEvent(stored, nowMs = BASE + 60_000L)
        }
        assertEquals(1, processed)
        assertNotNull(repo.getEventById("device-1", "evt-1")?.alertedAt)
        val postsAfterSweep = postCount
        // Sweep lần nữa không còn dòng chưa alerted, không chuông lại.
        val again = UnalertedSweepPolicy.sweep(repo, BASE + 120_000L) { stored ->
            coordinator.processEvent(stored, nowMs = BASE + 120_000L)
        }
        assertEquals(0, again)
        assertEquals(postsAfterSweep, postCount)
    }

    @Test
    fun `receiver silent drop poster does not mark alerted`() {
        var posterOk = false
        val coordinator = ReceiverCoordinator(
            inboxRepo = repo,
            quietHoursScheduler = quietHours,
            dbHelper = dbHelper,
            audioPlayer = TingTingAudioPlayer(),
            notificationPoster = { posterOk },
            silentNotificationPoster = { true },
            headsUpSilentNotificationPoster = { posterOk }
        )
        val ev = event(2)
        assertTrue(
            coordinator.processEvent(ev, nowMs = BASE + 1_000L)
                is ReceiverEventResult.Alerted
        )
        assertNull(repo.getEventById("device-1", "evt-2")?.alertedAt)
        posterOk = true
        coordinator.processEvent(ev, nowMs = BASE + 2_000L)
        assertNotNull(repo.getEventById("device-1", "evt-2")?.alertedAt)
    }

    @Test
    fun `timely unalerted replay after 10 minutes still rings`() {
        var posts = 0
        val coordinator = posCoordinator(poster = { posts++; true })
        // Tới kịp (persist ngay khi observed) nhưng chưa alerted.
        assertTrue(repo.persistEvent(event(3)))
        val result = coordinator.processEvent(
            event(3), nowMs = BASE + 10 * 60_000L
        )
        assertTrue(result is PosEventResult.Alerted)
        assertEquals(1, posts)
        assertNotNull(repo.getEventById("device-1", "evt-3")?.alertedAt)
    }

    @Test
    fun `truly late arrival stays silenced on replay`() {
        var posts = 0
        val coordinator = posCoordinator(poster = { posts++; true })
        // Persist muộn 10 phút sau observed = tin tới muộn thật.
        val late = event(4, persistedAt = BASE + 10 * 60_000L)
        assertTrue(repo.persistEvent(late))
        val result = coordinator.processEvent(
            late, nowMs = BASE + 11 * 60_000L
        )
        assertTrue(result is PosEventResult.Silenced)
        assertEquals(
            PosSilenceReason.LATE_EVENT,
            (result as PosEventResult.Silenced).reason
        )
        assertEquals(0, posts)
        // Đã quyết định im lặng: đánh dấu, không sweep chuông lại.
        assertNotNull(repo.getEventById("device-1", "evt-4")?.alertedAt)
    }

    @Test
    fun `timely re-alert in quiet hours stays unalerted then rings after`() {
        quietHours.addInterval(
            QuietHoursInterval(
                mode = AppMode.POS,
                dayOfWeek = Calendar.WEDNESDAY,
                startMinute = 0,
                endMinute = 1440,
                enabled = true
            )
        )
        val wednesday = Calendar.getInstance().apply {
            set(2026, Calendar.NOVEMBER, 25, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        var posts = 0
        val coordinator = posCoordinator(poster = { posts++; true })
        val ev = event(5, observedAt = wednesday, persistedAt = wednesday)
        assertTrue(repo.persistEvent(ev))
        val quietResult = coordinator.processEvent(
            ev, nowMs = wednesday + 10 * 60_000L
        )
        assertTrue(quietResult is PosEventResult.Silenced)
        assertEquals(
            PosSilenceReason.QUIET_HOURS,
            (quietResult as PosEventResult.Silenced).reason
        )
        assertEquals(0, posts)
        // Không đánh dấu im lặng vĩnh viễn.
        assertNull(repo.getEventById("device-1", "evt-5")?.alertedAt)

        // Hết giờ yên (xóa lịch), sweep trong trần 30 phút: chuông.
        quietHours.clearSchedule(AppMode.POS)
        val processed = UnalertedSweepPolicy.sweep(
            repo, wednesday + 15 * 60_000L
        ) { stored ->
            coordinator.processEvent(stored, nowMs = wednesday + 15 * 60_000L)
        }
        assertEquals(1, processed)
        assertEquals(1, posts)
        assertNotNull(repo.getEventById("device-1", "evt-5")?.alertedAt)
    }

    @Test
    fun `pos tts from stored row counts toward markAlerted`() {
        dbHelper.setReceiverTtsEnabled(true)
        var spokenAmount = -1L
        val coordinator = posCoordinator(
            poster = { false },
            ttsSpeaker = { stored -> spokenAmount = stored.amountMinor; true }
        )
        // Dòng đã lưu 200k, payload replay khác (999k): đọc bản đã lưu.
        assertTrue(repo.persistEvent(event(6, amountMinor = 200_000L)))
        val result = coordinator.processEvent(
            event(6, amountMinor = 999_000L), nowMs = BASE + 1_000L
        )
        assertTrue(result is PosEventResult.Alerted)
        assertEquals(200_000L, spokenAmount)
        assertNotNull(repo.getEventById("device-1", "evt-6")?.alertedAt)
    }

    @Test
    fun `pos tts failure with all channels failing stays unalerted`() {
        dbHelper.setReceiverTtsEnabled(true)
        val coordinator = posCoordinator(
            poster = { false },
            ttsSpeaker = { false }
        )
        coordinator.processEvent(event(7), nowMs = BASE + 1_000L)
        assertNull(repo.getEventById("device-1", "evt-7")?.alertedAt)
    }

    @Test
    fun `clearAll tombstones alerted rows and replay does not ring again`() {
        var posts = 0
        val coordinator = posCoordinator(poster = { posts++; true })
        coordinator.processEvent(event(8), nowMs = BASE + 1_000L)
        assertEquals(1, posts)
        // Dòng chưa alerted + tombstone cũ có sẵn.
        assertTrue(repo.persistEvent(event(9)))
        assertTrue(repo.persistEvent(event(10)))
        repo.markAlerted("device-1", "evt-10", BASE + 2_000L)
        repo.pruneToHistoryLimit("device-1", maxEntries = 1, nowMs = BASE + 3_000L)
        assertTrue(repo.isTombstoned("device-1", "evt-8") ||
            repo.getEventById("device-1", "evt-8") != null)

        repo.clearAll(nowMs = BASE + 4_000L)
        assertEquals(0, repo.countEvents("device-1"))
        // Replay dòng đã alerted trước khi xóa: Duplicate, không chuông.
        val replayAlerted = coordinator.processEvent(
            event(8), nowMs = BASE + 5_000L
        )
        assertTrue(replayAlerted is PosEventResult.Duplicate)
        assertEquals(1, posts)
        // Tombstone cũ không bị xóa theo lịch sử.
        assertFalse(repo.persistEvent(event(10)))
        // Dòng chưa từng alerted: replay vẫn alert một lần.
        val replayUnalerted = coordinator.processEvent(
            event(9), nowMs = BASE + 6_000L
        )
        assertTrue(replayUnalerted is PosEventResult.Alerted)
        assertEquals(2, posts)
    }

    @Test
    fun `pruneOlderThan tombstone uses caller trusted now`() {
        val trustedNow = BASE + 40L * 24 * 60 * 60 * 1000L
        assertTrue(repo.persistEvent(event(11)))
        repo.markAlerted("device-1", "evt-11", BASE + 1_000L)
        repo.pruneOlderThan(cutoffMs = BASE + 30L * 24 * 60 * 60 * 1000L, nowMs = trustedNow)
        assertTrue(repo.isTombstoned("device-1", "evt-11"))
        // seen_at = trustedNow: cutoff sau mốc đó xóa được tombstone;
        // nếu dùng giờ tường thô (lớn hơn nhiều) thì không xóa.
        assertEquals(1, repo.pruneTombstones(trustedNow + 1))
        assertFalse(repo.isTombstoned("device-1", "evt-11"))
    }

    @Test
    fun `tts pending queue does not duplicate same sentence`() {
        val queue = TtsPendingQueue()
        queue.offer("Đã nhận một trăm nghìn", false, BASE)
        queue.offer("Đã nhận một trăm nghìn", false, BASE + 60_000L)
        assertEquals(1, queue.size())
        queue.offer("Đã nhận hai trăm nghìn", false, BASE + 60_000L)
        assertEquals(2, queue.size())
    }

    @Test
    fun `sweep policy throttle and window`() {
        assertTrue(UnalertedSweepPolicy.shouldSweep(0L, BASE))
        assertFalse(
            UnalertedSweepPolicy.shouldSweep(BASE, BASE + 30_000L)
        )
        assertTrue(
            UnalertedSweepPolicy.shouldSweep(
                BASE, BASE + UnalertedSweepPolicy.MIN_INTERVAL_MS
            )
        )
        // Dòng unalerted quá cửa sổ 24h không nằm trong sweep.
        assertTrue(
            repo.persistEvent(
                event(12, observedAt = BASE, persistedAt = BASE)
            )
        )
        assertEquals(
            0,
            repo.getUnalertedEvents(
                BASE + UnalertedSweepPolicy.WINDOW_MS + 1, 10
            ).size
        )
    }

    companion object {
        private const val BASE = 1_700_000_000_000L
    }
}
