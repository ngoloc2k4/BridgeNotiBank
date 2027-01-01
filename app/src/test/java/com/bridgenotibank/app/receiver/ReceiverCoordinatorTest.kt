package com.bridgenotibank.app.receiver

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bridgenotibank.app.audio.TingTingAudioPlayer
import com.bridgenotibank.app.inbox.InboxEvent
import com.bridgenotibank.app.inbox.InboxRepository
import com.bridgenotibank.app.mode.AppMode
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
class ReceiverCoordinatorTest {

    private lateinit var dbHelper: BridgeDatabaseHelper
    private lateinit var inboxRepo: InboxRepository
    private lateinit var quietHours: QuietHoursScheduler
    private lateinit var audioPlayer: TingTingAudioPlayer
    private lateinit var coordinator: ReceiverCoordinator

    private var notifiedCount = 0

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        dbHelper = BridgeDatabaseHelper(context)
        dbHelper.setTingTingEnabled(AppMode.RECEIVER, true)
        inboxRepo = InboxRepository(dbHelper)
        quietHours = QuietHoursScheduler(dbHelper)
        audioPlayer = TingTingAudioPlayer()
        notifiedCount = 0

        coordinator = ReceiverCoordinator(
            inboxRepo = inboxRepo,
            quietHoursScheduler = quietHours,
            dbHelper = dbHelper,
            audioPlayer = audioPlayer,
            ttsPlayerProvider = { null },
            notificationPoster = { notifiedCount++; true }
        )
    }

    @After
    fun tearDown() {
        dbHelper.close()
    }

    private fun makeEvent(
        seq: Long,
        eventId: String = "evt-$seq",
        observedAt: Long = 1700000000000L
    ) = InboxEvent(
        recipientId = "receiver-term",
        eventId = eventId,
        serverSequence = seq,
        senderId = "sender-phone",
        sourcePackage = "com.tpbank",
        bankLabel = "TPBank",
        direction = "credit",
        amountMinor = 250_000L,
        currency = "VND",
        scale = 0,
        accountMasked = "***9999",
        memo = "Cafe buoi sang",
        observedAt = observedAt,
        acceptedAt = observedAt,
        persistedAt = observedAt
    )

    @Test
    fun `fresh event alerts with audio, advances cursor, and persists to inbox`() {
        val now = 1700000010000L // 10 seconds later
        val ev = makeEvent(1, observedAt = 1700000000000L)

        val result = coordinator.processEvent(ev, nowMs = now)
        assertTrue(result is ReceiverEventResult.Alerted)
        val alerted = result as ReceiverEventResult.Alerted
        assertTrue(alerted.audioPlayed)
        assertEquals(1, notifiedCount)
        assertEquals(1, inboxRepo.countEvents("receiver-term"))
        assertEquals(1L, inboxRepo.getCursor("receiver-term"))
    }

    @Test
    fun `duplicate event returns Duplicate and does not alert`() {
        val now = 1700000010000L
        val ev = makeEvent(1, observedAt = 1700000000000L)

        coordinator.processEvent(ev, nowMs = now)
        assertEquals(1, notifiedCount)

        val dupResult = coordinator.processEvent(ev, nowMs = now + 1000L)
        assertTrue(dupResult is ReceiverEventResult.Duplicate)
        assertEquals(1, notifiedCount) // no additional notification
    }

    @Test
    fun `late event older than 5 minutes persists and advances cursor but silences alerts`() {
        val observed = 1700000000000L
        val now = observed + (6 * 60 * 1000L) // 6 minutes late (> 5m cutoff)
        val ev = makeEvent(2, observedAt = observed)

        val result = coordinator.processEvent(ev, nowMs = now)
        assertTrue(result is ReceiverEventResult.Silenced)
        val silenced = result as ReceiverEventResult.Silenced
        assertEquals(SilenceReason.LATE_EVENT, silenced.reason)

        assertEquals("No notification popup for late event", 0, notifiedCount)
        assertEquals("Event must still be persisted for accounting", 1, inboxRepo.countEvents("receiver-term"))
        assertEquals("Cursor must still be advanced", 2L, inboxRepo.getCursor("receiver-term"))
    }

    @Test
    fun `event arriving during quiet hours persists and advances cursor but silences alerts`() {
        // Set quiet hours on Monday from 0m to 1440m (all day)
        quietHours.addInterval(
            QuietHoursInterval(
                mode = AppMode.RECEIVER,
                dayOfWeek = Calendar.MONDAY,
                startMinute = 0,
                endMinute = 1440,
                enabled = true
            )
        )

        // 2026-11-23 is Monday
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.NOVEMBER, 23, 12, 0, 0)
        }
        val mondayNoon = cal.timeInMillis
        val ev = makeEvent(3, observedAt = mondayNoon)

        val result = coordinator.processEvent(ev, nowMs = mondayNoon + 2000L)
        assertTrue(result is ReceiverEventResult.Silenced)
        val silenced = result as ReceiverEventResult.Silenced
        assertEquals(SilenceReason.QUIET_HOURS, silenced.reason)

        assertEquals(0, notifiedCount)
        assertEquals(1, inboxRepo.countEvents("receiver-term"))
        assertEquals(3L, inboxRepo.getCursor("receiver-term"))
    }

    // Đợt 18: như POS — Ting bật thì heads-up im lặng, tắt hết mới kêu.
    @Test
    fun `ting enabled posts heads-up silent instead of loud notification`() {
        var loud = 0; var headsUpSilent = 0
        val c = ReceiverCoordinator(
            inboxRepo = inboxRepo, quietHoursScheduler = quietHours,
            dbHelper = dbHelper, audioPlayer = audioPlayer, ttsPlayerProvider = { null },
            notificationPoster = { loud++; true },
            headsUpSilentNotificationPoster = { headsUpSilent++; true }
        )
        val now = 1700000000000L
        assertTrue(c.processEvent(makeEvent(301, observedAt = now), nowMs = now + 1000L)
            is ReceiverEventResult.Alerted)
        assertEquals(0, loud); assertEquals(1, headsUpSilent)
        dbHelper.setTingTingEnabled(AppMode.RECEIVER, false)
        dbHelper.setReceiverTtsEnabled(false)
        assertTrue(c.processEvent(makeEvent(302, observedAt = now), nowMs = now + 2000L)
            is ReceiverEventResult.Alerted)
        assertEquals(1, loud); assertEquals(1, headsUpSilent)
    }

    // Đợt 24: TTS lấy qua provider mỗi giao dịch — player xuất hiện
    // sau khi coordinator đã tạo (POS -> Receiver) vẫn đọc được.
    @Test
    fun `tts player from provider appearing later still speaks`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        dbHelper.setReceiverTtsEnabled(true)
        var spoken = 0
        val fakePlayer = object : ReceiverTtsPlayer(context) {
            override fun speakCredit(
                bankLabel: String,
                amountMinor: Long,
                memo: String?,
                timeMs: Long,
                modeProvider: () -> AppMode,
                useAlarmStream: Boolean
            ): Boolean {
                spoken++
                return true
            }
        }
        var currentPlayer: ReceiverTtsPlayer? = null
        val c = ReceiverCoordinator(
            inboxRepo = inboxRepo,
            quietHoursScheduler = quietHours,
            dbHelper = dbHelper,
            audioPlayer = audioPlayer,
            ttsPlayerProvider = { currentPlayer },
            notificationPoster = { true },
            headsUpSilentNotificationPoster = { true }
        )
        val now = 1700000000000L
        val r1 = c.processEvent(makeEvent(501, observedAt = now), nowMs = now + 1000L)
        assertTrue(r1 is ReceiverEventResult.Alerted)
        assertFalse((r1 as ReceiverEventResult.Alerted).ttsSpoken)
        assertEquals(0, spoken)

        // Player được tạo sau (như POS nhận tin rồi đổi sang Receiver).
        currentPlayer = fakePlayer
        val r2 = c.processEvent(makeEvent(502, observedAt = now), nowMs = now + 2000L)
        assertTrue((r2 as ReceiverEventResult.Alerted).ttsSpoken)
        assertEquals(1, spoken)
    }

    @Test
    fun `dot25 replay of persisted but unalerted event alerts again`() {
        // Crash giữa persist và alert: dòng đã lưu, alerted_at null.
        val now = 1700000010000L
        val ev = makeEvent(1, observedAt = 1700000000000L)
        assertTrue(inboxRepo.persistEvent(ev, now))
        assertEquals(0, notifiedCount)

        val result = coordinator.processEvent(ev, nowMs = now + 1000L)
        assertTrue(result is ReceiverEventResult.Alerted)
        assertEquals(1, notifiedCount)
        assertNotNull(inboxRepo.getEventById("receiver-term", "evt-1")?.alertedAt)

        // Replay tiếp theo mới là Duplicate im lặng.
        val dup = coordinator.processEvent(ev, nowMs = now + 2000L)
        assertTrue(dup is ReceiverEventResult.Duplicate)
        assertEquals(1, notifiedCount)
    }

    @Test
    fun `dot25 late silenced event is marked alerted and replay stays duplicate`() {
        val observed = 1700000000000L
        val now = observed + (6 * 60 * 1000L)
        val ev = makeEvent(2, observedAt = observed)
        val result = coordinator.processEvent(ev, nowMs = now)
        assertTrue(result is ReceiverEventResult.Silenced)
        assertNotNull(inboxRepo.getEventById("receiver-term", "evt-2")?.alertedAt)
        val dup = coordinator.processEvent(ev, nowMs = now + 1000L)
        assertTrue(dup is ReceiverEventResult.Duplicate)
    }
}
