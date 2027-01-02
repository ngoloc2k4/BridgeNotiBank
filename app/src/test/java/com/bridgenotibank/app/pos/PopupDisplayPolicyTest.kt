package com.bridgenotibank.app.pos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Đợt 31: chính sách hiển thị popup giao dịch nổi. */
class PopupDisplayPolicyTest {

    @Test
    fun `so tien cang dai chu cang nho de nam mot dong`() {
        assertEquals(28f, PopupDisplayPolicy.amountTextSizeSp("+500.000 VND"))
        assertEquals(24f, PopupDisplayPolicy.amountTextSizeSp("+50.000.000 VND"))
        assertEquals(21f, PopupDisplayPolicy.amountTextSizeSp("+1.234.567.890 VND"))
        assertEquals(18f, PopupDisplayPolicy.amountTextSizeSp("[GIẢ LẬP] +123.456.789.012 VND"))
        // Không bao giờ tăng cỡ khi chuỗi dài thêm.
        var previous = Float.MAX_VALUE
        for (len in 1..30) {
            val size = PopupDisplayPolicy.amountTextSizeSp("+".repeat(len))
            assertTrue(size <= previous)
            previous = size
        }
    }

    @Test
    fun `nhan dung loai tin giao dich that khong nhan`() {
        assertEquals("[GIẢ LẬP] ", PopupDisplayPolicy.labelPrefix(isSimulation = true, isTest = true))
        assertEquals("[DEMO] ", PopupDisplayPolicy.labelPrefix(isSimulation = false, isTest = true))
        assertEquals("", PopupDisplayPolicy.labelPrefix(isSimulation = false, isTest = false))
    }

    @Test
    fun `snippet chi hien cho giao dich vua toi`() {
        assertTrue(PopupDisplayPolicy.shouldShowSnippet(isNewTransaction = true, amountMinor = 500_000L))
        // Rời app hiện bubble thụ động: không báo lại tiền cũ.
        assertFalse(PopupDisplayPolicy.shouldShowSnippet(isNewTransaction = false, amountMinor = 500_000L))
        assertFalse(PopupDisplayPolicy.shouldShowSnippet(isNewTransaction = true, amountMinor = 0L))
    }

    @Test
    fun `badge chi khi chua xem va popup dang thu nho`() {
        assertTrue(PopupDisplayPolicy.shouldShowBadge(hasUnseenTransaction = true, popupExpanded = false))
        assertFalse(PopupDisplayPolicy.shouldShowBadge(hasUnseenTransaction = true, popupExpanded = true))
        assertFalse(PopupDisplayPolicy.shouldShowBadge(hasUnseenTransaction = false, popupExpanded = false))
    }

    @Test
    fun `tha tay hen lai tu dong chi khi dang hen`() {
        assertEquals(5_000L, PopupDisplayPolicy.rearmDelayMs(autoCollapseArmed = true, autoCollapseMs = 5_000L))
        // Popup mở tay không tự đóng sau khi chạm/kéo.
        assertNull(PopupDisplayPolicy.rearmDelayMs(autoCollapseArmed = false, autoCollapseMs = 0L))
        assertNull(PopupDisplayPolicy.rearmDelayMs(autoCollapseArmed = true, autoCollapseMs = 0L))
    }

    @Test
    fun `be rong popup khong vuot man hinh nho`() {
        // Màn 320dp (px giả định tỉ lệ 1): 84% = 268, trừ lề còn 296.
        assertEquals(268, PopupDisplayPolicy.popupWidthPx(320, maxWidthPx = 340, marginPx = 12))
        // Màn rất hẹp: không vượt màn trừ lề hai bên.
        assertTrue(PopupDisplayPolicy.popupWidthPx(200, maxWidthPx = 340, marginPx = 12) <= 176)
        // Màn lớn: trần 340.
        assertEquals(340, PopupDisplayPolicy.popupWidthPx(1080, maxWidthPx = 340, marginPx = 12))
        assertEquals(0, PopupDisplayPolicy.popupWidthPx(0, maxWidthPx = 340, marginPx = 12))
    }

    @Test
    fun `ma giao dich dai rut gon ma ngan giu nguyen`() {
        assertEquals("NT-abc123", PopupDisplayPolicy.shortTxId("NT-abc123"))
        val shortened = PopupDisplayPolicy.shortTxId("NT-0123456789abcdef0123456789")
        assertEquals(18, shortened.length)
        assertTrue(shortened.endsWith("…"))
        assertEquals("---", PopupDisplayPolicy.shortTxId("  ---  "))
    }
}
