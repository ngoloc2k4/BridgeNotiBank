package com.bridgenotibank.app.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.bridgenotibank.app.AppConfigStore
import com.bridgenotibank.app.BuildConfig
import com.bridgenotibank.app.MainActivity
import com.bridgenotibank.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Đợt 19: kiểm tra cập nhật dùng chung cho nút thủ công, lúc mở app và
 * lịch nền hằng ngày.
 *
 * Nguồn duy nhất vẫn là GitHub Releases ci-latest/version.json (đợt 2).
 * Kiểm tra chỉ ĐỌC thông tin phiên bản + dung lượng APK (HEAD); tải và
 * cài vẫn do Lộc bấm và đi qua kiểm SHA-256/package/version đợt 6 trong
 * MainActivity. Tự kiểm tra lỗi thì im lặng: không popup, không chuông,
 * chỉ ghi log và mốc lần kiểm tra để không dồn dập thử lại.
 */
object AppUpdateChecker {

    private const val TAG = "AppUpdateChecker"
    const val RELEASE_BASE =
        "https://github.com/ngoloc2k4/BridgeNotiBank/releases/download/ci-latest"
    const val EXTRA_OPEN_MANAGEMENT = "open_management"
    private const val WORK_NAME = "app_update_auto_check"
    private const val CHANNEL_ID = "app_update_available"
    private const val NOTIFICATION_ID = 19019
    private const val MAX_VERSION_JSON_BYTES = 64 * 1024

    // Đợt 20: một lần kiểm tra tại một thời điểm. Kiểm tra thủ công,
    // lúc mở app và lịch nền có thể chồng nhau: không khóa thì hai
    // luồng cùng fetch, cùng ghi mốc/bản đã biết và cùng qua cửa
    // shouldNotify trước khi luồng kia ghi lastNotified.
    private val checkLock = Any()

    sealed class CheckResult {
        data class Success(val remote: AppUpdatePolicy.RemoteUpdate) : CheckResult()
        data class Failure(val message: String) : CheckResult()
    }

    /**
     * Kiểm tra một lần (blocking, gọi từ thread nền). Luôn ghi mốc lần
     * kiểm tra; thành công thì lưu bản remote đã biết và nhắc im lặng
     * tối đa một lần cho mỗi phiên bản mới.
     */
    fun performCheck(context: Context): CheckResult = synchronized(checkLock) {
        val config = AppConfigStore(context)
        config.lastUpdateCheckMs = System.currentTimeMillis()
        val result = runCatching { fetchRemote() }
        return result.fold(
            onSuccess = { remote ->
                when (AppUpdatePolicy.compare(remote, BuildConfig.VERSION_CODE)) {
                    AppUpdatePolicy.Comparison.INVALID ->
                        CheckResult.Failure(
                            "Thông tin phiên bản trên máy chủ không hợp lệ, đã chặn cập nhật"
                        )
                    else -> {
                        config.lastKnownRemoteVersionCode = remote.versionCode
                        config.lastKnownRemoteVersionName = remote.versionName
                        config.lastKnownRemoteApkName = remote.apkName
                        config.lastKnownRemoteApkSizeBytes = remote.apkSizeBytes ?: 0L
                        notifyIfNew(context, config, remote)
                        CheckResult.Success(remote)
                    }
                }
            },
            onFailure = { err ->
                Log.w(TAG, "Update check failed: ${err.message}")
                CheckResult.Failure(err.message ?: "Không kiểm tra được cập nhật")
            }
        )
    }

    /**
     * Tự kiểm tra nếu đủ điều kiện (công tắc bật, qua giãn cách 6 giờ,
     * không đang tải/cài). Trả true nếu đã chạy kiểm tra. Blocking.
     */
    fun performAutoCheckIfDue(context: Context): Boolean = synchronized(checkLock) {
        // Kiểm tra điều kiện trong khóa: hai luồng tự kiểm tra chồng
        // nhau thì luồng sau thấy mốc vừa ghi và không fetch lại.
        val config = AppConfigStore(context)
        val due = AppUpdatePolicy.shouldAutoCheck(
            enabled = config.autoUpdateCheckEnabled,
            lastCheckMs = config.lastUpdateCheckMs,
            nowMs = System.currentTimeMillis(),
            updateBusy = config.isUpdateDownloadBusy
        )
        if (!due) return false
        performCheck(context)
        return true
    }

