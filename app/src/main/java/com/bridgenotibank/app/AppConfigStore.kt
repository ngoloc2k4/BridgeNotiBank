package com.bridgenotibank.app

import android.content.Context
import android.os.Build
import android.util.Log
import com.bridgenotibank.app.crypto.Base64Compat
import com.bridgenotibank.app.crypto.CryptoHelper
import com.bridgenotibank.app.mode.AppMode
import com.bridgenotibank.app.update.PendingInstall
import java.util.UUID

/**
 * Unified SharedPreferences store for ntfy, Telegram, Audio & App Configuration.
 */
/**
 * Seam mã hóa secret để test fail-closed không cần AndroidKeyStore thật.
 * encrypt trả null = thất bại, tuyệt đối không lưu plaintext thay thế.
 */
interface SecretCipher {
    fun encrypt(plainText: String): String?
    fun decrypt(encoded: String): String?
}

class AppConfigStore(
    context: Context,
    private val secretCipher: SecretCipher = AndroidKeystoreSecretCipher()
) {

    private val appContext = context.applicationContext
    private val prefs = context.getSharedPreferences("bridgenotibank_app_config", Context.MODE_PRIVATE)

    /**
     * Lỗi secret gần nhất đọc được (lưu/giải mã/migrate thất bại), null nếu ổn.
     * UI hiện cờ này để người dùng biết phải nhập lại, thay vì im lặng.
     */
    var lastSecretError: String?
        get() = prefs.getString(KEY_SECRET_ERROR, null)
        private set(value) {
            if (value == null) {
                prefs.edit().remove(KEY_SECRET_ERROR).apply()
            } else {
                prefs.edit().putString(KEY_SECRET_ERROR, value).apply()
            }
        }

    var hasSelectedMode: Boolean
        get() = prefs.getBoolean(KEY_HAS_SELECTED_MODE, false)
        set(value) = prefs.edit().putBoolean(KEY_HAS_SELECTED_MODE, value).apply()

    var activeMode: AppMode
        get() = AppMode.fromString(prefs.getString(KEY_ACTIVE_MODE, AppMode.POS.name))
        set(value) = prefs.edit().putString(KEY_ACTIVE_MODE, value.name).apply()

    var deviceId: String
        get() {
            val saved = prefs.getString(KEY_DEVICE_ID, null)
            return if (!saved.isNullOrBlank()) {
                saved
            } else {
                val def = newDeviceId(Build.MODEL, UUID.randomUUID().toString())
                prefs.edit().putString(KEY_DEVICE_ID, def).apply()
                def
            }
        }
        set(value) = prefs.edit().putString(KEY_DEVICE_ID, value.trim()).apply()

    var telegramBotToken: String
        get() = getSecret(KEY_TELEGRAM_BOT_TOKEN)
        set(value) { putSecret(KEY_TELEGRAM_BOT_TOKEN, value.trim()) }

    var telegramTargetUserId: String
        get() = prefs.getString(KEY_TELEGRAM_TARGET_USER_ID, "") ?: ""
        set(value) = prefs.edit().putString(KEY_TELEGRAM_TARGET_USER_ID, value.trim()).apply()

    var telegramGroupId: String
        get() = prefs.getString(KEY_TELEGRAM_GROUP_ID, "") ?: ""
        set(value) = prefs.edit().putString(KEY_TELEGRAM_GROUP_ID, value.trim()).apply()

    var telegramTopicId: String
        get() = prefs.getString(KEY_TELEGRAM_TOPIC_ID, "") ?: ""
        set(value) = prefs.edit().putString(KEY_TELEGRAM_TOPIC_ID, value.trim()).apply()

    var telegramEnabled: Boolean
        get() = prefs.getBoolean(KEY_TELEGRAM_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_TELEGRAM_ENABLED, value).apply()

    var telegramMessageTemplate: String
        get() = prefs.getString(KEY_TELEGRAM_TEMPLATE, DEFAULT_TELEGRAM_TEMPLATE) ?: DEFAULT_TELEGRAM_TEMPLATE
        set(value) = prefs.edit().putString(KEY_TELEGRAM_TEMPLATE, value).apply()

    var tingtingEnabled: Boolean
        get() = prefs.getBoolean(KEY_TINGTING_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_TINGTING_ENABLED, value).apply()

    var ttsEnabled: Boolean
        get() = prefs.getBoolean(KEY_TTS_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_TTS_ENABLED, value).apply()

    var useAlarmAudio: Boolean
        get() = prefs.getBoolean(KEY_USE_ALARM, false)
        set(value) = prefs.edit().putBoolean(KEY_USE_ALARM, value).apply()

    var ttsSpeechRate: Float
        get() = prefs.getFloat(KEY_TTS_SPEECH_RATE, 1.0f).coerceIn(0.8f, 1.3f)
        set(value) = prefs.edit().putFloat(KEY_TTS_SPEECH_RATE, value.coerceIn(0.8f, 1.3f)).apply()

    /** Đợt 13: cao độ giọng đọc, áp cho cả hai ngôn ngữ. */
    var ttsPitch: Float
        get() = prefs.getFloat(KEY_TTS_PITCH, 1.0f).coerceIn(0.8f, 1.2f)
        set(value) = prefs.edit().putFloat(KEY_TTS_PITCH, value.coerceIn(0.8f, 1.2f)).apply()

    /**
     * Đợt 13: ngôn ngữ đọc TTS. Mặc định chỉ tiếng Việt như hành vi cũ,
     * nâng cấp từ bản trước không đổi cách đọc cho tới khi Lộc chọn khác.
     */
    var ttsLanguageMode: com.bridgenotibank.app.audio.TtsLanguageMode
        get() = com.bridgenotibank.app.audio.TtsLanguageMode.fromString(
            prefs.getString(KEY_TTS_LANGUAGE_MODE, null)
        )
        set(value) = prefs.edit().putString(KEY_TTS_LANGUAGE_MODE, value.name).apply()

    /** Đợt 13: mẫu câu TTS tiếng Việt tùy chỉnh. */
    var ttsTemplateVi: String
        get() = prefs.getString(
            KEY_TTS_TEMPLATE_VI,
            com.bridgenotibank.app.audio.TtsSpeechPlan.DEFAULT_TEMPLATE_VI
        ) ?: com.bridgenotibank.app.audio.TtsSpeechPlan.DEFAULT_TEMPLATE_VI
        set(value) = prefs.edit().putString(KEY_TTS_TEMPLATE_VI, value).apply()

    /** Đợt 13: mẫu câu TTS tiếng Anh tùy chỉnh. */
    var ttsTemplateEn: String
        get() = prefs.getString(
            KEY_TTS_TEMPLATE_EN,
            com.bridgenotibank.app.audio.TtsSpeechPlan.DEFAULT_TEMPLATE_EN
        ) ?: com.bridgenotibank.app.audio.TtsSpeechPlan.DEFAULT_TEMPLATE_EN
        set(value) = prefs.edit().putString(KEY_TTS_TEMPLATE_EN, value).apply()

    // Cặp ngôn ngữ TTS tự chọn (vd vi-KO, ko-VN, ko-EN); chưa chọn
    // thì di trú từ chế độ Việt/Anh cũ.
    var ttsFirstLanguageTag: String
        get() = prefs.getString(KEY_TTS_LANG_FIRST, null)
            ?: ttsSpeechSettingsMigrated().firstLanguageTag
        set(value) = prefs.edit().putString(KEY_TTS_LANG_FIRST, value).apply()

    var ttsSecondLanguageTag: String?
        get() = if (prefs.contains(KEY_TTS_LANG_SECOND)) {
            prefs.getString(KEY_TTS_LANG_SECOND, null)?.ifBlank { null }
        } else {
            ttsSpeechSettingsMigrated().secondLanguageTag
        }
        set(value) = prefs.edit()
            .putString(KEY_TTS_LANG_SECOND, value ?: "").apply()

    var ttsTemplateFirst: String
        get() = prefs.getString(KEY_TTS_TEMPLATE_FIRST, null)
            ?: ttsSpeechSettingsMigrated().templateFirst
        set(value) = prefs.edit().putString(KEY_TTS_TEMPLATE_FIRST, value).apply()

    var ttsTemplateSecond: String
        get() = prefs.getString(KEY_TTS_TEMPLATE_SECOND, null)
            ?: ttsSpeechSettingsMigrated().templateSecond
        set(value) = prefs.edit().putString(KEY_TTS_TEMPLATE_SECOND, value).apply()

    private fun ttsSpeechSettingsMigrated() =
        com.bridgenotibank.app.audio.TtsSpeechPlan.Settings.fromMode(
            ttsLanguageMode, ttsTemplateVi, ttsTemplateEn
        )

    fun ttsSpeechSettings(): com.bridgenotibank.app.audio.TtsSpeechPlan.Settings =
        com.bridgenotibank.app.audio.TtsSpeechPlan.Settings(
            firstLanguageTag = ttsFirstLanguageTag,
            secondLanguageTag = ttsSecondLanguageTag,
            templateFirst = ttsTemplateFirst,
            templateSecond = ttsTemplateSecond
        )

    var overlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_OVERLAY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_OVERLAY_ENABLED, value).apply()

    var ntfyServerUrl: String
        get() = prefs.getString(KEY_NTFY_SERVER_URL, "https://ntfy.sh") ?: "https://ntfy.sh"
        set(value) = prefs.edit().putString(KEY_NTFY_SERVER_URL, value.trim().trimEnd('/')).apply()

    var ntfyChannelTopic: String
        get() = prefs.getString(KEY_NTFY_CHANNEL_TOPIC, "") ?: ""
        set(value) = prefs.edit().putString(KEY_NTFY_CHANNEL_TOPIC, value.trim()).apply()

    var ntfyAesKey: String
        get() = getSecret(KEY_NTFY_AES_KEY)
        set(value) { putSecret(KEY_NTFY_AES_KEY, value.trim()) }

    var ntfyEnabled: Boolean
        get() = prefs.getBoolean(KEY_NTFY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_NTFY_ENABLED, value).apply()

    var ntfyLastSyncId: String
        get() = prefs.getString(KEY_NTFY_LAST_SYNC_ID, "") ?: ""
        set(value) {
            val editor = prefs.edit().putString(KEY_NTFY_LAST_SYNC_ID, value.trim())
            // Xóa cursor (hủy/ghép lại) thì xóa luôn topic gắn kèm đợt 14.
            if (value.isBlank()) editor.remove(KEY_NTFY_LAST_SYNC_TOPIC)
            editor.apply()
        }

    /** Đợt 14: topic mà [ntfyLastSyncId] thuộc về; rỗng = cursor bản cũ. */
    var ntfyLastSyncTopic: String
        get() = prefs.getString(KEY_NTFY_LAST_SYNC_TOPIC, "") ?: ""
        set(value) = prefs.edit().putString(KEY_NTFY_LAST_SYNC_TOPIC, value.trim()).apply()

    /** Tiến cursor kèm topic trong một lần ghi, không để lệch nhau. */
    fun setNtfyCursor(cursorId: String, topic: String) {
        prefs.edit()
            .putString(KEY_NTFY_LAST_SYNC_ID, cursorId.trim())
            .putString(KEY_NTFY_LAST_SYNC_TOPIC, topic.trim())
            .apply()
    }

    /**
     * Đợt 14: bảng đếm lần xử lý thất bại theo msg.id ntfy (dead-letter),
     * serialize bởi ReceiverStreamPolicy. Lưu prefs để restart app không
     * reset bộ đếm rồi replay tin lỗi vĩnh viễn mãi.
     */
    var ntfyProcessingFailures: String
        get() = prefs.getString(KEY_NTFY_PROCESSING_FAILURES, "") ?: ""
        set(value) = prefs.edit().putString(KEY_NTFY_PROCESSING_FAILURES, value).apply()

    /**
     * Đợt 5 phía máy nhận: phiên bản giao thức của lần ghép gần nhất.
     * 0 = chưa từng ghép v4 (kênh dùng chung cũ hoặc chưa ghép).
     */
    var pairingProtocolVersion: Int
        get() = prefs.getInt(KEY_PAIRING_PROTOCOL_VERSION, 0)
        set(value) = prefs.edit().putInt(KEY_PAIRING_PROTOCOL_VERSION, value).apply()

    /** Máy nhận đang giữ kênh dùng chung cũ (trước đợt 5), phải ghép lại v4. */
    val hasLegacySharedChannel: Boolean
        get() = ntfyChannelTopic.isNotBlank() && ntfyAesKey.isNotBlank() &&
            pairingProtocolVersion < CryptoHelper.PAIRING_PROTOCOL_VERSION

    var lastInboxPruneMs: Long
        get() = prefs.getLong(KEY_LAST_INBOX_PRUNE_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_INBOX_PRUNE_MS, value).apply()

    /**
     * Đợt 20: giờ hiện tại đã qua guard nhảy đồng hồ (xem
     * [com.bridgenotibank.app.util.ClockGuardPolicy]). Mọi prune theo
     * tuổi dữ liệu và expireOverdue hàng chờ gửi phải dùng giờ này thay
     * vì System.currentTimeMillis() thô, để một lần đồng hồ nhảy xa
     * không xóa lịch sử/khóa dedupe hay đánh FAILED hàng loạt dòng
     * PENDING còn hạn. Trạng thái neo lưu trong prefs, khóa chung cho
     * mọi instance để hai luồng không ghi đè mốc neo của nhau.
     */
    fun trustedNowMs(): Long = synchronized(CLOCK_GUARD_LOCK) {
        val state = com.bridgenotibank.app.util.ClockGuardPolicy.State(
            anchorWallMs = prefs.getLong(KEY_CLOCK_ANCHOR_WALL_MS, 0L),
            anchorElapsedMs = prefs.getLong(KEY_CLOCK_ANCHOR_ELAPSED_MS, -1L),
            anchorBootCount = prefs.getInt(KEY_CLOCK_ANCHOR_BOOT_COUNT, -1),
            deviationSinceElapsedMs = prefs.getLong(KEY_CLOCK_DEVIATION_SINCE_MS, -1L)
        )
        val bootCount = runCatching {
            android.provider.Settings.Global.getInt(
                appContext.contentResolver,
                android.provider.Settings.Global.BOOT_COUNT,
                -1
            )
        }.getOrDefault(-1)
        val decision = com.bridgenotibank.app.util.ClockGuardPolicy.decide(
            state = state,
            wallNowMs = System.currentTimeMillis(),
            elapsedNowMs = android.os.SystemClock.elapsedRealtime(),
            bootCount = bootCount
        )
        if (decision.state != state) {
            prefs.edit()
                .putLong(KEY_CLOCK_ANCHOR_WALL_MS, decision.state.anchorWallMs)
                .putLong(KEY_CLOCK_ANCHOR_ELAPSED_MS, decision.state.anchorElapsedMs)
                .putInt(KEY_CLOCK_ANCHOR_BOOT_COUNT, decision.state.anchorBootCount)
                .putLong(
                    KEY_CLOCK_DEVIATION_SINCE_MS,
                    decision.state.deviationSinceElapsedMs
                )
                .apply()
        }
        decision.trustedNowMs
    }

    /**
     * Đợt 19: tự động kiểm tra cập nhật. Mặc định BẬT (kể cả nâng cấp
     * từ bản cũ chưa có khóa này); tắt thì hủy lịch nền, kiểm tra thủ
     * công vẫn dùng được. Tự kiểm tra không bao giờ tự tải/tự cài.
     */
    var autoUpdateCheckEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_UPDATE_CHECK, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_UPDATE_CHECK, value).apply()

    /** Lần kiểm tra cập nhật gần nhất (kể cả lần lỗi), 0 = chưa từng. */
    var lastUpdateCheckMs: Long
        get() = prefs.getLong(KEY_LAST_UPDATE_CHECK_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_UPDATE_CHECK_MS, value).apply()

    /** Bản remote mới nhất đã biết từ lần kiểm tra thành công gần nhất. */
    var lastKnownRemoteVersionCode: Int
        get() = prefs.getInt(KEY_KNOWN_REMOTE_CODE, 0)
        set(value) = prefs.edit().putInt(KEY_KNOWN_REMOTE_CODE, value).apply()

    var lastKnownRemoteVersionName: String
        get() = prefs.getString(KEY_KNOWN_REMOTE_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_KNOWN_REMOTE_NAME, value).apply()

    var lastKnownRemoteApkName: String
        get() = prefs.getString(KEY_KNOWN_REMOTE_APK, "") ?: ""
        set(value) = prefs.edit().putString(KEY_KNOWN_REMOTE_APK, value).apply()

    var lastKnownRemoteApkSizeBytes: Long
        get() = prefs.getLong(KEY_KNOWN_REMOTE_APK_SIZE, 0L)
        set(value) = prefs.edit().putLong(KEY_KNOWN_REMOTE_APK_SIZE, value).apply()

    /** Phiên bản mới nhất đã nhắc bằng thông báo hệ thống (một lần/bản). */
    var lastNotifiedUpdateVersionCode: Int
        get() = prefs.getInt(KEY_NOTIFIED_UPDATE_CODE, 0)
        set(value) = prefs.edit().putInt(KEY_NOTIFIED_UPDATE_CODE, value).apply()

    /**
     * Đang tải/cài cập nhật từ lúc nào (0 = không). Tự kiểm tra bỏ qua
     * khi cờ này còn mới; cờ cũ quá 30 phút coi như sót lại sau crash.
     */
    var updateDownloadStartedMs: Long
        get() = prefs.getLong(KEY_UPDATE_DOWNLOAD_STARTED_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_UPDATE_DOWNLOAD_STARTED_MS, value).apply()

    /**
     * Đợt 25: lượt cài cập nhật đã tải + kiểm SHA-256 xong nhưng
     * chưa cài xong, lưu bền qua recreate/process death. Ghi bằng
     * commit() để không mất khi process chết ngay sau khi tải xong.
     * Null = không có lượt chờ.
     */
    var pendingInstall: PendingInstall?
        get() {
            val path = prefs.getString(KEY_PENDING_INSTALL_PATH, "") ?: ""
            if (path.isBlank()) return null
            return PendingInstall(
                apkPath = path,
                versionCode = prefs.getInt(KEY_PENDING_INSTALL_CODE, 0),
                versionName = prefs.getString(KEY_PENDING_INSTALL_NAME, "") ?: "",
                sha256 = prefs.getString(KEY_PENDING_INSTALL_SHA256, "") ?: "",
                savedAtMs = prefs.getLong(KEY_PENDING_INSTALL_SAVED_MS, 0L)
            )
        }
        set(value) {
            if (value == null) {
                clearPendingInstall()
            } else {
                savePendingInstall(value)
            }
        }

    /**
     * Đợt 26: lưu lượt cài chờ và trả kết quả commit() thật — ghi
     * đĩa lỗi thì caller phải báo rõ thay vì tưởng đã lưu bền.
     */
    fun savePendingInstall(value: PendingInstall): Boolean =
        prefs.edit()
            .putString(KEY_PENDING_INSTALL_PATH, value.apkPath)
            .putInt(KEY_PENDING_INSTALL_CODE, value.versionCode)
            .putString(KEY_PENDING_INSTALL_NAME, value.versionName)
            .putString(KEY_PENDING_INSTALL_SHA256, value.sha256)
            .putLong(KEY_PENDING_INSTALL_SAVED_MS, value.savedAtMs)
            .commit()

    fun clearPendingInstall(): Boolean =
        prefs.edit()
            .remove(KEY_PENDING_INSTALL_PATH)
            .remove(KEY_PENDING_INSTALL_CODE)
            .remove(KEY_PENDING_INSTALL_NAME)
            .remove(KEY_PENDING_INSTALL_SHA256)
            .remove(KEY_PENDING_INSTALL_SAVED_MS)
            .commit()

    val isUpdateDownloadBusy: Boolean
        get() {
            val started = updateDownloadStartedMs
            return started > 0L &&
                System.currentTimeMillis() - started in 0 until 30L * 60 * 1000
        }

    fun syncRuntimeConfigToDb(dbHelper: com.bridgenotibank.app.storage.BridgeDatabaseHelper) {
        dbHelper.saveMode(activeMode)
        dbHelper.setTingTingEnabled(AppMode.SENDER, tingtingEnabled)
        dbHelper.setTingTingEnabled(AppMode.RECEIVER, tingtingEnabled)
        dbHelper.setTingTingEnabled(AppMode.POS, tingtingEnabled)
        dbHelper.setSenderTtsEnabled(ttsEnabled)
        dbHelper.setReceiverTtsEnabled(ttsEnabled)
        dbHelper.setUseAlarmAudio(useAlarmAudio)
    }

    /** Lưu secret, trả false nếu Keystore lỗi và không ghi gì cả. */
    fun saveTelegramBotToken(value: String): Boolean = putSecret(KEY_TELEGRAM_BOT_TOKEN, value.trim())
    fun saveNtfyAesKey(value: String): Boolean = putSecret(KEY_NTFY_AES_KEY, value.trim())

    /**
     * Đợt 5: mã hóa secret để lưu ngoài prefs (khóa riêng từng thiết bị
     * trong bảng paired_devices). Trả null nếu Keystore lỗi — caller
     * fail-closed, không lưu plaintext. Định dạng "enc:v1:..." như prefs.
     */
    fun encryptSecretForStorage(plainText: String): String? {
        if (plainText.isEmpty()) return ""
        val encrypted = secretCipher.encrypt(plainText) ?: run {
            lastSecretError = "Không lưu được dữ liệu bảo mật (Keystore lỗi), vui lòng thử lại."
            return null
        }
        // Đợt 17: mã hóa thành công = Keystore đã hồi phục, xóa lỗi cũ
        // để UI không treo cảnh báo mãi sau khi đã ghép/lưu lại được.
        clearSaveErrorIfSet()
        return "$ENC_PREFIX$encrypted"
    }

    /** Giải mã secret dạng "enc:v1:..."; null nếu lỗi/không đúng định dạng. */
    fun decryptStoredSecret(stored: String): String? {
        if (stored.isEmpty()) return ""
        if (!stored.startsWith(ENC_PREFIX)) return null
        val decrypted = secretCipher.decrypt(stored.removePrefix(ENC_PREFIX))
        if (decrypted == null) {
            lastSecretError = "Không giải mã được dữ liệu bảo mật đã lưu, vui lòng ghép lại thiết bị."
        } else {
            clearDecryptErrorIfSet()
        }
        return decrypted
    }

    fun formatTelegramMessage(
        amount: String,
        bank: String,
        memo: String,
        txId: String,
        time: String,
        account: String = "***"
    ): String {
        val tpl = telegramMessageTemplate.ifBlank { DEFAULT_TELEGRAM_TEMPLATE }
        return tpl
            .replace("{amount}", escapeHtml(amount))
            .replace("{bank}", escapeHtml(bank))
            .replace("{content}", escapeHtml(memo))
            .replace("{memo}", escapeHtml(memo))
            .replace("{txId}", escapeHtml(txId))
            .replace("{time}", escapeHtml(time))
            .replace("{account}", escapeHtml(account))
    }

    private fun escapeHtml(text: String): String {
        return text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
    }

    private fun getSecret(key: String): String {
        val raw = prefs.getString(key, "") ?: ""
        if (raw.isEmpty()) return ""
        if (!raw.startsWith(ENC_PREFIX)) {
            // Secret legacy plaintext: migrate được thì mã hóa ngay,
            // không migrate được thì XÓA plaintext và báo nhập lại,
            // không bao giờ giữ/ trả plaintext khi Keystore lỗi.
            return if (putSecret(key, raw)) {
                raw
            } else {
                prefs.edit().remove(key).apply()
                Log.w(TAG, "Legacy plaintext secret for key=$key removed: Keystore unavailable, re-entry required")
                lastSecretError = "Không mã hóa được dữ liệu bảo mật cũ, vui lòng nhập lại thông tin kết nối."
                ""
            }
        }
        val decrypted = secretCipher.decrypt(raw.removePrefix(ENC_PREFIX))
        if (decrypted == null) {
            Log.w(TAG, "Decrypt failed for key=$key")
            lastSecretError = "Không giải mã được dữ liệu bảo mật đã lưu, vui lòng nhập lại thông tin kết nối."
            return ""
        }
        clearDecryptErrorIfSet()
        return decrypted
    }

    /**
     * Đợt 17: mã hóa thành công chỉ xóa lỗi LƯU cũ ("Không lưu được...").
     * Lỗi giải mã dữ liệu cũ vẫn giữ vì secret cũ có thể vẫn hỏng dù
     * Keystore đã mã hóa lại được.
     */
    private fun clearSaveErrorIfSet() {
        if (lastSecretError?.startsWith("Không lưu") == true) {
            lastSecretError = null
        }
    }

    /**
     * Đợt 17: giải mã thành công chỉ xóa lỗi GIẢI MÃ cũ. Lỗi LƯU (token
     * mới không lưu được) phải giữ nguyên dù đọc giá trị cũ vẫn ổn, nếu
     * không người dùng tưởng đã lưu xong.
     */
    private fun clearDecryptErrorIfSet() {
        if (lastSecretError?.startsWith("Không giải mã") == true) {
            lastSecretError = null
        }
    }

    /**
     * Fail-closed: mã hóa lỗi thì không ghi plaintext, không ghi đè giá trị
     * cũ, trả false để caller báo người dùng.
     */
    private fun putSecret(key: String, value: String): Boolean {
        if (value.isEmpty()) {
            prefs.edit().putString(key, "").apply()
            return true
        }
        val encrypted = secretCipher.encrypt(value)
        if (encrypted == null) {
            Log.w(TAG, "Keystore encryption failed for key=$key; secret NOT stored")
            lastSecretError = "Không lưu được dữ liệu bảo mật (Keystore lỗi), vui lòng thử lại."
            return false
        }
        prefs.edit().putString(key, "$ENC_PREFIX$encrypted").apply()
        lastSecretError = null
        return true
    }

    companion object {
        private const val TAG = "AppConfigStore"

        /**
         * Đợt 15 (mục 10): mã máy mới sinh suffix 12 ký tự hex (48-bit)
         * thay vì 6 ký tự (24-bit, dễ trùng/giả). Chỉ áp dụng khi máy
         * chưa có mã: mã đã lưu của máy đã ghép giữ nguyên, không phải
         * ghép lại. Thuần để test.
         */
        fun newDeviceId(model: String, uuid: String): String {
            val suffix = uuid.replace("-", "").lowercase()
                .filter { it in '0'..'9' || it in 'a'..'f' }
                .take(12)
                .padEnd(12, '0')
            return "pos-${model.replace(" ", "-").lowercase()}-$suffix"
        }
        private const val ENC_PREFIX = "enc:v1:"
        private const val KEY_SECRET_ERROR = "secret_error"
        const val DEFAULT_TELEGRAM_TEMPLATE = """🔔 <b>BIẾN ĐỘNG SỐ DƯ (+{amount})</b>
🏦 <b>Ngân hàng:</b> {bank}
<b>Số tiền:</b> +{amount}
📝 <b>Nội dung:</b> {content}
🔖 <b>Mã GD:</b> {txId}
⏰ <b>Thời gian:</b> {time}"""

        private const val KEY_HAS_SELECTED_MODE = "has_selected_mode"
        private const val KEY_ACTIVE_MODE = "active_mode"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_TELEGRAM_BOT_TOKEN = "telegram_bot_token"
        private const val KEY_TELEGRAM_TARGET_USER_ID = "telegram_target_user_id"
        private const val KEY_TELEGRAM_GROUP_ID = "telegram_group_id"
        private const val KEY_TELEGRAM_TOPIC_ID = "telegram_topic_id"
        private const val KEY_TELEGRAM_ENABLED = "telegram_enabled"
        private const val KEY_TELEGRAM_TEMPLATE = "telegram_msg_template"
        private const val KEY_TINGTING_ENABLED = "tingting_enabled"
        private const val KEY_TTS_ENABLED = "tts_enabled"
        private const val KEY_TTS_SPEECH_RATE = "tts_speech_rate"
        private const val KEY_TTS_PITCH = "tts_pitch"
        private const val KEY_TTS_LANGUAGE_MODE = "tts_language_mode"
        private const val KEY_TTS_TEMPLATE_VI = "tts_template_vi"
        private const val KEY_TTS_TEMPLATE_EN = "tts_template_en"
        private const val KEY_TTS_LANG_FIRST = "tts_lang_first"
        private const val KEY_TTS_LANG_SECOND = "tts_lang_second"
        private const val KEY_TTS_TEMPLATE_FIRST = "tts_template_first"
        private const val KEY_TTS_TEMPLATE_SECOND = "tts_template_second"
        private const val KEY_USE_ALARM = "use_alarm_audio"
        private const val KEY_OVERLAY_ENABLED = "overlay_enabled"

        @Volatile
        var isAppInForeground: Boolean = false
        private const val KEY_NTFY_SERVER_URL = "ntfy_server_url"
        private const val KEY_NTFY_CHANNEL_TOPIC = "ntfy_channel_topic"
        private const val KEY_NTFY_AES_KEY = "ntfy_aes_key"
        private const val KEY_NTFY_ENABLED = "ntfy_enabled"
        private const val KEY_NTFY_LAST_SYNC_ID = "ntfy_last_sync_id"
        private const val KEY_NTFY_LAST_SYNC_TOPIC = "ntfy_last_sync_topic"
        private const val KEY_NTFY_PROCESSING_FAILURES = "ntfy_processing_failures"
        private const val KEY_LAST_INBOX_PRUNE_MS = "last_inbox_prune_ms"
        private const val KEY_PAIRING_PROTOCOL_VERSION = "pairing_protocol_version"
        private const val KEY_AUTO_UPDATE_CHECK = "auto_update_check_enabled"
        private const val KEY_LAST_UPDATE_CHECK_MS = "last_update_check_ms"
        private const val KEY_KNOWN_REMOTE_CODE = "known_remote_version_code"
        private const val KEY_KNOWN_REMOTE_NAME = "known_remote_version_name"
        private const val KEY_KNOWN_REMOTE_APK = "known_remote_apk_name"
        private const val KEY_KNOWN_REMOTE_APK_SIZE = "known_remote_apk_size"
        private const val KEY_NOTIFIED_UPDATE_CODE = "notified_update_version_code"
        private const val KEY_UPDATE_DOWNLOAD_STARTED_MS = "update_download_started_ms"
        private const val KEY_PENDING_INSTALL_PATH = "pending_install_apk_path"
        private const val KEY_PENDING_INSTALL_CODE = "pending_install_version_code"
        private const val KEY_PENDING_INSTALL_NAME = "pending_install_version_name"
        private const val KEY_PENDING_INSTALL_SHA256 = "pending_install_sha256"
        private const val KEY_PENDING_INSTALL_SAVED_MS = "pending_install_saved_ms"
        private const val KEY_CLOCK_ANCHOR_WALL_MS = "clock_anchor_wall_ms"
        private const val KEY_CLOCK_ANCHOR_ELAPSED_MS = "clock_anchor_elapsed_ms"
        private const val KEY_CLOCK_ANCHOR_BOOT_COUNT = "clock_anchor_boot_count"
        private const val KEY_CLOCK_DEVIATION_SINCE_MS = "clock_deviation_since_ms"
        private val CLOCK_GUARD_LOCK = Any()
    }
}

