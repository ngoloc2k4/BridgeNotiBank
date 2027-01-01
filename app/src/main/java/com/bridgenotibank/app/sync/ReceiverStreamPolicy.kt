package com.bridgenotibank.app.sync

/**
 * Logic thuần đợt 14 cho stream nhận ntfy, tách khỏi Android để test được:
 * - Dead-letter: tin giải mã được nhưng xử lý cứ ném exception thì không
 *   được chặn đầu hàng đợi mãi; đếm lần thử theo msg.id, quá ngưỡng thì
 *   tiến cursor + báo dead-letter hiển thị được.
 * - Cursor gắn topic: cursor của kênh cũ không được dùng cho kênh mới
 *   sau khi ghép lại (since của topic này vô nghĩa trên topic khác).
 * - Generation: callback của stream cũ không được xử lý tin/ghi cursor
 *   sau khi stream đã bị thay thế (đổi topic/key/server/mode).
 */
object ReceiverStreamPolicy {

    /** Số lần xử lý thất bại tối đa cho một tin trước khi dead-letter. */
    const val MAX_PROCESSING_ATTEMPTS = 3

    /** Giữ tối đa bấy nhiêu bộ đếm trong prefs, tránh phình vô hạn. */
    const val MAX_TRACKED_FAILURES = 20

    /**
     * Ghi nhận một lần thất bại của [msgId] vào bảng đếm đã serialize.
     * Trả về (bảng mới đã serialize, số lần thất bại của tin này).
     * Định dạng: "id:count;id:count" — id ntfy không chứa ':' hay ';'.
     */
    fun recordFailure(serialized: String, msgId: String): Pair<String, Int> {
        if (msgId.isBlank()) return serialized to 0
        val counts = parseFailures(serialized).toMutableMap()
        val attempts = (counts[msgId] ?: 0) + 1
        // Đưa tin vừa lỗi lên cuối để khi cắt bớt, tin cũ nhất bị loại trước.
        counts.remove(msgId)
        counts[msgId] = attempts
        while (counts.size > MAX_TRACKED_FAILURES) {
            counts.remove(counts.keys.first())
        }
        return serializeFailures(counts) to attempts
    }

    /** Xóa bộ đếm của [msgId] sau khi xử lý thành công hoặc dead-letter. */
    fun clearFailure(serialized: String, msgId: String): String {
        if (msgId.isBlank()) return serialized
        val counts = parseFailures(serialized).toMutableMap()
        if (counts.remove(msgId) == null) return serialized
        return serializeFailures(counts)
    }

    fun shouldDeadLetter(attempts: Int): Boolean = attempts >= MAX_PROCESSING_ATTEMPTS

    fun parseFailures(serialized: String): Map<String, Int> {
        if (serialized.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, Int>()
        for (part in serialized.split(';')) {
            val sep = part.lastIndexOf(':')
            if (sep <= 0) continue
            val id = part.substring(0, sep).trim()
            val count = part.substring(sep + 1).trim().toIntOrNull() ?: continue
            if (id.isNotBlank() && count > 0) out[id] = count
        }
        return out
    }

    private fun serializeFailures(counts: Map<String, Int>): String =
        counts.entries.joinToString(";") { "${it.key}:${it.value}" }

    /**
     * Cursor chỉ dùng được khi nó thuộc về [currentTopic]. Topic đã lưu
     * rỗng = cursor từ bản cũ trước đợt 14 (chưa gắn topic): chấp nhận
     * dùng tiếp cho topic hiện tại để nâng cấp không lỡ/trùng tin; lần
     * tiến cursor đầu tiên sẽ gắn topic vào. Ghép lại kênh mới luôn xóa
     * cursor từ trước nên không có đường cursor cũ lọt sang kênh mới.
     */
    fun cursorForTopic(storedTopic: String, storedCursor: String, currentTopic: String): String? {
        if (storedCursor.isBlank() || currentTopic.isBlank()) return null
        if (storedTopic.isNotBlank() && storedTopic != currentTopic) return null
        return storedCursor
    }

    /** Callback còn thuộc stream đang sống hay đã bị thay thế/dừng. */
    fun isStreamCurrent(
        capturedGeneration: Int,
        currentGeneration: Int,
        isRunning: Boolean,
        modeAcceptsMessages: Boolean
    ): Boolean = isRunning && modeAcceptsMessages && capturedGeneration == currentGeneration
}

/**
 * Đợt 15 (mục 5): máy nhận sai giờ >5 phút thì mọi giao dịch bị
 * LATE_EVENT câm lặng vì tuổi tin tính theo đồng hồ máy nhận. Ước lượng
 * lệch đồng hồ (offset = giờ máy nhận - giờ server) CHỈ từ sự kiện
 * open/keepalive của ntfy — hai sự kiện này mang giờ server hiện tại.
 * Tuyệt đối không ước lượng từ tin giao dịch: tin replay cũ mang giờ
 * server lúc gửi, lấy nó làm mốc sẽ biến tin cũ thành tin mới và chuông
 * lại. Với offset từ open/keepalive, tin cũ replay vẫn cũ theo giờ
 * server nên vẫn LATE như cũ, còn tin mới trên máy lệch giờ được phân
 * loại đúng.
 */
object ServerClockPolicy {

