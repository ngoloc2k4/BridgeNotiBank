package com.bridgenotibank.app.receiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Đợt 9: hàng đợi TTS chờ có cap 3 câu + TTL 60s, bỏ câu cũ nhất. */
class TtsPendingQueueTest {

    @Test
    fun `cap keeps newest three and drops oldest`() {
        val queue = TtsPendingQueue()
        for (i in 1..5) {
            queue.offer("câu $i", useAlarmStream = false, nowMs = i * 1_000L)
        }
        assertEquals(3, queue.size())
        val drained = queue.drain(nowMs = 5_000L)
        assertEquals(listOf("câu 3", "câu 4", "câu 5"), drained.map { it.text })
        assertEquals(0, queue.size())
    }

    @Test
    fun `drain drops entries older than ttl`() {
        val queue = TtsPendingQueue()
        queue.offer("cũ", useAlarmStream = false, nowMs = 0L)
        queue.offer("mới", useAlarmStream = true, nowMs = 50_000L)
        // Tại 61s: câu đầu tuổi 61s > TTL 60s bị bỏ, câu sau tuổi 11s giữ.
        val drained = queue.drain(nowMs = 61_000L)
        assertEquals(1, drained.size)
        assertEquals("mới", drained[0].text)
        assertTrue(drained[0].useAlarmStream)
    }

    @Test
    fun `entry exactly at ttl is kept`() {
        val queue = TtsPendingQueue()
        queue.offer("vừa hạn", useAlarmStream = false, nowMs = 0L)
        assertEquals(1, queue.drain(nowMs = TtsPendingQueue.TTL_MS).size)
    }

    @Test
    fun `clear empties queue`() {
        val queue = TtsPendingQueue()
        queue.offer("x", useAlarmStream = false, nowMs = 0L)
        queue.clear()
        assertEquals(0, queue.size())
        assertTrue(queue.drain(nowMs = 0L).isEmpty())
    }
}
