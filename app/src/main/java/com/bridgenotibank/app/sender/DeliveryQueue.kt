package com.bridgenotibank.app.sender

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.bridgenotibank.app.storage.BridgeDatabaseHelper

/**
 * Đợt 2: hàng đợi giao hàng ở sender cho 2 kênh ntfy + Telegram.
 *
 * Mỗi giao dịch x kênh một dòng trong bảng `delivery_queue`. Listener chỉ
 * persist + enqueue, không bắn trực tiếp nữa; [DeliveryWorker] flush các
 * dòng đến hạn. Một lịch retry duy nhất do app tính (xem [DeliveryRetryPolicy]),
 * WorkManager chỉ đóng vai hẹn giờ — không dùng backoff của WorkManager để
 * tránh lệch hai lịch như outbox Worker cũ.
 *
 * Đợt 5: ntfy fan-out theo từng thiết bị — mỗi máy đã ghép một dòng riêng
 * (deviceId phân biệt, topic/khóa riêng của máy đó), cộng 1 dòng Telegram
 * (deviceId = ''). Một máy lỗi/thu hồi không chặn máy khác; retry/FAILED
 * tính riêng từng dòng như đợt 2.
 */
enum class DeliveryChannel { NTFY, TELEGRAM }

enum class DeliveryStatus { PENDING, SENT, FAILED }

data class DeliveryItem(
    val eventId: String,
    val channel: DeliveryChannel,
    /** Máy nhận của dòng ntfy (đợt 5); Telegram và dòng cũ để ''. */
    val deviceId: String = "",
    val status: DeliveryStatus = DeliveryStatus.PENDING,
    val attempts: Int = 0,
    val nextAttemptAt: Long = 0L,
    val createdAt: Long,
    val lastError: String? = null,
    // Payload đủ để gửi lại mà không cần đọc lại inbox.
    val bankLabel: String,
    val amountMinor: Long,
    val memo: String?,
    val txId: String,
    val timestampMs: Long,
    val sourcePackage: String
)

sealed class DeliveryResult {
    object Success : DeliveryResult()
    /** Lỗi tạm thời (mạng, 5xx, 429): thử lại theo lịch. */
    data class Retryable(val error: String, val retryAfterMs: Long? = null) : DeliveryResult()
    /** Lỗi cấu hình vĩnh viễn: FAILED ngay, không retry. */
    data class Permanent(val error: String) : DeliveryResult()
}

/** Gửi một dòng hàng đợi qua kênh tương ứng. Fake được trong test. */
fun interface ChannelSender {
    fun send(item: DeliveryItem): DeliveryResult
}

object DeliveryRetryPolicy {
    /** Cửa sổ retry tối đa tính từ lúc tạo giao dịch (online-first). */
    const val WINDOW_MS: Long = 30L * 60_000L

    /** Giãn cách sau lần thử thất bại thứ 1, 2, 3... (attempts đã tăng). */
    private val DELAYS_MS = longArrayOf(
        30_000L,        // sau lần 1: 30s
        60_000L,        // sau lần 2: 1m
        2 * 60_000L,    // sau lần 3: 2m
        4 * 60_000L,    // sau lần 4: 4m
        8 * 60_000L,    // sau lần 5: 8m
        15 * 60_000L    // từ lần 6: 15m (vẫn bị chặn bởi cửa sổ 30m)
    )

    fun delayAfterAttempt(attempts: Int): Long =
        DELAYS_MS[(attempts - 1).coerceIn(0, DELAYS_MS.lastIndex)]

    fun deadline(createdAt: Long): Long = createdAt + WINDOW_MS

