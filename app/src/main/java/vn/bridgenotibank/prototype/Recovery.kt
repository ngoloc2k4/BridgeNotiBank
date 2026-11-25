package vn.bridgenotibank.prototype
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build

object Recovery {
    fun schedule(app: BridgeApp) {
        val job = JobInfo.Builder(700, ComponentName(app, RecoveryJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(15 * 60_000L).setPersisted(true).build()
        app.getSystemService(JobScheduler::class.java).schedule(job)
    }
    fun startSender(app: BridgeApp) { runCatching { val i = Intent(app, SenderService::class.java); if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i) else app.startService(i) } }
    fun sync(app: BridgeApp) { runCatching { val i = Intent(app, ReceiveService::class.java).putExtra("kind", "sync").putExtra("epoch", app.modes.epoch()); if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(i) else app.startService(i) } }
}
class RecoveryJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val app = application as BridgeApp; if (!app.modes.enabled()) return false
        val epoch = app.modes.epoch()
        app.io.execute {
            runCatching { if (app.modes.mode() == Mode.SEND) SenderService.flush(app, epoch) else ReceiveService.sync(app, epoch) }
            jobFinished(params, false)
        }
        return true
    }
    override fun onStopJob(params: JobParameters) = true
}
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { (context.applicationContext as BridgeApp).let { if (it.modes.enabled()) Recovery.schedule(it) } }
}
