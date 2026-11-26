package com.bridgenotibank.app.mode

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.bridgenotibank.app.Phase0MessagingService

class AndroidModeComponentManager(
    private val context: Context,
    private val senderListenerClassName: String = "com.bridgenotibank.app.sender.BankNotificationListenerService",
    private val pushServiceClassName: String = Phase0MessagingService::class.java.name,
    private val bootReceiverClassName: String = "com.bridgenotibank.app.mode.BootRecoveryReceiver"
) : ModeComponentManager {

    override fun setEnabled(component: ManagedComponent, enabled: Boolean) {
        val className = when (component) {
            ManagedComponent.SENDER_NOTIFICATION_LISTENER -> senderListenerClassName
            ManagedComponent.PUSH_MESSAGING_SERVICE -> pushServiceClassName
            ManagedComponent.BOOT_RECOVERY_RECEIVER -> bootReceiverClassName
        }
        val state = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        runCatching {
            context.packageManager.setComponentEnabledSetting(
                ComponentName(context, className),
                state,
                PackageManager.DONT_KILL_APP
            )
        }
    }
}
