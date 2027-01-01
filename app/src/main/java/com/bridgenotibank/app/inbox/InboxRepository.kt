package com.bridgenotibank.app.inbox

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.bridgenotibank.app.storage.BridgeDatabaseHelper

/**
 * SQLite Repository for persisting and querying Inbox Events and advancing Sequence Cursors.
 * Supports bounded 50-entry history for POS Mode and full searchable history for Receiver Mode.
 */
class InboxRepository(private val dbHelper: BridgeDatabaseHelper) {

    @Synchronized
    fun persistEvent(event: InboxEvent, nowMs: Long = System.currentTimeMillis()): Boolean {
        // Đợt 25: eventId đã thấy và dòng inbox đã bị prune (còn
        // tombstone) thì không insert lại — replay cũ không được
        // thông báo lại hay đẩy dòng mới ra khỏi lịch sử POS 50 dòng.
        if (isTombstoned(event.recipientId, event.eventId)) return false
        val values = ContentValues().apply {
            put("recipient_id", event.recipientId.trim())
            put("event_id", event.eventId.trim())
            put("server_sequence", event.serverSequence)
            put("sender_id", event.senderId.trim())
            put("source_package", event.sourcePackage.trim())
            put("bank_label", event.bankLabel.trim())
            put("direction", event.direction)
            put("amount_minor", event.amountMinor)
            put("currency", event.currency)
            put("scale", event.scale)
            put("account_masked", event.accountMasked.trim())
            put("memo", event.memo?.trim())
            put("observed_at", event.observedAt)
            put("accepted_at", event.acceptedAt)
            put("persisted_at", if (event.persistedAt > 0) event.persistedAt else nowMs)
            put("acked_at", event.ackedAt)
            put("alerted_at", event.alertedAt)
        }

        val rowId = dbHelper.writableDatabase.insertWithOnConflict(
            "inbox",
            null,
            values,
            SQLiteDatabase.CONFLICT_IGNORE
        )
        return rowId != -1L
    }

    @Synchronized
    fun advanceCursor(
        recipientId: String,
        sequence: Long,
        updatedAt: Long = System.currentTimeMillis()
    ) {
        val db = dbHelper.writableDatabase
        db.execSQL(
            """
            INSERT INTO cursor (recipient_id, last_sequence, updated_at)
            VALUES (?, ?, ?)
            ON CONFLICT(recipient_id) DO UPDATE SET
                last_sequence = MAX(last_sequence, excluded.last_sequence),
                updated_at = excluded.updated_at
            """.trimIndent(),
            arrayOf(recipientId.trim(), sequence, updatedAt)
        )
    }