    /** Lệch quá mức này coi như mẫu giờ hỏng, bỏ qua không áp dụng. */
    const val MAX_PLAUSIBLE_OFFSET_MS: Long = 30L * 24 * 60 * 60 * 1000

    /** Giờ server trước mốc này coi như hỏng (1970/mặc định), bỏ qua. */
    const val MIN_SERVER_TIME_MS: Long = 1_577_836_800_000L // 2020-01-01 UTC

    /**
     * Offset từ một sự kiện open/keepalive: [serverTimeMs] là msg.time
     * của server (đã đổi ra ms), [localNowMs] là đồng hồ máy nhận lúc
     * nhận sự kiện. Trả null nếu mẫu không đáng tin.
     */
    fun offsetFromServerEvent(serverTimeMs: Long, localNowMs: Long): Long? {
        if (serverTimeMs < MIN_SERVER_TIME_MS) return null
        val offset = localNowMs - serverTimeMs
        if (kotlin.math.abs(offset) > MAX_PLAUSIBLE_OFFSET_MS) return null
        return offset
    }

    /** Chỉ open/keepalive mới được dùng làm mẫu giờ server. */
    fun isClockSampleEvent(event: String): Boolean =
        event == "open" || event == "keepalive"

    /** Giờ hiện tại theo server ước lượng từ đồng hồ máy nhận + offset. */
    fun correctedNowMs(localNowMs: Long, offsetMs: Long?): Long =
        if (offsetMs == null) localNowMs else localNowMs - offsetMs

    /**
     * Tin có muộn quá [cutoffMs] không, tính theo giờ server đã sửa
     * lệch. Chưa có mẫu offset (chưa nhận open/keepalive) thì giữ hành
     * vi cũ theo đồng hồ máy nhận.
     */
    fun isLateEvent(
        observedAtMs: Long,
        localNowMs: Long,
        offsetMs: Long?,
        cutoffMs: Long
    ): Boolean = correctedNowMs(localNowMs, offsetMs) - observedAtMs > cutoffMs
}

/**
 * Đợt 15 (mục 6): đổi mạng không phải chờ backoff 2-30s mới nối lại, và
 * onAvailable đầu tiên lúc đăng ký callback không được giết stream vừa
 * nối. Logic thuần: chỉ ngắt stream khi mạng mặc định thật sự đổi sang
 * mạng khác; ngắt chủ động vì đổi mạng thì nối lại ngay, reset backoff.
 */
object NetworkReconnectPolicy {

    const val INITIAL_BACKOFF_MS: Long = 2_000L
    const val MAX_BACKOFF_MS: Long = 30_000L

    /**
     * [lastNetworkKey] null = chưa biết mạng nào (callback đầu tiên sau
     * khi đăng ký chỉ báo mạng hiện tại, không phải đổi mạng) -> không
     * ngắt. Cùng một mạng báo lại -> không ngắt. Khác mạng -> ngắt để
     * nối lại trên mạng mới.
     */
    fun shouldDisconnectOnAvailable(lastNetworkKey: String?, newNetworkKey: String): Boolean =
        lastNetworkKey != null && lastNetworkKey != newNetworkKey

    /**
     * Sau khi stream kết thúc: trả (thời gian chờ trước khi nối lại,
     * backoff cho lần sau). Ngắt chủ động vì đổi mạng -> chờ 0, reset
     * backoff; lỗi thật -> chờ backoff hiện tại rồi nhân đôi có trần.
     */
    fun reconnectDelay(intentionalDisconnect: Boolean, currentBackoffMs: Long): Pair<Long, Long> =
        if (intentionalDisconnect) {
            0L to INITIAL_BACKOFF_MS
        } else {
            currentBackoffMs to (currentBackoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
}

/**
 * Đợt 24: giải mã thất bại không được im lặng. Trước đây tin decrypt
 * fail (khóa lệch sau ghép lại/thu hồi, khóa lưu hỏng) bị tiến cursor
 * qua lặng lẽ: mọi giao dịch thật mất không chuông, không dấu vết nào
 * trên máy nhận ngoài log. Nay cảnh báo hiển thị được (im lặng, không
 * chuông) nhưng throttle để replay/topic lạ không thành lũ thông báo.
 * Cursor vẫn tiến qua tin hỏng để không poison replay.
 */
object DecryptFailurePolicy {

    /** Khóa AES-256 hợp lệ đúng 32 byte; Base64Compat.decode không ném
     *  lỗi với chuỗi rác nên phải kiểm độ dài tường minh lúc start. */
    const val AES_256_KEY_BYTES = 32

    fun isValidKey(keyBytes: ByteArray): Boolean = keyBytes.size == AES_256_KEY_BYTES

    /** Tối đa một cảnh báo mỗi 10 phút cho chuỗi decrypt fail liên tục. */
    const val WARN_INTERVAL_MS: Long = 10 * 60 * 1000L

    fun shouldWarn(lastWarnMs: Long, nowMs: Long): Boolean =
        lastWarnMs <= 0L || nowMs - lastWarnMs >= WARN_INTERVAL_MS
}
