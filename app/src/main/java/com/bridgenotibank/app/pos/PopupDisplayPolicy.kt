package com.bridgenotibank.app.pos

/**
 * Đợt 31: chính sách hiển thị popup giao dịch nổi, tách thuần để test.
 *
 * Các lỗi người dùng thật gặp trên popup cũ:
 * - Số tiền lớn (từ 10 chữ số) ở 24sp tràn/khó đọc trong khung popup
 *   hẹp; nay cỡ chữ giảm theo độ dài để luôn nằm một dòng.
 * - Rời app là snippet + badge giao dịch cũ hiện lại như tiền mới;
 *   nay chỉ giao dịch mới mới hiện snippet/badge "chưa xem".
 * - Chạm/kéo popup hủy hẹn tự đóng vĩnh viễn, popup kẹt trên màn
 *   hình; nay thả tay ra hẹn lại nếu popup đang trong chế độ tự đóng.
 * - Nhãn tin mẫu trên popup ghi cứng [DEMO] kể cả tin giả lập; nay
 *   nhãn theo đúng loại tin.
 */
object PopupDisplayPolicy {

    /** Số dòng tối đa của nội dung chuyển khoản trên popup. */
    const val MEMO_MAX_LINES = 4

    /** Cỡ chữ số tiền (sp) theo độ dài chuỗi đã định dạng. */
    fun amountTextSizeSp(formattedAmount: String): Float {
        val len = formattedAmount.trim().length
        return when {
            len <= 12 -> 28f
            len <= 15 -> 24f
            len <= 18 -> 21f
            else -> 18f
        }
    }

    /** Nhãn bề mặt theo loại tin; giao dịch thật không mang nhãn. */
    fun labelPrefix(isSimulation: Boolean, isTest: Boolean): String = when {
        isSimulation -> "[GIẢ LẬP] "
        isTest -> "[DEMO] "
        else -> ""
    }

    /** Snippet cạnh bubble chỉ hiện cho giao dịch vừa tới. */
    fun shouldShowSnippet(isNewTransaction: Boolean, amountMinor: Long): Boolean =
        isNewTransaction && amountMinor > 0L

    /**
     * Badge trên bubble: hiện khi có giao dịch chưa xem và popup
     * đang thu nhỏ; mở popup ra xem thì tắt.
     */
    fun shouldShowBadge(hasUnseenTransaction: Boolean, popupExpanded: Boolean): Boolean =
        hasUnseenTransaction && !popupExpanded

    /**
     * Sau khi người dùng chạm/kéo popup rồi thả tay: hẹn tự đóng lại
     * từ đầu nếu popup vốn đang hẹn tự đóng; popup mở tay (không hẹn)
     * thì giữ nguyên không tự đóng.
     */
    fun rearmDelayMs(autoCollapseArmed: Boolean, autoCollapseMs: Long): Long? =
        if (autoCollapseArmed && autoCollapseMs > 0L) autoCollapseMs else null

    /**
     * Bề rộng popup: 84% màn hình, tối đa [maxWidthPx], và không bao
     * giờ vượt màn hình trừ lề hai bên (màn nhỏ/xoay màn hình).
     */
    fun popupWidthPx(screenWidthPx: Int, maxWidthPx: Int, marginPx: Int): Int {
        val available = (screenWidthPx - marginPx * 2).coerceAtLeast(0)
        val preferred = (screenWidthPx * 0.84).toInt().coerceAtMost(maxWidthPx)
        return preferred.coerceAtMost(available).coerceAtLeast(0)
    }

    /** Mã giao dịch dài rút gọn để không đẩy vỡ dòng thời gian. */
    fun shortTxId(txId: String, maxLength: Int = 18): String {
        val id = txId.trim()
        if (id.length <= maxLength) return id
        val keep = (maxLength - 1).coerceAtLeast(1)
        return id.take(keep) + "…"
    }
}
