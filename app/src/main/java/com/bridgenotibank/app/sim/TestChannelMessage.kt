package com.bridgenotibank.app.sim

import java.util.UUID

/**
 * Đợt 28: tin test gửi qua kênh thật (ntfy/Telegram) để kiểm chứng
 * đường truyền đầu-cuối, theo bổ sung của Lộc 02/01/2027: "Đường
 * demo cũng ra ntfy/telegram được và thêm hastag #Test, [Test] để
 * còn kiểm chứng được nữa".
 *
 * Mọi tin test ra kênh thật bắt buộc mang đủ ba dấu hiệu:
 * - "[Test]" ở đầu nội dung hiển thị,
 * - hashtag "#Test" (Telegram tìm/lọc được),
 * - cờ test trong dữ liệu (payload ntfy mã hóa có "test": true và
 *   eventId tiền tố TEST-) để máy nhận nhận diện bằng dữ liệu,
 *   không chỉ bằng chữ hiển thị.
 *
 * Tin thật không bao giờ mang các dấu hiệu này: đường giao dịch
 * thật không dùng builder này, memo ngân hàng chứa "#Test" cũng
 * không làm tin thật thành tin test vì máy nhận chỉ xét cờ/eventId.
 */
object TestChannelMessage {

    const val LABEL = "[Test]"
    const val HASHTAG = "#Test"
    const val TEST_EVENT_PREFIX = "TEST-"

    fun newTestEventId(): String =
        TEST_EVENT_PREFIX + UUID.randomUUID().toString().take(12).uppercase()

    /** Nội dung hiển thị của tin test: [Test] ở đầu, #Test ở cuối. */
    fun labeledMemo(memo: String): String {
        val clean = memo.trim()
            .removePrefix(LABEL).trim()
            .removeSuffix(HASHTAG).trim()
        return if (clean.isEmpty()) "$LABEL Kiểm tra đường truyền $HASHTAG"
        else "$LABEL $clean $HASHTAG"
    }

    /**
     * Các trường payload ntfy của tin test (mã hóa trước khi gửi như
     * tin thật). Máy nhận xét [isTestPayload] trên các trường này.
     */
    data class NtfyPayloadFields(
        val eventId: String,
        val bank: String,
        val amountMinor: Long,
        val memo: String,
        val txId: String,
        val test: Boolean,
        val label: String,
        val hashtag: String
    )

    fun ntfyPayload(
        bankLabel: String,
        amountMinor: Long,
        memo: String,
        eventId: String = newTestEventId()
    ): NtfyPayloadFields = NtfyPayloadFields(
        eventId = eventId,
        bank = bankLabel,
        amountMinor = amountMinor,
        memo = labeledMemo(memo),
        txId = "TEST-CONNECTED-OK",
        test = true,
        label = LABEL,
        hashtag = HASHTAG
    )

    /** Máy nhận: tin có phải tin test theo dữ liệu payload không. */
    fun isTestPayload(eventId: String, testFlag: Boolean): Boolean =
        testFlag || eventId.startsWith(TEST_EVENT_PREFIX)

    /**
     * Text Telegram của tin test. Không gắn mã nhắc BNB- của giao
     * dịch thật; [com.bridgenotibank.app.sender.TelegramReminder]
     * nhận diện [Test]/#Test và bỏ qua, không đọc lại giao dịch thật.
     */
    fun telegramText(
        bankLabel: String,
        amountFormatted: String,
        memo: String,
        timeFormatted: String
    ): String = buildString {
        append("$LABEL 🧪 Kiểm tra đường truyền Telegram\n")
        append("+$amountFormatted từ $bankLabel\n")
        append("Nội dung: ${labeledMemo(memo)}\n")
        append("Thời gian: $timeFormatted\n")
        append(HASHTAG)
    }

    /** Text hiển thị có mang dấu hiệu tin test không. */
    fun isLabeledTestText(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("[test]") || lower.contains("#test") ||
            lower.contains("(test)")
    }
}
