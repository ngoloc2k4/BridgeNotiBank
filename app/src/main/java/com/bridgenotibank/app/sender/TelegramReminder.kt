package com.bridgenotibank.app.sender

import java.security.MessageDigest
import java.text.Normalizer

/**
 * Đợt 11: tin Telegram trên máy Sender là tin NHẮC LẠI, không phải giao
 * dịch mới.
 *
 * Lộc dùng Telegram để nhận tin ngay trên máy Sender; Telegram đăng
 * lại/gửi lại tin chưa đọc để nhắc, hoặc hàng đợi gửi lại làm trùng một
 * tin. Tin trùng đó không được cộng thêm giao dịch, không ghi inbox,
 * không forward lại — chỉ đọc lại (chuông/TTS) giao dịch cũ tương ứng.
 *
 * Khớp chính xác bằng mã nhắc ngắn suy từ eventId, gắn vào cuối mọi tin
 * Telegram gửi đi từ đợt 11. Tin cũ chưa có mã thì khớp dự phòng theo
 * số tiền + nội dung/ngân hàng trong cửa sổ 24 giờ, và chỉ khi khớp duy
 * nhất một giao dịch; mơ hồ hoặc không khớp thì bỏ qua lặng lẽ.
 */
object TelegramReminder {

    /** Các package Telegram phổ biến; thông báo từ đây không bao giờ là giao dịch ngân hàng. */
    val TELEGRAM_PACKAGES: Set<String> = setOf(
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "org.telegram.plus",
        "org.thunderdog.challegram",
        "nekox.messenger",
        "tw.nekomimi.nekogram"
    )

    fun isTelegramPackage(packageName: String): Boolean =
        packageName.trim().lowercase() in TELEGRAM_PACKAGES

    /** Cửa sổ khớp dự phòng cho tin cũ không có mã nhắc. */
    const val FALLBACK_WINDOW_MS: Long = 24L * 60 * 60 * 1000

    /** Khoảng cách tối thiểu giữa hai lần đọc nhắc cùng một giao dịch. */
    const val MIN_REPLAY_INTERVAL_MS: Long = 3L * 60 * 1000

    private val REF_CODE_REGEX = Regex("""BNB-[0-9A-F]{8}""")

    /**
     * Mã nhắc ổn định suy từ eventId: 8 ký tự hex đầu của SHA-256.
     * Không chứa thông tin giao dịch, không đổi theo khóa ghép đôi.
     */
    fun refCodeFor(eventId: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(eventId.trim().toByteArray(Charsets.UTF_8))
        val hex = digest.take(4).joinToString("") { "%02X".format(it) }
        return "BNB-$hex"
    }

    /** Dòng mã nhắc gắn cuối tin Telegram gửi đi. */
    fun refLineFor(eventId: String): String = "\n🔖 Mã nhắc: ${refCodeFor(eventId)}"

    fun extractRefCode(text: String): String? =
        REF_CODE_REGEX.find(text.uppercase())?.value

    data class Candidate(
        val eventId: String,
        val amountMinor: Long,
        val memo: String?,
        val bankLabel: String,
        val observedAt: Long
    )

    sealed class Decision {
        /** Đọc lại giao dịch cũ này; không cộng, không ghi, không forward. */
        data class Replay(val candidate: Candidate) : Decision()

        /** Bỏ qua lặng lẽ (không khớp/mơ hồ/giờ im lặng/đọc nhắc quá dày). */
        data class Suppress(val reason: String) : Decision()
    }

    /**
     * Khớp nội dung thông báo Telegram với một giao dịch đã có.
     * Trả null khi không khớp hoặc khớp mơ hồ (hơn một giao dịch).
     */
    fun match(text: String, candidates: List<Candidate>, nowMs: Long): Candidate? {
        // Đợt 28: tin test qua kênh thật mang [Test]/#Test (và tin mẫu
        // template cũ chứa "(test)") không phải nhắc giao dịch thật —
        // bỏ qua kể cả khi trùng số tiền/memo/mã nhắc của giao dịch
        // thật, không cộng và không đọc lại giao dịch thật.
        if (com.bridgenotibank.app.sim.TestChannelMessage.isLabeledTestText(text)) {
            return null
        }
        val refCode = extractRefCode(text)
        if (refCode != null) {
            val byRef = candidates.filter { refCodeFor(it.eventId) == refCode }
            return byRef.singleOrNull()
        }
        // Tin cũ chưa có mã nhắc: số tiền + nội dung/ngân hàng, trong
        // cửa sổ 24 giờ, khớp duy nhất mới đọc lại.
        val amounts = extractAmounts(text)
        if (amounts.isEmpty()) return null
        val normalizedText = normalize(text)
        val matches = candidates.filter { candidate ->
            candidate.amountMinor in amounts &&
                candidate.observedAt in (nowMs - FALLBACK_WINDOW_MS)..(nowMs + 60_000L) &&
                (memoContained(candidate.memo, normalizedText) ||
                    bankContained(candidate.bankLabel, normalizedText))
        }
        return matches.singleOrNull()
    }

