package vn.bridgenotibank.prototype
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import org.json.JSONObject

class SenderService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 34) startForeground(103, Notifications.service(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        else startForeground(103, Notifications.service(this))
        val app = application as BridgeApp; val epoch = app.modes.epoch()
        app.io.execute { try { flush(app, epoch) } finally { stopSelf(startId) } }
        return START_NOT_STICKY
    }
    companion object {
        fun flush(app: BridgeApp, epoch: Long) {
            if (app.modes.mode() != Mode.SEND || !app.modes.active(epoch)) return
            app.checkDay()
            val day = DayPolicy.key(System.currentTimeMillis())
            val config = runCatching { JSONObject(app.vault.get("sender")) }.getOrNull() ?: return
            for (event in app.outbox.pending()) {
                if (!app.modes.active(epoch) || DayPolicy.key(System.currentTimeMillis()) != day) return
                val ok = runCatching {
                    CloudApi.request(config.getString("url") + "/v1/sender/events", config.getString("credential"), "POST", RuleStore.core(event)).getBoolean("stored")
                }.getOrDefault(false)
                app.modes.runIf(epoch) { if (DayPolicy.key(System.currentTimeMillis()) == day) app.outbox.finish(event.eventId, ok) }
                if (!ok) break
            }
        }
    }
}
