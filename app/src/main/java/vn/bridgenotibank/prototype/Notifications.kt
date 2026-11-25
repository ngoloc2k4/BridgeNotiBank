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

    fun event(context: Context, event: BridgeEvent) {
        if (!allowed(context)) return
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = builder(context, EVENTS).setSmallIcon(R.drawable.ic_bridge)
            .setContentTitle(event.bankLabel).setContentText(event.displayAmount())
            .setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE).build()
        // One current card in the tray, not a second local transaction history.
        context.getSystemService(NotificationManager::class.java).notify(100, notification)
    }
    fun service(context: Context): Notification = builder(context, SERVICE).setSmallIcon(R.drawable.ic_bridge)
        .setContentTitle(context.getString(R.string.popup_running)).setOngoing(true).build()
    fun clearEvent(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(100)
}
