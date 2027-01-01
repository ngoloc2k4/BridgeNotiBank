package com.bridgenotibank.app.inbox

/**
 * Đợt 25: quyết định thuần khi một giao dịch tới máy nhận/POS.
 *
 * Trước đây persist inbox xong mới alert, crash giữa hai bước thì
 * replay bị coi Duplicate và mất chuông vĩnh viễn (at-most-once).
 * Nay dòng inbox có alerted_at: chỉ đánh dấu sau khi alert thật sự
 * phát (hoặc đã quyết định im lặng LATE/quiet-hours), replay của
 * dòng chưa alerted thì alert lại, dòng đã alerted mới là Duplicate.
 *
 * POS chỉ giữ 50 dòng: dòng đã alerted bị prune để lại tombstone
 * (dấu vết eventId đã thấy) để replay cũ không insert/thông báo lại.
 * Dòng chưa alerted bị prune KHÔNG tombstone: replay còn cơ hội
 * alert một lần, sau đó markAlerted ghi tombstone thay dòng đã mất.
 */
object InboxAlertPolicy {

    enum class ReplayDecision {
        /** Dòng mới insert: alert như thường. */
        ALERT_NEW,

        /** Dòng đã có nhưng chưa alerted (crash giữa persist và alert): alert lại. */
        RE_ALERT_UNALERTED,

        /** Dòng đã alerted: Duplicate im lặng như cũ. */
        DUPLICATE_ALERTED,

        /** Dòng đã bị prune nhưng còn tombstone: Duplicate im lặng. */
        DUPLICATE_TOMBSTONED,

        /** Không insert được mà cũng không thấy dòng/tombstone (race prune): Duplicate an toàn. */
        DUPLICATE_UNKNOWN
    }

    fun decide(
        isNew: Boolean,
        existingRowPresent: Boolean,
        existingAlertedAt: Long?,
        tombstoned: Boolean
    ): ReplayDecision = when {
        isNew -> ReplayDecision.ALERT_NEW
        existingRowPresent && existingAlertedAt == null ->
            ReplayDecision.RE_ALERT_UNALERTED
        existingRowPresent -> ReplayDecision.DUPLICATE_ALERTED
        tombstoned -> ReplayDecision.DUPLICATE_TOMBSTONED
        else -> ReplayDecision.DUPLICATE_UNKNOWN
    }

    fun isDuplicate(decision: ReplayDecision): Boolean =
        decision != ReplayDecision.ALERT_NEW &&
            decision != ReplayDecision.RE_ALERT_UNALERTED

    /**
     * Chỉ đánh dấu alerted khi ít nhất một kênh alert thật sự phát
     * (thông báo/chuông/TTS/banner). Mọi kênh cấu hình đều lỗi thì
     * để chưa alerted cho replay thử lại. Không kênh nào cấu hình
     * thì đánh dấu luôn, tránh replay alert vòng lặp vô ích.
     */
    fun shouldMarkAlerted(anyChannelSucceeded: Boolean, anyChannelConfigured: Boolean): Boolean =
        anyChannelSucceeded || !anyChannelConfigured
}

/** Đợt 25: trần tombstone để dấu vết eventId không phình vô hạn. */
object TombstonePolicy {
    /** Giữ tombstone 30 ngày như lịch sử inbox, tính từ lúc dòng bị prune. */
    const val RETENTION_MS: Long = 30L * 24L * 60L * 60L * 1000L

    /** Trần số tombstone mỗi máy nhận; vượt thì xóa cũ nhất. */
    const val MAX_PER_RECIPIENT: Int = 5000

    fun cutoffMs(nowMs: Long): Long = nowMs - RETENTION_MS

    /** Số tombstone thừa cần xóa để về trần, 0 nếu chưa vượt. */
    fun excessCount(count: Int, maxPerRecipient: Int = MAX_PER_RECIPIENT): Int =
        if (maxPerRecipient <= 0) 0 else (count - maxPerRecipient).coerceAtLeast(0)
}
