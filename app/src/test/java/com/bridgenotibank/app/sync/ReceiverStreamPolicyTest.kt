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

    // Đợt 15 mục 5: lệch đồng hồ máy nhận.
    @Test
    fun `may nhan nhanh hon server 10 phut tin moi khong bi late`() {
        val serverNow = 1_800_000_000_000L
        val localNow = serverNow + 10 * 60_000L
        val offset = ServerClockPolicy.offsetFromServerEvent(serverNow, localNow)
        assertEquals(10 * 60_000L, offset)
        // Tin mới (server vừa gửi): theo đồng hồ máy nhận thì tuổi 10
        // phút -> LATE câm lặng; sửa lệch thì tuổi ~0, chuông bình thường.
        assertFalse(
            ServerClockPolicy.isLateEvent(serverNow, localNow, offset, 5 * 60_000L)
        )
        assertTrue(
            ServerClockPolicy.isLateEvent(serverNow, localNow, null, 5 * 60_000L)
        )
    }

    @Test
    fun `may nhan cham hon server va replay tin cu van late`() {
        val serverNow = 1_800_000_000_000L
        val localNow = serverNow - 10 * 60_000L
        val offset = ServerClockPolicy.offsetFromServerEvent(serverNow, localNow)
        assertEquals(-10 * 60_000L, offset)
        // Replay tin cũ 1 giờ: vẫn LATE theo giờ server, không chuông lại.
        assertTrue(
            ServerClockPolicy.isLateEvent(
                serverNow - 60 * 60_000L, localNow, offset, 5 * 60_000L
            )
        )
        // Tin mới trên máy chậm giờ: không late.
        assertFalse(
            ServerClockPolicy.isLateEvent(serverNow, localNow, offset, 5 * 60_000L)
        )
    }

    @Test
    fun `chi open keepalive lam mau gio va mau hong bi bo qua`() {
        assertTrue(ServerClockPolicy.isClockSampleEvent("open"))
        assertTrue(ServerClockPolicy.isClockSampleEvent("keepalive"))
        assertFalse(ServerClockPolicy.isClockSampleEvent("message"))
        assertNull(ServerClockPolicy.offsetFromServerEvent(0L, 1_800_000_000_000L))
        assertNull(
            ServerClockPolicy.offsetFromServerEvent(
                1_800_000_000_000L,
                1_800_000_000_000L + ServerClockPolicy.MAX_PLAUSIBLE_OFFSET_MS + 1
            )
        )
    }

    // Đợt 15 mục 6: đổi mạng reconnect ngay.
    @Test
    fun `onAvailable dau tien khong giet stream doi mang moi ngat`() {
        assertFalse(NetworkReconnectPolicy.shouldDisconnectOnAvailable(null, "wifi"))
        assertFalse(NetworkReconnectPolicy.shouldDisconnectOnAvailable("wifi", "wifi"))
        assertTrue(NetworkReconnectPolicy.shouldDisconnectOnAvailable("wifi", "4g"))
    }

    @Test
    fun `ngat chu dong reconnect ngay loi that moi backoff`() {
        assertEquals(
            0L to NetworkReconnectPolicy.INITIAL_BACKOFF_MS,
            NetworkReconnectPolicy.reconnectDelay(true, 30_000L)
        )
        assertEquals(2_000L to 4_000L, NetworkReconnectPolicy.reconnectDelay(false, 2_000L))
        assertEquals(
            30_000L to 30_000L,
            NetworkReconnectPolicy.reconnectDelay(false, 30_000L)
        )
    }


    // Đợt 24: khóa phải đúng 32 byte, cảnh báo decrypt fail throttle.
    @Test
    fun `khoa aes256 dung 32 byte moi hop le`() {
        assertTrue(DecryptFailurePolicy.isValidKey(ByteArray(32)))
        assertFalse(DecryptFailurePolicy.isValidKey(ByteArray(0)))
        assertFalse(DecryptFailurePolicy.isValidKey(ByteArray(16)))
        assertFalse(DecryptFailurePolicy.isValidKey(ByteArray(33)))
    }

    @Test
    fun `canh bao decrypt fail throttle 10 phut`() {
        assertTrue(DecryptFailurePolicy.shouldWarn(0L, 1_000L))
        assertFalse(
            DecryptFailurePolicy.shouldWarn(1_000L, 1_000L + DecryptFailurePolicy.WARN_INTERVAL_MS - 1)
        )
        assertTrue(
            DecryptFailurePolicy.shouldWarn(1_000L, 1_000L + DecryptFailurePolicy.WARN_INTERVAL_MS)
        )
    }
}
