package com.bridgenotibank.app.sender

import com.bridgenotibank.app.util.CurrencyUtils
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

    private val CREDIT_INDICATORS = listOf(
        "+", "cộng", "cong", "nhận", "nhan", "tăng", "tang",
        "ghi có", "ghi co", "credit", "received", "vào tk", "vao tk"
    )

    private val AMOUNT_PATTERNS = listOf(
        // Explicit "(+)150.000" or "+ 250,000 VND" (formatted thousands or unformatted with explicit currency unit)
        Regex("""(?:\(\+\)|\+)\s*(?:([0-9]{1,3}(?:[.,][0-9]{3})+)\s*(?:VND|VNĐ|đ|d)?|([0-9]{4,})\s*(?:VND|VNĐ|đ|d)\b)""", RegexOption.IGNORE_CASE),
        // "Nhan 500000 VND"
        Regex("""(?:nhan|nhận|cộng|cong|vao|vào|credit)\s*(?:\(\+\)|\+)?\s*([0-9]{1,3}(?:[.,][0-9]{3})+|[0-9]{4,})\s*(?:VND|VNĐ|đ|d)?""", RegexOption.IGNORE_CASE),
        // Fallback: formatted amount anywhere
        Regex("""([0-9]{1,3}(?:[.,][0-9]{3})+)\s*(?:VND|VNĐ|đ|d)?""", RegexOption.IGNORE_CASE)
    )

    private val DEBIT_AMOUNT_REGEX = Regex("""(?:^|\s)-\s*[0-9]{1,3}(?:[.,][0-9]{3})+""")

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

    const val DEFAULT_AMOUNT_REGEX = """[+]?\s*([0-9]{1,3}(?:[.,][0-9]{3})+)\s*(?:VND|VNĐ|đ|d)?"""
    const val DEFAULT_MEMO_REGEX = """\b(?:ND|Noidung|Nội dung|Loi nhan|Lời nhắn|Content)[:\s]+([^.,\n|]+)"""
    const val DEFAULT_TXID_REGEX = """(?:Ma GD|Mã GD|GD|FT|Ref|Trace)[:\s#]*([A-Za-z0-9]{6,24})"""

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

        // 1. Must have at least one credit indicator or positive sign
        val isCredit = CREDIT_INDICATORS.any { lowerContent.contains(it) }
        if (!isCredit) return null

        // Avoid false positives from debit / transfer out notifications
        if (lowerContent.contains("chuyển đi") || lowerContent.contains("chuyen di") ||
            lowerContent.contains("thanh toan thanh cong") && lowerContent.contains("tru") ||
            lowerContent.contains("so du giam") || lowerContent.contains("số dư giảm") ||
            (DEBIT_AMOUNT_REGEX.containsMatchIn(lowerContent) && !lowerContent.contains("+"))
        ) {
            return null
        }

        // Try custom regex extraction first if provided
        if (customConfig != null && customConfig.amountRegex.isNotBlank()) {
            val customParsed = runCatching {
                val amountRegex = customConfig.amountRegex.toRegex(RegexOption.IGNORE_CASE)
                val memoRegex = customConfig.memoRegex.ifBlank { DEFAULT_MEMO_REGEX }.toRegex(RegexOption.IGNORE_CASE)
                val txIdRegex = customConfig.txIdRegex.ifBlank { DEFAULT_TXID_REGEX }.toRegex(RegexOption.IGNORE_CASE)

                val amtMatch = amountRegex.find(fullContent)
                val amtStr = if (amtMatch != null) {
                    if (amtMatch.groupValues.size > 1) amtMatch.groupValues[1] else amtMatch.value
                } else null

                val cleanDigits = amtStr?.replace(".", "")?.replace(",", "")?.filter { it.isDigit() }
                val parsedAmount = cleanDigits?.toLongOrNull()

                if (parsedAmount != null && parsedAmount >= 1_000L) {
                    val memoMatch = memoRegex.find(fullContent)
                    val extractedMemo = if (memoMatch != null && memoMatch.groupValues.size > 1) {
                        memoMatch.groupValues[1].trim()
                    } else if (memoMatch != null) {
                        memoMatch.value.trim()
                    } else {
                        "Chuyển khoản thanh toán"
                    }

                    val txMatch = txIdRegex.find(fullContent)
                    val extractedTxId = if (txMatch != null && txMatch.groupValues.size > 1) {
                        txMatch.groupValues[1].trim()
                    } else if (txMatch != null) {
                        txMatch.value.trim()
                    } else {
                        val sdf = SimpleDateFormat("yyMMddHHmmssSSS", Locale.getDefault())
                        "TX${sdf.format(Date())}"
                    }

                    ParsedNotification(
                        amountMinor = parsedAmount,
                        bankLabel = resolveBankLabel(packageName, title),
                        memo = extractedMemo,
                        txId = extractedTxId
                    )
                } else {
                    null
                }
            }.getOrNull()

            if (customParsed != null) {
                return customParsed
            }
        }

        // 2. Extract amount using default patterns
        var detectedAmount: Long? = null
        for (pattern in AMOUNT_PATTERNS) {
            val match = pattern.find(fullContent)
            if (match != null) {
                val rawGroup = (1 until match.groupValues.size)
                    .map { match.groupValues[it] }
                    .firstOrNull { it.isNotBlank() }
                    ?: continue
                val rawDigits = rawGroup.replace(".", "").replace(",", "").trim()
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
            memo = "Chuyển khoản thanh toán"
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
            val sdf = SimpleDateFormat("yyMMddHHmmssSSS", Locale.getDefault())
            txId = "TX${sdf.format(Date())}"
        }

        return ParsedNotification(
            amountMinor = amount,
            bankLabel = bankLabel,
            memo = memo,
            txId = txId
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
        val amt = runCatching {
            val r = amountRegexStr.ifBlank { DEFAULT_AMOUNT_REGEX }.toRegex(RegexOption.IGNORE_CASE)
            val m = r.find(sampleText)
            if (m != null && m.groupValues.size > 1) m.groupValues[1] else m?.value
        }.getOrNull()

        val memo = runCatching {
            val r = memoRegexStr.ifBlank { DEFAULT_MEMO_REGEX }.toRegex(RegexOption.IGNORE_CASE)
            val m = r.find(sampleText)
            if (m != null && m.groupValues.size > 1) m.groupValues[1] else m?.value
        }.getOrNull()

        val txId = runCatching {
            val r = txIdRegexStr.ifBlank { DEFAULT_TXID_REGEX }.toRegex(RegexOption.IGNORE_CASE)
            val m = r.find(sampleText)
            if (m != null && m.groupValues.size > 1) m.groupValues[1] else m?.value
        }.getOrNull()

        return Triple(amt, memo, txId)
    }

    fun formatVnd(amount: Long): String {
        return CurrencyUtils.formatVnd(amount)
    }
}
