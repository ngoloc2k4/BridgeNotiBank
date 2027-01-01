package com.bridgenotibank.app.inbox

/**
 * Đợt 18: tin mẫu gửi thử/ghép nối có eventId tiền tố `TEST-` (đã có
 * sẵn trên dây từ trước). Máy nhận vẫn chuông/TTS để test đường truyền,
 * nhưng phải ghi như demo để không cộng vào tổng tiền thật của POS/
 * Receiver — trước đây senderId "SENDER-NTFY" làm tin mẫu 10–50k tính
 * như tiền về thật.
 */
object TestEventPolicy {
    const val TEST_PREFIX = "TEST-"
    const val DEMO_SENDER_ID = "DEMO-STATION"
    const val REAL_SENDER_ID = "SENDER-NTFY"

    fun isTestEvent(eventId: String): Boolean = eventId.startsWith(TEST_PREFIX)

    fun senderIdFor(eventId: String): String =
        if (isTestEvent(eventId)) DEMO_SENDER_ID else REAL_SENDER_ID
}
