package com.bridgenotibank.app.receiver

import android.content.Context
import androidx.test.core.app.ApplicationProvider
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
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class QuietHoursSchedulerTest {

    private lateinit var dbHelper: BridgeDatabaseHelper
    private lateinit var scheduler: QuietHoursScheduler
    private val tz = TimeZone.getTimeZone("GMT+7")

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        dbHelper = BridgeDatabaseHelper(context)
        scheduler = QuietHoursScheduler(dbHelper)
    }

    @After
    fun tearDown() {
        dbHelper.close()
    }

    private fun makeTimestamp(dayOfWeek: Int, hour: Int, minute: Int): Long {
        val cal = Calendar.getInstance(tz).apply {
            set(Calendar.YEAR, 2026)
            set(Calendar.MONTH, Calendar.NOVEMBER)
            // 2026-11-23 is Monday (dayOfWeek=2), 2026-11-24 is Tuesday (3), ..., 2026-11-29 is Sunday (1)
            val dayOfMonth = when (dayOfWeek) {
                Calendar.SUNDAY -> 29
                Calendar.MONDAY -> 23
                Calendar.TUESDAY -> 24
                Calendar.WEDNESDAY -> 25
                Calendar.THURSDAY -> 26
                Calendar.FRIDAY -> 27
                Calendar.SATURDAY -> 28
                else -> 23
            }
            set(Calendar.DAY_OF_MONTH, dayOfMonth)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    @Test
    fun `same-day quiet hours interval suppresses during range`() {
        // Monday 13:00 (780m) to 14:00 (840m)
        scheduler.addInterval(
            QuietHoursInterval(
                mode = AppMode.RECEIVER,
                dayOfWeek = Calendar.MONDAY,
                startMinute = 780,
                endMinute = 840,
                enabled = true
            )
        )

        assertFalse(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 12, 59), tz))
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 13, 0), tz))
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 13, 30), tz))
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 13, 59), tz))
        assertFalse(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 14, 0), tz))
    }

    @Test
    fun `overnight quiet hours interval suppresses across midnight spillover`() {
        // Monday 22:00 (1320m) to Tuesday 06:00 (360m)
        scheduler.addInterval(
            QuietHoursInterval(
                mode = AppMode.RECEIVER,
                dayOfWeek = Calendar.MONDAY,
                startMinute = 1320,
                endMinute = 360,
                enabled = true
            )
        )

        assertFalse(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 21, 59), tz))
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 22, 0), tz))
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 23, 45), tz))

        // Tuesday morning spillover
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.TUESDAY, 1, 30), tz))
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.TUESDAY, 5, 59), tz))
        assertFalse(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.TUESDAY, 6, 0), tz))
    }

    @Test
    fun `disabled interval does not silence`() {
        val id = scheduler.addInterval(
            QuietHoursInterval(
                mode = AppMode.RECEIVER,
                dayOfWeek = Calendar.MONDAY,
                startMinute = 600,
                endMinute = 700,
                enabled = true
            )
        )
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 10, 30), tz))

        scheduler.setEnabled(id, false)
        assertFalse(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 10, 30), tz))
    }

    @Test
    fun `mode isolation keeps Receiver and POS schedules separate`() {
        scheduler.addInterval(
            QuietHoursInterval(
                mode = AppMode.RECEIVER,
                dayOfWeek = Calendar.FRIDAY,
                startMinute = 500,
                endMinute = 600,
                enabled = true
            )
        )
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.FRIDAY, 9, 0), tz))
        assertFalse("POS schedule must be independent", scheduler.isQuietNow(AppMode.POS, makeTimestamp(Calendar.FRIDAY, 9, 0), tz))
    }
}
