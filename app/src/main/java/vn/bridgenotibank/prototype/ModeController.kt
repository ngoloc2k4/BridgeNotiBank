package vn.bridgenotibank.prototype

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging

enum class Mode { SEND, RECEIVE, POS }
/** Pure epoch policy makes all six transitions and late callbacks testable without Android. */
class ModeEpoch(initial: Mode) {
    var mode = initial; private set
    var generation = 0L; private set
    fun switch(next: Mode) { generation++; mode = next }
    fun accepts(epoch: Long, expected: Mode) = generation == epoch && mode == expected
}
class ModeController(private val app: BridgeApp) {
    private val policy = ModeEpoch(runCatching { Mode.valueOf(app.settings.getString("mode", "POS")!!) }.getOrDefault(Mode.POS))
    @Synchronized fun mode() = policy.mode
    @Synchronized fun epoch() = policy.generation
    fun enabled() = !app.settings.getBoolean("paused", false)
    @Synchronized fun active(epoch: Long) = policy.generation == epoch && enabled()
    @Synchronized fun runIf(epoch: Long, action: () -> Unit): Boolean {
        if (!active(epoch)) return false
        action(); return true
    }
    @Synchronized fun switch(next: Mode) {
        policy.switch(next)
        CloudApi.cancelAll()
        NotificationSamples.clear()
        app.settings.edit().putString("mode", next.name).apply()
        app.stopService(Intent(app, ReceiveService::class.java))
        app.stopService(Intent(app, SenderService::class.java))
        app.stopService(Intent(app, PopupService::class.java))
        Speech.stop(); Chime.stop(); Notifications.clearEvent(app)
        configure()
    }
    fun configure() {
        val sending = enabled() && mode() == Mode.SEND
        app.packageManager.setComponentEnabledSetting(ComponentName(app, BankListener::class.java),
            if (sending) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP)
        if (sending || !enabled()) {
            if (FirebaseApp.getApps(app).any { it.name == FirebaseApp.DEFAULT_APP_NAME }) FirebaseMessaging.getInstance().isAutoInitEnabled = false
        } else app.io.execute { runCatching { FirebaseRuntime.initialize(app) } }
        if (enabled()) Recovery.schedule(app) else app.getSystemService(android.app.job.JobScheduler::class.java).cancel(700)
    }
}
