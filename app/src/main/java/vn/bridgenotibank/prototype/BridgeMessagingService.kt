package vn.bridgenotibank.prototype

import android.content.Intent
import android.os.Build
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/** This callback only hands bounded work to a short-lived service with an OS-visible lifecycle. */
class BridgeMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        val kind = message.data["kind"] ?: return
        if (kind !in listOf("hint", "event")) return
        val content = message.data[if (kind == "hint") "eventId" else "event"] ?: return
        if (content.length > 2048) return
        val intent = Intent(this, ReceiveService::class.java).putExtra("kind", kind).putExtra("content", content)
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        }.isSuccess
        if (!started) (application as BridgeApp).settings.edit().putString("cloudStatus", "background_start_blocked_sync_required").apply()
    }
    override fun onNewToken(token: String) {
        val app = application as BridgeApp
        app.io.execute {
            if (app.vault.get("receiver").isNotBlank()) runCatching { FirebaseRuntime.registerToken(app, token) }
                .onFailure { app.settings.edit().putString("cloudStatus", "token_registration_failed").apply() }
        }
    }
}
