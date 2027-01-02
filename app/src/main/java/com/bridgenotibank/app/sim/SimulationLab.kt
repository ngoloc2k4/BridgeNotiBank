package com.bridgenotibank.app.sim

import com.bridgenotibank.app.inbox.InboxEvent
import com.bridgenotibank.app.sender.BankNotificationParser
import com.bridgenotibank.app.sender.OtpGate
import java.util.UUID

/**
 * Đợt 27: khu vực test giả lập cách ly tuyệt đối với dữ liệu thật
 * (yêu cầu của Lộc 02/01/2027: "có cả khu vực test giả lập đi check
 * kĩ đi giúp, mà cần phải cách ly với cái data thật ra").
 *
 * Nguyên tắc cách ly — giả lập KHÔNG chạm bất kỳ kho dữ liệu thật nào:
 * - Không ghi bảng inbox/lịch sử thật, không vào tổng hôm nay/tổng ca.
 * - Không vào hàng đợi gửi (delivery_queue), không gửi ntfy/Telegram,
 *   không chạm thiết bị đã ghép.
 * - Không ghi khóa chống trùng thật (SenderDedupe): giả lập một giao
 *   dịch giống hệt giao dịch thật sắp tới không làm giao dịch thật bị
 *   chặn là trùng; giao dịch thật cũng không chặn giả lập.
 * - Không đổi cursor replay, tombstone, cấu hình, trạng thái ghép đôi.
 * - Dữ liệu giả lập chỉ sống trong bộ nhớ phiên test
 *   ([SimulationSessionStore]); xóa sạch hoặc thoát app là hết, không
 *   để lại trạng thái nào làm app thật chạy khác đi. Lỗi/crash giữa
 *   chừng cũng không để lại dữ liệu nửa vời trong bảng thật vì không
 *   hề ghi vào bảng thật.
 *
 * Thứ duy nhất giả lập dùng chung với đường thật là bề mặt báo tại máy
 * này (chuông/TTS/thông báo/banner) để test được cảm giác thật, luôn
 * gắn nhãn [GIẢ LẬP] và tôn trọng giờ yên lặng thật khi phát tiếng.
 */
object SimulationPolicy {
    const val SIM_PREFIX = "SIM-"
    const val SIM_SENDER_ID = "SIM-STATION"
    const val SIM_PACKAGE = "com.bank.simulation"
    const val LABEL = "[GIẢ LẬP]"

    /** Trần số tiền giả lập: đủ lớn để test, chặn nhập tràn số. */
    const val MAX_SIM_AMOUNT_MINOR = 999_999_999_999L

    fun isSimulationId(eventId: String): Boolean = eventId.startsWith(SIM_PREFIX)

    fun isSimulationEvent(eventId: String, senderId: String, sourcePackage: String): Boolean =
        isSimulationId(eventId) || senderId == SIM_SENDER_ID || sourcePackage == SIM_PACKAGE

    fun newSimulationId(): String =
        SIM_PREFIX + UUID.randomUUID().toString().take(12).uppercase()

    /** Số tiền giả lập hợp lệ: dương và không vượt trần. */
    fun validAmount(amountMinor: Long): Boolean =
        amountMinor in 1..MAX_SIM_AMOUNT_MINOR
}

enum class SimulationScenario {
    /** Giao dịch tiền về mẫu: báo như thật tại máy này. */
    CREDIT,

    /** Đăng lại đúng giao dịch giả lập trước: phải bị nhận diện trùng, không báo lại. */
    DUPLICATE_REPOST,

    /** Thông báo nhắc lại: im lặng hoàn toàn, không báo, không cộng gì. */
    REMINDER,

    /** Giao dịch thứ hai liên tiếp (khóa riêng): báo tiếp như giao dịch mới. */
    SECOND_CREDIT,

    /** Tin mẫu kết nối nhận tại máy này (không gửi qua mạng). */
    LOCAL_RECEIVER_SAMPLE,

    /** Tin test gửi qua kênh thật theo lựa chọn rõ ràng ([Test] #Test). */
    CHANNEL_TEST
}

data class SimulationEvent(
    val simId: String,
    /** Khóa chống trùng TRONG phiên giả lập; không liên quan dedupe thật. */
    val simKey: String,
    val scenario: SimulationScenario,
    val bankLabel: String,
    val amountMinor: Long,
    val memo: String,
    val createdAtMs: Long,
    /** true nếu đã phát báo tại máy; false nếu bị chặn (trùng/nhắc lại/giờ yên lặng). */
    val alerted: Boolean,
    val note: String
) {
    /**
     * Bản InboxEvent CHỈ để mượn bề mặt hiển thị (thông báo/banner).
     * Không bao giờ được persist: sender/package/eventId đều mang dấu
     * giả lập để mọi lớp lọc dữ liệu thật nhận diện được nếu lỡ lọt.
     */
    fun toDisplayEvent(): InboxEvent = InboxEvent(
        recipientId = "SIM-LOCAL",
        eventId = simId,
        serverSequence = createdAtMs,
        senderId = SimulationPolicy.SIM_SENDER_ID,
        sourcePackage = SimulationPolicy.SIM_PACKAGE,
        bankLabel = bankLabel,
        amountMinor = amountMinor,
        accountMasked = "GIẢ LẬP",
        memo = memo,
        observedAt = createdAtMs,
        acceptedAt = createdAtMs,
        persistedAt = createdAtMs,
        alertedAt = if (alerted) createdAtMs else null
    )
}