    @Synchronized
    fun getCursor(recipientId: String): Long {
        dbHelper.readableDatabase.rawQuery(
            "SELECT last_sequence FROM cursor WHERE recipient_id = ?",
            arrayOf(recipientId.trim())
        ).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getLong(0) else 0L
        }
    }

    @Synchronized
    fun markAckSent(
        recipientId: String,
        eventId: String,
        ackSentAt: Long = System.currentTimeMillis()
    ): Boolean {
        val values = ContentValues().apply {
            put("acked_at", ackSentAt)
        }
        val affected = dbHelper.writableDatabase.update(
            "inbox",
            values,
            "recipient_id = ? AND event_id = ?",
            arrayOf(recipientId.trim(), eventId.trim())
        )
        return affected > 0
    }

    /**
     * Đợt 25: đánh dấu alert đã phát (hoặc đã quyết định im lặng).
     * Chỉ ghi khi còn NULL. Dòng đã bị prune mất trong lúc alert
     * (POS prune 50 dòng) thì ghi tombstone thay thế để replay sau
     * không alert lại. Trả true nếu lần gọi này ghi dấu.
     */
    @Synchronized
    fun markAlerted(
        recipientId: String,
        eventId: String,
        alertedAt: Long = System.currentTimeMillis()
    ): Boolean {
        val safeRecipient = recipientId.trim()
        val safeEvent = eventId.trim()
        val values = ContentValues().apply { put("alerted_at", alertedAt) }
        val affected = dbHelper.writableDatabase.update(
            "inbox",
            values,
            "recipient_id = ? AND event_id = ? AND alerted_at IS NULL",
            arrayOf(safeRecipient, safeEvent)
        )
        if (affected > 0) return true
        if (getEventById(safeRecipient, safeEvent) != null) return false
        // Dòng không còn (đã prune): tombstone giữ dấu đã alert.
        val tombstone = ContentValues().apply {
            put("recipient_id", safeRecipient)
            put("event_id", safeEvent)
            put("seen_at", alertedAt)
        }
        val rowId = dbHelper.writableDatabase.insertWithOnConflict(
            "inbox_tombstones", null, tombstone, SQLiteDatabase.CONFLICT_IGNORE
        )
        return rowId != -1L
    }

    /** Đợt 25: eventId này đã thấy và dòng inbox đã bị prune chưa. */
    @Synchronized
    fun isTombstoned(recipientId: String, eventId: String): Boolean {
        dbHelper.readableDatabase.rawQuery(
            "SELECT 1 FROM inbox_tombstones WHERE recipient_id = ? AND event_id = ? LIMIT 1",
            arrayOf(recipientId.trim(), eventId.trim())
        ).use { c -> return c.moveToFirst() }
    }

    @Synchronized
    fun getEvents(
        recipientId: String,
        limit: Int = 50,
        query: String? = null
    ): List<InboxEvent> {
        val list = mutableListOf<InboxEvent>()
        val safeLimit = limit.coerceIn(1, 200)

        val cursor = if (!query.isNullOrBlank()) {
            val pattern = "%${query.trim()}%"
            dbHelper.readableDatabase.rawQuery(
                """
                SELECT recipient_id, event_id, server_sequence, sender_id, source_package,
                       bank_label, direction, amount_minor, currency, scale, account_masked,
                       memo, observed_at, accepted_at, persisted_at, acked_at, alerted_at
                FROM inbox
                WHERE recipient_id = ? AND (bank_label LIKE ? OR memo LIKE ? OR account_masked LIKE ?)
                ORDER BY server_sequence DESC, persisted_at DESC, rowid DESC
                LIMIT ?
                """.trimIndent(),
                arrayOf(recipientId.trim(), pattern, pattern, pattern, safeLimit.toString())
            )
        } else {
            dbHelper.readableDatabase.rawQuery(
                """
                SELECT recipient_id, event_id, server_sequence, sender_id, source_package,
                       bank_label, direction, amount_minor, currency, scale, account_masked,
                       memo, observed_at, accepted_at, persisted_at, acked_at, alerted_at
                FROM inbox
                WHERE recipient_id = ?
                ORDER BY server_sequence DESC, persisted_at DESC, rowid DESC
                LIMIT ?
                """.trimIndent(),
                arrayOf(recipientId.trim(), safeLimit.toString())
            )
        }

        cursor.use { c ->
            while (c.moveToNext()) {
                list.add(mapCursorToEvent(c))
            }
        }
        return list
    }

    @Synchronized
    fun getEventById(recipientId: String, eventId: String): InboxEvent? {
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT recipient_id, event_id, server_sequence, sender_id, source_package,
                   bank_label, direction, amount_minor, currency, scale, account_masked,
                   memo, observed_at, accepted_at, persisted_at, acked_at, alerted_at
            FROM inbox
            WHERE recipient_id = ? AND event_id = ?
            """.trimIndent(),
            arrayOf(recipientId.trim(), eventId.trim())
        ).use { c ->
            return if (c.moveToFirst()) mapCursorToEvent(c) else null
        }
    }

    @Synchronized
    fun countEvents(recipientId: String): Int {
        dbHelper.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM inbox WHERE recipient_id = ?",
            arrayOf(recipientId.trim())
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    /**
     * Strictly bounds Inbox history to [maxEntries] for POS low-RAM mode (Ticket 15).
     * Deletes oldest records while leaving cursor watermark intact.
     * Đợt 25: dòng đã alerted bị xóa để lại tombstone (seen_at =
     * [nowMs]) để replay cũ không insert/thông báo lại; dòng chưa
     * alerted không tombstone, replay còn cơ hội alert một lần rồi
     * markAlerted ghi tombstone. Tombstone cũng được prune tuổi/trần.
     */
    @Synchronized
    fun pruneToHistoryLimit(
        recipientId: String,
        maxEntries: Int = 50,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        if (maxEntries <= 0) return 0
        val safeRecipient = recipientId.trim()
        val db = dbHelper.writableDatabase
        var deleted = 0
        db.beginTransaction()
        try {
            db.execSQL(
                """
                INSERT OR IGNORE INTO inbox_tombstones (recipient_id, event_id, seen_at)
                SELECT recipient_id, event_id, ?
                FROM inbox
                WHERE recipient_id = ?
                  AND alerted_at IS NOT NULL
                  AND event_id NOT IN (
                      SELECT event_id FROM inbox
                      WHERE recipient_id = ?
                      ORDER BY server_sequence DESC, persisted_at DESC, rowid DESC
                      LIMIT ?
                  )
                """.trimIndent(),
                arrayOf(nowMs, safeRecipient, safeRecipient, maxEntries)
            )
            val stmt = db.compileStatement(
                """
                DELETE FROM inbox
                WHERE recipient_id = ?
                  AND event_id NOT IN (
                      SELECT event_id FROM inbox
                      WHERE recipient_id = ?
                      ORDER BY server_sequence DESC, persisted_at DESC, rowid DESC
                      LIMIT ?
                  )
                """.trimIndent()
            )
            stmt.bindString(1, safeRecipient)
            stmt.bindString(2, safeRecipient)
            stmt.bindLong(3, maxEntries.toLong())
            deleted = stmt.executeUpdateDelete()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        runCatching { pruneTombstones(TombstonePolicy.cutoffMs(nowMs)) }
        return deleted
    }

    /**
     * Đợt 25: prune tombstone theo tuổi (seen_at trước [cutoffMs])
     * và trần mỗi máy nhận (xóa cũ nhất). Không phình vô hạn.
     */
    @Synchronized
    fun pruneTombstones(
        cutoffMs: Long,
        maxPerRecipient: Int = TombstonePolicy.MAX_PER_RECIPIENT
    ): Int {
        val db = dbHelper.writableDatabase
        var deleted = db.delete("inbox_tombstones", "seen_at < ?", arrayOf(cutoffMs.toString()))
        if (maxPerRecipient <= 0) return deleted
        val recipients = mutableListOf<String>()
        db.rawQuery(
            "SELECT recipient_id, COUNT(*) FROM inbox_tombstones GROUP BY recipient_id",
            null
        ).use { c ->
            while (c.moveToNext()) {
                if (TombstonePolicy.excessCount(c.getInt(1), maxPerRecipient) > 0) {
                    recipients.add(c.getString(0))
                }
            }
        }
        for (recipient in recipients) {
            val count = db.rawQuery(
                "SELECT COUNT(*) FROM inbox_tombstones WHERE recipient_id = ?",
                arrayOf(recipient)
            ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
            val excess = TombstonePolicy.excessCount(count, maxPerRecipient)
            if (excess <= 0) continue
            val stmt = db.compileStatement(
                """
                DELETE FROM inbox_tombstones
                WHERE recipient_id = ? AND event_id IN (
                    SELECT event_id FROM inbox_tombstones
                    WHERE recipient_id = ?
                    ORDER BY seen_at ASC, event_id ASC
                    LIMIT ?
                )
                """.trimIndent()
            )
            stmt.bindString(1, recipient)
            stmt.bindString(2, recipient)
            stmt.bindLong(3, excess.toLong())
            deleted += stmt.executeUpdateDelete()
        }
        return deleted
    }

    @Synchronized
    fun getRecentEvents(limit: Int = 50): List<InboxEvent> {
        val list = mutableListOf<InboxEvent>()
        val safeLimit = limit.coerceIn(1, 200)
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT recipient_id, event_id, server_sequence, sender_id, source_package,
                   bank_label, direction, amount_minor, currency, scale, account_masked,
                   memo, observed_at, accepted_at, persisted_at, acked_at, alerted_at
            FROM inbox
            ORDER BY server_sequence DESC, persisted_at DESC, rowid DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(safeLimit.toString())
        ).use { c ->
            while (c.moveToNext()) {
                list.add(mapCursorToEvent(c))
            }
        }
        return list
    }

    @Synchronized
    fun clearInbox(recipientId: String): Int {
        return dbHelper.writableDatabase.delete(
            "inbox",
            "recipient_id = ?",
            arrayOf(recipientId.trim())
        )
    }

    @Synchronized
    fun deleteBySenderId(senderId: String): Int {
        val safeSender = senderId.trim()
        if (safeSender.isEmpty()) return 0
        return dbHelper.writableDatabase.delete(
            "inbox",
            "sender_id = ?",
            arrayOf(safeSender)
        )
    }

    /** Đếm giao dịch hôm nay bằng COUNT, không cap theo số dòng nạp lên UI. */
    @Synchronized
    fun countForwardedSince(startMs: Long): Int {
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT COUNT(*) FROM inbox
            WHERE observed_at >= ?
              AND sender_id != 'DEMO-STATION'
              AND event_id NOT LIKE 'TEST-%'
              AND source_package != 'com.bank.demo'
            """.trimIndent(),
            arrayOf(startMs.toString())
        ).use { c -> return if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    @Synchronized
    fun pruneOlderThan(
        cutoffMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        // Đợt 25: dòng đã alerted bị prune 30 ngày để lại tombstone
        // (seen_at = lúc prune) để replay rất cũ không insert lại;
        // tombstone tự hết hạn sau 30 ngày nữa + trần số lượng.
        val db = dbHelper.writableDatabase
        var deleted = 0
        db.beginTransaction()
        try {
            db.execSQL(
                """
                INSERT OR IGNORE INTO inbox_tombstones (recipient_id, event_id, seen_at)
                SELECT recipient_id, event_id, ?
                FROM inbox
                WHERE observed_at < ? AND alerted_at IS NOT NULL
                """.trimIndent(),
                arrayOf(nowMs, cutoffMs)
            )
            deleted = db.delete("inbox", "observed_at < ?", arrayOf(cutoffMs.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        runCatching { pruneTombstones(cutoffMs) }
        return deleted
    }

    @Synchronized
    fun clearAll(): Int {
        return dbHelper.writableDatabase.delete("inbox", null, null)
    }

    private fun mapCursorToEvent(c: Cursor): InboxEvent {
        return InboxEvent(
            recipientId = c.getString(0),
            eventId = c.getString(1),
            serverSequence = c.getLong(2),
            senderId = c.getString(3),
            sourcePackage = c.getString(4),
            bankLabel = c.getString(5),
            direction = c.getString(6),
            amountMinor = c.getLong(7),
            currency = c.getString(8),
            scale = c.getInt(9),
            accountMasked = c.getString(10),
            memo = if (c.isNull(11)) null else c.getString(11),
            observedAt = c.getLong(12),
            acceptedAt = c.getLong(13),
            persistedAt = c.getLong(14),
            ackedAt = if (c.isNull(15)) null else c.getLong(15),
            alertedAt = if (c.isNull(16)) null else c.getLong(16)
        )
    }
}
