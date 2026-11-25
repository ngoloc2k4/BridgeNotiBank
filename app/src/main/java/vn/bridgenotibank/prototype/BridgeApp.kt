package vn.bridgenotibank.prototype

import android.app.Application
import android.content.Intent
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

class BridgeApp : Application() {
    val io by lazy { Executors.newSingleThreadExecutor() }
    val vault by lazy { SecretVault(this) }
    val receipts by lazy { DailyReceipts(this) }
    val settings by lazy { getSharedPreferences("configuration", MODE_PRIVATE) }
    private val main = Handler(Looper.getMainLooper())
    private var activeDay: String? = null
    private val rollover = Runnable { io.execute { checkDay() } }
    @Synchronized fun checkDay() {
        val now = System.currentTimeMillis()
        val day = DayPolicy.key(now)
        val previous = activeDay ?: settings.getString("lastActiveDay", null)
        if (previous != null && previous != day) {
            main.post {
                stopService(Intent(this, PopupService::class.java))
                Notifications.clearEvent(this)
                Chime.stop()
            }
        }
        receipts.count(now) // purges old-day IDs before returning any data
        activeDay = day
        settings.edit().putString("lastActiveDay", day).apply()
        main.removeCallbacks(rollover)
        main.postDelayed(rollover, DayPolicy.millisUntilNextDay(now))
    }
    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
        io.execute { runCatching { checkDay(); FirebaseRuntime.initialize(this) } }
    }
}
