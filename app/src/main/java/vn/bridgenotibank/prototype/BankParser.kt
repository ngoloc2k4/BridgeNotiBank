package vn.bridgenotibank.prototype

import com.google.re2j.Pattern
import java.math.BigDecimal
import java.text.Normalizer

/** Rules are explicit: one amount capture, fixed currency/scale/direction, explicit separators. */
data class BankRule(val packageName: String, val bank: String, val pattern: String, val currency: String,
                    val scale: Int, val direction: String, val grouping: String = ",", val decimal: String = ".")
object BankParser {
    fun sensitive(text: String): Boolean {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()
        return Regex("otp|one.?time|verification|verify|xac.?thuc|mat.?khau|password|passcode|dang.?nhap|login|bao.?mat|security|authentication|authorization|ma.?bi.?mat").containsMatchIn(normalized)
    }
    fun validate(rule: BankRule) {
        require(rule.packageName.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")))
        require(rule.bank.length in 1..60 && !sensitive(rule.bank) && rule.bank.none { it.isISOControl() })
        require(rule.pattern.length in 1..1024 && Pattern.compile(rule.pattern).matcher("").groupCount() == 1)
        require(rule.currency.matches(Regex("[A-Z]{3}")) && rule.scale in 0..3 && (rule.currency != "VND" || rule.scale == 0))
        require(rule.direction in listOf("credit", "debit"))
        require(rule.grouping in listOf("", ",", ".", " ") && rule.decimal in listOf(".", ",") && rule.grouping != rule.decimal)
    }
    fun parse(rule: BankRule, text: String): Long? = runCatching {
        validate(rule)
        require(text.length in 1..8192 && !sensitive(text))
        val matcher = Pattern.compile(rule.pattern).matcher(text)
        if (!matcher.find()) return null
        val amount = matcher.group(1) ?: return null
        // Two matching amounts are ambiguous; never silently choose a balance or another amount.
        if (matcher.find()) return null
        val escapedGroup = Regex.escape(rule.grouping)
        val integer = if (rule.grouping.isEmpty()) "[0-9]+" else "(?:[0-9]+|[0-9]{1,3}(?:$escapedGroup[0-9]{3})+)"
        val fraction = if (rule.scale == 0) "" else "(?:${Regex.escape(rule.decimal)}[0-9]{1,${rule.scale}})?"
        require(amount.matches(Regex("$integer$fraction")))
        val clean = (if (rule.grouping.isEmpty()) amount else amount.replace(rule.grouping, "")).replace(rule.decimal, ".")
        BigDecimal(clean).movePointRight(rule.scale).longValueExact().also { require(it in 1..9_000_000_000_000_000L) }
    }.getOrNull()
}
