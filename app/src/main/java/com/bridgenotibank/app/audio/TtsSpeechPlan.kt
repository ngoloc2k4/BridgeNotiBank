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

    /** Ngôn ngữ dự phòng khi engine chưa sẵn sàng để liệt kê. */
    val FALLBACK_LANGUAGE_TAGS = listOf(
        "vi-VN", "en-US", "ko-KR", "ja-JP", "zh-CN", "th-TH",
        "id-ID", "ms-MY", "fr-FR", "de-DE", "es-ES", "ru-RU",
        "hi-IN", "ar-SA", "pt-BR", "it-IT"
    )

    fun defaultTemplateFor(languageTag: String): String = when {
        languageTag.startsWith("vi") -> DEFAULT_TEMPLATE_VI
        languageTag.startsWith("en") -> DEFAULT_TEMPLATE_EN
        // Ngôn ngữ khác: số dạng số, TTS tự đọc số theo ngôn ngữ đó.
        else -> "{amount} VND, {bank}"
    }

    data class Settings(
        val firstLanguageTag: String = "vi-VN",
        val secondLanguageTag: String? = null,
        val templateFirst: String = DEFAULT_TEMPLATE_VI,
        val templateSecond: String = DEFAULT_TEMPLATE_EN
    ) {
        companion object {
            /** Di trú chế độ Việt/Anh cũ sang cặp ngôn ngữ. */
            fun fromMode(
                mode: TtsLanguageMode,
                templateVi: String,
                templateEn: String
            ): Settings = when (mode) {
                TtsLanguageMode.VI_ONLY ->
                    Settings("vi-VN", null, templateVi, templateEn)
                TtsLanguageMode.EN_ONLY ->
                    Settings("en-US", null, templateEn, templateVi)
                TtsLanguageMode.VI_THEN_EN ->
                    Settings("vi-VN", "en-US", templateVi, templateEn)
                TtsLanguageMode.EN_THEN_VI ->
                    Settings("en-US", "vi-VN", templateEn, templateVi)
            }
        }
    }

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
        val amountDigits = groupThousands(
            amountMinor,
            if (languageTag.startsWith("vi")) '.' else ','
        )
        val amountWords = when {
            languageTag.startsWith("en") ->
                EnglishCurrencySpeller.toSpokenWords(amountMinor)
            languageTag.startsWith("vi") ->
                VietnameseCurrencySpeller.toSpokenWords(amountMinor)
            // Chưa có speller cho ngôn ngữ khác: để TTS đọc số.
            else -> amountDigits
        }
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
        val slots = listOfNotNull(
            settings.firstLanguageTag to settings.templateFirst,
            settings.secondLanguageTag?.let { it to settings.templateSecond }
        ).distinctBy { it.first }
        return slots.map { (tag, template) ->
            val usable = template.takeIf { validateTemplate(it) == null }
                ?: defaultTemplateFor(tag)
            Segment(render(usable, tag, amountMinor, bankLabel, memo, timeMs), tag)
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
