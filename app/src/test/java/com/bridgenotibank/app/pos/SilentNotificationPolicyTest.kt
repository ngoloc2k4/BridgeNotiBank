package com.bridgenotibank.app.pos

import org.junit.Assert.assertEquals
import org.junit.Test

/** Đợt 24: gộp thông báo im lặng + kẹp tọa độ overlay. */
class SilentNotificationPolicyTest {

    @Test
    fun `dem tin im lang trong cung chuoi`() {
        assertEquals(1, SilentNotificationPolicy.nextCount(0, 0L, 1_000L))
        assertEquals(2, SilentNotificationPolicy.nextCount(1, 1_000L, 2_000L))
        assertEquals(6, SilentNotificationPolicy.nextCount(5, 1_000L, 60_000L))
    }

    @Test
    fun `chuoi cach qua mot gio thi dem lai`() {
        val gap = SilentNotificationPolicy.RESET_GAP_MS
        assertEquals(3, SilentNotificationPolicy.nextCount(2, 1_000L, 1_000L + gap))
        assertEquals(1, SilentNotificationPolicy.nextCount(2, 1_000L, 1_001L + gap))
    }

    @Test
    fun `tieu de tom tat theo so luong`() {
        assertEquals(
            "Giao dịch đến trễ / giờ yên lặng",
            SilentNotificationPolicy.summaryTitle(1)
        )
        assertEquals(
            "12 giao dịch đến trễ / giờ yên lặng",
            SilentNotificationPolicy.summaryTitle(12)
        )
    }

    @Test
    fun `kep toa do overlay trong man hinh`() {
        assertEquals(0, OverlayClampPolicy.clamp(-50, 800))
        assertEquals(800, OverlayClampPolicy.clamp(1_500, 800))
        assertEquals(300, OverlayClampPolicy.clamp(300, 800))
        // View lớn hơn màn hình: max âm -> 0, không ném lỗi coerceIn.
        assertEquals(0, OverlayClampPolicy.clamp(300, -10))
    }
}
