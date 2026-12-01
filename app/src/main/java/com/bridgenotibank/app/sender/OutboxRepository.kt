package com.bridgenotibank.app.sender

import android.content.ContentValues
import android.database.Cursor
import com.bridgenotibank.app.storage.BridgeDatabaseHelper

/**
 * OutboxRepository – CRUD cho bảng outbox.
 * Ticket 10 – Sender Outbox & WorkManager Retry.
 */
class OutboxRepository(private val db: BridgeDatabaseHelper) {

    /** Thêm event mới vào outbox. Trả eventId nếu thành công, null nếu dedupeKey trùng. */
    @Synchronized
    fun enqueue(event: OutboxEvent): String? {
        val values = ContentValues().apply {
            put("event_id", event.eventId)
            put("sender_id", event.senderId)
            put("source_package", event.sourcePackage)
            put("bank_label", event.bankLabel)
            put("direction", event.direction)
            put("amount_minor", event.amountMinor)
            put("currency", event.currency)
            put("scale", event.scale)
            put("account_masked", event.accountMasked)
            put("memo", event.memo)
            put("observed_at", event.observedAt)
            put("occurred_at", event.occurredAt)
            put("rule_version", event.ruleVersion)
            put("dedupe_key", event.dedupeKey)
            put("status", OutboxStatus.PENDING.name)
            put("retry_count", 0)
            put("next_attempt_at", 0L)
            put("created_at", event.createdAt)
        }
        val rowId = db.writableDatabase.insertWithOnConflict(
            "outbox", null, values,
            android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE
        )
        return if (rowId != -1L) event.eventId else null
    }

    /** Đánh dấu event là SENT sau khi Worker xác nhận. */
    @Synchronized
    fun markSent(eventId: String, serverSeq: Long, nowMs: Long = System.currentTimeMillis()) {
        val values = ContentValues().apply {
            put("status", OutboxStatus.SENT.name)
            put("server_sequence", serverSeq)
            put("sent_at", nowMs)
        }
        db.writableDatabase.update("outbox", values, "event_id = ?", arrayOf(eventId))
    }

    /** Đánh dấu event là FAILED và lên lịch retry (giữ status='FAILED' khớp CHECK constraint). */
    @Synchronized
    fun markFailed(eventId: String, nextAttemptMs: Long) {
        db.writableDatabase.execSQL(
            """
            UPDATE outbox
            SET retry_count = retry_count + 1,
                status = 'FAILED',
                next_attempt_at = ?
            WHERE event_id = ?
            """.trimIndent(),
            arrayOf(nextAttemptMs, eventId)
        )
    }

    /** Xóa các event đã SENT hoặc FAILED vượt quá [maxRetries] sau TTL [maxAgeMs]. */
    @Synchronized
    fun pruneExpired(
        maxAgeMs: Long = 7L * 24 * 60 * 60 * 1000,
        maxRetries: Int = 5,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val cutoff = nowMs - maxAgeMs
        return db.writableDatabase.delete(
            "outbox",
            "created_at < ? AND (status = 'SENT' OR (status = 'FAILED' AND retry_count >= ?))",
            arrayOf(cutoff.toString(), maxRetries.toString())
        )
    }

    /** Lấy [limit] events PENDING hoặc FAILED còn lượt retry (retry_count < [maxRetries] && next_attempt_at <= nowMs). */
    @Synchronized
    fun getPending(
        limit: Int,
        nowMs: Long = System.currentTimeMillis(),
        maxRetries: Int = 5
    ): List<OutboxEvent> {
        val cursor = db.readableDatabase.rawQuery(
            """SELECT * FROM outbox
               WHERE (status = 'PENDING' OR (status = 'FAILED' AND retry_count < ? AND next_attempt_at <= ?))
               ORDER BY created_at ASC
               LIMIT ?""",
            arrayOf(maxRetries.toString(), nowMs.toString(), limit.toString())
        )
        return cursor.use { it.toOutboxEvents() }
    }

    /** Đếm số events theo status. */
    @Synchronized
    fun countByStatus(status: OutboxStatus): Int {
        db.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM outbox WHERE status = ?",
            arrayOf(status.name)
        ).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    private fun Cursor.toOutboxEvents(): List<OutboxEvent> {
        val list = mutableListOf<OutboxEvent>()
        while (moveToNext()) {
            list.add(
                OutboxEvent(
                    eventId = getString(getColumnIndexOrThrow("event_id")),
                    senderId = getString(getColumnIndexOrThrow("sender_id")),
                    sourcePackage = getString(getColumnIndexOrThrow("source_package")),
                    bankLabel = getString(getColumnIndexOrThrow("bank_label")),
                    direction = getString(getColumnIndexOrThrow("direction")),
                    amountMinor = getLong(getColumnIndexOrThrow("amount_minor")),
                    currency = getString(getColumnIndexOrThrow("currency")),
                    scale = getInt(getColumnIndexOrThrow("scale")),
                    accountMasked = getString(getColumnIndexOrThrow("account_masked")),
                    memo = getString(getColumnIndexOrThrow("memo")),
                    observedAt = getLong(getColumnIndexOrThrow("observed_at")),
                    occurredAt = getLong(getColumnIndexOrThrow("occurred_at")).takeIf { it > 0 },
                    ruleVersion = getInt(getColumnIndexOrThrow("rule_version")),
                    dedupeKey = getString(getColumnIndexOrThrow("dedupe_key")),
                    status = OutboxStatus.valueOf(getString(getColumnIndexOrThrow("status"))),
                    retryCount = getInt(getColumnIndexOrThrow("retry_count")),
                    nextAttemptAt = getLong(getColumnIndexOrThrow("next_attempt_at")),
                    serverSequence = getLong(getColumnIndexOrThrow("server_sequence")).takeIf { it > 0 },
                    createdAt = getLong(getColumnIndexOrThrow("created_at")),
                    sentAt = getLong(getColumnIndexOrThrow("sent_at")).takeIf { it > 0 }
                )
            )
        }
        return list
    }
}
