package com.bridgenotibank.app

import android.content.Context
import android.os.Build
import com.bridgenotibank.app.mode.AppMode
import java.util.UUID

/**
 * Unified SharedPreferences store for Worker, Telegram, Audio & App Configuration.
 */
class AppConfigStore(context: Context) {

    private val prefs = context.getSharedPreferences("bridgenotibank_app_config", Context.MODE_PRIVATE)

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

    var tingtingEnabled: Boolean
        get() = prefs.getBoolean(KEY_TINGTING_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_TINGTING_ENABLED, value).apply()

    var ttsEnabled: Boolean
        get() = prefs.getBoolean(KEY_TTS_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_TTS_ENABLED, value).apply()

    var useAlarmAudio: Boolean
        get() = prefs.getBoolean(KEY_USE_ALARM, false)
        set(value) = prefs.edit().putBoolean(KEY_USE_ALARM, value).apply()

    var activeMode: AppMode
        get() = AppMode.fromString(prefs.getString(KEY_ACTIVE_MODE, AppMode.POS.name))
        set(value) = prefs.edit().putString(KEY_ACTIVE_MODE, value.name).apply()

    companion object {
        private const val KEY_WORKER_URL = "worker_url"
        private const val KEY_WORKER_TOKEN = "worker_token"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_TELEGRAM_BOT_TOKEN = "telegram_bot_token"
        private const val KEY_TELEGRAM_TARGET_USER_ID = "telegram_target_user_id"
        private const val KEY_TELEGRAM_GROUP_ID = "telegram_group_id"
        private const val KEY_TELEGRAM_TOPIC_ID = "telegram_topic_id"
        private const val KEY_TELEGRAM_ENABLED = "telegram_enabled"
        private const val KEY_TINGTING_ENABLED = "tingting_enabled"
        private const val KEY_TTS_ENABLED = "tts_enabled"
        private const val KEY_USE_ALARM = "use_alarm_audio"
        private const val KEY_ACTIVE_MODE = "active_mode"
    }
}
