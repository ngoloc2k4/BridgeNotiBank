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

/**
 * Quy tắc thuần đợt 14 cho quiet hours:
 * - Giờ kết thúc 00:00 từ time picker là 0, nghĩa là hết ngày: chuẩn hóa
 *   thành 1440 thay vì ném lỗi require(1..1440) làm crash + mất lịch dở.
 * - start == end (vd 22:00 -> 22:00) coi như TẮT khung đó, không bao giờ
 *   im lặng: chọn phía an toàn cho chuông tiền, tránh câm cả ngày vì
 *   chọn nhầm; muốn im lặng cả ngày thì đặt 00:00 -> 00:00 (end chuẩn
 *   hóa 1440, phủ trọn ngày).
 */
object QuietHoursRules {

    fun normalizeEndMinute(endMinute: Int): Int = if (endMinute == 0) 1440 else endMinute

    /** Chuẩn hóa + kiểm tra một interval; ném IllegalArgumentException nếu sai. */
    fun normalized(interval: QuietHoursInterval): QuietHoursInterval {
        require(interval.dayOfWeek in 1..7) { "Invalid dayOfWeek: ${interval.dayOfWeek}" }
        require(interval.startMinute in 0..1439) { "Invalid startMinute: ${interval.startMinute}" }
        val end = normalizeEndMinute(interval.endMinute)
        require(end in 1..1440) { "Invalid endMinute: ${interval.endMinute}" }
        return interval.copy(endMinute = end)
    }

    /** Khung rỗng start == end không bao giờ im lặng. */
    fun isEmptyWindow(startMinute: Int, endMinute: Int): Boolean =
        startMinute == normalizeEndMinute(endMinute)
}
