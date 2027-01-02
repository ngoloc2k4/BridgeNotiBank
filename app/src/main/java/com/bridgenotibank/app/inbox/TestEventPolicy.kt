package com.bridgenotibank.app.inbox

import com.bridgenotibank.app.sim.SimulationPolicy

/**
 * Đợt 18: tin mẫu gửi thử/ghép nối có eventId tiền tố `TEST-` (đã có
 * sẵn trên dây từ trước). Máy nhận vẫn chuông/TTS để test đường truyền,
 * nhưng phải ghi như demo để không cộng vào tổng tiền thật của POS/
 * Receiver — trước đây senderId "SENDER-NTFY" làm tin mẫu 10–50k tính
 * như tiền về thật.
 *
 * Đợt 27: khu vực test giả lập (SIM-) dùng chung định nghĩa "không
 * phải dữ liệu thật" này ở mọi lớp lọc, để một dấu hiệu giả lập lọt
 * tới bất kỳ bề mặt thật nào cũng bị loại. Giả lập mới không ghi vào
 * bảng thật nữa (chỉ bộ nhớ phiên test); các dấu hiệu ở đây còn để
 * nhận diện và dọn dòng mẫu cũ của các bản trước.
 */
object TestEventPolicy {
    const val TEST_PREFIX = "TEST-"
    const val DEMO_SENDER_ID = "DEMO-STATION"
    const val DEMO_PACKAGE = "com.bank.demo"
    const val REAL_SENDER_ID = "SENDER-NTFY"

    fun isTestEvent(eventId: String): Boolean =
        eventId.startsWith(TEST_PREFIX) || SimulationPolicy.isSimulationId(eventId)

    /** Dòng không phải dữ liệu thật theo bất kỳ dấu hiệu nào. */
    fun isTestRow(eventId: String, senderId: String, sourcePackage: String): Boolean =
        isTestEvent(eventId) ||
            senderId == DEMO_SENDER_ID ||
            senderId == SimulationPolicy.SIM_SENDER_ID ||
            sourcePackage == DEMO_PACKAGE ||
            sourcePackage == SimulationPolicy.SIM_PACKAGE

    fun senderIdFor(eventId: String): String =
        if (isTestEvent(eventId)) DEMO_SENDER_ID else REAL_SENDER_ID
}
