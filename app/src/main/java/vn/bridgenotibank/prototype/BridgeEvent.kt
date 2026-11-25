package vn.bridgenotibank.prototype

import java.math.BigDecimal
import java.text.NumberFormat
import java.util.Locale

/** Only normalized transaction fields; no memo or raw notification field exists. */
data class BridgeEvent(
    val eventId: String,
    val bankLabel: String,
    val amountMinor: Long,
    val currency: String,
    val scale: Int,
    val direction: String,
    val acceptedAt: Long,
    val replay: Boolean = false,
) {
    fun isValid(): Boolean = eventId.matches(Regex("[A-Za-z0-9_-]{8,80}")) &&
        bankLabel.length in 1..60 && !bankLabel.any { it.isISOControl() } &&
        !Regex("(?i)otp|verification|mã xác thực|mật khẩu").containsMatchIn(bankLabel) &&
        amountMinor in 1..9_000_000_000_000_000L &&
        currency.matches(Regex("[A-Z]{3}")) && scale in 0..3 &&
        (currency != "VND" || scale == 0) && direction in setOf("credit", "debit") &&
        acceptedAt > 0

    fun displayAmount(): String = NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN")).apply {
        minimumFractionDigits = scale
        maximumFractionDigits = scale
    }.format(BigDecimal.valueOf(amountMinor, scale)) + " " + currency
}
