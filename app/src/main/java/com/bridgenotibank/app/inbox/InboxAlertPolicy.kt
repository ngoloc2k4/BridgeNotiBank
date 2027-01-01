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

    /** Tin tới kịp nếu lần persist đầu không muộn quá cutoff tin muộn. */
    const val TIMELY_ARRIVAL_MAX_MS: Long = 5 * 60 * 1000L

    /**
     * Đợt 26: trần tuổi cho alert lại dòng chưa alerted. Tin tới kịp
     * nhưng crash/mọi kênh alert lỗi thì replay/sweep trong 30 phút
     * vẫn chuông; quá trần thì im lặng như tin muộn thật, tránh
     * chuông giao dịch cũ bất ngờ.
     */
    const val RE_ALERT_MAX_AGE_MS: Long = 30 * 60 * 1000L

    /**
     * Đợt 26: dòng chưa alerted này có đáng alert lại không — nó đã
     * tới kịp lúc đầu ([persistedAtMs] - [observedAtMs] nhỏ, kể cả
     * âm do lệch đồng hồ máy gửi) và chưa quá già tính tới
     * [lateCheckNowMs]. Tin tới muộn thật (persisted cách observed
     * xa) không được miễn cutoff tin muộn.
     */
    fun isTimelyReAlert(
        decision: ReplayDecision,
        observedAtMs: Long,
        persistedAtMs: Long,
        lateCheckNowMs: Long
    ): Boolean {
        if (decision != ReplayDecision.RE_ALERT_UNALERTED) return false
        if (persistedAtMs - observedAtMs > TIMELY_ARRIVAL_MAX_MS) return false
        return lateCheckNowMs - observedAtMs <= RE_ALERT_MAX_AGE_MS
    }
}

/**
 * Đợt 26: sweep dòng alerted_at IS NULL. Trước đây mọi kênh alert
 * lỗi (hoặc crash) thì cursor vẫn tiến và không ai thử lại — tiền
 * về mất chuông vĩnh viễn dù dòng còn đó. Nay service quét định kỳ
 * (start/reconnect/throttle) các dòng chưa alerted gần đây và cho
 * coordinator xử lý lại đúng một lần thành công (markAlerted chặn
 * chuông đôi). Trần số lượng + cửa sổ tuổi tránh chuông lũ; dòng
 * quá già vẫn được đưa qua coordinator để quyết định im lặng +
 * đánh dấu, không nằm unalerted mãi.
 */
object UnalertedSweepPolicy {
    /** Chỉ quét dòng persist trong 24 giờ gần nhất. */
    const val WINDOW_MS: Long = 24L * 60L * 60L * 1000L

    /** Tối đa số dòng mỗi lượt quét, mới nhất trước. */
    const val MAX_PER_SWEEP: Int = 10

    /** Giãn cách tối thiểu giữa hai lượt quét trong một process. */
    const val MIN_INTERVAL_MS: Long = 60 * 1000L

    fun shouldSweep(lastSweepMs: Long, nowMs: Long): Boolean =
        lastSweepMs <= 0L || nowMs - lastSweepMs >= MIN_INTERVAL_MS

    /**
     * Quét và xử lý lại các dòng chưa alerted qua [process] (thường
     * là coordinator.processEvent với dòng đã lưu). Lỗi một dòng
     * không chặn các dòng sau. Trả số dòng đã đưa qua xử lý.
     */
    fun sweep(
        repo: InboxRepository,
        nowMs: Long,
        process: (InboxEvent) -> Unit
    ): Int {
        val rows = runCatching {
            repo.getUnalertedEvents(nowMs - WINDOW_MS, MAX_PER_SWEEP)
        }.getOrDefault(emptyList())
        var processed = 0
        for (row in rows) {
            runCatching { process(row) }
                .onSuccess { processed++ }
        }
        return processed
    }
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
