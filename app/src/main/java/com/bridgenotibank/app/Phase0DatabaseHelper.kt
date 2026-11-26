package com.bridgenotibank.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

class Phase0DatabaseHelper(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION), Phase0InboxStore {

    companion object {
        private const val DB_NAME = "bridgenotibank_phase0.db"
        private const val DB_VERSION = 1
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS phase0_inbox (
                event_id TEXT PRIMARY KEY,
                server_sequence INTEGER NOT NULL,
                variant TEXT NOT NULL,
                bank_label TEXT NOT NULL,
                direction TEXT NOT NULL,
                amount_minor TEXT NOT NULL,
                currency TEXT NOT NULL,
                scale INTEGER NOT NULL,
                account_masked TEXT NOT NULL,
                observed_at INTEGER NOT NULL,
                server_accepted_at INTEGER NOT NULL,
                fcm_received_at INTEGER,
                db_persisted_at INTEGER NOT NULL,
                popup_shown_at INTEGER,
                ack_sent_at INTEGER
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_phase0_inbox_seq ON phase0_inbox (server_sequence DESC)"
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS phase0_cursor (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                last_sequence INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("INSERT OR IGNORE INTO phase0_cursor (id, last_sequence) VALUES (1, 0)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    @Synchronized
    override fun getCursor(): Long {
        val db = readableDatabase
        db.rawQuery("SELECT last_sequence FROM phase0_cursor WHERE id = 1", null).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getLong(0) else 0L
        }
    }

    @Synchronized
    override fun advanceCursor(sequence: Long) {
        val db = writableDatabase
        db.execSQL(
            "UPDATE phase0_cursor SET last_sequence = MAX(last_sequence, ?) WHERE id = 1",
            arrayOf(sequence)
        )
    }

    @Synchronized
    override fun persistEvent(event: Phase0Event, fcmReceivedAt: Long?, dbPersistedAt: Long): Boolean {
        val values = ContentValues().apply {
            put("event_id", event.eventId)
            put("server_sequence", event.serverSequence)
            put("variant", event.variant)
            put("bank_label", event.bankLabel)
            put("direction", event.direction)
            put("amount_minor", event.amountMinor)
            put("currency", event.currency)
            put("scale", event.scale)
            put("account_masked", event.accountMasked)
            put("observed_at", event.observedAt)
            put("server_accepted_at", event.serverAcceptedAt)
            if (fcmReceivedAt != null) put("fcm_received_at", fcmReceivedAt)
            put("db_persisted_at", dbPersistedAt)
        }
        val rowId = writableDatabase.insertWithOnConflict(
            "phase0_inbox",
            null,
            values,
            SQLiteDatabase.CONFLICT_IGNORE
        )
        return rowId != -1L
    }

    @Synchronized
    override fun markPopupShown(eventId: String, popupShownAt: Long) {
        writableDatabase.execSQL(
            "UPDATE phase0_inbox SET popup_shown_at = COALESCE(popup_shown_at, ?) WHERE event_id = ?",
            arrayOf(popupShownAt, eventId)
        )
    }

    @Synchronized
    override fun markAckSent(eventId: String, ackSentAt: Long) {
        writableDatabase.execSQL(
            "UPDATE phase0_inbox SET ack_sent_at = COALESCE(ack_sent_at, ?) WHERE event_id = ?",
            arrayOf(ackSentAt, eventId)
        )
    }

    @Synchronized
    fun exportTelemetryJson(limit: Int = 50): String {
        val arr = JSONArray()
        val sql = """
            SELECT event_id, server_sequence, variant, bank_label, amount_minor, currency,
                   observed_at, server_accepted_at, fcm_received_at, db_persisted_at,
                   popup_shown_at, ack_sent_at
            FROM phase0_inbox
            ORDER BY server_sequence DESC
            LIMIT ?
        """.trimIndent()
        readableDatabase.rawQuery(sql, arrayOf(limit.toString())).use { c ->
            while (c.moveToNext()) {
                arr.put(
                    JSONObject().apply {
                        put("eventId", c.getString(0))
                        put("serverSequence", c.getLong(1))
                        put("variant", c.getString(2))
                        put("bankLabel", c.getString(3))
                        put("amountMinor", c.getString(4))
                        put("currency", c.getString(5))
                        put("observedAt", c.getLong(6))
                        put("serverAcceptedAt", c.getLong(7))
                        put("fcmReceivedAt", if (c.isNull(8)) JSONObject.NULL else c.getLong(8))
                        put("dbPersistedAt", c.getLong(9))
                        put("popupShownAt", if (c.isNull(10)) JSONObject.NULL else c.getLong(10))
                        put("ackSentAt", if (c.isNull(11)) JSONObject.NULL else c.getLong(11))
                    }
                )
            }
        }
        return JSONObject()
            .put("cursor", getCursor())
            .put("count", arr.length())
            .put("events", arr)
            .toString(2)
    }

    @Synchronized
    fun clearAll() {
        writableDatabase.execSQL("DELETE FROM phase0_inbox")
        writableDatabase.execSQL("UPDATE phase0_cursor SET last_sequence = 0 WHERE id = 1")
    }
}
