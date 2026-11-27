package com.bridgenotibank.app.util

import java.text.DecimalFormat

/**
 * Shared utility for thread-safe currency formatting across the app.
 */
object CurrencyUtils {
    private val decimalFormat = DecimalFormat("#,###")

    @JvmStatic
    @Synchronized
    fun formatVnd(amount: Long): String {
        return "${decimalFormat.format(amount)} đ"
    }

    @JvmStatic
    @Synchronized
    fun formatRaw(amount: Long): String {
        return decimalFormat.format(amount)
    }
}
