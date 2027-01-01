package com.bridgenotibank.app.sender

/**
 * Đoạn memo/nội dung chuyển khoản trong thông báo ngân hàng (đợt 9).
 *
 * Memo là chữ người gửi tự viết ("ND: rút tiền", "Lời nhắn: đăng nhập
 * giúp") — không phải tín hiệu của ngân hàng. Xét debit-phrase hay từ
 * khóa bảo mật "yếu" trên cả memo sẽ giết credit thật. Đoạn memo được
 * nhận diện bằng đúng nhãn + ranh giới mà parser dùng để trích memo
 * (ND/Nội dung/Lời nhắn/Content, kết thúc ở dấu chấm/phẩy/xuống
 * dòng/gạch đứng đầu tiên) rồi loại khỏi text dùng để xét các tín hiệu
 * yếu đó. Tín hiệu mạnh (OTP, mã xác thực, mã kèm dãy số) vẫn quét
 * toàn văn kể cả trong memo — xem [OtpGate].
 */
object MemoSegment {

    private val MEMO_SEGMENT_REGEX = Regex(
        // Đợt 16: cùng ranh giới memo với parser (phẩy trong memo được
        // giữ, dừng trước nhãn Ma GD/Ref/Số dư sau phẩy/chấm) để phần
        // memo sau phẩy vẫn bị blank khỏi quét tín hiệu credit/debit.
        """\b(?:ND|Noidung|Nội dung|Loi nhan|Lời nhắn|Content|Memo|Ghi chu|Ghi chú)[:\s]+[^.\n|]*?(?=[.,]\s*(?:Ma GD|Mã GD|Ref|Trace|So du|Số dư|Thoi gian|Thời gian)\b|[.,]\s*SD\s*:|[.\n|]|$)""",
        RegexOption.IGNORE_CASE
    )

    /** Text bỏ đoạn memo (thay bằng khoảng trắng để không dính từ hai phía). */
    fun strip(text: String): String = MEMO_SEGMENT_REGEX.replace(text, " ")

    /**
     * Đợt 12: như [strip] nhưng thay đoạn memo bằng khoảng trắng CÙNG
     * ĐỘ DÀI, để offset của phần còn lại không lệch — parser quét tín
     * hiệu credit/số tiền trên text này mà vẫn so nhãn số dư theo vị
     * trí gốc được.
     */
    fun blank(text: String): String =
        MEMO_SEGMENT_REGEX.replace(text) { match -> " ".repeat(match.value.length) }
}

/**
 * OtpGate — Fail-Closed OTP & Authentication Notification Filter.
 *
 * Nhiệm vụ cốt lõi (FR-02, Ticket 08):
 * - Đánh giá nội dung thông báo ngân hàng trước khi chuyển vào Rule Engine.
 * - Phát hiện và chặn đứng (fail-closed) mọi thông báo chứa mã OTP, mã xác thực,
 *   cảnh báo đăng nhập, thay đổi mật khẩu/PIN, hoặc thông báo bảo mật mơ hồ.
 * - Khi bị chặn: 0 lưu trữ SQLite, 0 ghi log nội dung thô, 0 gửi mạng.
 *
 * Đợt 9: hai tầng quét để memo/footer không giết credit thật mà không
 * làm yếu OTP:
 * - Tầng MẠNH quét TOÀN VĂN (kể cả trong memo): "otp", "mã xác thực/
 *   xác minh/kích hoạt/bảo mật", verification/security/auth code, mã
 *   kèm dãy 4-8 số, mã PIN kèm dãy số.
 * - Tầng YẾU (đăng nhập, thiết bị mới, mật khẩu, mã pin không kèm số,
 *   khóa thẻ/tài khoản) chỉ quét text đã bỏ đoạn memo ([MemoSegment])
 *   và bỏ phần câu khuyến cáo ("không chia sẻ/cung cấp/tiết lộ...") —
 *   footer "Quý khách không cung cấp mật khẩu cho bất kỳ ai" không còn
 *   chặn credit, nhưng cảnh báo đăng nhập/đổi mật khẩu thật (ngoài
 *   memo, ngoài câu khuyến cáo) vẫn bị chặn như cũ.
 */
object OtpGate {