sealed class SimulationOutcome {
    /** Đã ghi vào phiên giả lập; [event] cho biết có phát báo hay bị chặn. */
    data class Recorded(val event: SimulationEvent) : SimulationOutcome()

    /** Đăng lại trùng khóa giả lập: không ghi thêm, không báo lại. */
    data class DuplicateBlocked(val existing: SimulationEvent) : SimulationOutcome()

    /** Đầu vào không hợp lệ (số tiền), không ghi gì cả. */
    data class Invalid(val reason: String) : SimulationOutcome()
}

/**
 * Kho dữ liệu giả lập trong bộ nhớ phiên test. Không SQLite, không
 * SharedPreferences, không file: thoát app là mất sạch, nút xóa là
 * sạch ngay. Trần [MAX_EVENTS] dòng để phiên test dài không phình.
 */
class SimulationSessionStore(private val maxEvents: Int = MAX_EVENTS) {

    private val events = ArrayDeque<SimulationEvent>()

    @Synchronized
    fun record(event: SimulationEvent): SimulationOutcome {
        if (!SimulationPolicy.validAmount(event.amountMinor)) {
            return SimulationOutcome.Invalid("Số tiền giả lập phải từ 1 đến ${SimulationPolicy.MAX_SIM_AMOUNT_MINOR} đồng.")
        }
        // Chống trùng chỉ xét trong phiên giả lập và chỉ với giao dịch
        // đã báo: đăng lại cùng khóa thì chặn, khóa mới thì qua.
        val existing = events.firstOrNull { it.simKey == event.simKey && it.alerted }
        if (existing != null && event.scenario in DEDUPE_SCENARIOS) {
            return SimulationOutcome.DuplicateBlocked(existing)
        }
        events.addFirst(event)
        while (events.size > maxEvents) events.removeLast()
        return SimulationOutcome.Recorded(event)
    }

    @Synchronized
    fun list(): List<SimulationEvent> = events.toList()

    @Synchronized
    fun latestAlertedCredit(): SimulationEvent? =
        events.firstOrNull { it.alerted }

    @Synchronized
    fun clear(): Int {
        val count = events.size
        events.clear()
        return count
    }

    @Synchronized
    fun size(): Int = events.size

    companion object {
        const val MAX_EVENTS = 50

        /** Kịch bản đăng lại cùng khóa phải bị chặn báo lần hai. */
        private val DEDUPE_SCENARIOS = setOf(
            SimulationScenario.DUPLICATE_REPOST,
            SimulationScenario.LOCAL_RECEIVER_SAMPLE
        )

        /** Phiên giả lập dùng chung toàn app, chỉ trong bộ nhớ tiến trình. */
        val shared = SimulationSessionStore()
    }
}

/**
 * Giả lập parser: dán text thông báo ngân hàng, xem app thật sẽ hiểu
 * thế nào. Đi qua đúng [OtpGate] rồi [BankNotificationParser] như
 * listener thật, nhưng chỉ đọc — không ghi raw_notifications, không
 * claim dedupe, không enqueue, không lưu gì.
 */
object SimulationParserCheck {

    sealed class Verdict {
        data class Credit(
            val amountMinor: Long,
            val bankLabel: String,
            val memo: String,
            val txId: String
        ) : Verdict()

        /** Bị cổng OTP/bảo mật chặn trước khi parse, như đường thật. */
        data class BlockedByOtpGate(val reason: String) : Verdict()

        /** Qua cổng OTP nhưng parser không nhận diện là tiền về. */
        data class Ignored(val reason: String) : Verdict()
    }

    fun evaluate(
        text: String,
        packageName: String = "com.mbmobile",
        customConfig: com.bridgenotibank.app.storage.CustomAppRegexConfig? = null
    ): Verdict {
        val content = text.trim()
        if (content.isEmpty()) {
            return Verdict.Ignored("Chưa dán nội dung thông báo.")
        }
        val gate = OtpGate.evaluate(content)
        if (gate is OtpGate.Verdict.Rejected) {
            return Verdict.BlockedByOtpGate(
                "App sẽ CHẶN ở cổng OTP/bảo mật (${gate.reason}): không lưu, không gửi, không chuông."
            )
        }
        val parsed = BankNotificationParser.parseNotification(
            packageName = packageName,
            title = "",
            text = content,
            bigText = content,
            customConfig = customConfig
        ) ?: return Verdict.Ignored(
            "App sẽ BỎ QUA: không nhận diện là tiền về rõ ràng " +
                "(tiền ra, khuyến mãi/duyệt vay, số dư, hoặc thiếu dấu hiệu tiền vào)."
        )
        return Verdict.Credit(
            amountMinor = parsed.amountMinor,
            bankLabel = parsed.bankLabel,
            memo = parsed.memo,
            txId = parsed.txId
        )
    }
}
