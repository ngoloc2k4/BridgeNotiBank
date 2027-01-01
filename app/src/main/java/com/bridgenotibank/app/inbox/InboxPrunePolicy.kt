package com.bridgenotibank.app.inbox

/** Đợt 4: lịch sử inbox giữ 30 ngày, prune tối đa 1 lần/ngày. */
object InboxPrunePolicy {
    const val RETENTION_MS: Long = 30L * 24L * 60L * 60L * 1000L
    const val INTERVAL_MS: Long = 24L * 60L * 60L * 1000L

    /**
     * Đợt 17: khoảng nhảy đồng hồ tường tối đa còn tin được giữa hai
     * lần prune. Nhảy xa hơn (NTP sai, người dùng chỉnh giờ, máy POS
     * pin RTC chết rồi hồi) thì cutoff chỉ tiến tối đa ngần này tính
     * từ lần prune trước, thay vì xóa sạch lịch sử theo giờ sai trong
     * một lần. Giờ đúng lại thì lần prune sau xóa tiếp bình thường;
     * giờ sai bền thì chỉ chậm một chu kỳ, không mất dữ liệu oan.
     */
    const val MAX_TRUSTED_GAP_MS: Long = 45L * 24L * 60L * 60L * 1000L

    fun isDue(lastPruneMs: Long, nowMs: Long): Boolean =
        lastPruneMs <= 0L || nowMs - lastPruneMs >= INTERVAL_MS

    fun cutoffMs(nowMs: Long): Long = nowMs - RETENTION_MS

    /** "Bây giờ" đã chặn nhảy giờ, dùng để tính cutoff prune. */
    fun trustedNowMs(lastPruneMs: Long, nowMs: Long): Long = when {
        lastPruneMs <= 0L -> nowMs
        nowMs <= lastPruneMs -> lastPruneMs
        nowMs - lastPruneMs > MAX_TRUSTED_GAP_MS -> lastPruneMs + MAX_TRUSTED_GAP_MS
        else -> nowMs
    }

    fun cutoffMs(lastPruneMs: Long, nowMs: Long): Long =
        trustedNowMs(lastPruneMs, nowMs) - RETENTION_MS
}
