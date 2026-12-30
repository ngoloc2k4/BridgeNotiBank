package com.bridgenotibank.app.inbox

/** Đợt 4: lịch sử inbox giữ 30 ngày, prune tối đa 1 lần/ngày. */
object InboxPrunePolicy {
    const val RETENTION_MS: Long = 30L * 24L * 60L * 60L * 1000L
    const val INTERVAL_MS: Long = 24L * 60L * 60L * 1000L

    fun isDue(lastPruneMs: Long, nowMs: Long): Boolean =
        lastPruneMs <= 0L || nowMs - lastPruneMs >= INTERVAL_MS

    fun cutoffMs(nowMs: Long): Long = nowMs - RETENTION_MS
}
