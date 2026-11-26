package vn.bridgenotibank.prototype

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase

/** IDs only. Payloads, amounts and bank labels must never be persisted here. */
class DailyReceipts(private val context: Context) {
    private var db: SQLiteDatabase? = null
    private var openedDay: String? = null

    @Synchronized private fun current(now: Long): SQLiteDatabase {
        val day = DayPolicy.key(now)
        if (openedDay != null && openedDay != day) {
            db?.close()
            db = null
            context.deleteDatabase("daily-receipts.db")
            openedDay = day
        }
        val existing = db
        if (existing != null) return existing
        openedDay = day
        // The file stores its day too, so process restart in the same day keeps receipt IDs.
        val database = context.openOrCreateDatabase("daily-receipts.db", Context.MODE_PRIVATE, null)
        database.rawQuery("PRAGMA secure_delete=ON", null).close()
        database.execSQL("CREATE TABLE IF NOT EXISTS metadata(day TEXT NOT NULL)")
        val storedDay = database.rawQuery("SELECT day FROM metadata LIMIT 1", null).use { if (it.moveToFirst()) it.getString(0) else null }
        if (storedDay != day) {
            database.execSQL("DROP TABLE IF EXISTS receipts")
            database.execSQL("DELETE FROM metadata")
            database.execSQL("INSERT INTO metadata(day) VALUES (?)", arrayOf(day))
        }
        database.execSQL("CREATE TABLE IF NOT EXISTS receipts(event_id TEXT PRIMARY KEY, acknowledged INTEGER NOT NULL DEFAULT 0)")
        db = database
        return database
    }

    enum class State { NEW, PENDING, ACKNOWLEDGED }
    @Synchronized fun reserve(id: String, now: Long): State {
        val database = current(now)
        val exists = database.rawQuery("SELECT acknowledged FROM receipts WHERE event_id=?", arrayOf(id)).use { c -> if (c.moveToFirst()) c.getInt(0) else -1 }
        if (exists == 1) return State.ACKNOWLEDGED
        if (exists == 0) return State.PENDING
        check(count(now) < 5000 && database.pageSize * database.rawQuery("PRAGMA page_count", null).use { it.moveToFirst(); it.getLong(0) } < 1_048_576) { "daily_store_full" }
        val values = ContentValues().apply { put("event_id", id) }
        check(database.insertOrThrow("receipts", null, values) != -1L)
        return State.NEW
    }
    @Synchronized fun close() { db?.close(); db = null }
    @Synchronized fun count(now: Long): Int = current(now).rawQuery("SELECT COUNT(*) FROM receipts", null).use { it.moveToFirst(); it.getInt(0) }
    @Synchronized fun markAcknowledged(id: String, now: Long) {
        current(now).execSQL("UPDATE receipts SET acknowledged=1 WHERE event_id=?", arrayOf(id))
    }
}
