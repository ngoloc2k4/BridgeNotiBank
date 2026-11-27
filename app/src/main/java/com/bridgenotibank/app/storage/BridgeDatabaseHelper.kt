package com.bridgenotibank.app.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.bridgenotibank.app.mode.AppMode
import com.bridgenotibank.app.mode.ModeStateStore

interface SettingsStore {
    fun getSetting(key: String, defaultValue: String = ""): String
    fun putSetting(key: String, value: String)
}

class BridgeDatabaseHelper(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, BridgeSchemaMigrations.CURRENT_VERSION),
    ModeStateStore,
    SettingsStore {

    companion object {
        private const val DB_NAME = "bridgenotibank.db"
        private const val KEY_ACTIVE_MODE = "active_mode"
        private const val KEY_USE_ALARM = "tingting_use_alarm"
        private const val KEY_SENDER_TTS = "sender_tts_enabled"
        private const val KEY_RECEIVER_TTS = "receiver_tts_enabled"
    }

    override fun onCreate(db: SQLiteDatabase) {
        for (sql in BridgeSchemaMigrations.V1_STATEMENTS) {
            db.execSQL(sql)
        }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    @Synchronized
    override fun getSetting(key: String, defaultValue: String): String {
        readableDatabase.rawQuery(
            "SELECT value FROM settings WHERE key = ?",
            arrayOf(key)
        ).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getString(0) else defaultValue
        }
    }

    @Synchronized
    override fun putSetting(key: String, value: String) {
        val values = ContentValues().apply {
            put("key", key)
            put("value", value)
        }
        writableDatabase.insertWithOnConflict(
            "settings",
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    override fun loadMode(): AppMode = AppMode.fromString(getSetting(KEY_ACTIVE_MODE, AppMode.STOPPED.name))

    override fun saveMode(mode: AppMode) {
        putSetting(KEY_ACTIVE_MODE, mode.name)
    }

    fun isTingTingEnabled(mode: AppMode): Boolean {
        if (mode == AppMode.STOPPED) return false
        return getSetting("tingting_enabled_${mode.name.lowercase()}", "true") == "true"
    }

    fun setTingTingEnabled(mode: AppMode, enabled: Boolean) {
        putSetting("tingting_enabled_${mode.name.lowercase()}", enabled.toString())
    }

    fun isUseAlarmAudio(): Boolean = getSetting(KEY_USE_ALARM, "false") == "true"

    fun setUseAlarmAudio(enabled: Boolean) {
        putSetting(KEY_USE_ALARM, enabled.toString())
    }

    fun isSenderTtsEnabled(): Boolean = getSetting(KEY_SENDER_TTS, "false") == "true"

    fun setSenderTtsEnabled(enabled: Boolean) {
        putSetting(KEY_SENDER_TTS, enabled.toString())
    }

    fun isReceiverTtsEnabled(): Boolean = getSetting(KEY_RECEIVER_TTS, "false") == "true"

    fun setReceiverTtsEnabled(enabled: Boolean) {
        putSetting(KEY_RECEIVER_TTS, enabled.toString())
    }

    @Synchronized
    fun getAllowedPackages(): Set<String> {
        val out = LinkedHashSet<String>()
        readableDatabase.rawQuery("SELECT package_name FROM allowed_packages", null).use { c ->
            while (c.moveToNext()) {
                out.add(c.getString(0))
            }
        }
        return out
    }

    @Synchronized
    fun isPackageAllowed(packageName: String): Boolean {
        readableDatabase.rawQuery(
            "SELECT 1 FROM allowed_packages WHERE package_name = ? LIMIT 1",
            arrayOf(packageName.trim())
        ).use { c ->
            return c.moveToFirst()
        }
    }

    @Synchronized
    fun setPackageAllowed(packageName: String, displayName: String, allowed: Boolean, nowMs: Long = System.currentTimeMillis()) {
        if (allowed) {
            val values = ContentValues().apply {
                put("package_name", packageName.trim())
                put("display_name", displayName.trim())
                put("added_at", nowMs)
            }
            writableDatabase.insertWithOnConflict("allowed_packages", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        } else {
            writableDatabase.delete("allowed_packages", "package_name = ?", arrayOf(packageName.trim()))
        }
    }

    @Synchronized
    fun seedDefaultBankAppsIfEmpty() {
        val existing = getAllowedPackages()
        if (existing.isEmpty()) {
            val defaultApps = listOf(
                "com.VCB" to "Vietcombank",
                "com.mbmobile" to "MB Bank",
                "vn.com.techcombank.bb.app" to "Techcombank",
                "com.vpb.neo" to "VPBank",
                "mobile.acb.com.vn" to "ACB",
                "com.vnpay.bidv" to "BIDV",
                "com.vnpay.agribank" to "Agribank",
                "com.tpb.mb.gprsandroid" to "TPBank",
                "com.vietinbank.ipay" to "VietinBank",
                "com.mservice.momopay" to "MoMo",
                "vn.com.vng.zalopay" to "ZaloPay"
            )
            val now = System.currentTimeMillis()
            writableDatabase.beginTransaction()
            try {
                for ((pkg, name) in defaultApps) {
                    val values = ContentValues().apply {
                        put("package_name", pkg)
                        put("display_name", name)
                        put("added_at", now)
                    }
                    writableDatabase.insertWithOnConflict("allowed_packages", null, values, SQLiteDatabase.CONFLICT_REPLACE)
                }
                writableDatabase.setTransactionSuccessful()
            } finally {
                writableDatabase.endTransaction()
            }
        }
    }

    @Synchronized
    fun getSchemaDiagnostics(): String {
        val tables = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY name",
            null
        ).use { c ->
            while (c.moveToNext()) {
                tables.add(c.getString(0))
            }
        }
        return "DB v${BridgeSchemaMigrations.CURRENT_VERSION} tables=${tables.joinToString(",")}"
    }
}
