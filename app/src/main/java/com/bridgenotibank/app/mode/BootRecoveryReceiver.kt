package com.bridgenotibank.app.mode

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.bridgenotibank.app.AppConfigStore
import com.bridgenotibank.app.sync.NtfyReceiverService

class BootRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val config = AppConfigStore(context)
        if (!config.hasSelectedMode) return
        if ((config.activeMode == AppMode.POS || config.activeMode == AppMode.RECEIVER) &&
            config.ntfyChannelTopic.isNotBlank() &&
            config.ntfyAesKey.isNotBlank()
        ) {
            NtfyReceiverService.startService(context)
        }
    }
}
