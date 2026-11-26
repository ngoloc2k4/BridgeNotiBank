package vn.bridgenotibank.prototype

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

object Notifications {
    private const val EVENTS = "forwarded-events"
    private const val SERVICE = "popup-service"
    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = context.getSystemService(NotificationManager::class.java)
            val events = NotificationChannel(EVENTS, context.getString(R.string.channel_events), NotificationManager.IMPORTANCE_HIGH)
            events.setSound(null, null)
            manager.createNotificationChannel(events)
            manager.createNotificationChannel(NotificationChannel(SERVICE, context.getString(R.string.channel_service), NotificationManager.IMPORTANCE_LOW))
        }
    }
    fun allowed(context: Context): Boolean = (Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
        context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    private fun builder(context: Context, channel: String): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, channel) else Notification.Builder(context)

    private const val EVENT_TAG = "bridge-event:"
    fun event(context: Context, event: BridgeEvent) {
        if (!allowed(context)) return
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = builder(context, EVENTS).setSmallIcon(R.drawable.ic_bridge)
            .setContentTitle(event.bankLabel).setContentText(event.displayAmount())
            .setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE).build()
        val manager = context.getSystemService(NotificationManager::class.java)
        val tag = EVENT_TAG + event.eventId
        val id = event.eventId.hashCode()
        // The OS tray is the display fallback; retain at most 50 current-day cards and clear them at rollover.
        manager.notify(tag, id, notification)
        val active = manager.activeNotifications.filter { it.tag?.startsWith(EVENT_TAG) == true }
            .sortedBy { it.postTime }
        active.take((active.size - 50).coerceAtLeast(0)).forEach { manager.cancel(it.tag, it.id) }
    }
    fun service(context: Context): Notification = builder(context, SERVICE).setSmallIcon(R.drawable.ic_bridge)
        .setContentTitle(context.getString(R.string.popup_running)).setOngoing(true).build()
    fun clearEvent(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 23) manager.activeNotifications.filter { it.tag?.startsWith(EVENT_TAG) == true }.forEach { manager.cancel(it.tag, it.id) }
        manager.cancel(100)
    }
}
