package com.bridgenotibank.app.pos

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bridgenotibank.app.audio.TingTingAudioPlayer
import com.bridgenotibank.app.inbox.InboxEvent
import com.bridgenotibank.app.inbox.InboxRepository
import com.bridgenotibank.app.mode.AppMode
import com.bridgenotibank.app.receiver.QuietHoursInterval
import com.bridgenotibank.app.receiver.QuietHoursScheduler
import com.bridgenotibank.app.storage.BridgeDatabaseHelper
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PosCoordinatorTest {

    private lateinit var dbHelper: BridgeDatabaseHelper
    private lateinit var inboxRepo: InboxRepository
    private lateinit var quietHours: QuietHoursScheduler
    private lateinit var audioPlayer: TingTingAudioPlayer
    private lateinit var coordinator: PosCoordinator

    private var fallbackNotifiedCount = 0

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        dbHelper = BridgeDatabaseHelper(context)
        dbHelper.setTingTingEnabled(AppMode.POS, true)
        inboxRepo = InboxRepository(dbHelper)
        quietHours = QuietHoursScheduler(dbHelper)
        audioPlayer = TingTingAudioPlayer()
        fallbackNotifiedCount = 0

        coordinator = PosCoordinator(
            inboxRepo = inboxRepo,
            quietHoursScheduler = quietHours,
            dbHelper = dbHelper,
            audioPlayer = audioPlayer,
            overlayController = null, // Test fallback notification mode
            notificationFallback = { fallbackNotifiedCount++; true }
        )
    }

    @After
    fun tearDown() {
        dbHelper.close()
    }

    private fun makeEvent(
        seq: Long,
        eventId: String = "pos-evt-$seq",
        observedAt: Long = 1700000000000L
    ) = InboxEvent(
        recipientId = "pos-term-1",
        eventId = eventId,
        serverSequence = seq,
        senderId = "sender-phone",
        sourcePackage = "com.tpbank",
        bankLabel = "TPBank",
        direction = "credit",
        amountMinor = 120_000L,
        currency = "VND",
        scale = 0,
        accountMasked = "***5678",
        memo = "Ban banh mi",
        observedAt = observedAt,
        acceptedAt = observedAt,
        persistedAt = observedAt
    )

    @Test
    fun `fresh event alerts with audio, advances cursor, and invokes fallback notification`() {
        val now = 1700000005000L
        val ev = makeEvent(1, observedAt = 1700000000000L)

        val result = coordinator.processEvent(ev, nowMs = now)
        assertTrue(result is PosEventResult.Alerted)
        val alerted = result as PosEventResult.Alerted
        assertTrue(alerted.audioPlayed)
        assertEquals(1, fallbackNotifiedCount)
        assertEquals(1, inboxRepo.countEvents("pos-term-1"))
        assertEquals(1L, inboxRepo.getCursor("pos-term-1"))
    }

    @Test
    fun `burst of 70 events strictly bounds inbox history to latest 50 entries`() {
        val baseTime = 1700000000000L
        for (i in 1..70) {
            val ev = makeEvent(i.toLong(), observedAt = baseTime + i * 1000L)
            coordinator.processEvent(ev, nowMs = baseTime + i * 1000L + 100L)
        }

        // Bounded to 50 items strictly for low-RAM stability (Ticket 15)
        assertEquals(50, inboxRepo.countEvents("pos-term-1"))
        assertEquals("Cursor must track latest sequence without rollback", 70L, inboxRepo.getCursor("pos-term-1"))

        val events = inboxRepo.getEvents("pos-term-1", limit = 100)
        assertEquals(50, events.size)
        assertEquals(70L, events.first().serverSequence)
        assertEquals(21L, events.last().serverSequence)
    }

    @Test
    fun `late event older than 5 minutes is silenced but persisted`() {
        val observed = 1700000000000L
        val now = observed + (6 * 60 * 1000L) // 6 minutes late
        val ev = makeEvent(101, observedAt = observed)

        val result = coordinator.processEvent(ev, nowMs = now)
        assertTrue(result is PosEventResult.Silenced)
        val silenced = result as PosEventResult.Silenced
        assertEquals(PosSilenceReason.LATE_EVENT, silenced.reason)

        assertEquals("No alert for late event", 0, fallbackNotifiedCount)
        assertEquals(1, inboxRepo.countEvents("pos-term-1"))
        assertEquals(101L, inboxRepo.getCursor("pos-term-1"))
    }

    @Test
    fun `quiet hours silences pos alerts while persisting event`() {
        quietHours.addInterval(
            QuietHoursInterval(
                mode = AppMode.POS,
                dayOfWeek = Calendar.WEDNESDAY,
                startMinute = 0,
                endMinute = 1440,
                enabled = true
            )
        )

        // 2026-11-25 is Wednesday
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.NOVEMBER, 25, 10, 0, 0)
        }
        val wednesdayTime = cal.timeInMillis
        val ev = makeEvent(201, observedAt = wednesdayTime)

        val result = coordinator.processEvent(ev, nowMs = wednesdayTime + 1000L)
        assertTrue(result is PosEventResult.Silenced)
        val silenced = result as PosEventResult.Silenced
        assertEquals(PosSilenceReason.QUIET_HOURS, silenced.reason)

        assertEquals(0, fallbackNotifiedCount)
        assertEquals(1, inboxRepo.countEvents("pos-term-1"))
        assertEquals(201L, inboxRepo.getCursor("pos-term-1"))
    }

    // Đợt 18: TingTing bật (mặc định setUp) -> notification heads-up im
    // lặng, không chuông hệ thống kêu đôi; tắt cả Ting+TTS mới kêu.
    @Test
    fun `ting enabled posts heads-up silent instead of loud notification`() {
        var loud = 0; var headsUpSilent = 0
        val c = PosCoordinator(
            inboxRepo = inboxRepo, quietHoursScheduler = quietHours,
            dbHelper = dbHelper, audioPlayer = audioPlayer,
            notificationFallback = { loud++; true },
            headsUpSilentNotificationFallback = { headsUpSilent++; true }
        )
        val now = 1700000000000L
        val r = c.processEvent(makeEvent(301, observedAt = now), nowMs = now + 1000L)
        assertTrue(r is PosEventResult.Alerted)
        assertEquals(0, loud)
        assertEquals(1, headsUpSilent)

        dbHelper.setTingTingEnabled(AppMode.POS, false)
        dbHelper.setReceiverTtsEnabled(false)
        val r2 = c.processEvent(makeEvent(302, observedAt = now), nowMs = now + 2000L)
        assertTrue(r2 is PosEventResult.Alerted)
        assertEquals(1, loud)
        assertEquals(1, headsUpSilent)
    }

    // Đợt 24: tắt Cửa Sổ Nổi thì banner Tier-1 không hiện; bật thì hiện.
    @Test
    fun `overlay disabled suppresses pos banner`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var bannerCount = 0
        val fakeOverlay = object : PosOverlayController(context, inboxRepo) {
            override fun canDrawOverlays(): Boolean = true
            override fun showOrReplaceBanner(event: InboxEvent) { bannerCount++ }
        }
        var overlayEnabled = false
        val c = PosCoordinator(
            inboxRepo = inboxRepo, quietHoursScheduler = quietHours,
            dbHelper = dbHelper, audioPlayer = audioPlayer,
            overlayController = fakeOverlay,
            notificationFallback = { true },
            headsUpSilentNotificationFallback = { true },
            overlayEnabledProvider = { overlayEnabled }
        )
        val now = 1700000000000L
        val r1 = c.processEvent(makeEvent(401, observedAt = now), nowMs = now + 1000L)
        assertTrue(r1 is PosEventResult.Alerted)
        assertFalse((r1 as PosEventResult.Alerted).bannerShown)
        assertEquals(0, bannerCount)

        overlayEnabled = true
        val r2 = c.processEvent(makeEvent(402, observedAt = now), nowMs = now + 2000L)
        assertTrue((r2 as PosEventResult.Alerted).bannerShown)
        assertEquals(1, bannerCount)
    }

    @Test
    fun `dot25 replay of persisted but unalerted event alerts again`() {
        val now = 1700000010000L
        val ev = makeEvent(1, observedAt = 1700000000000L)
        assertTrue(inboxRepo.persistEvent(ev, now))
        assertEquals(0, fallbackNotifiedCount)

        val result = coordinator.processEvent(ev, nowMs = now + 1000L)
        assertTrue(result is PosEventResult.Alerted)
        assertEquals(1, fallbackNotifiedCount)
        assertNotNull(inboxRepo.getEventById("pos-term-1", "pos-evt-1")?.alertedAt)

        val dup = coordinator.processEvent(ev, nowMs = now + 2000L)
        assertTrue(dup is PosEventResult.Duplicate)
        assertEquals(1, fallbackNotifiedCount)
    }

    @Test
    fun `dot25 replay older than 50 rows is tombstoned duplicate`() {
        val base = 1700000000000L
        for (seq in 1L..55L) {
            val ev = makeEvent(seq, observedAt = base + seq * 1000L)
            val result = coordinator.processEvent(ev, nowMs = base + seq * 1000L + 500L)
            assertTrue(result is PosEventResult.Alerted)
        }
        assertEquals(50, inboxRepo.countEvents("pos-term-1"))
        val notifiedBefore = fallbackNotifiedCount

        // Replay tin đầu tiên (đã bị prune khỏi 50 dòng): Duplicate,
        // không insert lại, không thông báo lại.
        val replay = makeEvent(1, observedAt = base + 1000L)
        val result = coordinator.processEvent(replay, nowMs = base + 60_000L)
        assertTrue(result is PosEventResult.Duplicate)
        assertEquals(50, inboxRepo.countEvents("pos-term-1"))
        assertEquals(notifiedBefore, fallbackNotifiedCount)
    }
}
