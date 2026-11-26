package vn.bridgenotibank.prototype

import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import org.json.JSONObject

/** Runtime options are entered in UI; no google-services.json or build-time keys. */
object FirebaseRuntime {
    @Synchronized fun initialize(app: BridgeApp): Boolean {
        if (!app.modes.enabled() || app.modes.mode() == Mode.SEND) return false
        val raw = app.vault.get("receiver")
        if (raw.isBlank()) return false
        val config = JSONObject(raw)
        val options = FirebaseOptions.Builder().setApplicationId(config.getString("appId"))
            .setApiKey(config.getString("apiKey")).setProjectId(config.getString("projectId"))
            .setGcmSenderId(config.getString("senderId")).build()
        val existing = FirebaseApp.getApps(app).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
        if (existing != null && existing.options != options) existing.delete()
        if (FirebaseApp.getApps(app).none { it.name == FirebaseApp.DEFAULT_APP_NAME }) FirebaseApp.initializeApp(app, options)
        FirebaseMessaging.getInstance().isAutoInitEnabled = true
        return true
    }
    fun register(app: BridgeApp, result: (Boolean) -> Unit) {
        val epoch = app.modes.epoch()
        if (!initialize(app)) { result(false); return }
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            if (!app.modes.active(epoch) || app.modes.mode() == Mode.SEND) return@addOnCompleteListener
            if (!task.isSuccessful) { result(false); return@addOnCompleteListener }
            app.io.execute {
                val success = runCatching { check(app.modes.active(epoch)); registerToken(app, task.result) }.isSuccess
                if (!app.modes.active(epoch) || app.modes.mode() == Mode.SEND) return@execute
                app.settings.edit().putString("cloudStatus", if (success) "registered" else "registration_failed").apply()
                result(success)
            }
        }
    }
    fun registerToken(app: BridgeApp, token: String) {
        check(app.modes.mode() != Mode.SEND)
        val config = JSONObject(app.vault.get("receiver"))
        CloudApi.request(config.getString("url") + "/v0/device/register", config.getString("credential"), "POST", JSONObject().put("token", token))
    }
}
