package com.bridgenotibank.app.sender

/**
 * Đợt 13: thông báo NHẮC LẠI của mọi app trên máy Sender.
 *
 * Lộc chốt: không chỉ Telegram — app nào đăng lại/nhắc lại thông báo
 * cũ (nhắc tin chưa đọc, cập nhật cùng nội dung, tóm tắt nhóm) thì
 * không được gửi đi (không forward ntfy/Telegram, không ghi giao dịch
 * mới, không cộng) và không báo chuông/TTS. Riêng tin Telegram khớp
 * mã nhắc vẫn đọc lại giao dịch cũ theo đợt 11, xử lý trước cổng này.
 *
 * Chỉ chặn khi đủ bằng chứng là nhắc lại:
 * 1. Tự khai: category reminder, thông báo tóm tắt nhóm
 *    (FLAG_GROUP_SUMMARY), hoặc tiêu đề/mở đầu nội dung nói rõ
 *    "nhắc lại / chưa đọc / reminder / unread".
 * 2. Cùng sbn.key đăng lại với nội dung y hệt đã thấy trong tiến trình.
 * 3. Mốc giờ gốc của thông báo (notification.when) cũ hơn hẳn lúc đăng
 *    lại VÀ nội dung khớp một giao dịch đã xử lý — dấu hiệu kinh điển
 *    của thông báo nhắc lại giữ giờ cũ.
 * 4. FLAG_ONLY_ALERT_ONCE kèm khớp giao dịch đã xử lý và (cùng key
 *    hoặc giờ gốc cũ).
 *
 * Giao dịch thật mới — kể cả cùng số tiền, cùng ngân hàng, sát nhau,
 * nội dung giống hệt sau cửa sổ chống trùng — không bị cổng này chặn
 * vì không có bằng chứng nhắc lại; chống trùng 3 lớp vẫn xử lý như cũ.
 * Thuần Kotlin + tín hiệu truyền vào để test không cần Android.
 */
object ReminderNotificationGate {

    /** Giờ gốc cũ hơn lúc đăng lại quá mốc này mới tính là bằng chứng. */
    const val STALE_WHEN_MS: Long = 5L * 60 * 1000

    /** Giờ gốc cũ nhẹ, chỉ dùng khi kèm FLAG_ONLY_ALERT_ONCE + khớp cũ. */
    const val SLIGHTLY_STALE_WHEN_MS: Long = 60_000L

    data class Signals(
        val category: String?,
        val isGroupSummary: Boolean,
        val onlyAlertOnce: Boolean,
        val title: String,
        val text: String,
        /** notification.when: mốc giờ gốc app gắn cho thông báo. */
        val whenMs: Long,
        /** sbn.postTime: lúc thông báo được đăng (lại). */
        val postTimeMs: Long,
        /** Cùng sbn.key + nội dung y hệt đã thấy trước đó trong tiến trình. */
        val sameKeySameContentSeen: Boolean
    )

    sealed class Verdict {
        data object Pass : Verdict()
        data class Block(val reason: String) : Verdict()
    }

    private val REMINDER_TITLE_PHRASES = listOf(
        "nhac lai", "nhac nho", "tin chua doc", "thong bao chua doc",
        "chua doc", "reminder", "unread"
    )

    /** Bằng chứng tự khai là nhắc lại; kiểm tra trước khi parse. */
    fun selfDeclaredReminder(signals: Signals): Verdict {
        if (signals.category.equals("reminder", ignoreCase = true)) {
            return Verdict.Block("category reminder")
        }
        if (signals.isGroupSummary) {
            return Verdict.Block("thông báo tóm tắt nhóm")
        }
        val normalizedTitle = TelegramReminder.normalize(signals.title)
        if (REMINDER_TITLE_PHRASES.any { normalizedTitle.contains(it) }) {
            return Verdict.Block("tiêu đề nói rõ nhắc lại/chưa đọc")
        }
        // Mở đầu nội dung kiểu "Nhắc lại: ..." / "Reminder: ...".
        val normalizedTextStart = TelegramReminder.normalize(signals.text).take(40)
        if (REMINDER_TITLE_PHRASES.any {
                normalizedTextStart.startsWith(it) || normalizedTextStart.startsWith("$it:")
            }
        ) {
            return Verdict.Block("nội dung mở đầu bằng nhắc lại")
        }
        return Verdict.Pass
    }

    /**
     * Bằng chứng nhắc lại sau khi parse: cần khớp một giao dịch đã xử lý
     * ([matchesProcessed]) kèm dấu hiệu đăng lại, hoặc cùng key/nội dung
     * đã thấy. Không khớp giao dịch cũ thì không chặn ở đây.
     */
    fun evidenceReminder(signals: Signals, matchesProcessed: Boolean): Verdict {
        if (signals.sameKeySameContentSeen) {
            return Verdict.Block("cùng key đăng lại nội dung y hệt")
        }
        if (!matchesProcessed) return Verdict.Pass
        val whenAgeMs = signals.postTimeMs - signals.whenMs
        if (signals.whenMs > 0 && whenAgeMs > STALE_WHEN_MS) {
            return Verdict.Block("giờ gốc cũ hơn lúc đăng lại và khớp giao dịch đã xử lý")
        }
        if (signals.onlyAlertOnce && signals.whenMs > 0 && whenAgeMs > SLIGHTLY_STALE_WHEN_MS) {
            return Verdict.Block("only-alert-once, giờ gốc cũ, khớp giao dịch đã xử lý")
        }
        return Verdict.Pass
    }

    /**
     * Nhớ các (key, vân tay nội dung) đã thấy để nhận diện đăng lại y
     * hệt trong cùng tiến trình. Có trần để không phình bộ nhớ.
     */
    class SeenNotifications(private val maxEntries: Int = 300) {
        private val seen = LinkedHashMap<String, String>()

        /**
         * Đợt 22: chỉ KIỂM TRA, không ghi nhớ. Trước đây checkAndRemember
         * ghi nhớ ngay khi thông báo tới, trước OTP gate/parse/claim —
         * lần đầu lỗi trước claim (đọc máy ghép lỗi, claim ném lỗi DB)
         * thì đường hồi phục "ngân hàng re-post xử lý lại" bị chính
         * bằng chứng cùng-key chặn, giao dịch mất hẳn. Nay listener chỉ
         * [remember] sau khi claim xong (New/Duplicate); parse fail/OTP
         * reject/lỗi trước claim không ghi nhớ nên re-post còn cơ hội.
         */
        @Synchronized
        fun hasSeen(key: String, contentFingerprint: String): Boolean =
            seen[key] == contentFingerprint

        /** Ghi nhớ (key, nội dung) đã xử lý xong để nhận diện đăng lại. */
        @Synchronized
        fun remember(key: String, contentFingerprint: String) {
            seen[key] = contentFingerprint
            while (seen.size > maxEntries) {
                seen.remove(seen.keys.first())
            }
        }
    }
}
