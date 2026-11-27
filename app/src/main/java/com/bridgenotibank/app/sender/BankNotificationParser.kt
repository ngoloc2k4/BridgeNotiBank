package com.bridgenotibank.app.sender

import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    val occurredAt: Long = System.currentTimeMillis()
)

object BankNotificationParser {

    private val numberFormat = DecimalFormat("#,###")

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
        BankAppItem("com.bplus.vtpay", "Viettel Money", "Viettel Money", "VTM")
    )

    private val CREDIT_INDICATORS = listOf(
        "+", "cộng", "cong", "nhận", "nhan", "tăng", "tang",
        "ghi có", "ghi co", "credit", "received", "vào tk", "vao tk", "thanh toán", "thanh toan"
    )

    private val AMOUNT_PATTERNS = listOf(
        // "+ 250,000 VND" or "+250.000d"
        Regex("""[+]?\s*([0-9]{1,3}(?:[.,][0-9]{3})+)\s*(?:VND|VNĐ|đ|d)?""", RegexOption.IGNORE_CASE),
        // "Nhan 500000 VND"
        Regex("""(?:nhan|nhận|cộng|cong|vao|vào|credit)\s*[+]?\s*([0-9]{1,3}(?:[.,][0-9]{3})*|[0-9]{4,})\s*(?:VND|VNĐ|đ|d)?""", RegexOption.IGNORE_CASE),
        // "So du: +100,000"
        Regex("""so\s*du[:\s]+[+]?\s*([0-9]{1,3}(?:[.,][0-9]{3})+)\s*(?:VND|VNĐ|đ|d)?""", RegexOption.IGNORE_CASE)
    )

    private val MEMO_PATTERNS = listOf(
        Regex("""\b(?:ND|Noidung|Nội dung|Loi nhan|Lời nhắn|Content)[:\s]+([^.,\n|]+)""", RegexOption.IGNORE_CASE),
        Regex("""(?:tu|từ|from)\s+([A-Za-z0-9\s]+?)(?:den|đến|toi|tới|vao|vào|\.|\|)""", RegexOption.IGNORE_CASE)
    )

    private val TX_ID_PATTERNS = listOf(
        Regex("""(?:Ma GD|Mã GD|GD|FT|Ref|Trace)[:\s#]*([A-Za-z0-9]{6,24})""", RegexOption.IGNORE_CASE),
        Regex("""\b(FT[0-9A-Za-z]{10,20})\b"""),
        Regex("""\b(MB[0-9A-Za-z]{8,18})\b""")
    )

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
     * Parses notification text to check if it's an incoming credit transaction.
     */
    fun parseNotification(
        packageName: String,
        title: String,
        text: String,
        bigText: String
    ): ParsedNotification? {
        val fullContent = "$title\n$text\n$bigText".trim()
        val lowerContent = fullContent.lowercase()

        // 1. Must have at least one credit indicator or positive sign
        val isCredit = CREDIT_INDICATORS.any { lowerContent.contains(it) }
        if (!isCredit) return null

        // Avoid false positives from debit / transfer out notifications
        if (lowerContent.contains("chuyển đi") || lowerContent.contains("chuyen di") ||
            lowerContent.contains("thanh toan thanh cong") && lowerContent.contains("tru") ||
            lowerContent.contains("so du giam") || lowerContent.contains("số dư giảm") ||
            lowerContent.contains("-") && !lowerContent.contains("+")
        ) {
            return null
        }

        // 2. Extract amount
        var detectedAmount: Long? = null
        for (pattern in AMOUNT_PATTERNS) {
            val match = pattern.find(fullContent)
            if (match != null) {
                val rawDigits = match.groupValues[1].replace(".", "").replace(",", "").trim()
                val parsed = rawDigits.toLongOrNull()
                if (parsed != null && parsed >= 1_000L) {
                    detectedAmount = parsed
                    break
                }
            }
        }

        val amount = detectedAmount ?: return null

        // 3. Extract bank label
        val bankLabel = resolveBankLabel(packageName, title)

        // 4. Extract memo
        var memo = ""
        for (pattern in MEMO_PATTERNS) {
            val match = pattern.find(fullContent)
            if (match != null && match.groupValues.size > 1) {
                memo = match.groupValues[1].trim()
                break
            }
        }
        if (memo.isBlank()) {
            // Fallback to title or truncated text
            memo = if (text.isNotBlank()) text.take(60) else "Chuyển khoản thanh toán"
        }

        // 5. Extract transaction ID
        var txId = ""
        for (pattern in TX_ID_PATTERNS) {
            val match = pattern.find(fullContent)
            if (match != null && match.groupValues.size > 1) {
                txId = match.groupValues[1].trim()
                break
            }
        }
        if (txId.isBlank()) {
            val sdf = SimpleDateFormat("yyMMddHHmmss", Locale.getDefault())
            txId = "TX${sdf.format(Date())}"
        }

        return ParsedNotification(
            amountMinor = amount,
            bankLabel = bankLabel,
            memo = memo,
            txId = txId
        )
    }

    fun formatVnd(amount: Long): String {
        return "${numberFormat.format(amount)} đ"
    }
}
