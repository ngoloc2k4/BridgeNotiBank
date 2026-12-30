package com.bridgenotibank.app.mode

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.bridgenotibank.app.AppConfigStore
import com.bridgenotibank.app.sender.DeliveryWorker
import com.bridgenotibank.app.sync.NtfyReceiverService

class BootRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val config = AppConfigStore(context)
        if (!config.hasSelectedMode) return
        // Đợt 2: boot xong, máy SENDER flush hàng đợi giao hàng còn tồn
        // (dòng quá 30 phút sẽ thành FAILED, còn lại gửi bù khi có mạng).
        if (config.activeMode == AppMode.SENDER) {
            DeliveryWorker.scheduleNext(context)
        }
        if ((config.activeMode == AppMode.POS || config.activeMode == AppMode.RECEIVER) &&
            config.ntfyChannelTopic.isNotBlank() &&
            config.ntfyAesKey.isNotBlank()
        ) {
            NtfyReceiverService.startService(context)
        }
    }
}
