package com.bridgenotibank.app.audio

/**
 * Đợt 13: đọc số tiền VND bằng tiếng Anh cho TTS song ngữ.
 * 500_000 -> "five hundred thousand dong".
 */
object EnglishCurrencySpeller {

    private val ONES = arrayOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven",
        "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen",
        "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"
    )
    private val TENS = arrayOf(
        "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy",
        "eighty", "ninety"
    )
    private val SCALES = arrayOf(
        "", "thousand", "million", "billion", "trillion", "quadrillion"
    )

    fun toSpokenWords(amount: Long): String {
        if (amount <= 0L) return "zero dong"
        val groups = mutableListOf<String>()
        var remaining = amount
        var scaleIndex = 0
        while (remaining > 0L && scaleIndex < SCALES.size) {
            val chunk = (remaining % 1000L).toInt()
            remaining /= 1000L
            if (chunk > 0) {
                val scale = SCALES[scaleIndex]
                val part = if (scale.isEmpty()) readThreeDigits(chunk)
                else "${readThreeDigits(chunk)} $scale"
                groups.add(0, part)
            }
            scaleIndex++
        }
        return groups.joinToString(" ") + " dong"
    }

    private fun readThreeDigits(n: Int): String {
        val hundred = n / 100
        val rest = n % 100
        val parts = mutableListOf<String>()
        if (hundred > 0) parts.add("${ONES[hundred]} hundred")
        if (rest > 0) {
            if (rest < 20) {
                parts.add(ONES[rest])
            } else {
                val ten = rest / 10
                val unit = rest % 10
                parts.add(if (unit == 0) TENS[ten] else "${TENS[ten]}-${ONES[unit]}")
            }
        }
        return parts.joinToString(" ")
    }
}