    /** Quét toàn văn, không ngoại lệ memo/footer. */
    private val STRONG_PATTERNS = listOf(
        // OTP & Verification codes
        Regex("""(?i)\b(?:otp|one[- ]time[- ]password)\b"""),
        Regex("""(?i)\bm[aã]\s+(?:x[aá]c\s+th[uự]c|x[aá]c\s+minh|otp|k[ií]ch\s+ho[aạ]t)\b"""),
        Regex("""(?i)\b(?:verification|security|auth(?:entication)?)\s+code\b"""),
        Regex("""(?i)\bm[aã]\s+(?:b[aả]o\s+m[aậ]t|giao\s+d[iị]ch\s+otp)\b"""),

        // Contextual numeric OTP without explicit "OTP" keyword (e.g. "Mã của bạn là 482913")
        Regex("""(?i)\b(?:m[aã]|code)\s+(?:c[uủ]a\s+b[aạ]n\s+)?(?:l[aà]|:)\s*\d{4,8}\b"""),
        // Mã số trần kèm ngữ cảnh xác thực ở bất kỳ thứ tự nào trong đoạn ngắn:
        // "482913 la ma xac thuc cua ban", "xac thuc giao dich: 482913",
        // "482913 dung de xac thuc giao dich", "482913 - ma bao mat"
        Regex("""(?i)\b\d{4,8}\b[^\n]{0,40}\b(?:otp|x[aá]c\s+th[uự]c|x[aá]c\s+minh|b[aả]o\s+m[aậ]t|verification|security\s+code)\b"""),
        Regex("""(?i)\b(?:otp|x[aá]c\s+th[uự]c|x[aá]c\s+minh|b[aả]o\s+m[aậ]t|verification|security\s+code)\b[^\n]{0,40}\b\d{4,8}\b"""),

        // Đợt 9: mã PIN kèm dãy số là bí mật thật kể cả khi nằm trong memo;
        // "mã pin" trần (không số) ở tầng yếu.
        Regex("""(?i)\bm[aã]\s+pin\b[^\n]{0,20}\b\d{4,8}\b"""),
        Regex("""(?i)\b\d{4,8}\b[^\n]{0,20}\bm[aã]\s+pin\b""")
    )

    /** Chỉ quét ngoài đoạn memo + ngoài câu khuyến cáo (đợt 9). */
    private val WEAK_PATTERNS = listOf(
        // Login & Session alerts
        Regex("""(?i)\b(?:[đd][aă]ng\s+nh[aậ]p|login|logged\s+in|sign(?:ed)?\s+in)\b"""),
        Regex("""(?i)\b(?:thi[eế]t\s+b[iị]\s+m[oớ]i|new\s+device)\b"""),
        Regex("""(?i)\by[eê]u\s+c[aầ]u\s+[đd][aă]ng\s+nh[aậ]p\b"""),

        // Password & PIN management
        Regex("""(?i)\b(?:m[aậ]t\s+kh[aẩ]u|password|passcode)\b"""),
        Regex("""(?i)\bm[aã]\s+pin\b"""),
        Regex("""(?i)\b(?:[đd][oổ]i|reset|qu[eê]n)\s+(?:m[aậ]t\s+kh[aẩ]u|pin)\b"""),
        Regex("""(?i)\b(?:kh[oó]a|m[ởo]\s*kh[óo]a)\s+(?:th[eẻ]|t[aà]i\s+kho[aả]n)\b""")
    )

    /**
     * Phần câu khuyến cáo bảo mật ở footer ("không cung cấp/chia sẻ/
     * tiết lộ mật khẩu...", "tuyệt đối không..."): cắt từ cụm khuyến cáo
     * tới hết câu, giữ nguyên phần trước nó trong cùng câu để cảnh báo
     * thật kiểu "Đăng nhập thành công, không chia sẻ mật khẩu" vẫn bị
     * tầng yếu bắt ở "đăng nhập".
     */
    private val ADVISORY_TAIL_REGEX = Regex(
        """(?i)\b(?:kh[oô]ng\s+(?:cung\s+c[aấ]p|chia\s+s[eẻ]|ti[eế]t\s+l[oộ])|tuy[eệ]t\s+[đd][oố]i\s+kh[oô]ng|do\s+not\s+share|never\s+share)\b[^.\n]*"""
    )

    /**
     * Đợt 17: footer CTA của ngân hàng ("Vui lòng đăng nhập ứng dụng để
     * xem chi tiết giao dịch", "Log in to the app to view details") đi
     * kèm biến động số dư thật — tầng yếu bắt "đăng nhập" giết credit.
     * Chỉ cắt đúng cụm CTA có "ứng dụng/app" + "để xem/kiểm tra": cảnh
     * báo thật ("đăng nhập thành công", "yêu cầu đăng nhập", "thiết bị
     * mới đăng nhập") không khớp mẫu này nên vẫn bị chặn như cũ.
     */
    private val CTA_TAIL_REGEX = Regex(
        """(?i)\b(?:[đd][aă]ng\s+nh[aậ]p\s+(?:v[aà]o\s+)?(?:[uứ]ng\s+d[uụ]ng|app)|log\s*in\s+to\s+(?:the\s+)?app|sign\s*in\s+to\s+(?:the\s+)?app)\s+(?:[đd][eể]|to)\s+(?:xem|ki[eể]m\s+tra|view|check|see)\b[^.\n]*"""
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

        // Tầng mạnh: toàn văn, kể cả memo/footer.
        for (pattern in STRONG_PATTERNS) {
            if (pattern.containsMatchIn(text)) {
                return Verdict.Rejected("OTP_OR_AUTH_DETECTED")
            }
        }

        // Tầng yếu: bỏ đoạn memo + đuôi câu khuyến cáo rồi mới xét.
        val weakScanText = CTA_TAIL_REGEX.replace(
            ADVISORY_TAIL_REGEX.replace(MemoSegment.strip(text), " "), " "
        )
        for (pattern in WEAK_PATTERNS) {
            if (pattern.containsMatchIn(weakScanText)) {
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