/** Mã hóa secret bằng khóa AES-256 trong AndroidKeyStore. */
class AndroidKeystoreSecretCipher : SecretCipher {
    private fun getOrCreateKeystoreKey(): javax.crypto.SecretKey? {
        return try {
            val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing = ks.getKey(KEYSTORE_ALIAS, null) as? javax.crypto.SecretKey
            if (existing != null) return existing
            val gen = javax.crypto.KeyGenerator.getInstance(
                android.security.keystore.KeyProperties.KEY_ALGORITHM_AES,
                "AndroidKeyStore"
            )
            val spec = android.security.keystore.KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or
                    android.security.keystore.KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            gen.init(spec)
            gen.generateKey()
        } catch (_: Throwable) {
            null
        }
    }

    override fun encrypt(plainText: String): String? {
        return try {
            val key = getOrCreateKeystoreKey() ?: return null
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + ct.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ct, 0, combined, iv.size, ct.size)
            Base64Compat.encodeToString(combined)
        } catch (_: Throwable) {
            null
        }
    }

    override fun decrypt(encoded: String): String? {
        return try {
            val combined = Base64Compat.decode(encoded)
            if (combined.size <= 12) return null
            val iv = combined.copyOfRange(0, 12)
            val ct = combined.copyOfRange(12, combined.size)
            val key = getOrCreateKeystoreKey() ?: return null
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                javax.crypto.Cipher.DECRYPT_MODE,
                key,
                javax.crypto.spec.GCMParameterSpec(128, iv)
            )
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Throwable) {
            null
        }
    }

    private companion object {
        const val KEYSTORE_ALIAS = "bridgenotibank_prefs_aes"
    }
}
