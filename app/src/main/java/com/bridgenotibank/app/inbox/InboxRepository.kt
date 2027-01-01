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
                       memo, observed_at, accepted_at, persisted_at, acked_at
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
                       memo, observed_at, accepted_at, persisted_at, acked_at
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
                   memo, observed_at, accepted_at, persisted_at, acked_at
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
     */
    @Synchronized
    fun pruneToHistoryLimit(recipientId: String, maxEntries: Int = 50): Int {
        if (maxEntries <= 0) return 0
        val safeRecipient = recipientId.trim()
        val db = dbHelper.writableDatabase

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
        return stmt.executeUpdateDelete()
    }

    @Synchronized
    fun getRecentEvents(limit: Int = 50): List<InboxEvent> {
        val list = mutableListOf<InboxEvent>()
        val safeLimit = limit.coerceIn(1, 200)
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT recipient_id, event_id, server_sequence, sender_id, source_package,
                   bank_label, direction, amount_minor, currency, scale, account_masked,
                   memo, observed_at, accepted_at, persisted_at, acked_at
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
    fun pruneOlderThan(cutoffMs: Long): Int {
        return dbHelper.writableDatabase.delete(
            "inbox",
            "observed_at < ?",
            arrayOf(cutoffMs.toString())
        )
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
            ackedAt = if (c.isNull(15)) null else c.getLong(15)
        )
    }
}