    /**
     * Quyết định đọc nhắc: khớp duy nhất + không giờ im lặng + không
     * đọc nhắc quá dày cho cùng giao dịch. Lần nhắc đầu tiên luôn đọc
     * (trừ giờ im lặng); lần bị chặn vì quá dày không cập nhật mốc,
     * nên hết khoảng cách tối thiểu là đọc lại được.
     */
    fun decide(
        text: String,
        candidates: List<Candidate>,
        nowMs: Long,
        quietHours: Boolean,
        rateLimiter: ReminderRateLimiter
    ): Decision {
        val candidate = match(text, candidates, nowMs)
            ?: return Decision.Suppress("không khớp duy nhất giao dịch nào")
        if (quietHours) return Decision.Suppress("giờ im lặng Sender")
        if (!rateLimiter.tryAcquire(candidate.eventId, nowMs)) {
            return Decision.Suppress("đã đọc nhắc giao dịch này chưa lâu")
        }
        return Decision.Replay(candidate)
    }

    /**
     * Số tiền trong tin Telegram của bot: dạng "+500.000" hoặc
     * "500.000 đ". Chỉ lấy số có dấu + hoặc đơn vị tiền để tránh bắt
     * nhầm mã giao dịch/giờ trong tin.
     */
    internal fun extractAmounts(text: String): Set<Long> {
        val amounts = mutableSetOf<Long>()
        val signed = Regex("""\+\s*(\d{1,3}(?:[.,]\d{3})+|\d{4,})""")
        val withUnit = Regex("""(\d{1,3}(?:[.,]\d{3})+|\d{4,})\s*(?:đ|VND|VNĐ)""", RegexOption.IGNORE_CASE)
        for (regex in listOf(signed, withUnit)) {
            for (match in regex.findAll(text)) {
                val value = match.groupValues[1].replace(".", "").replace(",", "")
                    .toLongOrNull() ?: continue
                if (value > 0) amounts.add(value)
            }
        }
        return amounts
    }

    private fun memoContained(memo: String?, normalizedText: String): Boolean {
        val normalizedMemo = normalize(memo.orEmpty())
        // Memo quá ngắn/mặc định không đủ sức phân biệt giao dịch.
        if (normalizedMemo.length < 4) return false
        return normalizedText.contains(normalizedMemo)
    }

    private fun bankContained(bankLabel: String, normalizedText: String): Boolean {
        val normalizedBank = normalize(bankLabel)
        if (normalizedBank.length < 3) return false
        return normalizedText.contains(normalizedBank)
    }

    /** Hạ chữ thường, bỏ dấu tiếng Việt, gộp khoảng trắng để khớp memo. */
    internal fun normalize(text: String): String {
        val decomposed = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{Mn}+"), "")
            .replace('đ', 'd')
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}

/**
 * Chống đọc nhắc dồn dập khi Telegram đăng lại nhiều lần trong thời
 * gian ngắn. Trạng thái trong bộ nhớ tiến trình là đủ: service khởi
 * động lại thì lần nhắc đầu tiên đọc lại, đúng ý nhắc tin chưa đọc.
 */
class ReminderRateLimiter(
    private val minIntervalMs: Long = TelegramReminder.MIN_REPLAY_INTERVAL_MS
) {
    private val lastReplayAt = HashMap<String, Long>()

    @Synchronized
    fun tryAcquire(eventId: String, nowMs: Long): Boolean {
        val last = lastReplayAt[eventId]
        if (last != null && nowMs - last < minIntervalMs) return false
        lastReplayAt[eventId] = nowMs
        // Dọn mốc cũ để map không phình theo số giao dịch.
        if (lastReplayAt.size > 200) {
            lastReplayAt.entries.removeAll { nowMs - it.value >= minIntervalMs }
        }
        return true
    }
}
