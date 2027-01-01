package com.bridgenotibank.app.audio

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Đợt 13: custom TTS + song ngữ Việt/Anh.
 *
 * Mẫu câu riêng cho từng ngôn ngữ với biến {amount} (số, có dấu phân
 * cách nghìn), {amount_words} (số tiền bằng chữ theo ngôn ngữ đang
 * đọc), {bank}, {memo}, {time}. Mẫu sai biến hoặc thiếu biến số tiền
 * thì dùng mẫu mặc định của ngôn ngữ đó — TTS không bao giờ câm vì
 * mẫu hỏng. Thuần Kotlin để test không cần Android.
 */
enum class TtsLanguageMode(val labelVi: String) {
    VI_ONLY("Chỉ tiếng Việt"),
    EN_ONLY("Chỉ tiếng Anh"),
    VI_THEN_EN("Song ngữ: Việt rồi Anh"),
    EN_THEN_VI("Song ngữ: Anh rồi Việt");

    companion object {
        fun fromString(value: String?): TtsLanguageMode =
            entries.firstOrNull { it.name == value } ?: VI_ONLY
    }
}

object TtsSpeechPlan {

    const val DEFAULT_TEMPLATE_VI = "Đã nhận {amount_words} từ {bank}"
    const val DEFAULT_TEMPLATE_EN = "Received {amount_words} from {bank}"

    val SUPPORTED_VARIABLES = listOf("amount", "amount_words", "bank", "memo", "time")

    private val VARIABLE_REGEX = Regex("""\{([a-z_]+)\}""")

    data class Segment(val text: String, val languageTag: String)

    data class Settings(
        val mode: TtsLanguageMode = TtsLanguageMode.VI_ONLY,
        val templateVi: String = DEFAULT_TEMPLATE_VI,
        val templateEn: String = DEFAULT_TEMPLATE_EN
    )

    /** Lỗi mẫu để UI cảnh báo; null = mẫu dùng được. */
    fun validateTemplate(template: String): String? {
        if (template.isBlank()) return "Mẫu câu đang trống"
        val variables = VARIABLE_REGEX.findAll(template).map { it.groupValues[1] }.toList()
        val unknown = variables.filter { it !in SUPPORTED_VARIABLES }
        if (unknown.isNotEmpty()) {
            return "Biến không hỗ trợ: " + unknown.joinToString(", ") { "{$it}" }
        }
        if ("amount" !in variables && "amount_words" !in variables) {
            return "Mẫu thiếu {amount} hoặc {amount_words}"
        }
        return null
    }

    fun render(
        template: String,
        languageTag: String,
        amountMinor: Long,
        bankLabel: String,
        memo: String?,
        timeMs: Long
    ): String {
        val isEnglish = languageTag.startsWith("en")
        val amountWords = if (isEnglish) {
            EnglishCurrencySpeller.toSpokenWords(amountMinor)
        } else {
            VietnameseCurrencySpeller.toSpokenWords(amountMinor)
        }
        val amountDigits = groupThousands(amountMinor, if (isEnglish) ',' else '.')
        val time = SimpleDateFormat("HH:mm", Locale.US).format(Date(timeMs))
        val rendered = template
            .replace("{amount_words}", amountWords)
            .replace("{amount}", amountDigits)
            .replace("{bank}", bankLabel.trim())
            .replace("{memo}", memo.orEmpty().trim())
            .replace("{time}", time)
        // Memo trống để lại khoảng trắng/dấu câu thừa: dọn cho câu đọc tự nhiên.
        return rendered
            .replace(Regex("""\s*:\s*([,.!?])"""), "$1")
            .replace(Regex("""\s+([,.!?])"""), "$1")
            .replace(Regex("""([,.])\s*([,.!?])"""), "$2")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
            .trim(',', ' ')
    }

    /**
     * Kế hoạch đọc một giao dịch: danh sách câu theo thứ tự ngôn ngữ đã
     * chọn. Mẫu hỏng của một ngôn ngữ rơi về mặc định của ngôn ngữ đó.
     */
    fun plan(
        settings: Settings,
        amountMinor: Long,
        bankLabel: String,
        memo: String? = null,
        timeMs: Long = System.currentTimeMillis()
    ): List<Segment> {
        val viTemplate = settings.templateVi.takeIf { validateTemplate(it) == null }
            ?: DEFAULT_TEMPLATE_VI
        val enTemplate = settings.templateEn.takeIf { validateTemplate(it) == null }
            ?: DEFAULT_TEMPLATE_EN
        val vi = Segment(render(viTemplate, "vi-VN", amountMinor, bankLabel, memo, timeMs), "vi-VN")
        val en = Segment(render(enTemplate, "en-US", amountMinor, bankLabel, memo, timeMs), "en-US")
        return when (settings.mode) {
            TtsLanguageMode.VI_ONLY -> listOf(vi)
            TtsLanguageMode.EN_ONLY -> listOf(en)
            TtsLanguageMode.VI_THEN_EN -> listOf(vi, en)
            TtsLanguageMode.EN_THEN_VI -> listOf(en, vi)
        }.filter { it.text.isNotBlank() }
    }

    private fun groupThousands(amount: Long, separator: Char): String {
        val digits = amount.toString()
        val sb = StringBuilder()
        for ((index, ch) in digits.withIndex()) {
            if (index > 0 && (digits.length - index) % 3 == 0) sb.append(separator)
            sb.append(ch)
        }
        return sb.toString()
    }
}
