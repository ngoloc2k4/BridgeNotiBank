package vn.bridgenotibank.prototype

import android.content.Intent
import android.os.Build
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/** This callback only hands bounded work to a short-lived service with an OS-visible lifecycle. */
class BridgeMessagingService : FirebaseMessagingService() {
    override fun onMessageReceived(message: RemoteMessage) {
        if (!(application as BridgeApp).modes.enabled() || (application as BridgeApp).modes.mode() == Mode.SEND) return
        val kind = message.data["kind"] ?: return
        if (kind !in listOf("hint", "event")) return
        val content = message.data[if (kind == "hint") "eventId" else "event"] ?: return
        if (content.length > 2048) return
        val intent = Intent(this, ReceiveService::class.java).putExtra("epoch", (application as BridgeApp).modes.epoch()).putExtra("kind", kind).putExtra("content", content)
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        }.isSuccess
        if (!started) (application as BridgeApp).settings.edit().putString("cloudStatus", "background_start_blocked_sync_required").apply()
    }
    override fun onNewToken(token: String) {
        if (!(application as BridgeApp).modes.enabled() || (application as BridgeApp).modes.mode() == Mode.SEND) return
        if (token.length !in 20..4096) return
        val intent = Intent(this, ReceiveService::class.java).putExtra("epoch", (application as BridgeApp).modes.epoch()).putExtra("kind", "token").putExtra("content", token)
        runCatching { if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent) }
            .onFailure { (application as BridgeApp).settings.edit().putString("cloudStatus", "token_sync_required").apply() }
    }
}
