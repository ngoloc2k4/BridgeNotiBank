package vn.bridgenotibank.prototype

import android.app.Application
import android.content.Intent
import android.os.Handler
import android.os.Looper
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class BridgeApp : Application() {
    private val executor by lazy { ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, ArrayBlockingQueue(128)).apply { allowCoreThreadTimeOut(true) } }
    val io = Executor { command ->
        try { executor.execute(command) }
        catch (_: java.util.concurrent.RejectedExecutionException) { settings.edit().putString("cloudStatus", "busy_retry_or_sync_required").apply() }
    }
    val vault by lazy { SecretVault(this) }
    val receipts by lazy { DailyReceipts(this) }
    val outbox by lazy { DailyOutbox(this) }
    val settings by lazy { getSharedPreferences("configuration", MODE_PRIVATE) }
    val modes by lazy { ModeController(this) }
    private val main = Handler(Looper.getMainLooper())
    private var activeDay: String? = null
    private val rollover = Runnable { io.execute { checkDay() } }
    @Synchronized fun checkDay() {
        val now = System.currentTimeMillis(); val day = DayPolicy.key(now)
        val previous = activeDay ?: settings.getString("lastActiveDay", null)
        if (previous != null && previous != day) {
            Notifications.clearEvent(this)
            main.post { stopService(Intent(this, PopupService::class.java)); Chime.stop(); Speech.stop() }
        }
        receipts.count(now)
        if (getDatabasePath("daily-outbox.db").exists() || modes.mode() == Mode.SEND) outbox.purge()
        activeDay = day
        settings.edit().putString("lastActiveDay", day).apply()
        main.removeCallbacks(rollover); main.postDelayed(rollover, DayPolicy.millisUntilNextDay(now))
    }
    override fun onCreate() {
        super.onCreate(); Notifications.createChannels(this)
        modes.configure()
        io.execute { runCatching { checkDay() } }
    }
}
