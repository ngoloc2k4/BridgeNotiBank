package vn.bridgenotibank.prototype
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import java.security.MessageDigest

/** Normalized sender events only. Every access deletes expired data, including unuploaded events. */
class DailyOutbox(private val app: BridgeApp) {
    private var db: SQLiteDatabase? = null
    private var day: String? = null
    @Synchronized private fun current(): SQLiteDatabase {
        val today = DayPolicy.key(System.currentTimeMillis())
        if (day != today) { db?.close(); db = null; day = today }
        val opened = db ?: app.openOrCreateDatabase("daily-outbox.db", 0, null).also { db = it }
        opened.execSQL("PRAGMA secure_delete=ON")
        opened.execSQL("CREATE TABLE IF NOT EXISTS meta(day TEXT)")
        val stored = opened.rawQuery("SELECT day FROM meta LIMIT 1", null).use { if (it.moveToFirst()) it.getString(0) else "" }
        if (stored != today) {
            opened.execSQL("DROP TABLE IF EXISTS outbox")
            opened.execSQL("DELETE FROM meta"); opened.execSQL("INSERT INTO meta VALUES (?)", arrayOf(today))
            opened.execSQL("VACUUM")
        }
        opened.execSQL("CREATE TABLE IF NOT EXISTS outbox(id TEXT PRIMARY KEY,source TEXT UNIQUE,payload TEXT,attempt INTEGER NOT NULL DEFAULT 0,next_at INTEGER NOT NULL DEFAULT 0,sent INTEGER NOT NULL DEFAULT 0)")
        return opened
    }
    @Synchronized fun reserve(event: BridgeEvent, source: String): Boolean {
        val d = current()
        require(event.isValid())
        val count = d.rawQuery("SELECT COUNT(*) FROM outbox", null).use { it.moveToFirst(); it.getInt(0) }
        check(count < 2000 && app.getDatabasePath("daily-outbox.db").length() < 4 * 1024 * 1024)
        return d.insertWithOnConflict("outbox", null, ContentValues().apply {
            put("id", event.eventId); put("source", source); put("payload", EventCodec.encode(event))
        }, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    }
    @Synchronized fun pending(): List<BridgeEvent> = current().rawQuery("SELECT payload FROM outbox WHERE sent=0 AND next_at<=? ORDER BY rowid LIMIT 20", arrayOf(System.currentTimeMillis().toString())).use { c ->
        val list = mutableListOf<BridgeEvent>(); while (c.moveToNext()) list.add(EventCodec.decode(c.getString(0))); list
    }
    @Synchronized fun finish(id: String, success: Boolean) {
        val d = current()
        if (success) d.execSQL("UPDATE outbox SET sent=1,payload='' WHERE id=?", arrayOf(id))
        else d.execSQL("UPDATE outbox SET attempt=MIN(attempt+1,10),next_at=? WHERE id=?", arrayOf(System.currentTimeMillis() + 60_000, id))
    }
    @Synchronized fun purge() { current() }
    companion object { fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) } }
}
