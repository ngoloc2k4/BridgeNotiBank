package com.bridgenotibank.app.sender

import com.bridgenotibank.app.util.CurrencyUtils
import java.security.MessageDigest

/**
 * Definition of a banking or e-wallet application for notification listening.
 */
data class BankAppItem(
    val packageName: String,
    val displayName: String,
    val bankLabel: String,
    val shortCode: String
)

data class ParsedNotification(
    val amountMinor: Long,
    val bankLabel: String,
    val memo: String,
    val txId: String,
    val occurredAt: Long = System.currentTimeMillis(),
    /**
     * Đợt 8: vân tay toàn bộ nội dung thông báo, chỉ tính khi memo phải
     * dùng mặc định "Chuyển khoản thanh toán" (memo trích được thì rỗng).
     * Dedupe lớp (c) hash kèm vân tay này để hai giao dịch thật cùng số
     * tiền + memo mặc định nhưng nội dung khác nhau không bị nuốt.
     */
    val contentFingerprint: String = ""
)

/**
 * Đợt 9: chọn bigText cho listener. Thông báo InboxStyle thường không
 * có EXTRA_BIG_TEXT, nội dung thật nằm ở EXTRA_TEXT_LINES — chỉ dùng
 * các dòng đó làm fallback khi bigText trống, nên thông báo đã đọc
 * được bằng bigText không đổi hành vi parse.
 */
object NotificationTextFallback {

    fun resolveBigText(bigText: String, textLines: List<String>): String {
        if (bigText.isNotBlank()) return bigText
        return textLines.map { it.trim() }.filter { it.isNotEmpty() }
            .joinToString("\n")
    }
}

object BankNotificationParser {

    val DEFAULT_BANK_APPS = listOf(
        BankAppItem("com.VCB", "Vietcombank (VCB Digibank)", "Vietcombank", "VCB"),
        BankAppItem("com.vcb", "Vietcombank (Bản phụ)", "Vietcombank", "VCB"),
        BankAppItem("com.mbmobile", "MB Bank (Ngân hàng Quân Đội)", "MB Bank", "MB"),
        BankAppItem("vn.com.techcombank.bb.app", "Techcombank Mobile", "Techcombank", "TCB"),
        BankAppItem("com.vpb.neo", "VPBank NEO", "VPBank", "VPB"),
        BankAppItem("mobile.acb.com.vn", "ACB ONE", "ACB", "ACB"),
        BankAppItem("com.vnpay.bidv", "BIDV SmartBanking", "BIDV", "BIDV"),
        BankAppItem("com.vnpay.agribank", "Agribank Plus", "Agribank", "AGR"),
        BankAppItem("com.tpb.mb.gprsandroid", "TPBank Mobile", "TPBank", "TPB"),
        BankAppItem("com.vietinbank.ipay", "VietinBank iPay", "VietinBank", "CTG"),
        BankAppItem("com.mservice.momopay", "Ví MoMo", "MoMo", "MOMO"),
        BankAppItem("vn.com.vng.zalopay", "Ví ZaloPay", "ZaloPay", "ZLP"),
        BankAppItem("xyz.be.cake", "Cake by VPBank", "Cake", "CAKE"),
        BankAppItem("com.bplus.vtpay", "Viettel Money", "Viettel Money", "VTM"),
        BankAppItem("com.ocb.omni", "OCB OMNI", "OCB", "OCB"),
        BankAppItem("com.seabank.mb", "SeAMobile", "SeABank", "SEA"),
        BankAppItem("com.sacombank.mplus", "Sacombank mBanking", "Sacombank", "STB"),
        BankAppItem("com.vib.banking", "MyVIB", "VIB", "VIB"),
        BankAppItem("com.hdbank.mbank", "HDBank", "HDBank", "HDB"),
        BankAppItem("com.shb.mobilebanking", "SHB Mobile", "SHB", "SHB")
    )

    // Fail-closed (đợt 1): chỉ dấu credit phải khớp theo ranh giới từ, không dùng
    // substring trần ("nhan" trong "nhanh", "nhận" trong "nhận diện"/"người nhận").
    private const val AMOUNT_GROUP =
        """([0-9]{1,3}(?:[.,][0-9]{3})+|[0-9]{4,}\s*(?:VND|VNĐ|đ|d)\b)"""

