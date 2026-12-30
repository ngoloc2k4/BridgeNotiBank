package com.bridgenotibank.app

import android.content.Context
import android.os.Build
import android.util.Log
import com.bridgenotibank.app.crypto.Base64Compat
import com.bridgenotibank.app.crypto.CryptoHelper
import com.bridgenotibank.app.mode.AppMode
import java.util.UUID

/**
 * Unified SharedPreferences store for Worker, Telegram, Audio & App Configuration.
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

    var workerUrl: String
        get() = prefs.getString(KEY_WORKER_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WORKER_URL, value.trim().trimEnd('/')).apply()

    var workerToken: String
        get() = getSecret(KEY_WORKER_TOKEN)
        set(value) { putSecret(KEY_WORKER_TOKEN, value.trim()) }

    var deviceId: String
        get() {
            val saved = prefs.getString(KEY_DEVICE_ID, null)
            return if (!saved.isNullOrBlank()) {
                saved
            } else {
                val def = "pos-${Build.MODEL.replace(" ", "-").lowercase()}-${UUID.randomUUID().toString().take(6)}"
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

    var overlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_OVERLAY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_OVERLAY_ENABLED, value).apply()

    var webhookUrl: String
        get() = prefs.getString(KEY_WEBHOOK_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WEBHOOK_URL, value.trim()).apply()

    var webhookSecret: String
        get() = getSecret(KEY_WEBHOOK_SECRET)
        set(value) { putSecret(KEY_WEBHOOK_SECRET, value.trim()) }

    var webhookEnabled: Boolean
        get() = prefs.getBoolean(KEY_WEBHOOK_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_WEBHOOK_ENABLED, value).apply()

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
        set(value) = prefs.edit().putString(KEY_NTFY_LAST_SYNC_ID, value.trim()).apply()

    var lastInboxPruneMs: Long
        get() = prefs.getLong(KEY_LAST_INBOX_PRUNE_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_INBOX_PRUNE_MS, value).apply()

    fun syncRuntimeConfigToDb(dbHelper: com.bridgenotibank.app.storage.BridgeDatabaseHelper) {
        dbHelper.saveMode(activeMode)
        dbHelper.setTingTingEnabled(AppMode.SENDER, tingtingEnabled)
        dbHelper.setTingTingEnabled(AppMode.RECEIVER, tingtingEnabled)
        dbHelper.setTingTingEnabled(AppMode.POS, tingtingEnabled)
        dbHelper.setSenderTtsEnabled(ttsEnabled)
        dbHelper.setReceiverTtsEnabled(ttsEnabled)
        dbHelper.setUseAlarmAudio(useAlarmAudio)
    }

    /**
     * Trả null nếu không lưu được khóa AES vào Keystore (fail-closed):
     * không cấp topic/khóa mà máy này không giữ được an toàn.
     */
    fun ensureNtfyCredentials(): Pair<String, String>? {
        var topic = ntfyChannelTopic
        var key = ntfyAesKey
        if (key.isBlank()) {
            val rawKey = CryptoHelper.generateRandomKey32()
            key = Base64Compat.encodeToString(rawKey)
            if (!saveNtfyAesKey(key)) return null
        }
        if (topic.isBlank()) {
            topic = CryptoHelper.generateRandomChannelTopic()
            ntfyChannelTopic = topic
        }
        return Pair(topic, key)
    }

    /** Lưu secret, trả false nếu Keystore lỗi và không ghi gì cả. */
    fun saveTelegramBotToken(value: String): Boolean = putSecret(KEY_TELEGRAM_BOT_TOKEN, value.trim())
    fun saveNtfyAesKey(value: String): Boolean = putSecret(KEY_NTFY_AES_KEY, value.trim())
    fun saveWorkerToken(value: String): Boolean = putSecret(KEY_WORKER_TOKEN, value.trim())
    fun saveWebhookSecret(value: String): Boolean = putSecret(KEY_WEBHOOK_SECRET, value.trim())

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
        return decrypted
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
        private const val KEY_WORKER_URL = "worker_url"
        private const val KEY_WORKER_TOKEN = "worker_token"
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
        private const val KEY_USE_ALARM = "use_alarm_audio"
        private const val KEY_OVERLAY_ENABLED = "overlay_enabled"

        @Volatile
        var isAppInForeground: Boolean = false
        private const val KEY_WEBHOOK_URL = "webhook_url"
        private const val KEY_WEBHOOK_SECRET = "webhook_secret"
        private const val KEY_WEBHOOK_ENABLED = "webhook_enabled"
        private const val KEY_NTFY_SERVER_URL = "ntfy_server_url"
        private const val KEY_NTFY_CHANNEL_TOPIC = "ntfy_channel_topic"
        private const val KEY_NTFY_AES_KEY = "ntfy_aes_key"
        private const val KEY_NTFY_ENABLED = "ntfy_enabled"
        private const val KEY_NTFY_LAST_SYNC_ID = "ntfy_last_sync_id"
        private const val KEY_LAST_INBOX_PRUNE_MS = "last_inbox_prune_ms"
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
