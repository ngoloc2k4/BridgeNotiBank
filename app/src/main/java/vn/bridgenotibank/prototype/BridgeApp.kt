package vn.bridgenotibank.prototype

import android.app.Application
import java.util.concurrent.Executors

class BridgeApp : Application() {
    val io by lazy { Executors.newSingleThreadExecutor() }
    val receipts by lazy { DailyReceipts(this) }
    val settings by lazy { getSharedPreferences("configuration", MODE_PRIVATE) }
    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
    }
}