    // Cụm credit mạnh: điều kiện duy nhất để được dùng fallback số tiền trong text.
    // Đợt 12: bỏ "vào tài khoản/vào tk" — chuyển tiền ĐI cũng ghi "chuyển
    // 500.000 vào tài khoản X thành công", cụm này mơ hồ chiều. Tiền vào
    // thật vẫn có "tiền vào/ghi có/nhận tiền" hoặc động từ + số tiền.
    private val STRONG_CREDIT_REGEX = Regex(
        """(?<![\p{L}])(nhận tiền|nhan tien|tiền vào|tien vao|tiền về|tien ve|ghi có|ghi co|cộng tiền|cong tien|số dư tăng|so du tang|credit|received)(?![\p{L}])"""
    )

    // Explicit "(+)150.000" or "+ 250,000 VND" (formatted thousands or unformatted with explicit currency unit)
    private val EXPLICIT_PLUS_REGEX = Regex(
        """(?:\(\+\)|\+)\s*(?:([0-9]{1,3}(?:[.,][0-9]{3})+)\s*(?:VND|VNĐ|đ|d)?(?![\p{L}])|([0-9]{4,})\s*(?:VND|VNĐ|đ|d)\b)(?!\s*(?:điểm|diem|points?|km|%))""",
        RegexOption.IGNORE_CASE
    )

    // "Nhan 500000 VND", "cong 2.500.000 d", "ghi co 500,000 VND", "nhận được +150.000đ"
    private val CREDIT_VERB_AMOUNT_REGEX = Regex(
        """(?<![\p{L}])(?:nhận|nhan|cộng|cong|ghi có|ghi co|credit|received|vào|vao)(?![\p{L}])\s*(?:được|duoc)?\s*(?:\(\+\)|\+)?\s*$AMOUNT_GROUP\s*(?:VND|VNĐ|đ|d)?(?![\p{L}])(?!\s*(?:điểm|diem|points?|km|%))""",
        RegexOption.IGNORE_CASE
    )

    // Fallback: formatted amount anywhere — chỉ dùng khi có cụm credit mạnh
    // và số đó không phải số dư (xem isBalanceLabelled).
    private val FALLBACK_AMOUNT_REGEX = Regex(
        """([0-9]{1,3}(?:[.,][0-9]{3})+)\s*(?:VND|VNĐ|đ|d)?(?![\p{L}])(?!\s*(?:điểm|diem|points?|km|%))""",
        RegexOption.IGNORE_CASE
    )

    private val BALANCE_LABEL_REGEX = Regex(
        """(?<![\p{L}])(số dư|so du|dư cuối|du cuoi|balance|sd)(?![\p{L}])\s*:?\s*$"""
    )

    private val DEBIT_PHRASE_REGEX = Regex(
        """(?<![\p{L}])(chuyển đi|chuyen di|bị trừ|bi tru|trừ tiền|tru tien|ghi nợ|ghi no|số dư giảm|so du giam|rút tiền|rut tien|debit)(?![\p{L}])"""
    )

    private val PAYMENT_SUCCESS_REGEX = Regex(
        """(?<![\p{L}])(thanh toán thành công|thanh toan thanh cong)(?![\p{L}])"""
    )

    // "trừ"/"tru" phải là từ riêng, không dính "trung", "trước", "truyền"...
    private val TRU_WORD_REGEX = Regex("""(?<![\p{L}])(trừ|tru)(?![\p{L}])""")

    private val DEBIT_AMOUNT_REGEX = Regex("""(?:^|\s)-\s*[0-9]{1,3}(?:[.,][0-9]{3})+""")

