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

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        for (sql in BridgeSchemaMigrations.V1_STATEMENTS) {
            // Đợt 17: không nuốt lỗi tạo bảng/index im lặng nữa. Vẫn
            // không crash onOpen (bảng thiếu sẽ lỗi rõ ở truy vấn sau),
            // nhưng log đủ để chẩn đoán thay vì mất dấu hoàn toàn.
            runCatching { db.execSQL(sql) }.onFailure {
                android.util.Log.e(
                    "BridgeDatabaseHelper",
                    "Schema statement failed: ${sql.lineSequence().firstOrNull()?.trim()}",
                    it
                )
            }
        }
        migrateQuietHoursAllowSender(db)
        migrateDot5PerDeviceKeys(db)
        migrateDot25AlertedAt(db)
    }

    private fun tableColumns(db: SQLiteDatabase, table: String): Set<String> {
        val out = HashSet<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                if (nameIdx >= 0) out.add(c.getString(nameIdx))
            }
        }
        return out
    }

    /**
     * Đợt 5: khóa riêng từng thiết bị trên bản đã cài.
     * - paired_devices: ADD COLUMN channel_topic/aes_key_enc/protocol_version
     *   nếu thiếu (dòng cũ giữ nguyên, topic/khóa rỗng = kênh chung cũ,
     *   phải ghép lại v4 mới nhận được).
     * - delivery_queue: dựng lại bảng thêm device_id vào khóa chính,
     *   copy nguyên dòng cũ với device_id = '' (dòng ntfy cũ thuộc kênh
     *   chung đã ngừng, worker sẽ đánh FAILED rõ ràng thay vì gửi âm thầm).
     * Inbox/hàng đợi/cấu hình Telegram không bị đụng tới.
     */
    private fun migrateDot5PerDeviceKeys(db: SQLiteDatabase) {
        runCatching {
            val pairedCols = tableColumns(db, "paired_devices")
            if (pairedCols.isNotEmpty()) {
                if ("channel_topic" !in pairedCols) {
                    db.execSQL(
                        "ALTER TABLE paired_devices ADD COLUMN channel_topic TEXT NOT NULL DEFAULT ''"
                    )
                }
                if ("aes_key_enc" !in pairedCols) {
                    db.execSQL(
                        "ALTER TABLE paired_devices ADD COLUMN aes_key_enc TEXT NOT NULL DEFAULT ''"
                    )
                }
                if ("protocol_version" !in pairedCols) {
                    db.execSQL(
                        "ALTER TABLE paired_devices ADD COLUMN protocol_version INTEGER NOT NULL DEFAULT 0"
                    )
                }
            }
            val queueCols = tableColumns(db, "delivery_queue")
            if (queueCols.isNotEmpty() && "device_id" !in queueCols) {
                db.beginTransaction()
                try {
                    db.execSQL(
                        """
                        CREATE TABLE delivery_queue_new (
                            event_id TEXT NOT NULL,
                            channel TEXT NOT NULL CHECK (channel IN ('NTFY', 'TELEGRAM')),
                            device_id TEXT NOT NULL DEFAULT '',
                            status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
                            attempts INTEGER NOT NULL DEFAULT 0,
                            next_attempt_at INTEGER NOT NULL DEFAULT 0,
                            created_at INTEGER NOT NULL,
                            last_error TEXT,
                            bank_label TEXT NOT NULL,
                            amount_minor INTEGER NOT NULL CHECK (amount_minor > 0),
                            memo TEXT,
                            tx_id TEXT NOT NULL DEFAULT '',
                            timestamp_ms INTEGER NOT NULL,
                            source_package TEXT NOT NULL,
                            PRIMARY KEY (event_id, channel, device_id)
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        "INSERT INTO delivery_queue_new (event_id, channel, device_id, status, attempts, " +
                            "next_attempt_at, created_at, last_error, bank_label, amount_minor, memo, tx_id, " +
                            "timestamp_ms, source_package) " +
                            "SELECT event_id, channel, '', status, attempts, next_attempt_at, created_at, " +
                            "last_error, bank_label, amount_minor, memo, tx_id, timestamp_ms, source_package " +
                            "FROM delivery_queue"
                    )
                    db.execSQL("DROP TABLE delivery_queue")
                    db.execSQL("ALTER TABLE delivery_queue_new RENAME TO delivery_queue")
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS idx_delivery_queue_due " +
                            "ON delivery_queue (status, next_attempt_at)"
                    )
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }
            }
        }.onFailure {
            android.util.Log.e("BridgeDatabaseHelper", "Dot5 migration failed", it)
        }
    }

    /**
     * Đợt 4: bản đã cài có CHECK chỉ RECEIVER/POS nên không lưu được lịch
     * im lặng SENDER. Dựng lại bảng giữ nguyên dòng cũ, một lần duy nhất
     * (kiểm tra sql trong sqlite_master).
     */
    private fun migrateQuietHoursAllowSender(db: SQLiteDatabase) {
        runCatching {
            val sql = db.rawQuery(
                "SELECT sql FROM sqlite_master WHERE type='table' AND name='quiet_hours_schedule'",
                null
            ).use { c -> if (c.moveToFirst()) c.getString(0) ?: "" else "" }
            if (sql.isEmpty() || sql.contains("'SENDER'")) return
            db.beginTransaction()
            try {
                db.execSQL(
                    """
                    CREATE TABLE quiet_hours_schedule_new (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        mode TEXT NOT NULL CHECK (mode IN ('SENDER', 'RECEIVER', 'POS')),
                        day_of_week INTEGER NOT NULL CHECK (day_of_week BETWEEN 1 AND 7),
                        start_minute INTEGER NOT NULL CHECK (start_minute BETWEEN 0 AND 1439),
                        end_minute INTEGER NOT NULL CHECK (end_minute BETWEEN 1 AND 1440),
                        enabled INTEGER NOT NULL DEFAULT 1
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "INSERT INTO quiet_hours_schedule_new (id, mode, day_of_week, start_minute, end_minute, enabled) " +
                        "SELECT id, mode, day_of_week, start_minute, end_minute, enabled FROM quiet_hours_schedule"
                )
                db.execSQL("DROP TABLE quiet_hours_schedule")
                db.execSQL("ALTER TABLE quiet_hours_schedule_new RENAME TO quiet_hours_schedule")
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }.onFailure {
            android.util.Log.e("BridgeDatabaseHelper", "Quiet hours migration failed", it)
        }
    }

    /**
     * Đợt 25: cột alerted_at cho inbox trên bản đã cài. Chỉ khi cột
     * vừa được thêm mới backfill alerted_at = persisted_at cho dòng
     * cũ (coi như đã alert, không chuông lại hàng loạt khi replay).
     * Backfill KHÔNG chạy lại ở các lần mở sau: dòng mới insert với
     * alerted_at NULL mà crash trước alert phải giữ NULL qua restart
     * để replay alert lại, backfill lại sẽ nuốt mất chuông đó.
     * ADD COLUMN + backfill trong một transaction.
     */
    private fun migrateDot25AlertedAt(db: SQLiteDatabase) {
        runCatching {
            val cols = tableColumns(db, "inbox")
            if (cols.isEmpty() || "alerted_at" in cols) return
            db.beginTransaction()
            try {
                db.execSQL("ALTER TABLE inbox ADD COLUMN alerted_at INTEGER")
                db.execSQL(
                    "UPDATE inbox SET alerted_at = persisted_at WHERE alerted_at IS NULL"
                )
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }.onFailure {
            android.util.Log.e("BridgeDatabaseHelper", "Dot25 alerted_at migration failed", it)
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
            setPackageUserDisabled(packageName, false)
        } else {
            writableDatabase.delete("allowed_packages", "package_name = ?", arrayOf(packageName.trim()))
            setPackageUserDisabled(packageName, true)
        }
    }

    fun isPackageUserDisabled(packageName: String): Boolean =
        getSetting("disabled_pkg_${packageName.trim().lowercase()}", "false") == "true"

    fun setPackageUserDisabled(packageName: String, disabled: Boolean) {
        putSetting("disabled_pkg_${packageName.trim().lowercase()}", disabled.toString())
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
    fun insertRawNotification(
        packageName: String,
        bankLabel: String,
        title: String,
        text: String,
        bigText: String,
        postTime: Long = System.currentTimeMillis()
    ): Long {
        val cv = ContentValues().apply {
            put("package_name", packageName.trim())
            put("bank_label", bankLabel.trim())
            put("title", title.trim())
            put("text", text.trim())
            put("big_text", bigText.trim())
            put("post_time", postTime)
        }
        return writableDatabase.insert("raw_notifications", null, cv)
    }

    @Synchronized
    fun getRawNotifications(packageName: String? = null, limit: Int = 30): List<RawNotificationRecord> {
        val out = mutableListOf<RawNotificationRecord>()
        val hasPkg = !packageName.isNullOrBlank()
        val query = if (hasPkg) {
            "SELECT id, package_name, bank_label, title, text, big_text, post_time FROM raw_notifications WHERE package_name = ? ORDER BY post_time DESC LIMIT ?"
        } else {
            "SELECT id, package_name, bank_label, title, text, big_text, post_time FROM raw_notifications ORDER BY post_time DESC LIMIT ?"
        }
        val args = if (hasPkg) arrayOf(packageName!!.trim(), limit.toString()) else arrayOf(limit.toString())
        readableDatabase.rawQuery(query, args).use { c ->
            while (c.moveToNext()) {
                out.add(
                    RawNotificationRecord(
                        id = c.getLong(0),
                        packageName = c.getString(1),
                        bankLabel = c.getString(2),
                        title = c.getString(3),
                        text = c.getString(4),
                        bigText = c.getString(5),
                        postTime = c.getLong(6)
                    )
                )
            }
        }
        return out
    }

    /**
     * Đợt 27: xóa tin mẫu regex do nút "Tạo tin mẫu" của bản cũ ghi
     * vào raw_notifications thật (nội dung mẫu cố định, nhận diện
     * chính xác). Tin thật của ngân hàng không khớp mẫu này.
     */
    @Synchronized
    fun deleteGeneratedRawSamples(): Int =
        writableDatabase.delete(
            "raw_notifications",
            "title = ? AND text LIKE ?",
            arrayOf(
                "Biến động số dư",
                "TK 123456789 +250,000VND vao 12:30. ND: Khach chuyen tien mua hang. GD 883921%"
            )
        )

    /** Đợt 3: xóa raw thông báo cũ hơn [cutoffMs], trả số dòng đã xóa. */
    @Synchronized
    fun pruneRawNotificationsOlderThan(cutoffMs: Long): Int {
        return writableDatabase.delete(
            "raw_notifications",
            "post_time < ?",
            arrayOf(cutoffMs.toString())
        )
    }

    /**
     * Đợt 5: ghi thiết bị kèm topic + khóa riêng của chính máy đó.
     * [aesKeyEnc] đã mã hóa bằng Keystore (xem PairedDeviceStore),
     * tuyệt đối không truyền khóa plaintext vào đây.
     */
    @Synchronized
    fun upsertPairedDevice(
        deviceId: String,
        deviceName: String,
        nonce: String,
        pairedAtMs: Long,
        channelTopic: String = "",
        aesKeyEnc: String = "",
        protocolVersion: Int = 0
    ) {
        val cv = ContentValues().apply {
            put("device_id", deviceId.trim())
            put("device_name", deviceName.trim())
            put("paired_at", pairedAtMs)
            put("last_nonce", nonce.trim())
            put("needs_repair", 0)
            put("channel_topic", channelTopic.trim())
            put("aes_key_enc", aesKeyEnc)
            put("protocol_version", protocolVersion)
        }
        writableDatabase.insertWithOnConflict(
            "paired_devices", null, cv, SQLiteDatabase.CONFLICT_REPLACE
        )
    }

    @Synchronized
    fun getPairedDevices(): List<PairedDeviceRecord> {
        val out = mutableListOf<PairedDeviceRecord>()
        readableDatabase.rawQuery(
            "SELECT device_id, device_name, paired_at, last_nonce, needs_repair, " +
                "channel_topic, aes_key_enc, protocol_version " +
                "FROM paired_devices ORDER BY paired_at ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    PairedDeviceRecord(
                        deviceId = c.getString(0),
                        deviceName = c.getString(1),
                        pairedAtMs = c.getLong(2),
                        lastNonce = c.getString(3),
                        needsRepair = c.getInt(4) != 0,
                        channelTopic = c.getString(5) ?: "",
                        aesKeyEnc = c.getString(6) ?: "",
                        protocolVersion = c.getInt(7)
                    )
                )
            }
        }
        return out
    }

    @Synchronized
    fun getPairedDevice(deviceId: String): PairedDeviceRecord? =
        getPairedDevices().firstOrNull { it.deviceId == deviceId.trim() }

    /**
     * Đổi topic/khóa riêng của đúng một máy (xoay khóa thủ công): máy đó
     * phải ghép lại để nhận khóa mới, các máy khác không bị ảnh hưởng.
     */
    @Synchronized
    fun updatePairedDeviceCredentials(deviceId: String, channelTopic: String, aesKeyEnc: String) {
        val cv = ContentValues().apply {
            put("channel_topic", channelTopic.trim())
            put("aes_key_enc", aesKeyEnc)
            put("needs_repair", 1)
        }
        writableDatabase.update(
            "paired_devices", cv, "device_id = ?", arrayOf(deviceId.trim())
        )
    }

    @Synchronized
    fun deletePairedDevice(deviceId: String) {
        writableDatabase.delete("paired_devices", "device_id = ?", arrayOf(deviceId.trim()))
    }

    /** Mọi máy trong sổ phải ghép lại (chỉ dùng khi đổi khóa toàn bộ). */
    @Synchronized
    fun markAllPairedDevicesNeedRepair() {
        val cv = ContentValues().apply { put("needs_repair", 1) }
        writableDatabase.update("paired_devices", cv, null, null)
    }

    @Synchronized
    fun clearPairedDevices() {
        writableDatabase.delete("paired_devices", null, null)
    }

    @Synchronized
    fun getCustomRegex(packageName: String): CustomAppRegexConfig? {
        readableDatabase.rawQuery(
            "SELECT package_name, amount_regex, memo_regex, txid_regex, updated_at FROM custom_app_regex WHERE package_name = ? LIMIT 1",
            arrayOf(packageName.trim())
        ).use { c ->
            if (c.moveToFirst()) {
                return CustomAppRegexConfig(
                    packageName = c.getString(0),
                    amountRegex = c.getString(1),
                    memoRegex = c.getString(2),
                    txIdRegex = c.getString(3),
                    updatedAt = c.getLong(4)
                )
            }
        }
        return null
    }

    @Synchronized
    fun saveCustomRegex(config: CustomAppRegexConfig) {
        val cv = ContentValues().apply {
            put("package_name", config.packageName.trim())
            put("amount_regex", config.amountRegex.trim())
            put("memo_regex", config.memoRegex.trim())
            put("txid_regex", config.txIdRegex.trim())
            put("updated_at", config.updatedAt)
        }
        writableDatabase.insertWithOnConflict("custom_app_regex", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun deleteCustomRegex(packageName: String) {
        writableDatabase.delete("custom_app_regex", "package_name = ?", arrayOf(packageName.trim()))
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

data class RawNotificationRecord(
    val id: Long,
    val packageName: String,
    val bankLabel: String,
    val title: String,
    val text: String,
    val bigText: String,
    val postTime: Long
)

data class CustomAppRegexConfig(
    val packageName: String,
    val amountRegex: String,
    val memoRegex: String,
    val txIdRegex: String,
    val updatedAt: Long = System.currentTimeMillis()
)

data class PairedDeviceRecord(
    val deviceId: String,
    val deviceName: String,
    val pairedAtMs: Long,
    val lastNonce: String,
    val needsRepair: Boolean,
    /** Topic ntfy riêng của máy này (đợt 5); rỗng = ghép kiểu kênh chung cũ. */
    val channelTopic: String = "",
    /** Khóa AES riêng đã mã hóa bằng Keystore; rỗng = chưa có khóa riêng. */
    val aesKeyEnc: String = "",
    val protocolVersion: Int = 0
) {
    /** Máy nhận được giao dịch ngay: có topic/khóa riêng và không chờ ghép lại. */
    val isActive: Boolean
        get() = !needsRepair && channelTopic.isNotBlank() && aesKeyEnc.isNotBlank()
}
