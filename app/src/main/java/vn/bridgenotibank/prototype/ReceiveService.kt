package vn.bridgenotibank.prototype

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import org.json.JSONObject

/** Finite receive/fetch/ACK work. Recovery job drains paginated D1 data without a permanent socket. */
class ReceiveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 34) startForeground(102, Notifications.service(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        else startForeground(102, Notifications.service(this))
        val app = application as BridgeApp; val epoch = intent?.getLongExtra("epoch", -1) ?: -1
        val kind = intent?.getStringExtra("kind"); val content = intent?.getStringExtra("content")
        val requestDay = DayPolicy.key(System.currentTimeMillis())
        app.io.execute {
            try {
                ensure(app, epoch, requestDay); app.checkDay()
                if (kind == "token") {
                    require(content != null && content.length in 20..4096)
                    FirebaseRuntime.registerToken(app, content)
                } else if (kind == "sync") sync(app, epoch)
                else {
                    val config = JSONObject(app.vault.get("receiver"))
                    val url = config.getString("url"); val credential = config.getString("credential")
                    val event = if (kind == "hint") {
                        require(content != null && content.matches(Regex("[A-Za-z0-9_-]{8,80}")))
                        EventCodec.decode(CloudApi.request("$url/v0/device/event?id=$content", credential).toString())
                    } else EventCodec.decode(content ?: "")
                    process(app, event, url, credential, requestDay, epoch)
                }
                app.settings.edit().putString("cloudStatus", "receive_ack_complete").apply()
            } catch (_: Exception) { app.settings.edit().putString("cloudStatus", "receive_failed_sync_required").apply() }
            finally { stopSelf(startId) }
        }
        return START_NOT_STICKY
    }
    companion object {
        private fun ensure(app: BridgeApp, epoch: Long, day: String) {
            check(app.modes.active(epoch) && app.modes.mode() != Mode.SEND && DayPolicy.key(System.currentTimeMillis()) == day)
        }
        fun sync(app: BridgeApp, epoch: Long) {
            val day = DayPolicy.key(System.currentTimeMillis()); ensure(app, epoch, day); app.checkDay()
            val config = JSONObject(app.vault.get("receiver")); val url = config.getString("url"); val credential = config.getString("credential")
            var cursor = app.settings.getLong("cursor", 0)
            for (page in 0 until 4) {
                ensure(app, epoch, day)
                val result = CloudApi.request("$url/v0/device/replay?after=$cursor", credential)
                val events = result.getJSONArray("events")
                for (i in 0 until events.length()) process(app, EventCodec.decode(events.getJSONObject(i).toString()), url, credential, day, epoch)
                val next = result.getLong("cursor")
                ensure(app, epoch, day)
                app.modes.runIf(epoch) { app.settings.edit().putLong("cursor", next).apply() }
                if (events.length() < 25 || next <= cursor) break
                cursor = next
            }
        }
        private fun process(app: BridgeApp, event: BridgeEvent, url: String, credential: String, day: String, epoch: Long) {
            ensure(app, epoch, day)
            check(app.modes.runIf(epoch) { EventReceiver.receive(app, event, epoch) })
            ensure(app, epoch, day)
            // Acknowledges durable receipt ID only; never claims that a person saw/heard the event.
            CloudApi.request("$url/v0/device/ack", credential, "POST", JSONObject().put("eventId", event.eventId))
            app.modes.runIf(epoch) { if (DayPolicy.key(System.currentTimeMillis()) == day) app.receipts.markAcknowledged(event.eventId, System.currentTimeMillis()) }
        }
    }
}
