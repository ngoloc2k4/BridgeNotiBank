package com.bridgenotibank.app

import android.content.Context
import android.os.Build
import java.util.UUID

class Phase0ConfigStore(context: Context) {
    private val prefs = context.getSharedPreferences("bridgenotibank_phase0", Context.MODE_PRIVATE)

    fun load(): Phase0Config {
        val defaultDeviceId = "pos-${Build.MODEL.replace(" ", "-").lowercase()}-${shortId()}"
        val savedDeviceId = prefs.getString(KEY_DEVICE_ID, null)
        val deviceId = if (!savedDeviceId.isNullOrBlank()) {
            savedDeviceId
        } else {
            prefs.edit().putString(KEY_DEVICE_ID, defaultDeviceId).apply()
            defaultDeviceId
        }
        return Phase0Config(
            workerUrl = prefs.getString(KEY_WORKER_URL, "") ?: "",
            testToken = prefs.getString(KEY_TEST_TOKEN, "") ?: "",
            deviceId = deviceId,
            variant = FcmVariant.fromString(prefs.getString(KEY_VARIANT, "A")),
            useAlarmAudio = prefs.getBoolean(KEY_USE_ALARM, false)
        )
    }

    fun save(config: Phase0Config) {
        prefs.edit()
            .putString(KEY_WORKER_URL, config.workerUrl.trim().trimEnd('/'))
            .putString(KEY_TEST_TOKEN, config.testToken.trim())
            .putString(KEY_DEVICE_ID, config.deviceId.trim())
            .putString(KEY_VARIANT, config.variant.name)
            .putBoolean(KEY_USE_ALARM, config.useAlarmAudio)
            .apply()
    }

    private fun shortId(): String = UUID.randomUUID().toString().substring(0, 6)

    companion object {
        private const val KEY_WORKER_URL = "worker_url"
        private const val KEY_TEST_TOKEN = "test_token"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_VARIANT = "variant"
        private const val KEY_USE_ALARM = "use_alarm_audio"
    }
}
