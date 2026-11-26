package com.bridgenotibank.app.rule

/**
 * ParsedRule – Đại diện 1 rule trích xuất thông báo ngân hàng.
 * Ticket 09 – Rule Engine.
 */
data class ParsedRule(
    val id: Long,
    val packageName: String,
    val bankLabel: String,
    val regexPattern: String,
    /** Chỉ số capture group cho memo (null = không capture). */
    val memoGroup: Int?,
    val memoEnabled: Boolean,
    val currency: String = "VND",
    /** Scale: số chữ số thập phân (0 = đơn vị VNĐ nguyên). */
    val scale: Int = 0,
    val enabled: Boolean = true,
    val ruleVersion: Int = 1
)

/**
 * MatchResult – Kết quả khi 1 rule khớp với thông báo.
 */
data class MatchResult(
    val rule: ParsedRule,
    /** Số tiền theo đơn vị nhỏ nhất (amountMinor). Ví dụ scale=0 → VNĐ nguyên. */
    val amountMinor: Long,
    val memo: String?
)
