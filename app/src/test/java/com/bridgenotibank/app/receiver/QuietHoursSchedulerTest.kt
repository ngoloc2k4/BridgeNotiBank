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

    @Test
    fun `user scenario - Monday 23h to 16h next day suppresses accurately`() {
        // Monday 23:00 (1380m) to Tuesday 16:00 (960m)
        scheduler.addInterval(
            QuietHoursInterval(
                mode = AppMode.RECEIVER,
                dayOfWeek = Calendar.MONDAY,
                startMinute = 23 * 60,
                endMinute = 16 * 60,
                enabled = true
            )
        )

        // Monday before 23:00 MUST NOT be quiet
        assertFalse("Monday 10:00 must NOT be quiet", scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 10, 0), tz))
        assertFalse("Monday 22:59 must NOT be quiet", scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 22, 59), tz))

        // Monday night from 23:00 onwards MUST be quiet
        assertTrue("Monday 23:00 must be quiet", scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 23, 0), tz))
        assertTrue("Monday 23:45 must be quiet", scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 23, 45), tz))

        // Tuesday morning and afternoon until 16:00 MUST be quiet
        assertTrue("Tuesday 01:00 must be quiet", scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.TUESDAY, 1, 0), tz))
        assertTrue("Tuesday 10:00 must be quiet", scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.TUESDAY, 10, 0), tz))
        assertTrue("Tuesday 15:59 must be quiet", scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.TUESDAY, 15, 59), tz))

        // Tuesday 16:00 onwards MUST NOT be quiet
        assertFalse("Tuesday 16:00 must NOT be quiet", scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.TUESDAY, 16, 0), tz))
        assertFalse("Tuesday 17:00 must NOT be quiet", scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.TUESDAY, 17, 0), tz))
    }

    @Test
    fun `user scenario - Saturday 23h to 11h Sunday next day suppresses accurately`() {
        // Saturday 23:00 (1380m) to Sunday 11:00 (660m)
        scheduler.addInterval(
            QuietHoursInterval(
                mode = AppMode.RECEIVER,
                dayOfWeek = Calendar.SATURDAY,
                startMinute = 23 * 60,
                endMinute = 11 * 60,
                enabled = true
            )
        )

        assertFalse("Saturday 20:00 must NOT be quiet", scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.SATURDAY, 20, 0), tz))
        assertFalse("Saturday 22:59 must NOT be quiet", scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.SATURDAY, 22, 59), tz))
        assertTrue("Saturday 23:00 must be quiet", scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.SATURDAY, 23, 0), tz))

        // Sunday morning
        assertTrue("Sunday 08:30 must be quiet", scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.SUNDAY, 8, 30), tz))
        assertTrue("Sunday 10:59 must be quiet", scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.SUNDAY, 10, 59), tz))
        assertFalse("Sunday 11:00 must NOT be quiet", scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.SUNDAY, 11, 0), tz))
        assertFalse("Sunday 12:00 must NOT be quiet", scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.SUNDAY, 12, 0), tz))
    }

    @Test
    fun `per-weekday independent schedules work together seamlessly`() {
        // Monday: 23:00 to 16:00 next day
        scheduler.addInterval(
            QuietHoursInterval(
                mode = AppMode.RECEIVER,
                dayOfWeek = Calendar.MONDAY,
                startMinute = 23 * 60,
                endMinute = 16 * 60,
                enabled = true
            )
        )
        // Wednesday: same-day 12:00 to 13:30 (siesta)
        scheduler.addInterval(
            QuietHoursInterval(
                mode = AppMode.RECEIVER,
                dayOfWeek = Calendar.WEDNESDAY,
                startMinute = 12 * 60,
                endMinute = 13 * 60 + 30,
                enabled = true
            )
        )
        // Saturday: 23:00 to 11:00 Sunday next day
        scheduler.addInterval(
            QuietHoursInterval(
                mode = AppMode.RECEIVER,
                dayOfWeek = Calendar.SATURDAY,
                startMinute = 23 * 60,
                endMinute = 11 * 60,
                enabled = true
            )
        )

        // Test Monday overnight
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 23, 30), tz))
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.TUESDAY, 14, 0), tz))
        assertFalse(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.TUESDAY, 16, 30), tz))

        // Test Wednesday siesta
        assertFalse(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.WEDNESDAY, 11, 59), tz))
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.WEDNESDAY, 12, 15), tz))
        assertFalse(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.WEDNESDAY, 13, 31), tz))

        // Test Thursday (no interval)
        assertFalse(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.THURSDAY, 12, 0), tz))

        // Test Saturday overnight
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.SATURDAY, 23, 10), tz))
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.SUNDAY, 9, 0), tz))
        assertFalse(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.SUNDAY, 11, 15), tz))
    }

    @Test
    fun `sender quiet hours interval can be stored and evaluated`() {
        val rowId = scheduler.addInterval(
            QuietHoursInterval(
                mode = AppMode.SENDER,
                dayOfWeek = Calendar.MONDAY,
                startMinute = 22 * 60,
                endMinute = 7 * 60,
                enabled = true
            )
        )
        assertTrue(rowId > 0)
        assertTrue(scheduler.isQuietNow(AppMode.SENDER, makeTimestamp(Calendar.MONDAY, 23, 0), tz))
        assertFalse(scheduler.isQuietNow(AppMode.SENDER, makeTimestamp(Calendar.MONDAY, 12, 0), tz))
        assertEquals(1, scheduler.getIntervals(AppMode.SENDER).size)
    }

    @Test
    fun `end 00-00 chuan hoa thanh het ngay khong crash`() {
        // Đợt 14: picker chọn kết thúc 00:00 -> endMinute=0, trước đây
        // require(1..1440) ném lỗi. Giờ lưu thành 1440: im lặng tới hết
        // ngày, sang hôm sau 00:00 là hết.
        val rowId = scheduler.addInterval(
            QuietHoursInterval(
                mode = AppMode.RECEIVER,
                dayOfWeek = Calendar.MONDAY,
                startMinute = 22 * 60,
                endMinute = 0,
                enabled = true
            )
        )
        assertTrue(rowId > 0)
        assertEquals(1440, scheduler.getIntervals(AppMode.RECEIVER).single().endMinute)
        assertFalse(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 21, 59), tz))
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 23, 59), tz))
        assertFalse(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.TUESDAY, 0, 0), tz))
        assertFalse(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.TUESDAY, 0, 30), tz))
    }

    @Test
    fun `start bang end la khung rong khong bao gio im lang`() {
        scheduler.addInterval(
            QuietHoursInterval(
                mode = AppMode.RECEIVER,
                dayOfWeek = Calendar.MONDAY,
                startMinute = 22 * 60,
                endMinute = 22 * 60,
                enabled = true
            )
        )
        assertFalse(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 22, 0), tz))
        assertFalse(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 23, 0), tz))
        assertFalse(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.TUESDAY, 10, 0), tz))
    }

    @Test
    fun `00-00 den 00-00 la im lang ca ngay`() {
        scheduler.addInterval(
            QuietHoursInterval(
                mode = AppMode.RECEIVER,
                dayOfWeek = Calendar.MONDAY,
                startMinute = 0,
                endMinute = 0,
                enabled = true
            )
        )
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 0, 0), tz))
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 12, 0), tz))
        assertTrue(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.MONDAY, 23, 59), tz))
        assertFalse(scheduler.isQuietNow(AppMode.RECEIVER, makeTimestamp(Calendar.TUESDAY, 12, 0), tz))
    }

    @Test
    fun `replaceSchedules loi thi lich cu giu nguyen`() {
        scheduler.addInterval(
            QuietHoursInterval(
                mode = AppMode.RECEIVER,
                dayOfWeek = Calendar.MONDAY,
                startMinute = 22 * 60,
                endMinute = 7 * 60,
                enabled = true
            )
        )
        // Một interval hỏng (startMinute ngoài 0..1439) trong cả gói:
        // không mode nào bị xóa/ghi dở.
        val ok = scheduler.replaceSchedules(
            mapOf(
                AppMode.RECEIVER to listOf(
                    QuietHoursInterval(mode = AppMode.RECEIVER, dayOfWeek = Calendar.TUESDAY, startMinute = 10 * 60, endMinute = 11 * 60, enabled = true)
                ),
                AppMode.POS to listOf(
                    QuietHoursInterval(mode = AppMode.POS, dayOfWeek = Calendar.TUESDAY, startMinute = 9999, endMinute = 11 * 60, enabled = true)
                )
            )
        )
        assertFalse(ok)
        val receiver = scheduler.getIntervals(AppMode.RECEIVER)
        assertEquals(1, receiver.size)
        assertEquals(Calendar.MONDAY, receiver.single().dayOfWeek)
        assertTrue(scheduler.getIntervals(AppMode.POS).isEmpty())
    }

    @Test
    fun `replaceSchedules thanh cong thay ca ba mode va chuan hoa end`() {
        val ok = scheduler.replaceSchedules(
            listOf(AppMode.SENDER, AppMode.POS, AppMode.RECEIVER).associateWith { mode ->
                listOf(QuietHoursInterval(mode = mode, dayOfWeek = Calendar.MONDAY, startMinute = 22 * 60, endMinute = 0, enabled = true))
            }
        )
        assertTrue(ok)
        for (mode in listOf(AppMode.SENDER, AppMode.POS, AppMode.RECEIVER)) {
            val intervals = scheduler.getIntervals(mode)
            assertEquals(1, intervals.size)
            assertEquals(1440, intervals.single().endMinute)
        }
    }
}