    // Đợt 22: khuyến mãi/duyệt vay/tăng hạn mức có dấu "+số tiền" bị
    // báo thành tiền về ("Nhận ngay +500.000 VND khi mở thẻ tín dụng",
    // "Bạn được duyệt vay +50.000.000 VND", "Hạn mức thẻ tăng
    // +10.000.000 VND"). Guard hẹp trên guardContent (đã bỏ memo nên
    // memo chứa các cụm này không giết credit thật); không chặn chữ
    // "ưu đãi/khuyến mãi" trần vì footer quảng cáo hay đi kèm credit
    // thật, và "giải ngân vào TK" là tiền vào thật nên không chặn.
    private val PROMO_CREDIT_REGEX = Regex(
        """(?<![\p{L}])(?:duyệt\s+vay|duyet\s+vay|phê\s+duyệt\s+(?:vay|khoản\s+vay|hạn\s+mức)|phe\s+duyet\s+(?:vay|khoan\s+vay|han\s+muc)|được\s+duyệt\s+(?:vay|khoản\s+vay|hạn\s+mức)|duoc\s+duyet\s+(?:vay|khoan\s+vay|han\s+muc)|hạn\s+mức[^.\n]{0,40}?(?:tăng|nâng|cấp\s+mới)|han\s+muc[^.\n]{0,40}?(?:tang|nang|cap\s+moi)|(?:tăng|nâng)\s+hạn\s+mức|(?:tang|nang)\s+han\s+muc|khi\s+(?:mở\s+thẻ|đăng\s+ký|giới\s+thiệu)|khi\s+(?:mo\s+the|dang\s+ky|gioi\s+thieu)|giới\s+thiệu\s+bạn|gioi\s+thieu\s+ban)(?![\p{L}])"""
    )

    /** Cụm dễ gây báo giả: bỏ khỏi text dùng để xét chỉ dấu credit/debit. */
    private fun stripFalseCreditPhrases(lowerContent: String): String =
        lowerContent
            .replace("người nhận", " ")
            .replace("nguoi nhan", " ")
            .replace("nhận diện", " ")
            .replace("nhan dien", " ")
            // Đợt 12: "credit card statement" không phải tín hiệu tiền vào.
            .replace("credit card", " ")

    /** Số tiền nằm ngay sau nhãn số dư thì là số dư, không phải tiền vào. */
    private fun isBalanceLabelled(lowerContent: String, matchStart: Int): Boolean {
        val prefix = lowerContent.substring(maxOf(0, matchStart - 24), matchStart)
        return BALANCE_LABEL_REGEX.containsMatchIn(prefix)
    }

    private fun amountFromMatch(match: MatchResult): Long? {
        val rawGroup = (1 until match.groupValues.size)
            .map { match.groupValues[it] }
            .firstOrNull { it.isNotBlank() }
            ?: return null
        val rawDigits = rawGroup.replace(".", "").replace(",", "")
            .filter { it.isDigit() }
        return rawDigits.toLongOrNull()?.takeIf { it >= 1_000L }
    }

    /**
     * Số tiền credit ghi rõ dấu +; số điện thoại +84... không tính là credit
     * nên không vô hiệu được debit guard.
     */
    private fun explicitCreditAmount(fullContent: String): Long? {
        for (match in EXPLICIT_PLUS_REGEX.findAll(fullContent)) {
            val digits = match.value.filter { it.isDigit() }
            if (digits.startsWith("84") && digits.length >= 11) continue
            // Không loại theo nhãn số dư: "Bien dong so du: +500,000 VND" là
            // tiền vào ghi rõ dấu +, nhãn số dư chỉ áp dụng cho fallback.
            amountFromMatch(match)?.let { return it }
        }
        return null
    }

    // Đợt 16: memo được chứa dấu phẩy ("BAN HANG, CHI NHANH 2") — trước
    // đây cắt ở phẩy đầu tiên nên hai giao dịch cùng tiền, memo chỉ khác
    // sau phẩy bị dedupe lớp (c) nuốt mất một. Chỉ dừng trước nhãn
    // trường ngân hàng đứng sau phẩy/chấm (Ma GD/Ref/Số dư...) để không
    // nuốt mã GD/số dư vào memo; chấm vẫn là ranh giới câu. Đợt 22:
    // chấm giữa hai chữ số (phân cách nghìn) thuộc memo, nhãn Ma/Mã
    // trần cũng là điểm dừng — cùng ranh giới MemoSegment.
    private val MEMO_PATTERNS = listOf(
        Regex("""\b(?:ND|Noidung|Nội dung|Loi nhan|Lời nhắn|Content|Memo|Ghi chu|Ghi chú)[:\s]+((?:(?![.,]\s*(?:Ma GD|Mã GD|Ma|Mã|Ref|Trace|So du|Số dư|Thoi gian|Thời gian)\b|[.,]\s*SD\s*:)(?:[^.\n|]|(?<=\d)\.(?=\d)))+)""", RegexOption.IGNORE_CASE),
        Regex("""(?:tu|từ|from)\s+([A-Za-z0-9\s]+?)(?:den|đến|toi|tới|vao|vào|\.|\|)""", RegexOption.IGNORE_CASE)
    )

