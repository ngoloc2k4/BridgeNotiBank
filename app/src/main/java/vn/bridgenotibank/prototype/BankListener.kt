package vn.bridgenotibank.prototype
import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.UUID

class BankListener : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val app = application as BridgeApp
        if (sbn == null || !app.modes.enabled() || app.modes.mode() != Mode.SEND) return
        val epoch = app.modes.epoch()
        val sampleArmed = NotificationSamples.isArmedFor(sbn.packageName, epoch)
        val rules = runCatching { RuleStore.load(app).filter { it.packageName == sbn.packageName } }.getOrDefault(emptyList())
        if ((rules.isEmpty() && !sampleArmed) || sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        // Only allowed packages reach content access. Transient strings never enter storage/logs/network.
        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.length > 1024 || text.length > 8192) return
        when (NotificationSamples.offer(sbn.packageName, epoch, title, text)) {
            EphemeralNotificationBuffer.Offer.CAPTURED, EphemeralNotificationBuffer.Offer.REJECTED -> return
            EphemeralNotificationBuffer.Offer.NOT_ARMED -> Unit
        }
        if (BankParser.sensitive("$title\n$text")) return
        val matches = rules.mapNotNull { r -> BankParser.parse(r, "$title\n$text")?.let { r to it } }
        if (matches.size != 1) return
        val (rule, amount) = matches.single()
        val event = BridgeEvent(UUID.randomUUID().toString(), rule.bank, amount, rule.currency, rule.scale, rule.direction, System.currentTimeMillis())
        val source = DailyOutbox.digest(sbn.key + "|" + sbn.postTime + "|" + RuleStore.core(event).apply { remove("eventId") }.toString())
        val day = DayPolicy.key(System.currentTimeMillis())
        app.io.execute {
            app.modes.runIf(epoch) {
                if (DayPolicy.key(System.currentTimeMillis()) == day && app.outbox.reserve(event, source)) {
                    Speech.present(app, event, epoch)
                    Recovery.startSender(app)
                }
            }
        }
    }
}