    /**
     * Thời điểm thử lại tiếp theo, hoặc null nếu vượt cửa sổ 30 phút
     * (khi đó dòng chuyển FAILED). [retryAfterMs] (Telegram 429) thắng
     * lịch mặc định nếu dài hơn.
     */
    fun nextAttemptAt(item: DeliveryItem, nowMs: Long, retryAfterMs: Long? = null): Long? {
        val deadline = deadline(item.createdAt)
        // >= chứ không >: thử đúng ở deadline mà fail thì FAILED, hẹn
        // tiếp về chính deadline sẽ thành vòng lặp thử lại vô hạn.
        if (nowMs >= deadline) return null
        // Đợt 12: lịch mặc định 30s/1m/2m/4m/8m/15m cộng dồn tới phút
        // 15,5 rồi hẹn tiếp phút 30,5 — trước đây vượt deadline nên dòng
        // FAILED ngay ở phút ~15,5, cửa sổ "30 phút" thực tế chỉ còn nửa.
        // Nay kẹp lần hẹn mặc định về đúng deadline để còn một lần thử
        // cuối ở phút 30. Riêng retryAfterMs (Telegram 429) là lệnh của
        // server: hẹn sớm hơn chỉ ăn 429 tiếp, nên nếu server bắt chờ
        // quá deadline thì FAILED như cũ, không kẹp.
        val serverEarliest = nowMs + (retryAfterMs ?: 0L)
        if (serverEarliest > deadline) return null
        val delay = maxOf(delayAfterAttempt(item.attempts), retryAfterMs ?: 0L)
        return minOf(nowMs + delay, deadline)
    }

    fun isExpired(item: DeliveryItem, nowMs: Long): Boolean = nowMs > deadline(item.createdAt)

    /** Phân loại mã HTTP thành retry được hay vĩnh viễn, theo kênh. */
    fun classifyHttp(channel: DeliveryChannel, httpCode: Int, error: String, retryAfterMs: Long? = null): DeliveryResult {
        if (httpCode in 200..299) return DeliveryResult.Success
        val permanent = when (channel) {
            // Telegram: sai token/chat/quyền thì retry không ích gì.
            DeliveryChannel.TELEGRAM -> httpCode in intArrayOf(400, 401, 403, 404)
            // ntfy: 4xx (trừ 408/429) là lỗi cấu hình/topic.
            DeliveryChannel.NTFY -> httpCode in 400..499 && httpCode != 408 && httpCode != 429
        }
        return if (permanent) {
            DeliveryResult.Permanent(error)
        } else {
            DeliveryResult.Retryable(error, retryAfterMs)
        }
    }
}

class DeliveryQueueRepository(private val dbHelper: BridgeDatabaseHelper) {

    /**
     * Enqueue một dòng; trùng (event_id, channel, device_id) bị bỏ qua.
     * Trả true nếu thêm mới. Đợt 15: tôn trọng status/lastError của item
     * để dòng FAILED "không có đích" ghi thẳng trạng thái cuối hiển thị
     * được, thay vì bị ép thành PENDING rồi worker mới đánh FAILED.
     */
    @Synchronized
    fun enqueue(item: DeliveryItem): Boolean {
        val values = ContentValues().apply {
            put("event_id", item.eventId)
            put("channel", item.channel.name)
            put("device_id", item.deviceId)
            put("status", item.status.name)
            put("attempts", item.attempts)
            put(
                "next_attempt_at",
                if (item.nextAttemptAt > 0L) item.nextAttemptAt else item.createdAt
            )
            put("created_at", item.createdAt)
            put("last_error", item.lastError)
            put("bank_label", item.bankLabel)
            put("amount_minor", item.amountMinor)
            put("memo", item.memo)
            put("tx_id", item.txId)
            put("timestamp_ms", item.timestampMs)
            put("source_package", item.sourcePackage)
        }
        val rowId = dbHelper.writableDatabase.insertWithOnConflict(
            TABLE, null, values, SQLiteDatabase.CONFLICT_IGNORE
        )
        return rowId != -1L
    }

    @Synchronized
    fun dueItems(nowMs: Long, limit: Int = 50): List<DeliveryItem> =
        query(
            "status = 'PENDING' AND next_attempt_at <= ?",
            arrayOf(nowMs.toString()),
            "next_attempt_at ASC LIMIT $limit"
        )