    // Đợt 8: nhãn mã GD phải đứng riêng theo ranh giới chữ — "Ref" trong
    // "Reference", "GD" trong "SGD123456" không phải nhãn. Ứng viên còn
    // phải chứa ít nhất 1 chữ số (xem extractTxId) để "Ref chuyen tien"
    // không bắt "chuyen" làm mã.
    private val TX_ID_PATTERNS = listOf(
        Regex("""(?<![\p{L}])(?:Ma GD|Mã GD|GD|FT|Ref|Trace)(?![\p{L}])[:\s#]*([A-Za-z0-9]{6,24})""", RegexOption.IGNORE_CASE),
        Regex("""\b(FT[0-9A-Za-z]{10,20})\b"""),
        Regex("""\b(MB[0-9A-Za-z]{8,18})\b""")
    )

    /** Mã GD thật đầu tiên theo thứ tự pattern; ứng viên không có chữ số bị bỏ. */
    private fun extractTxId(fullContent: String): String {
        for (pattern in TX_ID_PATTERNS) {
            for (match in pattern.findAll(fullContent)) {
                val candidate = match.groupValues.getOrNull(1)?.trim().orEmpty()
                if (candidate.any { it.isDigit() }) return candidate
            }
        }
        return ""
    }

    /** Vân tay nội dung cho dedupe khi memo mặc định (xem [ParsedNotification.contentFingerprint]). */
    private fun contentFingerprint(fullContent: String): String {
        val normalized = fullContent.lowercase().replace(Regex("\\s+"), " ").trim()
        return MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    fun resolveBankLabel(packageName: String, title: String): String {
        val found = DEFAULT_BANK_APPS.find { it.packageName.equals(packageName, ignoreCase = true) }
        if (found != null) return found.bankLabel

        val titleLower = title.lowercase()
        return when {
            titleLower.contains("vietcombank") || titleLower.contains("vcb") -> "Vietcombank"
            titleLower.contains("mbbank") || titleLower.contains("mb bank") -> "MB Bank"
            titleLower.contains("techcombank") || titleLower.contains("tcb") -> "Techcombank"
            titleLower.contains("vpbank") -> "VPBank"
            titleLower.contains("acb") -> "ACB"
            titleLower.contains("bidv") -> "BIDV"
            titleLower.contains("agribank") -> "Agribank"
            titleLower.contains("tpbank") -> "TPBank"
            titleLower.contains("vietinbank") -> "VietinBank"
            titleLower.contains("momo") -> "MoMo"
            titleLower.contains("zalopay") -> "ZaloPay"
            titleLower.contains("cake") -> "Cake"
            titleLower.contains("viettel") -> "Viettel Money"
            else -> "Ngân Hàng"
        }
    }

    /**
     * Đợt 22: trần độ dài memo. Memo không trần (nhất là qua custom
     * regex `(.*)`) dài quá ~4.000 ký tự làm Telegram trả 400 FAILED
     * vĩnh viễn phía Telegram trong khi ntfy vẫn gửi, và card POS cao
     * quá màn hình. Cắt nhất quán ở parser để dedupe/display cùng một
     * memo.
     */
    const val MAX_MEMO_LENGTH = 1000

    const val DEFAULT_AMOUNT_REGEX = """[+]?\s*([0-9]{1,3}(?:[.,][0-9]{3})+)\s*(?:VND|VNĐ|đ|d)?"""
    const val DEFAULT_MEMO_REGEX = """\b(?:ND|Noidung|Nội dung|Loi nhan|Lời nhắn|Content|Memo|Ghi chu|Ghi chú)[:\s]+((?:(?![.,]\s*(?:Ma GD|Mã GD|Ma|Mã|Ref|Trace|So du|Số dư|Thoi gian|Thời gian)\b|[.,]\s*SD\s*:)(?:[^.\n|]|(?<=\d)\.(?=\d)))+)"""

    /** DEFAULT_MEMO_REGEX trước đợt 22, đã lưu thành custom ở máy cũ. */
    private const val LEGACY_DEFAULT_MEMO_REGEX = """\b(?:ND|Noidung|Nội dung|Loi nhan|Lời nhắn|Content|Memo|Ghi chu|Ghi chú)[:\s]+([^.\n|]+?)(?=[.,]\s*(?:Ma GD|Mã GD|Ref|Trace|So du|Số dư|Thoi gian|Thời gian)\b|[.,]\s*SD\s*:|[.\n|]|$)"""
    const val DEFAULT_TXID_REGEX = """(?<![\p{L}])(?:Ma GD|Mã GD|GD|FT|Ref|Trace)(?![\p{L}])[:\s#]*([A-Za-z0-9]{6,24})"""

    /**
     * Parses notification text to check if it's an incoming credit transaction.
     * Supports per-app custom regex overrides with graceful fallback to default heuristics.
     */
    fun parseNotification(
        packageName: String,
        title: String,
        text: String,
        bigText: String,
        customConfig: com.bridgenotibank.app.storage.CustomAppRegexConfig? = null
    ): ParsedNotification? {
        val fullContent = "$title\n$text\n$bigText".trim()
        val lowerContent = fullContent.lowercase()
        // Đợt 12: tín hiệu credit/số tiền/mã GD chỉ quét NGOÀI đoạn memo.
        // Memo là chữ người gửi tự viết: chuyển tiền đi ghi ND "tien ve
        // roi" / "nhan 500.000 VND tien hang" trước đây báo thành tiền
        // về (sai cả chiều lẫn số tiền), mã kiểu FT... trong memo bị
        // nhận làm mã GD thật rồi dedupe chặn giao dịch thật sau. Blank
        // giữ nguyên độ dài nên offset nhãn số dư không lệch. Memo vẫn
        // trích từ toàn văn ở dưới.
        val scanContent = MemoSegment.blank(fullContent)
        val signalContent = stripFalseCreditPhrases(MemoSegment.blank(lowerContent))

        val explicitAmount = explicitCreditAmount(scanContent)
        val verbAmount = CREDIT_VERB_AMOUNT_REGEX.findAll(scanContent)
            .firstNotNullOfOrNull { match ->
                if (isBalanceLabelled(lowerContent, match.range.first)) null
                else amountFromMatch(match)
            }
        val hasStrongCredit = STRONG_CREDIT_REGEX.containsMatchIn(signalContent)

        // 1. Fail-closed: phải có số tiền credit rõ ràng hoặc cụm credit mạnh.
        //    Dấu "+" trần (vd số điện thoại +84) không còn là chỉ dấu credit.
        if (explicitAmount == null && verbAmount == null && !hasStrongCredit) return null

        // 2. Tránh báo giả từ thông báo tiền ra. Số điện thoại +84 không cứu được
        //    debit guard vì explicitAmount đã loại số điện thoại.
        //    Đợt 9: debit guard xét trên text đã bỏ đoạn memo — memo là chữ
        //    người gửi tự viết ("ND: rút tiền", "ND: thanh toán thành công
        //    trừ nợ") không phải tín hiệu tiền ra của ngân hàng, trước đây
        //    giết credit thật. Debit thật vẫn có cụm tiền ra ngoài memo.
        val guardContent = MemoSegment.strip(signalContent)
        if (DEBIT_PHRASE_REGEX.containsMatchIn(guardContent) ||
            (PAYMENT_SUCCESS_REGEX.containsMatchIn(guardContent) &&
                TRU_WORD_REGEX.containsMatchIn(guardContent)) ||
            (DEBIT_AMOUNT_REGEX.containsMatchIn(guardContent) && explicitAmount == null) ||
            // Đợt 22: "+số tiền" của khuyến mãi/duyệt vay/hạn mức
            // không phải tiền về (xem PROMO_CREDIT_REGEX).
            PROMO_CREDIT_REGEX.containsMatchIn(guardContent)
        ) {
            return null
        }

        // Try custom regex extraction first if provided.
        // Đợt 22: bộ regex đúng bằng mặc định (dialog prefill mặc định,
        // user bấm Lưu không sửa) thì coi như không có custom — trước
        // đây chỉ mở dialog rồi Lưu là app rơi xuống đường custom yếu
        // hơn đường mặc định vĩnh viễn.
        val isDefaultCustom = customConfig != null &&
            customConfig.amountRegex == DEFAULT_AMOUNT_REGEX &&
            customConfig.memoRegex in listOf("", DEFAULT_MEMO_REGEX, LEGACY_DEFAULT_MEMO_REGEX) &&
            customConfig.txIdRegex in listOf("", DEFAULT_TXID_REGEX)
        if (customConfig != null && customConfig.amountRegex.isNotBlank() && !isDefaultCustom) {
            val customParsed = runCatching {
                val amountRegex = customConfig.amountRegex.toRegex(RegexOption.IGNORE_CASE)
                val memoRegex = customConfig.memoRegex.ifBlank { DEFAULT_MEMO_REGEX }.toRegex(RegexOption.IGNORE_CASE)
                val txIdRegex = customConfig.txIdRegex.ifBlank { DEFAULT_TXID_REGEX }.toRegex(RegexOption.IGNORE_CASE)

                // Đợt 22: amount/txId custom quét trên scanContent (đã
                // blank memo) như đường mặc định đợt 12 — trước đây quét
                // toàn văn nên bắt số dư đứng trước ("Số dư: 15.200.000
                // VND. Tiền vào +500.000") làm số tiền về, bắt số tiền/
                // mã FT... người gửi viết trong memo làm txId thật rồi
                // dedupe chặn giao dịch thật sau. Duyệt mọi ứng viên:
                // bỏ ứng viên dính nhãn số dư và dưới 1.000. Memo vẫn
                // trích từ toàn văn.
                val parsedAmount = amountRegex.findAll(scanContent)
                    .filter { match -> !isBalanceLabelled(lowerContent, match.range.first) }
                    .mapNotNull { match ->
                        val amtStr =
                            if (match.groupValues.size > 1) match.groupValues[1] else match.value
                        amtStr.replace(".", "").replace(",", "")
                            .filter { it.isDigit() }.toLongOrNull()
                            ?.takeIf { it >= 1_000L }
                    }
                    .firstOrNull()

                if (parsedAmount != null && parsedAmount >= 1_000L) {
                    val memoMatch = memoRegex.find(fullContent)
                    val rawMemo = if (memoMatch != null && memoMatch.groupValues.size > 1) {
                        memoMatch.groupValues[1].trim()
                    } else if (memoMatch != null) {
                        memoMatch.value.trim()
                    } else {
                        ""
                    }
                    // Đợt 8: memo phải dùng mặc định thì kèm vân tay nội
                    // dung cho dedupe, như đường parse mặc định.
                    val extractedMemo = rawMemo.ifBlank { "Chuyển khoản thanh toán" }
                        .take(MAX_MEMO_LENGTH)
                    val fingerprint = if (rawMemo.isBlank()) {
                        contentFingerprint(fullContent)
                    } else {
                        ""
                    }

                    // Đợt 22: txId custom cũng chỉ quét ngoài memo.
                    val txMatch = txIdRegex.find(scanContent)
                    val rawTxId = if (txMatch != null && txMatch.groupValues.size > 1) {
                        txMatch.groupValues[1].trim()
                    } else if (txMatch != null) {
                        txMatch.value.trim()
                    } else {
                        ""
                    }
                    // Đợt 12: như đường mặc định (đợt 8), mã GD phải chứa
                    // chữ số — "Ref chuyen tien" trích "chuyen" làm mã thì
                    // dedupe lớp (b) nuốt vĩnh viễn mọi credit sau có cùng
                    // cụm. Không đạt thì để rỗng cho dedupe lớp (c) xử lý.
                    val extractedTxId = rawTxId.takeIf { id -> id.any { it.isDigit() } } ?: ""

                    ParsedNotification(
                        amountMinor = parsedAmount,
                        bankLabel = resolveBankLabel(packageName, title),
                        memo = extractedMemo,
                        txId = extractedTxId,
                        contentFingerprint = fingerprint
                    )
                } else {
                    null
                }
            }.getOrNull()

            if (customParsed != null) {
                return customParsed
            }
        }

        // 3. Extract amount: dấu + rõ ràng, rồi động từ credit + số tiền,
        //    cuối cùng mới fallback số tiền trong text khi có cụm credit mạnh
        //    và số đó không mang nhãn số dư.
        val fallbackAmount = if (hasStrongCredit) {
            // Đợt 12: ứng viên dính chữ số ngay phía trước là mảnh của số
            // điện thoại/tài khoản dài hơn ("0901.234.567" chứa mảnh
            // "901.234.567") — bỏ. Trong các ứng viên còn lại, ưu tiên số
            // có đơn vị tiền đi kèm thay vì số format-nghìn đầu tiên bất kỳ.
            val candidates = FALLBACK_AMOUNT_REGEX.findAll(scanContent)
                .filter { match ->
                    match.range.first == 0 || !scanContent[match.range.first - 1].isDigit()
                }
                .filter { match -> !isBalanceLabelled(lowerContent, match.range.first) }
                .mapNotNull { match ->
                    amountFromMatch(match)?.let { amount ->
                        amount to (match.value.trimEnd().lastOrNull()?.isLetter() == true)
                    }
                }
                .toList()
            (candidates.firstOrNull { it.second } ?: candidates.firstOrNull())?.first
        } else {
            null
        }
        val amount = explicitAmount ?: verbAmount ?: fallbackAmount ?: return null

        // 4. Extract bank label
        val bankLabel = resolveBankLabel(packageName, title)

        // 5. Extract memo
        var memo = ""
        for (pattern in MEMO_PATTERNS) {
            val match = pattern.find(fullContent)
            if (match != null && match.groupValues.size > 1) {
                memo = match.groupValues[1].trim().trimEnd(',').trim()
                break
            }
        }
        // Đợt 8: memo phải dùng mặc định thì kèm vân tay toàn bộ nội
        // dung để dedupe lớp (c) phân biệt hai giao dịch thật cùng tiền.
        val fingerprint = if (memo.isBlank()) contentFingerprint(fullContent) else ""
        if (memo.isBlank()) {
            memo = "Chuyển khoản thanh toán"
        }
        memo = memo.take(MAX_MEMO_LENGTH)

        // 6. Extract transaction ID (ứng viên phải chứa chữ số, đợt 8).
        val txId = extractTxId(scanContent)
        // txId rỗng nghĩa là thông báo không có mã GD thật (dedupe lớp c).

        return ParsedNotification(
            amountMinor = amount,
            bankLabel = bankLabel,
            memo = memo,
            txId = txId,
            contentFingerprint = fingerprint
        )
    }

    /**
     * Test custom regexes against a sample notification text for instant UI validation.
     */
    fun testRegexOnSample(
        sampleText: String,
        amountRegexStr: String,
        memoRegexStr: String,
        txIdRegexStr: String
    ): Triple<String?, String?, String?> {
        // Đợt 22: mirror đúng đường parse thật — amount/txId quét
        // ngoài memo, bỏ ứng viên dính nhãn số dư; memo toàn văn.
        val scanSample = MemoSegment.blank(sampleText)
        val lowerSample = sampleText.lowercase()
        val amt = runCatching {
            val r = amountRegexStr.ifBlank { DEFAULT_AMOUNT_REGEX }.toRegex(RegexOption.IGNORE_CASE)
            val m = r.findAll(scanSample)
                .firstOrNull { match -> !isBalanceLabelled(lowerSample, match.range.first) }
            if (m != null && m.groupValues.size > 1) m.groupValues[1] else m?.value
        }.getOrNull()

        val memo = runCatching {
            val r = memoRegexStr.ifBlank { DEFAULT_MEMO_REGEX }.toRegex(RegexOption.IGNORE_CASE)
            val m = r.find(sampleText)
            if (m != null && m.groupValues.size > 1) m.groupValues[1] else m?.value
        }.getOrNull()

        val txId = runCatching {
            val r = txIdRegexStr.ifBlank { DEFAULT_TXID_REGEX }.toRegex(RegexOption.IGNORE_CASE)
            val m = r.find(scanSample)
            if (m != null && m.groupValues.size > 1) m.groupValues[1] else m?.value
        }.getOrNull()

        return Triple(amt, memo, txId)
    }

    fun formatVnd(amount: Long): String {
        return CurrencyUtils.formatVnd(amount)
    }
}
