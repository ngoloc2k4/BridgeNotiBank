package com.bridgenotibank.app.audio

/**
 * Utility converting numerical VND amounts into authentic, natural spoken Vietnamese words.
 * Ensures consistent and natural pronunciation on all Android Text-To-Speech engines.
 */
object VietnameseCurrencySpeller {

    private val DIGITS = arrayOf("không", "một", "hai", "ba", "bốn", "năm", "sáu", "bảy", "tám", "chín")
    private val UNITS = arrayOf("", "nghìn", "triệu", "tỷ", "nghìn tỷ", "triệu tỷ", "tỷ tỷ")

    /**
     * Converts a numeric amount into spoken Vietnamese words ending with "đồng".
     * Example:
     * 350_000L -> "ba trăm năm mươi nghìn đồng"
     * 1_200_000L -> "một triệu hai trăm nghìn đồng"
     */
    fun toSpokenWords(amount: Long): String {
        if (amount <= 0L) return "không đồng"

        val groups = mutableListOf<String>()
        var remaining = amount
        var unitIndex = 0

        while (remaining > 0L && unitIndex < UNITS.size) {
            val chunk = (remaining % 1000L).toInt()
            remaining /= 1000L
            if (chunk > 0) {
                val hasHigher = remaining > 0L
                val chunkText = readThreeDigits(chunk, hasHigher)
                val unitName = UNITS[unitIndex]
                val part = if (unitName.isEmpty()) chunkText else "$chunkText $unitName"
                groups.add(0, part)
            }
            unitIndex++
        }

        val result = groups.joinToString(" ").trim()
        return "$result đồng"
    }

    private fun readThreeDigits(n: Int, fillHundredsZero: Boolean): String {
        val hundred = n / 100
        val ten = (n % 100) / 10
        val unit = n % 10

        val words = mutableListOf<String>()

        if (hundred > 0 || fillHundredsZero) {
            words.add("${DIGITS[hundred]} trăm")
        }

        if (ten > 1) {
            words.add("${DIGITS[ten]} mươi")
            if (unit == 1) words.add("mốt")
            else if (unit == 4) words.add("tư")
            else if (unit == 5) words.add("lăm")
            else if (unit > 0) words.add(DIGITS[unit])
        } else if (ten == 1) {
            words.add("mười")
            if (unit == 5) words.add("lăm")
            else if (unit > 0) words.add(DIGITS[unit])
        } else {
            // ten == 0
            if ((hundred > 0 || fillHundredsZero) && unit > 0) {
                words.add("lẻ")
                words.add(DIGITS[unit])
            } else if (unit > 0 && hundred == 0 && !fillHundredsZero) {
                words.add(DIGITS[unit])
            }
        }

        return words.joinToString(" ")
    }
}
