package com.bridgenotibank.app.sender

import org.junit.Assert.assertTrue
import org.junit.Test

/** Đợt 13: thông báo nhắc lại của mọi app trên Sender bị chặn im lặng. */
class ReminderNotificationGateTest {

    private val postTime = 1_700_000_000_000L

    private fun signals(
        category: String? = "msg",
        isGroupSummary: Boolean = false,
        onlyAlertOnce: Boolean = false,
        title: String = "MB Bank",
        text: String = "TK 123 +500,000 VND chuyen tien",
        whenMs: Long = postTime,
        sameKeySameContentSeen: Boolean = false
    ) = ReminderNotificationGate.Signals(
        category = category,
        isGroupSummary = isGroupSummary,
        onlyAlertOnce = onlyAlertOnce,
        title = title,
        text = text,
        whenMs = whenMs,
        postTimeMs = postTime,
        sameKeySameContentSeen = sameKeySameContentSeen
    )

    private fun assertBlocked(verdict: ReminderNotificationGate.Verdict) =
        assertTrue(verdict is ReminderNotificationGate.Verdict.Block)

    private fun assertPass(verdict: ReminderNotificationGate.Verdict) =
        assertTrue(verdict is ReminderNotificationGate.Verdict.Pass)

    @Test
    fun `category reminder bi chan`() {
        assertBlocked(
            ReminderNotificationGate.selfDeclaredReminder(signals(category = "reminder"))
        )
    }

    @Test
    fun `tom tat nhom bi chan`() {
        assertBlocked(
            ReminderNotificationGate.selfDeclaredReminder(signals(isGroupSummary = true))
        )
    }

    @Test
    fun `tieu de nhac lai chua doc bi chan`() {
        assertBlocked(
            ReminderNotificationGate.selfDeclaredReminder(
                signals(title = "Nhắc lại: thông báo chưa đọc")
            )
        )
        assertBlocked(
            ReminderNotificationGate.selfDeclaredReminder(
                signals(title = "MB Bank", text = "Reminder: +500,000 VND")
            )
        )
    }

    @Test
    fun `cung key dang lai noi dung y het bi chan`() {
        assertBlocked(
            ReminderNotificationGate.evidenceReminder(
                signals(sameKeySameContentSeen = true), matchesProcessed = false
            )
        )
    }

    @Test
    fun `gio goc cu va khop giao dich da xu ly bi chan`() {
        assertBlocked(
            ReminderNotificationGate.evidenceReminder(
                signals(whenMs = postTime - 30 * 60_000L), matchesProcessed = true
            )
        )
        assertBlocked(
            ReminderNotificationGate.evidenceReminder(
                signals(onlyAlertOnce = true, whenMs = postTime - 2 * 60_000L),
                matchesProcessed = true
            )
        )
    }

    @Test
    fun `giao dich that moi cung tien van qua`() {
        // Cùng tiền, khớp nội dung cũ nhưng giờ gốc mới: giao dịch thật
        // lặp lại hợp lệ, không bằng chứng nhắc lại.
        assertPass(ReminderNotificationGate.selfDeclaredReminder(signals()))
        assertPass(
            ReminderNotificationGate.evidenceReminder(signals(), matchesProcessed = true)
        )
    }

    @Test
    fun `hai giao dich that sat nhau deu qua`() {
        assertPass(
            ReminderNotificationGate.evidenceReminder(
                signals(whenMs = postTime - 5_000L), matchesProcessed = true
            )
        )
        assertPass(
            ReminderNotificationGate.evidenceReminder(
                signals(onlyAlertOnce = true, whenMs = postTime - 5_000L),
                matchesProcessed = true
            )
        )
    }

    @Test
    fun `gio goc cu nhung khong khop giao dich nao thi khong chan`() {
        // Giao hàng chậm của giao dịch chưa từng xử lý: không nuốt.
        assertPass(
            ReminderNotificationGate.evidenceReminder(
                signals(whenMs = postTime - 60 * 60_000L), matchesProcessed = false
            )
        )
    }

    @Test
    fun `seen notifications nhan dien dang lai y het`() {
        val seen = ReminderNotificationGate.SeenNotifications(maxEntries = 2)
        assertTrue(!seen.hasSeen("key1", "hash-a"))
        seen.remember("key1", "hash-a")
        assertTrue(seen.hasSeen("key1", "hash-a"))
        // Cùng key nhưng nội dung đổi: không phải đăng lại y hệt.
        assertTrue(!seen.hasSeen("key1", "hash-b"))
    }

    // Đợt 22: kiểm tra không ghi nhớ — lần đầu lỗi trước claim thì
    // re-post cùng key/nội dung không bị coi là đã thấy (đường hồi
    // phục còn mở); chỉ sau khi remember (claim xong) mới chặn.
    @Test
    fun `kiem tra khong ghi nho de con duong hoi phuc repost`() {
        val seen = ReminderNotificationGate.SeenNotifications()
        assertTrue(!seen.hasSeen("key1", "hash-a"))
        // Lỗi trước claim: không remember -> re-post vẫn chưa thấy.
        assertTrue(!seen.hasSeen("key1", "hash-a"))
        seen.remember("key1", "hash-a")
        assertTrue(seen.hasSeen("key1", "hash-a"))
    }
}
