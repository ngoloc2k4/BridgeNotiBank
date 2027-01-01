package com.bridgenotibank.app.pos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Đợt 9: shared view chỉ được gán sau addView thành công; addView lỗi
 * thì chạy nhánh reset/fallback, không để lại view ma.
 */
class PosOverlayAttachTest {

    @Test
    fun `onAttached runs only after add succeeds`() {
        val order = mutableListOf<String>()
        val attached = OverlayAttach.tryAttach(
            add = { order.add("add") },
            onAttached = { order.add("attached") },
            onFailed = { order.add("failed") }
        )
        assertTrue(attached)
        assertEquals(listOf("add", "attached"), order)
    }

    @Test
    fun `add failure runs onFailed and never onAttached`() {
        var sharedView: String? = "view-cũ"
        var fallbackPosted = false
        val attached = OverlayAttach.tryAttach(
            add = { throw IllegalStateException("addView lỗi giả lập") },
            onAttached = { sharedView = "view-mới" },
            onFailed = {
                sharedView = null
                fallbackPosted = true
            }
        )
        assertFalse(attached)
        assertEquals(null, sharedView)
        assertTrue(fallbackPosted)
    }
}
