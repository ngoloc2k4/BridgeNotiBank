package vn.bridgenotibank.prototype

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Calendar retention is fixed to Vietnam, independently of the device timezone. */
object DayPolicy {
    fun key(now: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply {
        timeZone = TimeZone.getTimeZone("Asia/Ho_Chi_Minh")
    }.format(Date(now))
}