    /** Bật/tắt lịch nền hằng ngày theo công tắc; tắt là hủy hẳn. */
    fun syncAutoCheckSchedule(context: Context) {
        val config = AppConfigStore(context)
        val workManager = WorkManager.getInstance(context)
        if (!config.autoUpdateCheckEnabled) {
            workManager.cancelUniqueWork(WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<AppUpdateWorker>(
            AppUpdatePolicy.AUTO_CHECK_PERIOD_HOURS, TimeUnit.HOURS
        )
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .build()
        workManager.enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    private fun fetchRemote(): AppUpdatePolicy.RemoteUpdate {
        val conn = (URL("$RELEASE_BASE/version.json").openConnection()
            as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 10_000
            instanceFollowRedirects = true
        }
        try {
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("GitHub trả mã ${conn.responseCode}")
            }
            val text = conn.inputStream.use {
                AppUpdateVerifier.readTextCapped(it, MAX_VERSION_JSON_BYTES)
            }
            val json = JSONObject(text)
            val remoteCode = json.optInt("versionCode", 0)
            val remoteName = json.optString("versionName", "").trim()
                .ifBlank { "ci-latest" }
            val apkName = AppUpdateVerifier.validApkName(
                json.optString("apkName", "bridgenotibank-phase0-release.apk")
            ) ?: throw IllegalStateException(
                "version.json có apkName không hợp lệ, đã chặn cập nhật"
            )
            // Dung lượng chỉ để hiện cho Lộc biết trước khi tải; HEAD lỗi
            // thì coi như không biết, không làm hỏng cả lần kiểm tra.
            val size = if (remoteCode > BuildConfig.VERSION_CODE) {
                runCatching { fetchApkSize(apkName) }.getOrNull()
            } else {
                null
            }
            return AppUpdatePolicy.RemoteUpdate(remoteCode, remoteName, apkName, size)
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchApkSize(apkName: String): Long? {
        val conn = (URL("$RELEASE_BASE/$apkName").openConnection()
            as HttpURLConnection).apply {
            requestMethod = "HEAD"
            connectTimeout = 10_000
            readTimeout = 10_000
            instanceFollowRedirects = true
        }
        try {
            if (conn.responseCode !in 200..299) return null
            return conn.contentLengthLong.takeIf { it > 0L }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Thông báo hệ thống im lặng tối đa một lần cho mỗi phiên bản mới.
     * Bấm vào mở đúng khu vực Quản lí & phiên bản. Không chuông, không
     * rung, không tự tải/cài. Thiếu quyền thông báo thì bỏ qua lặng lẽ
     * (banner trong app vẫn hiện) và vẫn ghi đã nhắc để không thử lại
     * mỗi lần kiểm tra.
     */
    private fun notifyIfNew(
        context: Context,
        config: AppConfigStore,
        remote: AppUpdatePolicy.RemoteUpdate
    ) {
        if (!AppUpdatePolicy.shouldNotify(
                remote.versionCode,
                BuildConfig.VERSION_CODE,
                config.lastNotifiedUpdateVersionCode
            )
        ) {
            return
        }
        config.lastNotifiedUpdateVersionCode = remote.versionCode
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = NotificationManagerCompat.from(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Bản cập nhật mới",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Nhắc im lặng khi có bản BridgeNotiBank mới"
                setSound(null, null)
                enableVibration(false)
            }
            manager.createNotificationChannel(channel)
        }
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_MANAGEMENT, true)
        }
        val pending = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val sizeText = AppUpdatePolicy.formatBytes(remote.apkSizeBytes)
            ?.let { " ($it)" } ?: ""
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Có bản cập nhật BridgeNotiBank mới")
            .setContentText(
                "Phiên bản ${remote.versionName}$sizeText đã sẵn sàng. " +
                    "Bấm để xem trong Quản lí & phiên bản."
            )
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setSilent(true)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
            .onFailure { Log.w(TAG, "Update notify failed: ${it.message}") }
    }
}

/** Kiểm tra nền hằng ngày; lỗi mạng thì im lặng, lượt sau kiểm tra tiếp. */
class AppUpdateWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        runCatching { AppUpdateChecker.performAutoCheckIfDue(applicationContext) }
            .onFailure { Log.w("AppUpdateWorker", "Auto check failed: ${it.message}") }
        Result.success()
    }
}
