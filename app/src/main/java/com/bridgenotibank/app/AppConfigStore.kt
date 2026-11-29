package com.bridgenotibank.app

import android.content.Context
import android.os.Build
import com.bridgenotibank.app.crypto.Base64Compat
import com.bridgenotibank.app.crypto.CryptoHelper
import com.bridgenotibank.app.mode.AppMode
import java.util.UUID

/**
 * Unified SharedPreferences store for Worker, Telegram, Audio & App Configuration.
 */
class AppConfigStore(context: Context) {

    private val prefs = context.getSharedPreferences("bridgenotibank_app_config", Context.MODE_PRIVATE)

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
        get() = prefs.getString(KEY_WORKER_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WORKER_TOKEN, value.trim()).apply()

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
        get() = prefs.getString(KEY_TELEGRAM_BOT_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_TELEGRAM_BOT_TOKEN, value.trim()).apply()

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

    var webhookUrl: String
        get() = prefs.getString(KEY_WEBHOOK_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WEBHOOK_URL, value.trim()).apply()

    var webhookSecret: String
        get() = prefs.getString(KEY_WEBHOOK_SECRET, "") ?: ""
        set(value) = prefs.edit().putString(KEY_WEBHOOK_SECRET, value.trim()).apply()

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
        get() = prefs.getString(KEY_NTFY_AES_KEY, "") ?: ""
        set(value) = prefs.edit().putString(KEY_NTFY_AES_KEY, value.trim()).apply()

    var ntfyEnabled: Boolean
        get() = prefs.getBoolean(KEY_NTFY_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_NTFY_ENABLED, value).apply()

    var ntfyLastSyncId: String
        get() = prefs.getString(KEY_NTFY_LAST_SYNC_ID, "") ?: ""
        set(value) = prefs.edit().putString(KEY_NTFY_LAST_SYNC_ID, value.trim()).apply()

    fun ensureNtfyCredentials(): Pair<String, String> {
        var topic = ntfyChannelTopic
        var key = ntfyAesKey
        if (topic.isBlank()) {
            topic = CryptoHelper.generateRandomChannelTopic()
            ntfyChannelTopic = topic
        }
        if (key.isBlank()) {
            val rawKey = CryptoHelper.generateRandomKey32()
            key = Base64Compat.encodeToString(rawKey)
            ntfyAesKey = key
        }
        return Pair(topic, key)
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

    companion object {
        const val DEFAULT_TELEGRAM_TEMPLATE = """🔔 <b>BIẾN ĐỘNG SỐ DƯ (+{amount})</b>
🏦 <b>Ngân hàng:</b> {bank}
💰 <b>Số tiền:</b> +{amount}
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
        private const val KEY_USE_ALARM = "use_alarm_audio"
        private const val KEY_WEBHOOK_URL = "webhook_url"
        private const val KEY_WEBHOOK_SECRET = "webhook_secret"
        private const val KEY_WEBHOOK_ENABLED = "webhook_enabled"
        private const val KEY_NTFY_SERVER_URL = "ntfy_server_url"
        private const val KEY_NTFY_CHANNEL_TOPIC = "ntfy_channel_topic"
        private const val KEY_NTFY_AES_KEY = "ntfy_aes_key"
        private const val KEY_NTFY_ENABLED = "ntfy_enabled"
        private const val KEY_NTFY_LAST_SYNC_ID = "ntfy_last_sync_id"
    }
}
