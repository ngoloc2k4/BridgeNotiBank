package com.bridgenotibank.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.Switch
import android.widget.TextView
import com.google.firebase.messaging.FirebaseMessaging
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private lateinit var configStore: Phase0ConfigStore
    private lateinit var dbHelper: Phase0DatabaseHelper
    private lateinit var audioPlayer: Phase0AudioPlayer
    private lateinit var overlayController: Phase0OverlayController

    private lateinit var edtWorkerUrl: EditText
    private lateinit var edtTestToken: EditText
    private lateinit var edtDeviceId: EditText
    private lateinit var rbVariantA: RadioButton
    private lateinit var rbVariantB: RadioButton
    private lateinit var swUsageAlarm: Switch
    private lateinit var txtFcmToken: TextView
    private lateinit var txtStatus: TextView

    private var cachedFcmToken: String? = null
    private var syntheticSeqCounter: Long = 9000L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        configStore = Phase0ConfigStore(this)
        dbHelper = Phase0DatabaseHelper(applicationContext)
        audioPlayer = Phase0AudioPlayer()
        overlayController = Phase0OverlayController(applicationContext, audioPlayer) {
            swUsageAlarm.isChecked
        }

        bindViews()
        loadConfigToUi()
        loadFcmTokenSafely()
        requestPostNotificationsIfNeeded()
        refreshTelemetryView("Sẵn sàng đo Phase 0.")
    }

    private fun requestPostNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
        }
    }

    private fun bindViews() {
        edtWorkerUrl = findViewById(R.id.edtWorkerUrl)
        edtTestToken = findViewById(R.id.edtTestToken)
        edtDeviceId = findViewById(R.id.edtDeviceId)
        rbVariantA = findViewById(R.id.rbVariantA)
        rbVariantB = findViewById(R.id.rbVariantB)
        swUsageAlarm = findViewById(R.id.swUsageAlarm)
        txtFcmToken = findViewById(R.id.txtFcmToken)
        txtStatus = findViewById(R.id.txtStatus)

        findViewById<Button>(R.id.btnSaveConfig).setOnClickListener {
            val saved = saveUiConfig()
            refreshTelemetryView("Đã lưu cấu hình (${saved.variant}, device=${saved.deviceId}).")
        }

        findViewById<Button>(R.id.btnOverlayPermission).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                refreshTelemetryView("Quyền SYSTEM_ALERT_WINDOW đã được cấp.")
            }
        }

        findViewById<Button>(R.id.btnTestOverlay).setOnClickListener {
            val now = System.currentTimeMillis()
            syntheticSeqCounter++
            val synthetic = Phase0Event(
                serverSequence = syntheticSeqCounter,
                eventId = UUID.randomUUID().toString(),
                variant = currentVariant().name,
                bankLabel = "TPBank (Test)",
                direction = "credit",
                amountMinor = "150000",
                currency = "VND",
                scale = 0,
                accountMasked = "***1234",
                observedAt = now,
                serverAcceptedAt = now
            )
            overlayController.showEventAlert(synthetic)
            refreshTelemetryView("Đã phát thử Banner 2 tầng + Ting Ting (USAGE_ALARM=${swUsageAlarm.isChecked}).")
        }

        findViewById<Button>(R.id.btnSyncNow).setOnClickListener {
            val cfg = saveUiConfig()
            runNetworkTask("Cursor Sync") {
                val client = Phase0WorkerClient(cfg.workerUrl, cfg.testToken)
                val coordinator = Phase0SyncCoordinator(
                    deviceId = cfg.deviceId,
                    store = dbHelper,
                    transport = client,
                    alertSink = overlayController
                )
                val synced = coordinator.syncCatchUp()
                "Đồng bộ Cursor xong: +$synced event mới (cursor=${dbHelper.getCursor()})."
            }
        }

        findViewById<Button>(R.id.btnTriggerOne).setOnClickListener {
            triggerRemoteBurst(1)
        }

        findViewById<Button>(R.id.btnTriggerBurst).setOnClickListener {
            triggerRemoteBurst(15)
        }

        findViewById<Button>(R.id.btnShowReport).setOnClickListener {
            val cfg = saveUiConfig()
            if (cfg.workerUrl.isBlank()) {
                refreshTelemetryView(dbHelper.exportTelemetryJson(20))
                return@setOnClickListener
            }
            runNetworkTask("Fetch Report") {
                val report = Phase0WorkerClient(cfg.workerUrl, cfg.testToken).fetchReport()
                "=== SERVER REPORT ===\n$report\n\n=== LOCAL INBOX ===\n${dbHelper.exportTelemetryJson(10)}"
            }
        }

        findViewById<Button>(R.id.btnClearInbox).setOnClickListener {
            dbHelper.clearAll()
            refreshTelemetryView("Đã xóa local Phase 0 Inbox & reset Cursor = 0.")
        }
    }

    private fun triggerRemoteBurst(count: Int) {
        val cfg = saveUiConfig()
        runNetworkTask("Trigger $count (${cfg.variant})") {
            val client = Phase0WorkerClient(cfg.workerUrl, cfg.testToken)
            client.triggerSynthetic(cfg.variant, count, cachedFcmToken)
        }
    }

    private fun runNetworkTask(label: String, block: () -> String) {
        val cfg = saveUiConfig()
        if (cfg.workerUrl.isBlank() || cfg.testToken.isBlank()) {
            refreshTelemetryView("[$label] Vui lòng nhập Worker URL và Test Token.")
            return
        }
        ioExecutor.execute {
            val output = try {
                "[$label] OK\n${block()}"
            } catch (e: Exception) {
                "[$label] LỖI: ${e.message}"
            }
            runOnUiThread { refreshTelemetryView(output) }
        }
    }

    private fun loadConfigToUi() {
        val cfg = configStore.load()
        edtWorkerUrl.setText(cfg.workerUrl)
        edtTestToken.setText(cfg.testToken)
        edtDeviceId.setText(cfg.deviceId)
        rbVariantA.isChecked = cfg.variant == FcmVariant.A
        rbVariantB.isChecked = cfg.variant == FcmVariant.B
        swUsageAlarm.isChecked = cfg.useAlarmAudio
    }

    private fun saveUiConfig(): Phase0Config {
        val cfg = Phase0Config(
            workerUrl = edtWorkerUrl.text.toString(),
            testToken = edtTestToken.text.toString(),
            deviceId = edtDeviceId.text.toString(),
            variant = currentVariant(),
            useAlarmAudio = swUsageAlarm.isChecked
        )
        configStore.save(cfg)
        return cfg
    }

    private fun currentVariant(): FcmVariant =
        if (rbVariantB.isChecked) FcmVariant.B else FcmVariant.A

    private fun loadFcmTokenSafely() {
        runCatching {
            FirebaseMessaging.getInstance().token
                .addOnSuccessListener { token ->
                    cachedFcmToken = token
                    txtFcmToken.text = "FCM Token: $token"
                }
                .addOnFailureListener { err ->
                    txtFcmToken.text = "FCM Token chưa sẵn sàng: ${err.message}"
                }
        }.onFailure {
            txtFcmToken.text = "FCM chưa khởi tạo (cần google-services.json khi build CI)."
        }
    }

    private fun refreshTelemetryView(message: String) {
        val overlayState = if (overlayController.canDrawOverlays()) "GRANTED" else "DENIED"
        txtStatus.text = "Overlay=$overlayState | Cursor=${dbHelper.getCursor()}\n$message"
    }
}
