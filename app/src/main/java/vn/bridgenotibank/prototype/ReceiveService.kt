package vn.bridgenotibank.prototype

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import org.json.JSONObject

/** Finite receive/fetch/ACK work. No permanent socket, polling, or transaction history. */
class ReceiveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 34) startForeground(102, Notifications.service(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        else startForeground(102, Notifications.service(this))
        val app = application as BridgeApp
        val kind = intent?.getStringExtra("kind")
        val content = intent?.getStringExtra("content")
        val requestDay = DayPolicy.key(System.currentTimeMillis())
        app.io.execute {
            try {
                app.checkDay()
                check(DayPolicy.key(System.currentTimeMillis()) == requestDay)
                if (kind == "token") {
                    require(content != null && content.length in 20..4096)
                    FirebaseRuntime.registerToken(app, content)
                    return@execute
                }
                val config = JSONObject(app.vault.get("receiver"))
                val url = config.getString("url"); val credential = config.getString("credential")
                if (kind == "sync") {
                    var cursor = 0L
                    // Bounded prototype replay: at most 100 synthetic events per tap.
                    for (page in 0 until 4) {
                        val result = CloudApi.request("$url/v0/device/replay?after=$cursor", credential)
                        val events = result.getJSONArray("events")
                        for (i in 0 until events.length()) process(app, EventCodec.decode(events.getJSONObject(i).toString()), url, credential, requestDay)
                        val next = result.getLong("cursor")
                        if (events.length() < 25 || next <= cursor) break
                        cursor = next
                    }
                } else {
                    val event = if (kind == "hint") {
                        require(content != null && content.matches(Regex("[A-Za-z0-9_-]{8,80}")))
                        EventCodec.decode(CloudApi.request("$url/v0/device/event?id=$content", credential).toString())
                    } else EventCodec.decode(content ?: "")
                    process(app, event, url, credential, requestDay)
                }
                app.settings.edit().putString("cloudStatus", "receive_ack_complete").apply()
            } catch (_: Exception) { app.settings.edit().putString("cloudStatus", "receive_failed_sync_required").apply() }
            finally { stopSelf(startId) }
        }
        return START_NOT_STICKY
    }
    private fun process(app: BridgeApp, event: BridgeEvent, url: String, credential: String, requestDay: String) {
        check(DayPolicy.key(System.currentTimeMillis()) == requestDay)
        EventReceiver.receive(app, event)
        check(DayPolicy.key(System.currentTimeMillis()) == requestDay)
        CloudApi.request("$url/v0/device/ack", credential, "POST", JSONObject().put("eventId", event.eventId))
        if (DayPolicy.key(System.currentTimeMillis()) == requestDay) app.receipts.markAcknowledged(event.eventId, System.currentTimeMillis())
    }
}
