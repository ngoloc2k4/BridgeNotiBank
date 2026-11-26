package vn.bridgenotibank.prototype
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings

object EventReceiver {
    fun receive(app: BridgeApp, event: BridgeEvent, epoch: Long = app.modes.epoch()): Boolean {
        require(event.isValid()); check(app.modes.active(epoch) && app.modes.mode() != Mode.SEND)
        app.checkDay(); val now = System.currentTimeMillis()
        val state = app.receipts.reserve(event.eventId, now)
        if (!shouldPresent(state, event.acceptedAt, now)) return state == DailyReceipts.State.NEW
        Notifications.event(app, event)
        if (state == DailyReceipts.State.NEW) Speech.present(app, event, epoch)
        if (app.modes.mode() == Mode.POS && Settings.canDrawOverlays(app)) {
            val expectedDay = DayPolicy.key(now)
            Handler(Looper.getMainLooper()).post { app.modes.runIf(epoch) {
                if (DayPolicy.key(System.currentTimeMillis()) == expectedDay) {
                    val intent = Intent(app, PopupService::class.java).putExtra("event", EventCodec.encode(event)).putExtra("epoch", epoch)
                    runCatching { if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent) }
                }
            } }
        }
        return state == DailyReceipts.State.NEW
    }
    fun shouldPresent(state: DailyReceipts.State, acceptedAt: Long, now: Long): Boolean =
        state != DailyReceipts.State.ACKNOWLEDGED && DayPolicy.key(acceptedAt) == DayPolicy.key(now)
}
