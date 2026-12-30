package com.bridgenotibank.app.sync

/**
 * Đợt 4: WakeLock của stream ntfy không giữ vô hạn. Mỗi lần acquire có
 * timeout; hoạt động stream/keepalive gia hạn lại. Nếu stream chết lặng,
 * WakeLock tự hết hạn thay vì giữ CPU thức mãi.
 */
object WakeLockPolicy {
    const val TIMEOUT_MS: Long = 3 * 60 * 1000L
    const val RENEW_AFTER_MS: Long = 60 * 1000L

    fun shouldRenew(lastRenewMs: Long, nowMs: Long): Boolean =
        lastRenewMs <= 0L || nowMs - lastRenewMs >= RENEW_AFTER_MS
}
