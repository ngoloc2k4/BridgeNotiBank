package com.bridgenotibank.app.sender

/**
 * OtpGate — Fail-Closed OTP & Authentication Notification Filter.
 *
 * Nhiệm vụ cốt lõi (FR-02, Ticket 08):
 * - Đánh giá nội dung thông báo ngân hàng trước khi chuyển vào Rule Engine.
 * - Phát hiện và chặn đứng (fail-closed) mọi thông báo chứa mã OTP, mã xác thực,
 *   cảnh báo đăng nhập, thay đổi mật khẩu/PIN, hoặc thông báo bảo mật mơ hồ.
 * - Khi bị chặn: 0 lưu trữ SQLite, 0 ghi log nội dung thô, 0 gửi mạng.
 */
object OtpGate {

    private val OTP_PATTERNS = listOf(
        // OTP & Verification codes
        Regex("""(?i)\b(?:otp|one[- ]time[- ]password)\b"""),
        Regex("""(?i)\bm[aã]\s+(?:x[aá]c\s+th[uự]c|x[aá]c\s+minh|otp|k[ií]ch\s+ho[aạ]t)\b"""),
        Regex("""(?i)\b(?:verification|security|auth(?:entication)?)\s+code\b"""),
        Regex("""(?i)\bm[aã]\s+(?:b[aả]o\s+m[aậ]t|giao\s+d[iị]ch\s+otp)\b"""),

        // Login & Session alerts
        Regex("""(?i)\b(?:[đd][aă]ng\s+nh[aậ]p|login|logged\s+in|sign(?:ed)?\s+in)\b"""),
        Regex("""(?i)\b(?:thi[eế]t\s+b[iị]\s+m[oớ]i|new\s+device)\b"""),
        Regex("""(?i)\by[eê]u\s+c[aầ]u\s+[đd][aă]ng\s+nh[aậ]p\b"""),

        // Password & PIN management
        Regex("""(?i)\b(?:m[aậ]t\s+kh[aẩ]u|password|passcode)\b"""),
        Regex("""(?i)\bm[aã]\s+pin\b"""),
        Regex("""(?i)\b(?:[đd][oổ]i|reset|qu[eê]n)\s+(?:m[aậ]t\s+kh[aẩ]u|pin)\b"""),
        Regex("""(?i)\b(?:kh[oó]a|m[ởo]\s*kh[óo]a)\s+(?:th[eẻ]|t[aà]i\s+kho[aả]n)\b"""),

        // Contextual numeric OTP without explicit "OTP" keyword (e.g. "Mã của bạn là 482913")
        Regex("""(?i)\b(?:m[aã]|code)\s+(?:c[uủ]a\s+b[aạ]n\s+)?(?:l[aà]|:)\s*\d{4,8}\b"""),
        // Mã số trần kèm ngữ cảnh xác thực ở bất kỳ thứ tự nào trong đoạn ngắn:
        // "482913 la ma xac thuc cua ban", "xac thuc giao dich: 482913",
        // "482913 dung de xac thuc giao dich", "482913 - ma bao mat"
        Regex("""(?i)\b\d{4,8}\b[^\n]{0,40}\b(?:otp|x[aá]c\s+th[uự]c|x[aá]c\s+minh|b[aả]o\s+m[aậ]t|verification|security\s+code)\b"""),
        Regex("""(?i)\b(?:otp|x[aá]c\s+th[uự]c|x[aá]c\s+minh|b[aả]o\s+m[aậ]t|verification|security\s+code)\b[^\n]{0,40}\b\d{4,8}\b""")
    )

    private val BARE_DIGITS_OTP_REGEX = Regex("""^\s*\d{4,8}\s*$""")

    sealed class Verdict {
        object Allowed : Verdict()
        data class Rejected(val reason: String) : Verdict()
    }

    /**
     * Đánh giá text thông báo. Trả về [Verdict.Allowed] nếu an toàn,
     * hoặc [Verdict.Rejected] nếu phát hiện dấu hiệu OTP/bảo mật.
     */
    fun evaluate(text: String?): Verdict {
        if (text.isNullOrBlank()) {
            return Verdict.Rejected("EMPTY_OR_BLANK_TEXT")
        }

        if (BARE_DIGITS_OTP_REGEX.matches(text)) {
            return Verdict.Rejected("BARE_NUMERIC_OTP_DETECTED")
        }

        for (pattern in OTP_PATTERNS) {
            if (pattern.containsMatchIn(text)) {
                return Verdict.Rejected("OTP_OR_AUTH_DETECTED")
            }
        }

        return Verdict.Allowed
    }

    /**
     * Tiện ích kiểm tra nhanh: true nếu bị chặn, false nếu an toàn để xử lý tiếp.
     */
    fun isOtpOrAuth(text: String?): Boolean = evaluate(text) is Verdict.Rejected
}
