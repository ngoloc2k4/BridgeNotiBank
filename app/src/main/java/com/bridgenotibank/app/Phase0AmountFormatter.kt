package com.bridgenotibank.app

object Phase0AmountFormatter {
    fun formatCredit(amountMinor: String, currency: String, scale: Int): String {
        val digits = amountMinor.trim()
        if (!digits.all { it.isDigit() } || digits.isEmpty()) {
            return "+0 $currency"
        }
        if (scale <= 0) {
            return "+${groupThousands(digits)} $currency"
        }
        val padded = digits.padStart(scale + 1, '0')
        val whole = padded.substring(0, padded.length - scale)
        val frac = padded.substring(padded.length - scale)
        return "+${groupThousands(whole)}.$frac $currency"
    }

    private fun groupThousands(digits: String): String {
        val trimmed = digits.trimStart('0').ifEmpty { "0" }
        val sb = StringBuilder(trimmed.length + trimmed.length / 3)
        var count = 0
        for (i in trimmed.length - 1 downTo 0) {
            if (count > 0 && count % 3 == 0) {
                sb.append(',')
            }
            sb.append(trimmed[i])
            count++
        }
        return sb.reverse().toString()
    }
}
