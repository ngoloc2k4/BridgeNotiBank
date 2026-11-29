package com.bridgenotibank.app.receiver

import android.content.ContentValues
import android.database.Cursor
import com.bridgenotibank.app.mode.AppMode
import com.bridgenotibank.app.storage.BridgeDatabaseHelper
import java.util.Calendar
import java.util.TimeZone

/**
 * Evaluates and manages per-weekday Quiet Hours schedules for Receiver and POS modes.
 * Ticket 14 & Ticket 15: Mon-Sun schedule with multiple intervals and overnight spillover support.
 */
class QuietHoursScheduler(private val dbHelper: BridgeDatabaseHelper) {

    @Synchronized
    fun addInterval(interval: QuietHoursInterval): Long {
        require(interval.dayOfWeek in Calendar.SUNDAY..Calendar.SATURDAY) { "Invalid dayOfWeek: ${interval.dayOfWeek}" }
        require(interval.startMinute in 0..1439) { "Invalid startMinute: ${interval.startMinute}" }
        require(interval.endMinute in 1..1440) { "Invalid endMinute: ${interval.endMinute}" }

        val values = ContentValues().apply {
            put("mode", interval.mode.name)
            put("day_of_week", interval.dayOfWeek)
            put("start_minute", interval.startMinute)
            put("end_minute", interval.endMinute)
            put("enabled", if (interval.enabled) 1 else 0)
        }
        return dbHelper.writableDatabase.insert("quiet_hours_schedule", null, values)
    }

    @Synchronized
    fun deleteInterval(id: Long): Boolean {
        val count = dbHelper.writableDatabase.delete(
            "quiet_hours_schedule",
            "id = ?",
            arrayOf(id.toString())
        )
        return count > 0
    }

    @Synchronized
    fun setEnabled(id: Long, enabled: Boolean): Boolean {
        val values = ContentValues().apply {
            put("enabled", if (enabled) 1 else 0)
        }
        val count = dbHelper.writableDatabase.update(
            "quiet_hours_schedule",
            values,
            "id = ?",
            arrayOf(id.toString())
        )
        return count > 0
    }

    @Synchronized
    fun getIntervals(mode: AppMode): List<QuietHoursInterval> {
        val out = mutableListOf<QuietHoursInterval>()
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT id, mode, day_of_week, start_minute, end_minute, enabled
            FROM quiet_hours_schedule
            WHERE mode = ?
            ORDER BY day_of_week ASC, start_minute ASC
            """.trimIndent(),
            arrayOf(mode.name)
        ).use { c ->
            while (c.moveToNext()) {
                out.add(mapRow(c))
            }
        }
        return out
    }

    @Synchronized
    fun clearSchedule(mode: AppMode): Int {
        return dbHelper.writableDatabase.delete(
            "quiet_hours_schedule",
            "mode = ?",
            arrayOf(mode.name)
        )
    }

    /**
     * Determines whether the current [timestampMs] in [timeZone] is within an active quiet period.
     * Evaluates both today's intervals and yesterday's overnight intervals (e.g. 22:00 to 06:00).
     */
    @Synchronized
    fun isQuietNow(
        mode: AppMode,
        timestampMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        if (mode == AppMode.STOPPED) return false

        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = timestampMs }
        val today = cal.get(Calendar.DAY_OF_WEEK)
        val yesterday = if (today == Calendar.SUNDAY) Calendar.SATURDAY else today - 1
        val currentMinute = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)

        // 1. Query enabled intervals for today and yesterday
        val intervals = mutableListOf<QuietHoursInterval>()
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT id, mode, day_of_week, start_minute, end_minute, enabled
            FROM quiet_hours_schedule
            WHERE mode = ? AND enabled = 1 AND day_of_week IN (?, ?)
            """.trimIndent(),
            arrayOf(mode.name, today.toString(), yesterday.toString())
        ).use { c ->
            while (c.moveToNext()) {
                intervals.add(mapRow(c))
            }
        }

        for (iv in intervals) {
            if (iv.dayOfWeek == today) {
                if (iv.startMinute < iv.endMinute) {
                    // Standard same-day window (e.g. 13:00 to 14:00)
                    if (currentMinute >= iv.startMinute && currentMinute < iv.endMinute) {
                        return true
                    }
                } else if (iv.startMinute > iv.endMinute) {
                    // Overnight window configured on today (e.g. Monday 23:00 to Tuesday 16:00)
                    // On the start day, quiet hours only apply from startMinute until midnight.
                    if (currentMinute >= iv.startMinute) {
                        return true
                    }
                }
            } else if (iv.dayOfWeek == yesterday) {
                // Overnight window configured on yesterday that extends into today's morning
                if (iv.startMinute > iv.endMinute && currentMinute < iv.endMinute) {
                    return true
                }
            }
        }

        return false
    }

    private fun mapRow(c: Cursor): QuietHoursInterval {
        return QuietHoursInterval(
            id = c.getLong(0),
            mode = AppMode.fromString(c.getString(1)),
            dayOfWeek = c.getInt(2),
            startMinute = c.getInt(3),
            endMinute = c.getInt(4),
            enabled = c.getInt(5) == 1
        )
    }
}