    /**
     * Đợt 8: nhận quyền gửi đúng một dòng đến hạn sớm nhất bằng lease —
     * đẩy next_attempt_at tới nowMs + [leaseMs] ngay trước khi gửi.
     * WorkManager REPLACE hủy worker cũ nhưng HTTP đang block vẫn gửi
     * xong; nếu worker mới cũng thấy dòng còn PENDING đến hạn thì gửi
     * trùng (Telegram không có idempotency phía server). UPDATE có điều
     * kiện status/next_attempt_at là chốt nguyên tử kể cả khi hai
     * repository khác instance cùng claim: chỉ một bên update được 1
     * dòng, bên kia nhận null. Worker chết giữa chừng thì sau lease
     * dòng đến hạn lại và được gửi bù như thường.
     */
    @Synchronized
    fun claimNextDue(nowMs: Long, leaseMs: Long = CLAIM_LEASE_MS): DeliveryItem? {
        val candidate = query(
            "status = 'PENDING' AND next_attempt_at <= ?",
            arrayOf(nowMs.toString()),
            "next_attempt_at ASC LIMIT 1"
        ).firstOrNull() ?: return null
        val leaseUntil = nowMs + leaseMs
        val values = ContentValues().apply { put("next_attempt_at", leaseUntil) }
        val updated = dbHelper.writableDatabase.update(
            TABLE, values,
            "event_id = ? AND channel = ? AND device_id = ?" +
                " AND status = 'PENDING' AND next_attempt_at <= ?",
            arrayOf(
                candidate.eventId, candidate.channel.name, candidate.deviceId,
                nowMs.toString()
            )
        )
        return if (updated == 1) candidate.copy(nextAttemptAt = leaseUntil) else null
    }

