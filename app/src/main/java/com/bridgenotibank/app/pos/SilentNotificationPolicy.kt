package com.bridgenotibank.app.pos

/**
 * Đợt 24: gộp thông báo im lặng (tin muộn/giờ yên lặng) thành một
 * thông báo tóm tắt duy nhất. Trước đây mỗi tin replay cũ/giờ yên
 * lặng post một thông báo riêng: reconnect replay hàng chục tin là
 * lũ thông báo trong khay. Nay một notifId cố định, đếm số tin và
 * hiện tin mới nhất; lịch sử đầy đủ vẫn trong app.
 */
object SilentNotificationPolicy {

    /** notifId cố định của thông báo tóm tắt im lặng. */
    const val SUMMARY_NOTIFICATION_ID: Int = 7_790

    /** Chuỗi tin im lặng cách nhau quá lâu thì đếm lại từ đầu. */
    const val RESET_GAP_MS: Long = 60 * 60 * 1000L

    /** Số đếm mới sau một tin im lặng nữa. */
    fun nextCount(previousCount: Int, lastSilentMs: Long, nowMs: Long): Int = when {
        previousCount <= 0 || lastSilentMs <= 0L -> 1
        nowMs - lastSilentMs > RESET_GAP_MS -> 1
        else -> previousCount + 1
    }

    fun summaryTitle(count: Int): String =
        if (count <= 1) {
            "Giao dịch đến trễ / giờ yên lặng"
        } else {
            "$count giao dịch đến trễ / giờ yên lặng"
        }
}

/**
 * Đợt 24: kẹp tọa độ overlay trong màn hình. Kéo bubble/popup ra
 * ngoài mép hoặc xoay màn hình (tọa độ lưu từ chiều ngang) làm cửa
 * sổ nổi nằm ngoài màn hình, không chạm được nữa.
 */
object OverlayClampPolicy {

    /** Kẹp [value] vào [0, max]; max âm (view lớn hơn màn hình) -> 0. */
    fun clamp(value: Int, max: Int): Int =
        if (max <= 0) 0 else value.coerceIn(0, max)
}
