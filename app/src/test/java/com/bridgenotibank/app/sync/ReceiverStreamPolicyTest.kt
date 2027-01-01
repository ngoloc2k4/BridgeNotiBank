package com.bridgenotibank.app.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReceiverStreamPolicyTest {

    @Test
    fun `dead letter sau 3 lan that bai cung mot tin`() {
        var stored = ""
        var attempts = 0
        repeat(2) {
            val (next, count) = ReceiverStreamPolicy.recordFailure(stored, "msg-1")
            stored = next
            attempts = count
            assertFalse(ReceiverStreamPolicy.shouldDeadLetter(attempts))
        }
        val (next, count) = ReceiverStreamPolicy.recordFailure(stored, "msg-1")
        stored = next
        attempts = count
        assertEquals(3, attempts)
        assertTrue(ReceiverStreamPolicy.shouldDeadLetter(attempts))
        // Dead-letter xong xóa bộ đếm, tin sau không bị dính số cũ.
        assertEquals("", ReceiverStreamPolicy.clearFailure(stored, "msg-1"))
    }

    @Test
    fun `dem rieng tung tin va thanh cong thi xoa dem`() {
        var stored = ""
        stored = ReceiverStreamPolicy.recordFailure(stored, "a").first
        stored = ReceiverStreamPolicy.recordFailure(stored, "b").first
        val (next, attemptsA) = ReceiverStreamPolicy.recordFailure(stored, "a")
        stored = next
        assertEquals(2, attemptsA)
        stored = ReceiverStreamPolicy.clearFailure(stored, "a")
        assertEquals(mapOf("b" to 1), ReceiverStreamPolicy.parseFailures(stored))
    }

    @Test
    fun `bang dem bi gioi han va du lieu hong bi bo qua`() {
        var stored = "hong;::x;ok:2"
        assertEquals(mapOf("ok" to 2), ReceiverStreamPolicy.parseFailures(stored))
        repeat(ReceiverStreamPolicy.MAX_TRACKED_FAILURES + 5) { i ->
            stored = ReceiverStreamPolicy.recordFailure(stored, "m$i").first
        }
        assertEquals(
            ReceiverStreamPolicy.MAX_TRACKED_FAILURES,
            ReceiverStreamPolicy.parseFailures(stored).size
        )
        // Tin mới nhất vẫn còn trong bảng sau khi cắt bớt.
        val last = "m${ReceiverStreamPolicy.MAX_TRACKED_FAILURES + 4}"
        assertEquals(1, ReceiverStreamPolicy.parseFailures(stored)[last])
    }

    @Test
    fun `msg id rong khong dem`() {
        val (stored, attempts) = ReceiverStreamPolicy.recordFailure("a:1", "")
        assertEquals("a:1", stored)
        assertEquals(0, attempts)
    }

    @Test
    fun `cursor chi dung cho dung topic`() {
        assertEquals(
            "cur1",
            ReceiverStreamPolicy.cursorForTopic("topic-a", "cur1", "topic-a")
        )
        // Ghép lại kênh mới: cursor kênh cũ không được dùng.
        assertNull(ReceiverStreamPolicy.cursorForTopic("topic-a", "cur1", "topic-b"))
        assertNull(ReceiverStreamPolicy.cursorForTopic("topic-a", "", "topic-a"))
        assertNull(ReceiverStreamPolicy.cursorForTopic("topic-a", "cur1", ""))
    }

    @Test
    fun `cursor ban cu chua gan topic van dung duoc khi nang cap`() {
        assertEquals(
            "cur-cu",
            ReceiverStreamPolicy.cursorForTopic("", "cur-cu", "topic-a")
        )
    }

    @Test
    fun `callback stream cu hoac sai mode bi chan`() {
        assertTrue(ReceiverStreamPolicy.isStreamCurrent(5, 5, true, true))
        assertFalse(ReceiverStreamPolicy.isStreamCurrent(4, 5, true, true))
        assertFalse(ReceiverStreamPolicy.isStreamCurrent(5, 5, false, true))
        assertFalse(ReceiverStreamPolicy.isStreamCurrent(5, 5, true, false))
    }
}