    /** Thời điểm hẹn sớm nhất còn lại, null nếu hàng đợi trống. */
    @Synchronized
    fun earliestNextAttemptAt(): Long? {
        dbHelper.readableDatabase.rawQuery(
            "SELECT MIN(next_attempt_at) FROM $TABLE WHERE status = 'PENDING'", null
        ).use { c ->
            return if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }

    @Synchronized
    fun markSent(eventId: String, channel: DeliveryChannel, attempts: Int, deviceId: String = "") {
        update(eventId, channel, deviceId, ContentValues().apply {
            put("status", DeliveryStatus.SENT.name)
            put("attempts", attempts)
            putNull("last_error")
        })
    }

    @Synchronized
    fun markRetry(eventId: String, channel: DeliveryChannel, attempts: Int, nextAttemptAt: Long, error: String, deviceId: String = "") {
        update(eventId, channel, deviceId, ContentValues().apply {
            put("status", DeliveryStatus.PENDING.name)
            put("attempts", attempts)
            put("next_attempt_at", nextAttemptAt)
            put("last_error", error)
        })
    }

    @Synchronized
    fun markFailed(eventId: String, channel: DeliveryChannel, attempts: Int, error: String, deviceId: String = "") {
        update(eventId, channel, deviceId, ContentValues().apply {
            put("status", DeliveryStatus.FAILED.name)
            put("attempts", attempts)
            put("last_error", error)
        })
    }

    /**
     * Dòng PENDING quá cửa sổ 30 phút -> FAILED, kể cả khi chưa có mạng
     * để flush. Đợt 16: không đánh FAILED dòng đang trong lease gửi dở
     * (next_attempt_at bị claim đẩy về tương lai, còn lịch retry thật
     * luôn bị kẹp <= deadline nên quá hạn mà next_attempt_at > now chỉ
     * có thể là lease) — trước đây expireOverdue chạy song song lúc gửi
     * chốt FAILED, rồi markSent không ghi đè được trạng thái cuối nên
     * tin đã gửi thành công vẫn hiện FAILED. Lease hết hạn mà chưa chốt
     * thì lượt expire sau xử lý như thường.
     */
    @Synchronized
    fun expireOverdue(nowMs: Long): Int {
        val values = ContentValues().apply {
            put("status", DeliveryStatus.FAILED.name)
            put("last_error", "Quá cửa sổ gửi lại 30 phút")
        }
        return dbHelper.writableDatabase.update(
            TABLE, values,
            "status = 'PENDING' AND created_at < ? AND next_attempt_at <= ?",
            arrayOf(
                (nowMs - DeliveryRetryPolicy.WINDOW_MS).toString(),
                nowMs.toString()
            )
        )
    }

    /**
     * Đợt 6: retention hàng đợi — dòng SENT cũ hơn 7 ngày và FAILED cũ
     * hơn 30 ngày bị xóa (payload memo plaintext không giữ vô hạn; FAILED
     * giữ đủ lâu để còn nhìn thấy trên dashboard). PENDING không bao giờ
     * bị prune ở đây: [expireOverdue] chuyển nó thành FAILED trước, rồi
     * mới tới lượt retention này. Tuổi tính theo created_at (dòng SENT/
     * FAILED chốt trạng thái trong cửa sổ 30 phút sau khi tạo). Trả số
     * dòng đã xóa. Không thêm index riêng: bảng bị chặn kích thước bởi
     * chính retention này, quét toàn bảng khi prune là đủ rẻ.
     */
    @Synchronized
    fun pruneTerminal(nowMs: Long): Int =
        dbHelper.writableDatabase.delete(
            TABLE,
            "(status = 'SENT' AND created_at < ?) OR (status = 'FAILED' AND created_at < ?)",
            arrayOf(
                (nowMs - SENT_RETENTION_MS).toString(),
                (nowMs - FAILED_RETENTION_MS).toString()
            )
        )

    @Synchronized
    fun countByStatus(status: DeliveryStatus): Int = count("status = ?", arrayOf(status.name))

    @Synchronized
    fun countByChannelStatus(channel: DeliveryChannel, status: DeliveryStatus): Int =
        count("channel = ? AND status = ?", arrayOf(channel.name, status.name))

    @Synchronized
    fun find(eventId: String, channel: DeliveryChannel, deviceId: String = ""): DeliveryItem? =
        query(
            "event_id = ? AND channel = ? AND device_id = ?",
            arrayOf(eventId, channel.name, deviceId), null
        ).firstOrNull()

    /**
     * Đợt 5: thu hồi một máy thì hủy các dòng ntfy còn chờ của đúng máy đó
     * (FAILED hiện rõ trên UI), máy khác và Telegram không bị ảnh hưởng.
     */
    @Synchronized
    fun cancelPendingForDevice(deviceId: String): Int {
        val values = ContentValues().apply {
            put("status", DeliveryStatus.FAILED.name)
            put("last_error", "Thiết bị đã bị thu hồi")
        }
        return dbHelper.writableDatabase.update(
            TABLE, values,
            "status = 'PENDING' AND channel = 'NTFY' AND device_id = ?",
            arrayOf(deviceId.trim())
        )
    }

    private fun count(where: String, args: Array<String>): Int {
        dbHelper.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM $TABLE WHERE $where", args
        ).use { c -> return if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    private fun update(eventId: String, channel: DeliveryChannel, deviceId: String, values: ContentValues) {
        // Đợt 8: chỉ ghi khi dòng còn PENDING — không ghi đè trạng thái
        // cuối đã chốt trong lúc gửi (thu hồi thiết bị, hết hạn cửa sổ).
        dbHelper.writableDatabase.update(
            TABLE, values,
            "event_id = ? AND channel = ? AND device_id = ? AND status = 'PENDING'",
            arrayOf(eventId, channel.name, deviceId)
        )
    }

    private fun query(where: String, args: Array<String>, orderBy: String?): List<DeliveryItem> {
        val out = mutableListOf<DeliveryItem>()
        dbHelper.readableDatabase.query(TABLE, null, where, args, null, null, orderBy).use { c ->
            while (c.moveToNext()) {
                out.add(
                    DeliveryItem(
                        eventId = c.getString(c.getColumnIndexOrThrow("event_id")),
                        channel = DeliveryChannel.valueOf(c.getString(c.getColumnIndexOrThrow("channel"))),
                        deviceId = c.getString(c.getColumnIndexOrThrow("device_id")) ?: "",
                        status = DeliveryStatus.valueOf(c.getString(c.getColumnIndexOrThrow("status"))),
                        attempts = c.getInt(c.getColumnIndexOrThrow("attempts")),
                        nextAttemptAt = c.getLong(c.getColumnIndexOrThrow("next_attempt_at")),
                        createdAt = c.getLong(c.getColumnIndexOrThrow("created_at")),
                        lastError = c.getString(c.getColumnIndexOrThrow("last_error")),
                        bankLabel = c.getString(c.getColumnIndexOrThrow("bank_label")),
                        amountMinor = c.getLong(c.getColumnIndexOrThrow("amount_minor")),
                        memo = c.getString(c.getColumnIndexOrThrow("memo")),
                        txId = c.getString(c.getColumnIndexOrThrow("tx_id")).orEmpty(),
                        timestampMs = c.getLong(c.getColumnIndexOrThrow("timestamp_ms")),
                        sourcePackage = c.getString(c.getColumnIndexOrThrow("source_package"))
                    )
                )
            }
        }
        return out
    }

    companion object {
        const val TABLE = "delivery_queue"

        /** Đợt 8: lease khi claim một dòng để gửi (xem [claimNextDue]). */
        const val CLAIM_LEASE_MS: Long = 120_000L

        /** Đợt 6: SENT giữ 7 ngày, FAILED giữ 30 ngày (xem [pruneTerminal]). */
        const val SENT_RETENTION_MS: Long = 7L * 24 * 60 * 60 * 1000
        const val FAILED_RETENTION_MS: Long = 30L * 24 * 60 * 60 * 1000
    }
}

/**
 * Flush các dòng đến hạn qua sender theo kênh. Tách khỏi WorkManager để
 * test bằng fake sender + đồng hồ giả.
 *
 * Đợt 10: đồng hồ lấy giờ tươi qua [clock] ở mỗi vòng thay vì dùng
 * nguyên nowMs lúc bắt đầu flush. Flush tối đa 50 dòng, mỗi lần gửi
 * mạng có thể mất vài giây: giờ cố định làm (a) lịch retry tính từ
 * lúc bắt đầu nên hẹn lại có thể đã ở quá khứ khi flush xong — mất
 * backoff, thử lại ngay; (b) dòng hết cửa sổ 30 phút giữa flush vẫn
 * được gửi; (c) lease claim tính từ giờ cũ. Mặc định clock trả
 * nowMs truyền vào (test đồng hồ giả không đổi), worker truyền đồng
 * hồ thật.
 */
class DeliveryFlusher(
    private val repository: DeliveryQueueRepository,
    private val senders: Map<DeliveryChannel, ChannelSender>
) {
    data class Summary(val sent: Int, val retried: Int, val failed: Int)

    fun flush(
        nowMs: Long,
        shouldContinue: () -> Boolean = { true },
        clock: () -> Long = { nowMs }
    ): Summary {
        var sent = 0
        var retried = 0
        var failed = repository.expireOverdue(clock())
        // Đợt 8: claim từng dòng ngay trước khi gửi (không claim cả lô),
        // tối đa 50 dòng mỗi lượt như giới hạn dueItems trước đây. Hai
        // flush chồng nhau không gửi trùng một dòng nhờ lease claim.
        repeat(50) {
            if (!shouldContinue()) return Summary(sent, retried, failed)
            val claimNowMs = clock()
            val item = repository.claimNextDue(claimNowMs)
                ?: return Summary(sent, retried, failed)
            if (DeliveryRetryPolicy.isExpired(item, claimNowMs)) {
                repository.markFailed(item.eventId, item.channel, item.attempts, "Quá cửa sổ gửi lại 30 phút", item.deviceId)
                failed++
                return@repeat
            }
            val sender = senders[item.channel]
            val result = if (sender == null) {
                DeliveryResult.Permanent("Không có sender cho kênh ${item.channel}")
            } else {
                runCatching { sender.send(item) }
                    .getOrElse { DeliveryResult.Retryable("Lỗi gửi: ${it.message}") }
            }
            val attempts = item.attempts + 1
            when (result) {
                is DeliveryResult.Success -> {
                    repository.markSent(item.eventId, item.channel, attempts, item.deviceId)
                    sent++
                }
                is DeliveryResult.Permanent -> {
                    repository.markFailed(item.eventId, item.channel, attempts, result.error, item.deviceId)
                    failed++
                }
                is DeliveryResult.Retryable -> {
                    val attempted = item.copy(attempts = attempts)
                    val next = DeliveryRetryPolicy.nextAttemptAt(attempted, clock(), result.retryAfterMs)
                    if (next == null) {
                        repository.markFailed(item.eventId, item.channel, attempts, result.error, item.deviceId)
                        failed++
                    } else {
                        repository.markRetry(item.eventId, item.channel, attempts, next, result.error, item.deviceId)
                        retried++
                    }
                }
            }
        }
        return Summary(sent, retried, failed)
    }
}

/**
 * Đợt 5: fan-out một giao dịch thành các dòng hàng đợi — một dòng ntfy
 * cho từng thiết bị đang ghép (khóa/topic riêng của máy đó) + tối đa một
 * dòng Telegram. Thuần Kotlin để test không cần DB/mạng.
 */
object DeliveryFanOut {

    const val ERROR_NO_NTFY_DESTINATION =
        "Kênh ntfy đang bật nhưng chưa ghép máy nhận nào: giao dịch không tới được POS/Receiver"
    const val ERROR_NO_TELEGRAM_DESTINATION =
        "Kênh Telegram đang bật nhưng thiếu Bot Token hoặc Chat ID: giao dịch không gửi được Telegram"

    /**
     * [telegramEnabled] = Telegram sẵn sàng gửi thật (đã có token/chat).
     * Đợt 15 (mục 8): [ntfyChannelEnabled]/[telegramChannelEnabled] là cờ
     * kênh đang bật; kênh bật mà không có đích nào thì tạo dòng FAILED
     * hiển lý do ngay trong cùng transaction claim, thay vì claim commit
     * rồi mất im lặng phía POS/Telegram. Kênh tắt hẳn thì không tạo
     * dòng nào (tắt là chủ ý, không phải lỗi). Dedupe/claim không đổi.
     */
    fun itemsFor(
        eventId: String,
        createdAt: Long,
        bankLabel: String,
        amountMinor: Long,
        memo: String?,
        txId: String,
        timestampMs: Long,
        sourcePackage: String,
        ntfyDeviceIds: List<String>,
        telegramEnabled: Boolean,
        ntfyChannelEnabled: Boolean = false,
        telegramChannelEnabled: Boolean = false
    ): List<DeliveryItem> {
        fun base(channel: DeliveryChannel, deviceId: String) = DeliveryItem(
            eventId = eventId,
            channel = channel,
            deviceId = deviceId,
            createdAt = createdAt,
            bankLabel = bankLabel,
            amountMinor = amountMinor,
            memo = memo,
            txId = txId,
            timestampMs = timestampMs,
            sourcePackage = sourcePackage
        )
        val items = mutableListOf<DeliveryItem>()
        val distinctDeviceIds =
            ntfyDeviceIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        for (deviceId in distinctDeviceIds) {
            items.add(base(DeliveryChannel.NTFY, deviceId))
        }
        if (distinctDeviceIds.isEmpty() && ntfyChannelEnabled) {
            items.add(
                base(DeliveryChannel.NTFY, "").copy(
                    status = DeliveryStatus.FAILED,
                    lastError = ERROR_NO_NTFY_DESTINATION
                )
            )
        }
        if (telegramEnabled) {
            items.add(base(DeliveryChannel.TELEGRAM, ""))
        } else if (telegramChannelEnabled) {
            items.add(
                base(DeliveryChannel.TELEGRAM, "").copy(
                    status = DeliveryStatus.FAILED,
                    lastError = ERROR_NO_TELEGRAM_DESTINATION
                )
            )
        }
        return items
    }
}
