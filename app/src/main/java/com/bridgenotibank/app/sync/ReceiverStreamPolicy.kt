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
