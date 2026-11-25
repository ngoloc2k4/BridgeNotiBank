package vn.bridgenotibank.prototype

import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/** Called on the bounded application IO executor. No transaction payload is stored. */
object EventReceiver {
    fun receive(app: BridgeApp, event: BridgeEvent): Boolean {
        require(event.isValid())
        app.checkDay()
        val now = System.currentTimeMillis()
        val fresh = app.receipts.reserve(event.eventId, now)
        if (!fresh || event.replay || DayPolicy.key(event.acceptedAt) != DayPolicy.key(now)) return fresh
        Notifications.event(app, event)
        if (app.settings.getBoolean("sound", true)) Chime.play()
        if (Settings.canDrawOverlays(app)) {
            val expectedDay = DayPolicy.key(now)
            Handler(Looper.getMainLooper()).post {
                if (DayPolicy.key(System.currentTimeMillis()) != expectedDay) return@post
                val intent = Intent(app, PopupService::class.java).putExtra("event", EventCodec.encode(event))
                runCatching { if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent) }
            }
        }
        return fresh
    }
}
