package com.bridgenotibank.app.mode

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

class AndroidModeComponentManager(
    private val context: Context,
    private val senderListenerClassName: String = "com.bridgenotibank.app.sender.BankNotificationListenerService",
    private val bootReceiverClassName: String = "com.bridgenotibank.app.mode.BootRecoveryReceiver"
) : ModeComponentManager {

    override fun setEnabled(component: ManagedComponent, enabled: Boolean) {
        val className = when (component) {
            ManagedComponent.SENDER_NOTIFICATION_LISTENER -> senderListenerClassName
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
