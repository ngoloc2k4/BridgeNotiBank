package com.bridgenotibank.app.receiver

import com.bridgenotibank.app.mode.AppMode

/**
 * Data model for a configured quiet hours interval.
 * Ticket 14: Per-weekday quiet hours schedule (Monday through Sunday).
 * [dayOfWeek] matches java.util.Calendar.DAY_OF_WEEK (1 = Sunday, 2 = Monday, ..., 7 = Saturday).
 * [startMinute] is 0..1439 (minute of day, e.g. 22:00 = 1320).
 * [endMinute] is 1..1440 (minute of day, e.g. 06:00 = 360).
 */
data class QuietHoursInterval(
    val id: Long = 0,
    val mode: AppMode,
    val dayOfWeek: Int,
    val startMinute: Int,
    val endMinute: Int,
    val enabled: Boolean = true
)
