package com.bridgenotibank.app.rule

import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/**
 * RuleEngine – Khớp text thông báo với danh sách rules.
 *
 * Dùng java.util.regex.Pattern (stdlib) thay RE2/J để tránh thêm dependency
 * (ADR-0004: minSdk 24, không có RE2/J sẵn có).
 * Tự động chuẩn hóa cú pháp named group từ Python (?P<name>...) sang Java (?<name>...).
 * Hỗ trợ hoàn toàn minSdk 24 bằng cách truy xuất group theo chỉ số int (thay vì group(String) chỉ có từ API 26).
 *
 * Ticket 09 – Rule Engine.
 */
object RuleEngine {

    /**
     * Thử khớp [rawText] với [rules] theo thứ tự.
     * Trả về MatchResult đầu tiên hợp lệ, hoặc null nếu không có rule nào khớp.
     *
     * @param packageName Tên package của ứng dụng nguồn (dùng lọc nhanh).
     * @param rawText     Nội dung thông báo nguyên bản.
     * @param rules       Danh sách ParsedRule đã được lọc và sắp xếp.
     */
    fun match(packageName: String, rawText: String, rules: List<ParsedRule>): MatchResult? {
        for (rule in rules) {
            if (!rule.enabled) continue
            if (rule.packageName != packageName) continue
            val result = tryMatch(rawText, rule) ?: continue
            return result
        }
        return null
    }

    private val PYTHON_NAMED_GROUP_REGEX = Regex("""\(\?P<([a-zA-Z0-9]+)>""")
    private val CLEAN_PUNCTUATION_REGEX = Regex("[.,\\s+]")
    private val SPLIT_DELIMITERS_REGEX = Regex("[,.]")

    private fun tryMatch(rawText: String, rule: ParsedRule): MatchResult? {
        // Tự động chuẩn hóa Python (?P<group>) sang Java (?<group>)
        val normalizedPattern = rule.regexPattern.replace(
            PYTHON_NAMED_GROUP_REGEX,
            "(?<$1>"
        )

        val pattern: Pattern = try {
            Pattern.compile(normalizedPattern, Pattern.CASE_INSENSITIVE or Pattern.DOTALL)
        } catch (e: PatternSyntaxException) {
            return null
        }

        val matcher = pattern.matcher(rawText)
        if (!matcher.find()) return null

        // Xác định vị trí group index của "amount" tương thích minSdk 24 (tránh Matcher#group(String) cần API 26)
        val amountIndex = findNamedGroupIndex(rule.regexPattern, "amount").let { if (it > 0) it else 1 }

        val rawAmount: String? = runCatching { matcher.group(amountIndex) }.getOrNull()
            ?: runCatching { matcher.group(1) }.getOrNull()

        val amountMinor = parseAmountMinor(rawAmount ?: return null, rule.scale)
            ?: return null

        val memoIndex = if (rule.memoEnabled) {
            rule.memoGroup ?: findNamedGroupIndex(rule.regexPattern, "memo").takeIf { it > 0 }
        } else null

        val memo: String? = if (memoIndex != null) {
            runCatching { matcher.group(memoIndex) }.getOrNull()?.trim()
        } else null

        return MatchResult(rule = rule, amountMinor = amountMinor, memo = memo)
    }

    /**
     * Tìm vị trí group index của một named group trong chuỗi regex pattern (1-based index).
     * Giúp tương thích hoàn toàn với Android 7.0 (API 24) mà không cần Matcher#group(String).
     */
    fun findNamedGroupIndex(patternStr: String, groupName: String): Int {
        var groupCount = 0
        var targetIndex = -1
        var i = 0
        while (i < patternStr.length) {
            if (patternStr[i] == '\\') {
                i += 2
                continue
            }
            if (patternStr[i] == '(') {
                if (i + 1 < patternStr.length && patternStr[i + 1] == '?') {
                    if (patternStr.startsWith("(?<$groupName>", i) || patternStr.startsWith("(?P<$groupName>", i)) {
                        groupCount++
                        targetIndex = groupCount
                    } else if (!patternStr.startsWith("(?:", i) &&
                        !patternStr.startsWith("(?=", i) &&
                        !patternStr.startsWith("(?!", i) &&
                        !patternStr.startsWith("(?<=", i) &&
                        !patternStr.startsWith("(?<!", i)
                    ) {
                        groupCount++
                    }
                } else {
                    groupCount++
                }
            }
            i++
        }
        return targetIndex
    }

    /**
     * Parse số tiền từ chuỗi (ví dụ "1.500.000" hoặc "1,500,000") sang Long.
     * [scale] xác định số chữ số thập phân (VND: scale = 0).
     */
    fun parseAmountMinor(raw: String, scale: Int): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("-")) return null

        if (scale == 0) {
            val cleaned = trimmed.replace(CLEAN_PUNCTUATION_REGEX, "")
            val value = cleaned.toLongOrNull() ?: return null
            return if (value > 0) value else null
        } else {
            // Trường hợp có scale thập phân (vd USD scale = 2)
            val parts = trimmed.replace("+", "").replace(" ", "").split(SPLIT_DELIMITERS_REGEX)
            if (parts.size == 1) {
                var value = parts[0].toLongOrNull() ?: return null
                if (value <= 0) return null
                repeat(scale) { value *= 10 }
                return value
            } else {
                val wholePart = parts.dropLast(1).joinToString("")
                val whole = wholePart.toLongOrNull() ?: return null
                var fracStr = parts.last()
                if (fracStr.length > scale) fracStr = fracStr.substring(0, scale)
                while (fracStr.length < scale) fracStr += "0"
                val frac = fracStr.toLongOrNull() ?: return null
                var total = whole
                repeat(scale) { total *= 10 }
                total += frac
                return if (total > 0) total else null
            }
        }
    }
}
