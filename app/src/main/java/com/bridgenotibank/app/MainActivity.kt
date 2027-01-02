package com.bridgenotibank.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Gravity
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import android.content.res.ColorStateList
import android.graphics.Color
import androidx.core.widget.TextViewCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import com.bridgenotibank.app.audio.AppTtsPlayer
import com.bridgenotibank.app.audio.TingTingAudioPlayer
import com.bridgenotibank.app.audio.VietnameseCurrencySpeller
import com.bridgenotibank.app.inbox.InboxEvent
import com.bridgenotibank.app.inbox.InboxRepository
import com.bridgenotibank.app.mode.AppMode
import com.bridgenotibank.app.pos.PosOverlayController
import com.bridgenotibank.app.sender.BankAppItem
import com.bridgenotibank.app.sender.BankNotificationListenerService
import com.bridgenotibank.app.sender.BankNotificationParser
import com.bridgenotibank.app.sender.DeliveryChannel
import com.bridgenotibank.app.sender.DeliveryQueueRepository
import com.bridgenotibank.app.sender.DeliveryStatus
import com.bridgenotibank.app.sender.DeliveryWorker
import com.bridgenotibank.app.storage.BridgeDatabaseHelper
import com.bridgenotibank.app.storage.CustomAppRegexConfig
import com.bridgenotibank.app.update.AppUpdateChecker
import com.bridgenotibank.app.update.AppUpdatePolicy
import com.bridgenotibank.app.update.AppUpdateVerifier
import com.bridgenotibank.app.update.PendingInstall
import com.bridgenotibank.app.update.PendingInstallPolicy
import com.bridgenotibank.app.util.CurrencyUtils
import java.text.SimpleDateFormat
import android.app.TimePickerDialog
import android.net.ConnectivityManager
import com.bridgenotibank.app.receiver.QuietHoursInterval
import com.bridgenotibank.app.receiver.QuietHoursScheduler
import com.bridgenotibank.app.crypto.Base64Compat
import com.bridgenotibank.app.crypto.CryptoHelper
import com.bridgenotibank.app.sync.NtfyClient
import com.bridgenotibank.app.sync.NtfyPairingManager
import com.bridgenotibank.app.sync.NtfyReceiverService
import com.bridgenotibank.app.sync.TelegramClient
import com.bridgenotibank.app.sync.PairedDeviceStore
import com.bridgenotibank.app.sync.PairingMethod
import com.bridgenotibank.app.sync.PairingRequest
import com.bridgenotibank.app.sync.PairingIdentityPolicy
import com.bridgenotibank.app.sync.PairingWarningPolicy
import com.bridgenotibank.app.sync.PairingSessionHandle
import com.bridgenotibank.app.sync.QrCodeBitmap
import com.bridgenotibank.app.sync.QrPairingPayload
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

data class UiTransaction(
    val id: String,
    val bank: String,
    val amount: Long,
    val time: String,
    val relative: String,
    val memo: String,
    val isDemo: Boolean = false,
    val observedAt: Long = 0L
)

data class InstalledAppPickerItem(
    val packageName: String,
    val appName: String,
    val icon: Drawable?,
    var isAllowed: Boolean
)

class MainActivity : Activity() {

    private lateinit var dbHelper: BridgeDatabaseHelper
    private lateinit var inboxRepository: InboxRepository
    private lateinit var deliveryQueue: DeliveryQueueRepository
    private lateinit var configStore: AppConfigStore
    private lateinit var pairedDeviceStore: PairedDeviceStore
    private lateinit var audioPlayer: TingTingAudioPlayer
    private lateinit var ttsPlayer: AppTtsPlayer
    private lateinit var overlayController: PosOverlayController

    // Header & Navigation
    private lateinit var txtAppTitle: TextView
    private lateinit var txtAppSubtitle: TextView
    private lateinit var txtModeBadge: TextView
    private lateinit var btnHeaderDemo: Button
    private lateinit var btnHeaderSettings: Button
    private lateinit var tabActiveMode: Button
    private lateinit var tabSetup: Button

    // 4-Tab Navigation
    private lateinit var tabNavDashboard: Button
    private lateinit var tabNavHistory: Button
    private lateinit var tabNavInfo: Button
    private lateinit var tabNavSettings: Button

    // Chat Popup Controls
    private lateinit var btnPreviewChatPopup: Button
    private lateinit var btnOpenPopupInApp: Button
    private lateinit var btnSwitchToPopupMode: Button
    private lateinit var btnDismissFloatingOverlay: Button

    // Screen Info (Tab 3)
    private lateinit var screenInfo: LinearLayout
    private lateinit var txtInfoDeviceId: TextView
    private lateinit var txtInfoAppMode: TextView
    private lateinit var txtInfoAppVersion: TextView
    private lateinit var txtInfoNetworkState: TextView
    private lateinit var txtInfoNotiStatus: TextView
    private lateinit var btnInfoGrantNoti: Button
    private lateinit var txtInfoOverlayStatus: TextView
    private lateinit var btnInfoGrantOverlay: Button
    private lateinit var txtInfoBatteryStatus: TextView
    private lateinit var btnInfoGrantBattery: Button
    private lateinit var txtInfoWorkerStatus: TextView
    private lateinit var txtInfoTelegramStatus: TextView
    private lateinit var btnInfoTestConnectivity: Button

    // Sender Go To Settings
    private lateinit var btnSenderGoToBankApps: Button

    // Additional Bank Switches
    private lateinit var swAppCake: Switch
    private lateinit var swAppViettel: Switch

    // Quiet Hours Scheduler
    private lateinit var quietHoursScheduler: QuietHoursScheduler
    private lateinit var swQuietHoursSetting: Switch
    private lateinit var chipDayMon: Button
    private lateinit var chipDayTue: Button
    private lateinit var chipDayWed: Button
    private lateinit var chipDayThu: Button
    private lateinit var chipDayFri: Button
    private lateinit var chipDaySat: Button
    private lateinit var chipDaySun: Button
    private lateinit var btnSelectStartTime: Button
    private lateinit var btnSelectEndTime: Button
    private lateinit var txtQuietHoursSummary: TextView
    private lateinit var btnSaveQuietHours: Button
    private lateinit var txtSelectedDayTitle: TextView
    private lateinit var swSelectedDayEnabled: Switch
    private lateinit var txtOvernightBadge: TextView
    private lateinit var btnCopyTimeToAllDays: Button

    data class DayQuietSchedule(
        val dayOfWeek: Int,
        val dayName: String,
        val dayShort: String,
        var startMinute: Int,
        var endMinute: Int,
        var enabled: Boolean
    )

    private val perDayQuietSchedules = mutableMapOf<Int, DayQuietSchedule>()
    private var currentQuietEditingDay: Int = Calendar.MONDAY

    // Legacy tab buttons kept for compatibility
    private lateinit var tabPos: Button
    private lateinit var tabReceiver: Button
    private lateinit var tabSender: Button

    // Screens
    private lateinit var screenModeChooser: LinearLayout
    private lateinit var screenPos: LinearLayout
    private lateinit var screenReceiver: LinearLayout
    private lateinit var screenSender: LinearLayout
    private lateinit var screenSetup: LinearLayout
    private lateinit var screenDemoLab: LinearLayout

    // Mode Chooser Views
    private lateinit var cardChoosePos: LinearLayout
    private lateinit var cardChooseSender: LinearLayout
    private lateinit var cardChooseReceiver: LinearLayout
    private lateinit var rbSelectPos: RadioButton
    private lateinit var rbSelectSender: RadioButton
    private lateinit var rbSelectReceiver: RadioButton
    private lateinit var btnSaveAndStartMode: Button
    private var candidateMode = AppMode.POS

    // POS Views
    private lateinit var posHeroCard: LinearLayout
    private lateinit var txtPosHeroAmount: TextView
    private lateinit var txtPosHeroBankTime: TextView
    private lateinit var txtPosHeroMemo: TextView
    private lateinit var btnReplayChime: Button
    private lateinit var btnToggleOverlay: Button
    private lateinit var txtPosShiftTotal: TextView
    private lateinit var emptyStatePos: LinearLayout
    private lateinit var btnPosGoToDemo: Button
    private lateinit var posTxContainer: LinearLayout
    private lateinit var bannerPermissionsAlert: LinearLayout
    private lateinit var txtAlertBannerMessage: TextView
    private lateinit var btnAlertBannerAction: Button

    // SENDER Views
    private lateinit var cardSenderPermNotification: LinearLayout
    private lateinit var txtStatusPermNotiSender: TextView
    private lateinit var btnGrantNotiSender: Button
    private lateinit var cardSenderPermBattery: LinearLayout
    private lateinit var txtStatusPermBatterySender: TextView
    private lateinit var btnIgnoreBatterySender: Button
    private lateinit var txtBankAppsCount: TextView
    private lateinit var btnEnableAllBankApps: Button
    private lateinit var btnDisableAllBankApps: Button
    private lateinit var layoutBankAppsListContainer: LinearLayout
    private lateinit var btnPickInstalledApp: Button
    private lateinit var edtCustomPackage: EditText
    private lateinit var btnAddCustomPackage: Button
    private lateinit var txtSenderOutboxCount: TextView
    private lateinit var txtSenderPendingCount: TextView
    private lateinit var btnSenderCreatePairing: Button
    private lateinit var senderRecentTxContainer: LinearLayout

    // Legacy hidden sender switches
    private lateinit var swVcb: Switch
    private lateinit var swMb: Switch
    private lateinit var swTcb: Switch

    // RECEIVER Views
    private lateinit var txtReceiverSummary: TextView
    private lateinit var edtSearchReceiver: EditText
    private lateinit var swQuietHours: Switch
    private lateinit var emptyStateReceiver: LinearLayout
    private lateinit var btnReceiverGoToDemo: Button
    private lateinit var receiverTxContainer: LinearLayout

    // Settings Views
    private lateinit var txtSettingsCurrentMode: TextView
    private lateinit var btnSwitchMode: Button
    private lateinit var btnSelectSender: Button
    private lateinit var btnSelectReceiver: Button
    private lateinit var btnSelectPos: Button
    private lateinit var txtRoleDesc: TextView
    private lateinit var txtSettingsNotiPermStatus: TextView
    private lateinit var btnSettingsGrantNoti: Button
    private lateinit var swPermOverlay: Switch
    private lateinit var txtSettingsBatteryStatus: TextView
    private lateinit var btnSettingsIgnoreBattery: Button
    private lateinit var swPermBattery: Switch
    // Sender Settings Views
    private lateinit var cardSettingsSenderSection: LinearLayout
    private lateinit var txtSenderDeviceInfo: TextView
    private lateinit var txtSenderPermDetails: TextView
    private lateinit var txtSenderChannelDetails: TextView
    private lateinit var btnCopySenderChannel: Button
    private lateinit var btnResetSenderKey: Button
    private lateinit var btnSettingsCreatePairing: Button
    private lateinit var edtNtfyServerUrlSender: EditText
    private lateinit var btnSaveNtfyServerSender: Button
    private lateinit var txtSenderPairingChannelInfo: TextView
    private lateinit var txtPairedDevicesList: TextView
    private lateinit var btnRevokePairedDevice: Button

    // Receiver / POS Settings Views
    private lateinit var cardSettingsReceiverSection: LinearLayout
    private lateinit var txtBadgeReceiverRole: TextView
    private lateinit var txtReceiverDeviceInfo: TextView
    private lateinit var txtReceiverAudioStatus: TextView
    private lateinit var cardReceiverPairedStatus: LinearLayout
    private lateinit var txtReceiverPairedDetails: TextView
    private lateinit var btnUnpairNtfy: Button
    private lateinit var cardReceiverUnpairedGuide: LinearLayout
    private lateinit var edtPairingCode: EditText
    private lateinit var btnSubmitPairing: Button
    private lateinit var btnScanQrPairing: Button
    private lateinit var btnScanQrPairingPaired: Button
    private lateinit var btnPastePairingOtp: Button
    private lateinit var txtNtfyPairingStatus: TextView
    private lateinit var edtNtfyServerUrlReceiver: EditText
    private lateinit var btnSaveNtfyServerReceiver: Button

    // POS Cashier Banner
    private lateinit var bannerPosPairingAlert: LinearLayout
    private lateinit var btnPosGoToPairing: Button

    private var activeHostPairingHandle: PairingSessionHandle? = null
    private var activeClientPairingHandle: PairingSessionHandle? = null
    private var senderPairingDialog: AlertDialog? = null
    private var clientProgressDialog: AlertDialog? = null

    private companion object {
        const val REQUEST_CAMERA_QR = 2001
        const val REQUEST_SCAN_QR = 2002

        // Đợt 20: một lần tải cập nhật tại một thời điểm trong cả
        // process, kể cả khi activity bị tạo lại giữa chừng.
        val updateDownloadInProgress = java.util.concurrent.atomic.AtomicBoolean(false)
    }

    // Audio & TTS Settings
    private lateinit var swTingTingAudio: Switch
    private lateinit var swTtsVoice: Switch
    private lateinit var swAlarmChannel: Switch
    private lateinit var btnTtsRateSlow: Button
    private lateinit var btnTtsRateNormal: Button
    private lateinit var btnTtsRateFast: Button
    private lateinit var btnTestAudioAndTts: Button
    // Đợt 13: custom TTS + song ngữ
    private lateinit var btnTtsLangVi: Button
    private lateinit var btnTtsLangEn: Button
    private lateinit var btnTtsLangViEn: Button
    private lateinit var btnTtsLangEnVi: Button
    private lateinit var edtTtsTemplateVi: EditText
    private lateinit var edtTtsTemplateEn: EditText
    private lateinit var btnTtsPitchLow: Button
    private lateinit var btnTtsPitchNormal: Button
    private lateinit var btnTtsPitchHigh: Button


    // Telegram Views
    private lateinit var swTelegramEnabled: Switch
    private lateinit var edtTelegramBotToken: EditText
    private lateinit var edtTelegramTargetUserId: EditText
    private lateinit var edtTelegramGroupId: EditText
    private lateinit var edtTelegramTopicId: EditText
    private lateinit var edtTelegramMessageTemplate: EditText
    private lateinit var cardTelegramPreview: LinearLayout
    private lateinit var txtTelegramTemplatePreview: TextView
    private lateinit var btnResetTelegramTemplate: Button
    private lateinit var btnTestTelegramTemplate: Button
    private lateinit var btnSaveTelegramWorker: Button
    private lateinit var btnTestTelegram: Button
    private lateinit var txtTelegramResult: TextView

    // Data & Demo Lab Views
    private lateinit var btnOpenDemoScreen: Button
    private lateinit var btnClearAllData: Button
    private lateinit var btnBackFromDemo: Button
    private lateinit var btnQuickMb: Button
    private lateinit var btnQuickVcb: Button
    private lateinit var btnQuickTcb: Button
    private lateinit var btnQuickAcb: Button
    private lateinit var edtDemoAmount: EditText
    private lateinit var chipAmount50k: Button
    private lateinit var chipAmount250k: Button
    private lateinit var chipAmount500k: Button
    private lateinit var chipAmount1200k: Button
    private lateinit var edtDemoMemo: EditText
    private lateinit var btnExecuteDemoTx: Button
    private lateinit var btnDemoChimeOnly: Button
    private lateinit var btnDemoTtsOnly: Button
    private lateinit var btnDemoSendNtfyTest: Button
    private lateinit var btnCleanDemoHistory: Button
    // Đợt 27: khu vực test giả lập cách ly.
    private lateinit var btnSimDuplicate: Button
    private lateinit var btnSimReminder: Button
    private lateinit var btnSimSecond: Button
    private lateinit var edtSimParserText: EditText
    private lateinit var btnSimParserCheck: Button
    private lateinit var btnSimSendNtfy: Button
    private lateinit var btnSimSendTelegram: Button
    private lateinit var txtSimParserResult: TextView
    private lateinit var txtSimStatus: TextView
    private lateinit var simHistoryContainer: LinearLayout
    private var selectedDemoBank = "MB Bank"

    // Dashboard Quick Mock Views
    private lateinit var btnQuickMockVcb: Button
    private lateinit var btnQuickMockMb: Button
    private lateinit var btnQuickMockTcb: Button
    private lateinit var btnQuickMockRandom: Button

    // History Action Bar Views
    private lateinit var btnExportHistoryCsv: Button
    private lateinit var btnClearHistoryReceiver: Button


    // Keep-Alive / Battery Optimization Views
    private lateinit var txtBatteryOptimizationBadge: TextView
    private lateinit var txtBatteryOptimizationDesc: TextView
    private lateinit var btnIgnoreBatteryOptimization: Button
    private lateinit var btnOpenAutostartSettings: Button

    // Persistent Bottom Bar
    private lateinit var btnSoundToggle: Button
    private lateinit var btnTtsToggle: Button
    private lateinit var btnOpenSettingsNav: Button

    // State
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var currentMode = AppMode.POS
    private var overlayEnabled = true
    private var selectedDateFilter: String = "ALL" // ALL, TODAY, YESTERDAY
    private var currentSearchQuery: String = ""
    private val realTransactions = mutableListOf<UiTransaction>()

    private val transactionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == BankNotificationListenerService.ACTION_NEW_TRANSACTION) {
                val amount = intent.getLongExtra(BankNotificationListenerService.EXTRA_AMOUNT, 0L)
                val bank = intent.getStringExtra(BankNotificationListenerService.EXTRA_BANK).orEmpty()
                val memo = intent.getStringExtra(BankNotificationListenerService.EXTRA_MEMO).orEmpty()
                val txId = intent.getStringExtra(BankNotificationListenerService.EXTRA_TX_ID).orEmpty()

                runOnUiThread {
                    loadRealTransactionsFromDatabase()
                    refreshSenderTelemetry()
                    Toast.makeText(this@MainActivity, "🔔 Tiền về: +${formatVnd(amount)} từ $bank", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun attachBaseContext(newBase: Context) {
        val config = newBase.resources.configuration
        val fixedConfig = android.content.res.Configuration(config).apply {
            fontScale = 1.0f
        }
        val fixedContext = newBase.createConfigurationContext(fixedConfig)
        super.attachBaseContext(fixedContext)
    }

    override fun applyOverrideConfiguration(overrideConfiguration: android.content.res.Configuration?) {
        overrideConfiguration?.fontScale = 1.0f
        super.applyOverrideConfiguration(overrideConfiguration)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val config = resources.configuration
        if (config.fontScale != 1.0f) {
            config.fontScale = 1.0f
            @Suppress("DEPRECATION")
            resources.updateConfiguration(config, resources.displayMetrics)
        }
        setContentView(R.layout.activity_main)

        dbHelper = BridgeDatabaseHelper(applicationContext)
        dbHelper.seedDefaultBankAppsIfEmpty()
        inboxRepository = InboxRepository(dbHelper)
        deliveryQueue = DeliveryQueueRepository(dbHelper)
        configStore = AppConfigStore(applicationContext)
        pairedDeviceStore = PairedDeviceStore(dbHelper, configStore)
        audioPlayer = TingTingAudioPlayer()
        ttsPlayer = AppTtsPlayer(applicationContext)
        overlayController = PosOverlayController(applicationContext, inboxRepository)
        overlayEnabled = configStore.overlayEnabled
        setupDateFilterButtons()
        quietHoursScheduler = QuietHoursScheduler(dbHelper)

        currentMode = configStore.activeMode
        candidateMode = currentMode

        bindViews()
        setupListeners()
        populateSettingsFields()
        setupBankAppsWhitelist()
        setupSettingsAccordion()
        setupTelegramTemplateSection()
        setupQuietHoursScheduler()
        setupChatPopupControls()
        setupInfoScreenControls()

        // Check whether user has confirmed their mode
        if (!configStore.hasSelectedMode) {
            showModeChooserScreen()
        } else {
            activateSavedMode(currentMode)
        }

        // Đợt 3: prune raw thông báo quá 7 ngày ở nền, không chặn UI.
        // Đợt 6: cạnh đó prune delivery_queue (SENT 7 ngày, FAILED 30
        // ngày, PENDING không đụng). Lỗi từng prune chỉ log, không chặn
        // prune còn lại hay UI/giao dịch.
        Thread {
            // Đợt 20: prune theo giờ đã qua guard nhảy đồng hồ.
            val trustedNowMs = configStore.trustedNowMs()
            runCatching {
                dbHelper.pruneRawNotificationsOlderThan(
                    trustedNowMs - 7L * 24 * 60 * 60 * 1000
                )
            }.onFailure {
                android.util.Log.w("MainActivity", "Raw prune failed: ${it.message}")
            }
            runCatching {
                deliveryQueue.pruneTerminal(trustedNowMs)
            }.onSuccess { deleted ->
                if (deleted > 0) {
                    android.util.Log.i(
                        "MainActivity", "Pruned $deleted old delivery_queue rows"
                    )
                }
            }.onFailure {
                android.util.Log.w(
                    "MainActivity", "Delivery queue prune failed: ${it.message}"
                )
            }
        }.apply { isDaemon = true }.start()
        loadRealTransactionsFromDatabase()
        // Đợt 2: mở app thì flush hàng đợi giao hàng còn tồn (mode SENDER).
        if (configStore.activeMode == AppMode.SENDER) {
            DeliveryWorker.scheduleNext(applicationContext)
        }
        requestNotificationPermissionIfNeeded()

        // Đợt 19: lịch nền hằng ngày theo công tắc + tự kiểm tra khi mở
        // app nếu đã qua giãn cách 6 giờ. Lỗi mạng im lặng, không popup;
        // có bản mới thì banner trong Quản lí + thông báo im lặng một
        // lần (AppUpdateChecker), không tự tải/cài.
        runCatching { AppUpdateChecker.syncAutoCheckSchedule(applicationContext) }
        Thread {
            val ran = runCatching {
                AppUpdateChecker.performAutoCheckIfDue(applicationContext)
            }.getOrDefault(false)
            if (ran) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) refreshManagementUi()
                }
            }
        }.apply { isDaemon = true }.start()
        refreshManagementUi()
        if (intent?.getBooleanExtra(AppUpdateChecker.EXTRA_OPEN_MANAGEMENT, false) == true) {
            openManagementSection()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(AppUpdateChecker.EXTRA_OPEN_MANAGEMENT, false)) {
            openManagementSection()
        }
    }

    override fun onResume() {
        super.onResume()
        AppConfigStore.isAppInForeground = true
        // Auto-hide floating bubble/overlay while the app is active in foreground
        overlayController.removeMessengerOverlay()
        overlayController.removeTier1Banner()
        // Đợt 31: thẻ chi tiết nổi cũng gỡ khi vào app; nút Cửa Sổ
        // Nổi đồng bộ lại vì popup có thể đã tắt nổi từ ngoài app.
        overlayController.removeTier2DetailCard()
        if (::btnToggleOverlay.isInitialized) updateOverlayToggleUi()

        checkSystemPermissions()
        refreshSenderTelemetry()
        updateNtfyStatusUi()
        refreshTtsEngineStatus()
        refreshManagementUi()

        val filter = IntentFilter(BankNotificationListenerService.ACTION_NEW_TRANSACTION)
        ContextCompat.registerReceiver(
            this,
            transactionReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onPause() {
        super.onPause()
        runCatching { unregisterReceiver(transactionReceiver) }
    }

    override fun onStop() {
        super.onStop()
        AppConfigStore.isAppInForeground = false
        // Auto-show floating bubble when leaving app to background (if enabled & permitted)
        if (!isChangingConfigurations &&
            configStore.overlayEnabled &&
            configStore.hasSelectedMode &&
            configStore.activeMode != AppMode.STOPPED &&
            Settings.canDrawOverlays(this)
        ) {
            openMessengerPopupFromRealData(autoExpand = false)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        senderPairingDialog?.dismiss()
        senderPairingDialog = null
        clientProgressDialog?.dismiss()
        clientProgressDialog = null
        activeHostPairingHandle?.cancel()
        activeHostPairingHandle = null
        activeClientPairingHandle?.cancel()
        activeClientPairingHandle = null
        audioPlayer.shutdown()
        ttsPlayer.shutdown()
        overlayController.removeTier1Banner()
        overlayController.removeTier2DetailCard()
        overlayController.removeMessengerOverlay()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
        }
    }

    private fun bindViews() {
        // Header & Nav
        txtAppTitle = findViewById(R.id.txtAppTitle)
        txtAppSubtitle = findViewById(R.id.txtAppSubtitle)
        txtModeBadge = findViewById(R.id.txtModeBadge)
        btnHeaderDemo = findViewById(R.id.btnHeaderDemo)
        btnHeaderSettings = findViewById(R.id.btnHeaderSettings)
        tabActiveMode = findViewById(R.id.tabActiveMode)
        tabSetup = findViewById(R.id.tabSetup)
        tabNavDashboard = findViewById(R.id.tabNavDashboard)
        tabNavHistory = findViewById(R.id.tabNavHistory)
        tabNavInfo = findViewById(R.id.tabNavInfo)
        tabNavSettings = findViewById(R.id.tabNavSettings)
        tabPos = findViewById(R.id.tabPos)
        tabReceiver = findViewById(R.id.tabReceiver)
        tabSender = findViewById(R.id.tabSender)

        // Screens
        screenModeChooser = findViewById(R.id.screenModeChooser)
        screenPos = findViewById(R.id.screenPos)
        screenReceiver = findViewById(R.id.screenReceiver)
        screenSender = findViewById(R.id.screenSender)
        screenInfo = findViewById(R.id.screenInfo)
        screenSetup = findViewById(R.id.screenSetup)
        screenDemoLab = findViewById(R.id.screenDemoLab)

        // Info Screen Views
        txtInfoDeviceId = findViewById(R.id.txtInfoDeviceId)
        txtInfoAppMode = findViewById(R.id.txtInfoAppMode)
        txtInfoAppVersion = findViewById(R.id.txtInfoAppVersion)
        txtInfoNetworkState = findViewById(R.id.txtInfoNetworkState)
        txtInfoNotiStatus = findViewById(R.id.txtInfoNotiStatus)
        btnInfoGrantNoti = findViewById(R.id.btnInfoGrantNoti)
        txtInfoOverlayStatus = findViewById(R.id.txtInfoOverlayStatus)
        btnInfoGrantOverlay = findViewById(R.id.btnInfoGrantOverlay)
        txtInfoBatteryStatus = findViewById(R.id.txtInfoBatteryStatus)
        btnInfoGrantBattery = findViewById(R.id.btnInfoGrantBattery)
        txtInfoWorkerStatus = findViewById(R.id.txtInfoWorkerStatus)
        txtInfoTelegramStatus = findViewById(R.id.txtInfoTelegramStatus)
        btnInfoTestConnectivity = findViewById(R.id.btnInfoTestConnectivity)

        // Mode Chooser
        cardChoosePos = findViewById(R.id.cardChoosePos)
        cardChooseSender = findViewById(R.id.cardChooseSender)
        cardChooseReceiver = findViewById(R.id.cardChooseReceiver)
        rbSelectPos = findViewById(R.id.rbSelectPos)
        rbSelectSender = findViewById(R.id.rbSelectSender)
        rbSelectReceiver = findViewById(R.id.rbSelectReceiver)
        btnSaveAndStartMode = findViewById(R.id.btnSaveAndStartMode)

        // POS
        posHeroCard = findViewById(R.id.posHeroCard)
        txtPosHeroAmount = findViewById(R.id.txtPosHeroAmount)
        txtPosHeroBankTime = findViewById(R.id.txtPosHeroBankTime)
        txtPosHeroMemo = findViewById(R.id.txtPosHeroMemo)
        btnReplayChime = findViewById(R.id.btnReplayChime)
        btnToggleOverlay = findViewById(R.id.btnToggleOverlay)
        btnPreviewChatPopup = findViewById(R.id.btnPreviewChatPopup)
        btnOpenPopupInApp = findViewById(R.id.btnOpenPopupInApp)
        btnSwitchToPopupMode = findViewById(R.id.btnSwitchToPopupMode)
        btnDismissFloatingOverlay = findViewById(R.id.btnDismissFloatingOverlay)
        txtPosShiftTotal = findViewById(R.id.txtPosShiftTotal)
        emptyStatePos = findViewById(R.id.emptyStatePos)
        btnPosGoToDemo = findViewById(R.id.btnPosGoToDemo)
        posTxContainer = findViewById(R.id.posTxContainer)
        bannerPermissionsAlert = findViewById(R.id.bannerPermissionsAlert)
        txtAlertBannerMessage = findViewById(R.id.txtAlertBannerMessage)
        btnAlertBannerAction = findViewById(R.id.btnAlertBannerAction)

        // SENDER
        cardSenderPermNotification = findViewById(R.id.cardSenderPermNotification)
        txtStatusPermNotiSender = findViewById(R.id.txtStatusPermNotiSender)
        btnGrantNotiSender = findViewById(R.id.btnGrantNotiSender)
        cardSenderPermBattery = findViewById(R.id.cardSenderPermBattery)
        txtStatusPermBatterySender = findViewById(R.id.txtStatusPermBatterySender)
        btnIgnoreBatterySender = findViewById(R.id.btnIgnoreBatterySender)
        txtBankAppsCount = findViewById(R.id.txtBankAppsCount)
        btnEnableAllBankApps = findViewById(R.id.btnEnableAllBankApps)
        btnDisableAllBankApps = findViewById(R.id.btnDisableAllBankApps)
        layoutBankAppsListContainer = findViewById(R.id.layoutBankAppsListContainer)
        btnSenderGoToBankApps = findViewById(R.id.btnSenderGoToBankApps)
        edtCustomPackage = findViewById(R.id.edtCustomPackage)

        // Quiet Hours Views
        swQuietHoursSetting = findViewById(R.id.swQuietHoursSetting)
        chipDayMon = findViewById(R.id.chipDayMon)
        chipDayTue = findViewById(R.id.chipDayTue)
        chipDayWed = findViewById(R.id.chipDayWed)
        chipDayThu = findViewById(R.id.chipDayThu)
        chipDayFri = findViewById(R.id.chipDayFri)
        chipDaySat = findViewById(R.id.chipDaySat)
        chipDaySun = findViewById(R.id.chipDaySun)
        btnSelectStartTime = findViewById(R.id.btnSelectStartTime)
        btnSelectEndTime = findViewById(R.id.btnSelectEndTime)
        txtQuietHoursSummary = findViewById(R.id.txtQuietHoursSummary)
        btnSaveQuietHours = findViewById(R.id.btnSaveQuietHours)
        txtSelectedDayTitle = findViewById(R.id.txtSelectedDayTitle)
        swSelectedDayEnabled = findViewById(R.id.swSelectedDayEnabled)
        txtOvernightBadge = findViewById(R.id.txtOvernightBadge)
        btnCopyTimeToAllDays = findViewById(R.id.btnCopyTimeToAllDays)
        btnPickInstalledApp = findViewById(R.id.btnPickInstalledApp)
        btnAddCustomPackage = findViewById(R.id.btnAddCustomPackage)
        txtSenderOutboxCount = findViewById(R.id.txtSenderOutboxCount)
        txtSenderPendingCount = findViewById(R.id.txtSenderPendingCount)
        btnSenderCreatePairing = findViewById(R.id.btnSenderCreatePairing)
        senderRecentTxContainer = findViewById(R.id.senderRecentTxContainer)
        swVcb = findViewById(R.id.swVcb)
        swMb = findViewById(R.id.swMb)
        swTcb = findViewById(R.id.swTcb)

        // RECEIVER
        txtReceiverSummary = findViewById(R.id.txtReceiverSummary)
        edtSearchReceiver = findViewById(R.id.edtSearchReceiver)
        swQuietHours = findViewById(R.id.swQuietHours)
        emptyStateReceiver = findViewById(R.id.emptyStateReceiver)
        btnReceiverGoToDemo = findViewById(R.id.btnReceiverGoToDemo)
        receiverTxContainer = findViewById(R.id.receiverTxContainer)

        // Settings
        txtSettingsCurrentMode = findViewById(R.id.txtSettingsCurrentMode)
        btnSwitchMode = findViewById(R.id.btnSwitchMode)
        btnSelectSender = findViewById(R.id.btnSelectSender)
        btnSelectReceiver = findViewById(R.id.btnSelectReceiver)
        btnSelectPos = findViewById(R.id.btnSelectPos)
        txtRoleDesc = findViewById(R.id.txtRoleDesc)
        txtSettingsNotiPermStatus = findViewById(R.id.txtSettingsNotiPermStatus)
        btnSettingsGrantNoti = findViewById(R.id.btnSettingsGrantNoti)
        swPermOverlay = findViewById(R.id.swPermOverlay)
        txtSettingsBatteryStatus = findViewById(R.id.txtSettingsBatteryStatus)
        btnSettingsIgnoreBattery = findViewById(R.id.btnSettingsIgnoreBattery)
        swPermBattery = findViewById(R.id.swPermBattery)
        // POS Banner
        bannerPosPairingAlert = findViewById(R.id.bannerPosPairingAlert)
        btnPosGoToPairing = findViewById(R.id.btnPosGoToPairing)

        // Sender Category 4
        cardSettingsSenderSection = findViewById(R.id.cardSettingsSenderSection)
        txtSenderDeviceInfo = findViewById(R.id.txtSenderDeviceInfo)
        txtSenderPermDetails = findViewById(R.id.txtSenderPermDetails)
        txtSenderChannelDetails = findViewById(R.id.txtSenderChannelDetails)
        btnCopySenderChannel = findViewById(R.id.btnCopySenderChannel)
        btnResetSenderKey = findViewById(R.id.btnResetSenderKey)
        btnSettingsCreatePairing = findViewById(R.id.btnSettingsCreatePairing)
        edtNtfyServerUrlSender = findViewById(R.id.edtNtfyServerUrlSender)
        btnSaveNtfyServerSender = findViewById(R.id.btnSaveNtfyServerSender)
        txtSenderPairingChannelInfo = findViewById(R.id.txtSenderPairingChannelInfo)
        txtPairedDevicesList = findViewById(R.id.txtPairedDevicesList)
        btnRevokePairedDevice = findViewById(R.id.btnRevokePairedDevice)

        // Receiver Category 4
        cardSettingsReceiverSection = findViewById(R.id.cardSettingsReceiverSection)
        txtBadgeReceiverRole = findViewById(R.id.txtBadgeReceiverRole)
        txtReceiverDeviceInfo = findViewById(R.id.txtReceiverDeviceInfo)
        txtReceiverAudioStatus = findViewById(R.id.txtReceiverAudioStatus)
        cardReceiverPairedStatus = findViewById(R.id.cardReceiverPairedStatus)
        txtReceiverPairedDetails = findViewById(R.id.txtReceiverPairedDetails)
        btnUnpairNtfy = findViewById(R.id.btnUnpairNtfy)
        cardReceiverUnpairedGuide = findViewById(R.id.cardReceiverUnpairedGuide)
        edtPairingCode = findViewById(R.id.edtPairingCode)
        btnSubmitPairing = findViewById(R.id.btnSubmitPairing)
        btnScanQrPairing = findViewById(R.id.btnScanQrPairing)
        btnScanQrPairingPaired = findViewById(R.id.btnScanQrPairingPaired)
        btnPastePairingOtp = findViewById(R.id.btnPastePairingOtp)
        txtNtfyPairingStatus = findViewById(R.id.txtNtfyPairingStatus)
        edtNtfyServerUrlReceiver = findViewById(R.id.edtNtfyServerUrlReceiver)
        btnSaveNtfyServerReceiver = findViewById(R.id.btnSaveNtfyServerReceiver)

        // Audio & TTS
        swTingTingAudio = findViewById(R.id.swTingTingAudio)
        swTtsVoice = findViewById(R.id.swTtsVoice)
        swAlarmChannel = findViewById(R.id.swAlarmChannel)
        btnTtsRateSlow = findViewById(R.id.btnTtsRateSlow)
        btnTtsRateNormal = findViewById(R.id.btnTtsRateNormal)
        btnTtsRateFast = findViewById(R.id.btnTtsRateFast)
        btnTestAudioAndTts = findViewById(R.id.btnTestAudioAndTts)
        btnTtsLangVi = findViewById(R.id.btnTtsLangVi)
        btnTtsLangEn = findViewById(R.id.btnTtsLangEn)
        btnTtsLangViEn = findViewById(R.id.btnTtsLangViEn)
        btnTtsLangEnVi = findViewById(R.id.btnTtsLangEnVi)
        edtTtsTemplateVi = findViewById(R.id.edtTtsTemplateVi)
        edtTtsTemplateEn = findViewById(R.id.edtTtsTemplateEn)
        btnTtsPitchLow = findViewById(R.id.btnTtsPitchLow)
        btnTtsPitchNormal = findViewById(R.id.btnTtsPitchNormal)
        btnTtsPitchHigh = findViewById(R.id.btnTtsPitchHigh)


        // Telegram
        swTelegramEnabled = findViewById(R.id.swTelegramEnabled)
        edtTelegramBotToken = findViewById(R.id.edtTelegramBotToken)
        edtTelegramTargetUserId = findViewById(R.id.edtTelegramTargetUserId)
        edtTelegramGroupId = findViewById(R.id.edtTelegramGroupId)
        edtTelegramTopicId = findViewById(R.id.edtTelegramTopicId)
        edtTelegramMessageTemplate = findViewById(R.id.edtTelegramMessageTemplate)
        cardTelegramPreview = findViewById(R.id.cardTelegramPreview)
        txtTelegramTemplatePreview = findViewById(R.id.txtTelegramTemplatePreview)
        btnResetTelegramTemplate = findViewById(R.id.btnResetTelegramTemplate)
        btnTestTelegramTemplate = findViewById(R.id.btnTestTelegramTemplate)
        btnSaveTelegramWorker = findViewById(R.id.btnSaveTelegramWorker)
        btnTestTelegram = findViewById(R.id.btnTestTelegram)
        txtTelegramResult = findViewById(R.id.txtTelegramResult)

        // Demo Lab & Data
        btnOpenDemoScreen = findViewById(R.id.btnOpenDemoScreen)
        btnClearAllData = findViewById(R.id.btnClearAllData)
        btnBackFromDemo = findViewById(R.id.btnBackFromDemo)
        btnQuickMb = findViewById(R.id.btnQuickMb)
        btnQuickVcb = findViewById(R.id.btnQuickVcb)
        btnQuickTcb = findViewById(R.id.btnQuickTcb)
        btnQuickAcb = findViewById(R.id.btnQuickAcb)
        edtDemoAmount = findViewById(R.id.edtDemoAmount)
        chipAmount50k = findViewById(R.id.chipAmount50k)
        chipAmount250k = findViewById(R.id.chipAmount250k)
        chipAmount500k = findViewById(R.id.chipAmount500k)
        chipAmount1200k = findViewById(R.id.chipAmount1200k)
        edtDemoMemo = findViewById(R.id.edtDemoMemo)
        btnExecuteDemoTx = findViewById(R.id.btnExecuteDemoTx)
        btnDemoChimeOnly = findViewById(R.id.btnDemoChimeOnly)
        btnDemoTtsOnly = findViewById(R.id.btnDemoTtsOnly)
        btnDemoSendNtfyTest = findViewById(R.id.btnDemoSendNtfyTest)
        btnCleanDemoHistory = findViewById(R.id.btnCleanDemoHistory)
        btnSimDuplicate = findViewById(R.id.btnSimDuplicate)
        btnSimReminder = findViewById(R.id.btnSimReminder)
        btnSimSecond = findViewById(R.id.btnSimSecond)
        edtSimParserText = findViewById(R.id.edtSimParserText)
        btnSimParserCheck = findViewById(R.id.btnSimParserCheck)
        btnSimSendNtfy = findViewById(R.id.btnSimSendNtfy)
        btnSimSendTelegram = findViewById(R.id.btnSimSendTelegram)
        txtSimParserResult = findViewById(R.id.txtSimParserResult)
        txtSimStatus = findViewById(R.id.txtSimStatus)
        simHistoryContainer = findViewById(R.id.simHistoryContainer)

        // Persistent Bottom Bar
        btnSoundToggle = findViewById(R.id.btnSoundToggle)
        btnTtsToggle = findViewById(R.id.btnTtsToggle)
        btnOpenSettingsNav = findViewById(R.id.btnOpenSettingsNav)

        // Dashboard Quick Mock Views
        btnQuickMockVcb = findViewById(R.id.btnQuickMockVcb)
        btnQuickMockMb = findViewById(R.id.btnQuickMockMb)
        btnQuickMockTcb = findViewById(R.id.btnQuickMockTcb)
        btnQuickMockRandom = findViewById(R.id.btnQuickMockRandom)

        // History Actions
        btnExportHistoryCsv = findViewById(R.id.btnExportHistoryCsv)
        btnClearHistoryReceiver = findViewById(R.id.btnClearHistoryReceiver)


        // Keep-Alive / Battery Optimization
        txtBatteryOptimizationBadge = findViewById(R.id.txtBatteryOptimizationBadge)
        txtBatteryOptimizationDesc = findViewById(R.id.txtBatteryOptimizationDesc)
        btnIgnoreBatteryOptimization = findViewById(R.id.btnIgnoreBatteryOptimization)
        btnOpenAutostartSettings = findViewById(R.id.btnOpenAutostartSettings)
    }

    private fun setupListeners() {
        // 4-Tab Navigation Listeners
        tabNavDashboard.setOnClickListener {
            selectNavTab(NavTab.DASHBOARD)
        }
        tabNavHistory.setOnClickListener {
            selectNavTab(NavTab.HISTORY)
        }
        tabNavInfo.setOnClickListener {
            selectNavTab(NavTab.INFO)
        }
        tabNavSettings.setOnClickListener {
            selectNavTab(NavTab.SETTINGS)
        }
        btnSenderGoToBankApps.setOnClickListener {
            selectNavTab(NavTab.SETTINGS)
        }

        // Top Nav Tabs (Legacy compatibility)
        tabActiveMode.setOnClickListener {
            selectNavTab(NavTab.DASHBOARD)
        }
        tabSetup.setOnClickListener {
            selectNavTab(NavTab.SETTINGS)
        }
        btnHeaderSettings.setOnClickListener {
            showSettingsScreen()
        }
        btnOpenSettingsNav.setOnClickListener {
            showSettingsScreen()
        }
        btnHeaderDemo.setOnClickListener {
            showDemoLabScreen()
        }
        btnOpenDemoScreen.setOnClickListener {
            showDemoLabScreen()
        }
        btnPosGoToDemo.setOnClickListener {
            showDemoLabScreen()
        }
        btnReceiverGoToDemo.setOnClickListener {
            showDemoLabScreen()
        }
        btnBackFromDemo.setOnClickListener {
            showActiveModeScreen()
        }

        // Mode Chooser Card selections
        cardChoosePos.setOnClickListener { selectCandidateMode(AppMode.POS) }
        cardChooseSender.setOnClickListener { selectCandidateMode(AppMode.SENDER) }
        cardChooseReceiver.setOnClickListener { selectCandidateMode(AppMode.RECEIVER) }

        btnSaveAndStartMode.setOnClickListener {
            currentMode = candidateMode
            configStore.activeMode = currentMode
            configStore.hasSelectedMode = true
            activateSavedMode(currentMode)
            Toast.makeText(this, "Đã lưu và kích hoạt ${currentMode.name}!", Toast.LENGTH_SHORT).show()
        }

        btnSwitchMode.setOnClickListener {
            showModeChooserScreen()
        }

        // Đợt 19: khu vực Quản lí & phiên bản + tự động kiểm tra cập nhật.
        setupManagementSection()

        // Permission Handlers
        btnGrantNotiSender.setOnClickListener { openNotificationListenerSettings() }
        btnSettingsGrantNoti.setOnClickListener { openNotificationListenerSettings() }
        btnIgnoreBatterySender.setOnClickListener { requestIgnoreBatteryOptimization() }
        btnSettingsIgnoreBattery.setOnClickListener { requestIgnoreBatteryOptimization() }

        swPermOverlay.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked && !Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }
        }

        btnToggleOverlay.setOnClickListener {
            // Đợt 31: đọc trạng thái thật từ config (popup ngoài app
            // có thể đã tắt nổi) thay vì biến cũ trong activity.
            overlayEnabled = !configStore.overlayEnabled
            configStore.overlayEnabled = overlayEnabled
            updateOverlayToggleUi()
            if (!overlayEnabled) {
                overlayController.removeMessengerOverlay()
                overlayController.removeTier1Banner()
                overlayController.removeTier2DetailCard()
            }
            Toast.makeText(this, if (overlayEnabled) "Đã bật cửa sổ nổi" else "Đã tắt cửa sổ nổi", Toast.LENGTH_SHORT).show()
        }
        updateOverlayToggleUi()

        btnReplayChime.setOnClickListener {
            audioPlayer.playRaw(useAlarmStream = configStore.useAlarmAudio)
        }

        // Audio & TTS
        configStore.syncRuntimeConfigToDb(dbHelper)
        swTingTingAudio.setOnCheckedChangeListener { _, isChecked ->
            configStore.tingtingEnabled = isChecked
            configStore.syncRuntimeConfigToDb(dbHelper)
            updateSoundButtonsState()
        }
        swTtsVoice.setOnCheckedChangeListener { _, isChecked ->
            configStore.ttsEnabled = isChecked
            configStore.syncRuntimeConfigToDb(dbHelper)
            updateSoundButtonsState()
        }
        swAlarmChannel.setOnCheckedChangeListener { _, isChecked ->
            configStore.useAlarmAudio = isChecked
            configStore.syncRuntimeConfigToDb(dbHelper)
        }
        val onSelectTtsRate: (Float) -> Unit = { rate ->
            configStore.ttsSpeechRate = rate
            ttsPlayer.setSpeechRate(rate)
            updateTtsRateButtonsState()
        }
        btnTtsRateSlow.setOnClickListener { onSelectTtsRate(0.9f) }
        btnTtsRateNormal.setOnClickListener { onSelectTtsRate(1.0f) }
        btnTtsRateFast.setOnClickListener { onSelectTtsRate(1.1f) }
        // Đợt 13: ngôn ngữ đọc, mẫu câu custom, cao độ, nghe thử.
        val onSelectTtsLanguage: (com.bridgenotibank.app.audio.TtsLanguageMode) -> Unit = { mode ->
            configStore.ttsLanguageMode = mode
            val migrated = com.bridgenotibank.app.audio.TtsSpeechPlan
                .Settings.fromMode(
                    mode, configStore.ttsTemplateVi, configStore.ttsTemplateEn
                )
            configStore.ttsFirstLanguageTag = migrated.firstLanguageTag
            configStore.ttsSecondLanguageTag = migrated.secondLanguageTag
            configStore.ttsTemplateFirst = migrated.templateFirst
            configStore.ttsTemplateSecond = migrated.templateSecond
            edtTtsTemplateVi.setText(migrated.templateFirst)
            edtTtsTemplateEn.setText(migrated.templateSecond)
            updateTtsCustomState()
        }
        btnTtsLangVi.setOnClickListener {
            onSelectTtsLanguage(com.bridgenotibank.app.audio.TtsLanguageMode.VI_ONLY)
        }
        btnTtsLangEn.setOnClickListener {
            onSelectTtsLanguage(com.bridgenotibank.app.audio.TtsLanguageMode.EN_ONLY)
        }
        btnTtsLangViEn.setOnClickListener {
            onSelectTtsLanguage(com.bridgenotibank.app.audio.TtsLanguageMode.VI_THEN_EN)
        }
        btnTtsLangEnVi.setOnClickListener {
            onSelectTtsLanguage(com.bridgenotibank.app.audio.TtsLanguageMode.EN_THEN_VI)
        }
        val templateWatcher = object : android.text.TextWatcher {
            override fun beforeTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun onTextChanged(c: CharSequence?, a: Int, b: Int, d: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) {
                configStore.ttsTemplateFirst = edtTtsTemplateVi.text.toString()
                configStore.ttsTemplateSecond = edtTtsTemplateEn.text.toString()
                updateTtsTemplateWarning()
            }
        }
        findViewById<Button>(R.id.btnTtsLangFirst)?.setOnClickListener {
            showTtsLanguagePicker(first = true)
        }
        findViewById<Button>(R.id.btnTtsLangSecond)?.setOnClickListener {
            showTtsLanguagePicker(first = false)
        }
        edtTtsTemplateVi.addTextChangedListener(templateWatcher)
        edtTtsTemplateEn.addTextChangedListener(templateWatcher)
        val onSelectTtsPitch: (Float) -> Unit = { pitch ->
            configStore.ttsPitch = pitch
            updateTtsCustomState()
        }
        btnTtsPitchLow.setOnClickListener { onSelectTtsPitch(0.9f) }
        btnTtsPitchNormal.setOnClickListener { onSelectTtsPitch(1.0f) }
        btnTtsPitchHigh.setOnClickListener { onSelectTtsPitch(1.1f) }
        findViewById<Button>(R.id.btnTtsPreview)?.setOnClickListener {
            // Nghe thử giao dịch mẫu theo đúng mẫu/ngôn ngữ đã chọn.
            ttsPlayer.speakCreditPayment(
                500_000L, "Giả lập MB Bank",
                useAlarmStream = configStore.useAlarmAudio,
                memo = "chuyen tien mau"
            )
        }
        findViewById<Button>(R.id.btnTtsTemplateReset)?.setOnClickListener {
            configStore.ttsTemplateFirst =
                com.bridgenotibank.app.audio.TtsSpeechPlan
                    .defaultTemplateFor(configStore.ttsFirstLanguageTag)
            configStore.ttsTemplateSecond =
                com.bridgenotibank.app.audio.TtsSpeechPlan
                    .defaultTemplateFor(
                        configStore.ttsSecondLanguageTag ?: "en-US"
                    )
            edtTtsTemplateVi.setText(configStore.ttsTemplateFirst)
            edtTtsTemplateEn.setText(configStore.ttsTemplateSecond)
            updateTtsTemplateWarning()
            Toast.makeText(this, "Đã khôi phục mẫu câu mặc định", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.btnGoogleTtsAction)?.setOnClickListener {
            openOrInstallGoogleTts()
        }
        btnTestAudioAndTts.setOnClickListener {
            if (!com.bridgenotibank.app.audio.AppTtsPlayer.isGoogleTtsInstalled(this)) {
                AlertDialog.Builder(this)
                    .setTitle("⚠️ Cần cài Google TTS")
                    .setMessage("Máy Samsung mặc định thường thiếu giọng tiếng Việt. Vui lòng cài ứng dụng Google Speech Recognition & Synthesis (package: ${com.bridgenotibank.app.audio.AppTtsPlayer.GOOGLE_TTS_PACKAGE}) để đọc số tiền tiếng Việt.")
                    .setPositiveButton("Cài Google TTS") { _, _ -> openOrInstallGoogleTts() }
                    .setNegativeButton("Vẫn thử đọc") { _, _ ->
                        Toast.makeText(this, "🔔 Chuông TingTing & 🔊 Giọng đọc TTS...", Toast.LENGTH_SHORT).show()
                        announceTransaction(250_000L, "Giả lập MB Bank", forceAnnounce = true)
                    }
                    .show()
            } else {
                Toast.makeText(this, "🔔 Chuông TingTing & 🔊 Giọng đọc TTS...", Toast.LENGTH_SHORT).show()
                announceTransaction(250_000L, "Giả lập MB Bank", forceAnnounce = true)
            }
        }
        btnSoundToggle.setOnClickListener {
            configStore.tingtingEnabled = !configStore.tingtingEnabled
            configStore.syncRuntimeConfigToDb(dbHelper)
            swTingTingAudio.isChecked = configStore.tingtingEnabled
            updateSoundButtonsState()
        }
        btnTtsToggle.setOnClickListener {
            configStore.ttsEnabled = !configStore.ttsEnabled
            configStore.syncRuntimeConfigToDb(dbHelper)
            swTtsVoice.isChecked = configStore.ttsEnabled
            updateSoundButtonsState()
        }

        // Sender Pairing Controls
        btnSettingsCreatePairing.setOnClickListener {
            showSenderPairingDialog()
        }

        btnCopySenderChannel.setOnClickListener {
            showRevokePairedDeviceDialog()
        }

        btnResetSenderKey.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Đổi Khóa Tất Cả Máy")
                .setMessage(
                    "Đổi topic + khóa riêng mới cho TẤT CẢ máy đã ghép?\n\n" +
                        "Mọi máy phụ / POS sẽ phải ghép lại bằng QR hoặc mã 8 ký tự mới nhận tiếp được.\n" +
                        "Nếu chỉ muốn ngắt một máy, hãy dùng 'Thu Hồi / Đổi Khóa Từng Thiết Bị' — máy còn lại không bị ảnh hưởng."
                )
                .setPositiveButton("Đổi Khóa Tất Cả") { _, _ ->
                    rotateAllDeviceKeys()
                }
                .setNegativeButton("Hủy", null)
                .show()
        }

        btnSaveNtfyServerSender.setOnClickListener {
            var serverUrl = edtNtfyServerUrlSender.text.toString().trim()
            if (serverUrl.isNotBlank() && !serverUrl.startsWith("http://") && !serverUrl.startsWith("https://")) {
                serverUrl = "https://$serverUrl"
                edtNtfyServerUrlSender.setText(serverUrl)
            }
            configStore.ntfyServerUrl = serverUrl
            val displayUrl = if (serverUrl.isBlank()) NtfyClient.DEFAULT_SERVER_URL else serverUrl
            updateNtfyStatusUi()
            // Đợt 17: http:// vẫn lưu được (server LAN tự host) nhưng
            // cảnh báo rõ thay vì chấp nhận im lặng.
            if (com.bridgenotibank.app.sync.NtfyServerUrlPolicy.isInsecureHttp(displayUrl)) {
                Toast.makeText(
                    this,
                    "Đã lưu máy chủ ntfy: $displayUrl\n⚠️ " +
                        com.bridgenotibank.app.sync.NtfyServerUrlPolicy.INSECURE_HTTP_WARNING,
                    Toast.LENGTH_LONG
                ).show()
            } else {
                Toast.makeText(this, "Đã lưu máy chủ ntfy: $displayUrl", Toast.LENGTH_SHORT).show()
            }
        }

        // Receiver Pairing Controls
        btnSubmitPairing.setOnClickListener {
            submitClientPairing()
        }

        btnScanQrPairing.setOnClickListener {
            startQrScanPairing()
        }
        btnScanQrPairingPaired.setOnClickListener {
            startQrScanPairing()
        }

        btnPastePairingOtp.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = clipboard.primaryClip?.getItemAt(0)?.text?.toString() ?: ""
            val code = CryptoHelper.normalizePairingCode(clipText).filter { it.isLetterOrDigit() }.take(8)
            if (code.length == 8) {
                edtPairingCode.setText(code)
                Toast.makeText(this, "Đã dán mã: $code", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Không tìm thấy mã ghép nối 8 ký tự trong clipboard", Toast.LENGTH_SHORT).show()
            }
        }

        btnSaveNtfyServerReceiver.setOnClickListener {
            var serverUrl = edtNtfyServerUrlReceiver.text.toString().trim()
            if (serverUrl.isNotBlank() && !serverUrl.startsWith("http://") && !serverUrl.startsWith("https://")) {
                serverUrl = "https://$serverUrl"
                edtNtfyServerUrlReceiver.setText(serverUrl)
            }
            configStore.ntfyServerUrl = serverUrl
            val displayUrl = if (serverUrl.isBlank()) NtfyClient.DEFAULT_SERVER_URL else serverUrl
            // Đợt 14: áp dụng ngay — service so activeServerUrl và tự
            // restart stream sang server mới, không chờ mở lại app.
            if (configStore.activeMode == AppMode.RECEIVER || configStore.activeMode == AppMode.POS) {
                NtfyReceiverService.startService(this)
            }
            updateNtfyStatusUi()
            // Đợt 17: http:// vẫn lưu được (server LAN tự host) nhưng
            // cảnh báo rõ thay vì chấp nhận im lặng.
            if (com.bridgenotibank.app.sync.NtfyServerUrlPolicy.isInsecureHttp(displayUrl)) {
                Toast.makeText(
                    this,
                    "Đã lưu máy chủ ntfy: $displayUrl\n⚠️ " +
                        com.bridgenotibank.app.sync.NtfyServerUrlPolicy.INSECURE_HTTP_WARNING,
                    Toast.LENGTH_LONG
                ).show()
            } else {
                Toast.makeText(this, "Đã lưu máy chủ ntfy: $displayUrl", Toast.LENGTH_SHORT).show()
            }
        }

        btnPosGoToPairing.setOnClickListener {
            selectNavTab(NavTab.SETTINGS)
            openSettingsPage(R.id.containerCategorySync)
            edtPairingCode.requestFocus()
        }

        btnUnpairNtfy.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Hủy Ghép Đôi")
                .setMessage("Bạn có chắc muốn hủy ghép nối với máy chính hiện tại không? Thiết bị sẽ dừng nhận thông báo giao dịch cho đến khi ghép đôi lại.")
                .setPositiveButton("Hủy Ghép") { _, _ ->
                    configStore.ntfyChannelTopic = ""
                    configStore.ntfyAesKey = ""
                    configStore.ntfyLastSyncId = ""
                    configStore.pairingProtocolVersion = 0
                    NtfyReceiverService.stopService(this)
                    updateNtfyStatusUi()
                    Toast.makeText(this, "Đã hủy ghép đôi thiết bị", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Quay Lại", null)
                .show()
        }

        btnSenderCreatePairing.setOnClickListener {
            showSenderPairingDialog()
        }

        btnRevokePairedDevice.setOnClickListener {
            showRevokePairedDeviceDialog()
        }

        updateNtfyStatusUi()

        // Search Receiver
        edtSearchReceiver.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                filterTransactions(s.toString())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        // Clear Data
        btnClearAllData.setOnClickListener {
            inboxRepository.clearAll(configStore.trustedNowMs())
            realTransactions.clear()
            renderTransactionsList()
            updatePosShiftTotal()
            Toast.makeText(this, "Đã xóa sạch lịch sử giao dịch", Toast.LENGTH_SHORT).show()
        }

        setupDemoBankButtons()
        setupDemoAmountChips()
        btnExecuteDemoTx.setOnClickListener { executeDemoTransaction() }
        btnDemoChimeOnly.setOnClickListener {
            if (isSimulationQuiet()) {
                Toast.makeText(this, "🌙 Giờ yên lặng đang chặn tiếng giả lập", Toast.LENGTH_SHORT).show()
            } else {
                audioPlayer.playRaw(useAlarmStream = configStore.useAlarmAudio)
            }
        }
        btnDemoTtsOnly.setOnClickListener {
            val amount = edtDemoAmount.text.toString().toLongOrNull() ?: 250_000L
            if (isSimulationQuiet()) {
                Toast.makeText(this, "🌙 Giờ yên lặng đang chặn tiếng giả lập", Toast.LENGTH_SHORT).show()
            } else {
                val spoken = VietnameseCurrencySpeller.toSpokenWords(amount)
                Toast.makeText(this, "🔊 [GIẢ LẬP] Đang đọc: Đã nhận $spoken từ $selectedDemoBank", Toast.LENGTH_SHORT).show()
                ttsPlayer.speakCreditPayment(amount, "Giả lập $selectedDemoBank", useAlarmStream = configStore.useAlarmAudio)
            }
        }
        // Đợt 27: nút này trước đây gửi tin mẫu qua ntfy THẬT tới máy
        // đã ghép — vi phạm cách ly của khu vực giả lập. Nay chỉ giả
        // lập máy nhận báo tại máy này, không mạng, không máy ghép.
        // Tin mẫu sau ghép nối thành công vẫn đi đường riêng của nó.
        btnDemoSendNtfyTest.setOnClickListener {
            val amount = edtDemoAmount.text.toString().toLongOrNull()?.takeIf { it > 0L } ?: 50_000L
            runSimulation(
                scenario = com.bridgenotibank.app.sim.SimulationScenario.LOCAL_RECEIVER_SAMPLE,
                bank = selectedDemoBank,
                amount = amount,
                memo = "Giả lập máy nhận: kiểm tra hiển thị & giọng đọc TTS tại máy này"
            )
        }
        btnSimDuplicate.setOnClickListener {
            val last = com.bridgenotibank.app.sim.SimulationSessionStore.shared.latestAlertedCredit()
            if (last == null) {
                Toast.makeText(this, "Chạy một giao dịch giả lập trước, rồi mới đăng lại trùng được", Toast.LENGTH_SHORT).show()
            } else {
                runSimulation(
                    scenario = com.bridgenotibank.app.sim.SimulationScenario.DUPLICATE_REPOST,
                    bank = last.bankLabel,
                    amount = last.amountMinor,
                    memo = last.memo,
                    simKey = last.simKey
                )
            }
        }
        btnSimReminder.setOnClickListener {
            val amount = edtDemoAmount.text.toString().toLongOrNull()?.takeIf { it > 0L } ?: 250_000L
            runSimulation(
                scenario = com.bridgenotibank.app.sim.SimulationScenario.REMINDER,
                bank = selectedDemoBank,
                amount = amount,
                memo = "Thông báo nhắc lại giao dịch chưa đọc"
            )
        }
        btnSimSecond.setOnClickListener {
            val amount = edtDemoAmount.text.toString().toLongOrNull()?.takeIf { it > 0L } ?: 250_000L
            runSimulation(
                scenario = com.bridgenotibank.app.sim.SimulationScenario.SECOND_CREDIT,
                bank = selectedDemoBank,
                amount = amount,
                memo = edtDemoMemo.text.toString().trim().ifEmpty { "GIAO DICH GIA LAP THU HAI" }
            )
        }
        btnSimParserCheck.setOnClickListener { runSimulationParserCheck() }
        // Đợt 28: gửi test qua kênh thật là lựa chọn rõ ràng, mặc định
        // giả lập vẫn nội bộ. Mọi tin đều [Test] + #Test + cờ test.
        btnSimSendNtfy.setOnClickListener {
            val amount = edtDemoAmount.text.toString().toLongOrNull()?.takeIf { it > 0L } ?: 50_000L
            sendNtfyConnectedSample(
                amountMinor = amount,
                bankLabel = selectedDemoBank,
                memo = edtDemoMemo.text.toString().trim()
                    .ifEmpty { "Kiểm tra đường truyền ntfy đầu-cuối" },
                recordInSimulation = true
            )
        }
        btnSimSendTelegram.setOnClickListener { sendSimulationTelegramTest() }
        btnCleanDemoHistory.setOnClickListener {
            val store = com.bridgenotibank.app.sim.SimulationSessionStore.shared
            // Hủy thông báo giả lập còn trong khay trước khi xóa phiên.
            store.list().forEach { overlayController.cancelNotificationForEvent(it.simId) }
            val clearedSession = store.clear()
            val deletedLegacy = runCatching { inboxRepository.deleteTestEvents() }.getOrDefault(0)
            runCatching { dbHelper.deleteGeneratedRawSamples() }
            overlayController.resetToLatestRealEvent()
            loadRealTransactionsFromDatabase()
            renderSimulationHistory()
            Toast.makeText(
                this,
                "🧹 Đã xóa $clearedSession mục giả lập trong phiên" +
                    if (deletedLegacy > 0) " và $deletedLegacy tin mẫu cũ trong lịch sử (giữ nguyên giao dịch thật)"
                    else " (giữ nguyên giao dịch thật)",
                Toast.LENGTH_SHORT
            ).show()
        }

        // Dashboard Quick Mock 1-Touch
        btnQuickMockVcb.setOnClickListener {
            executeDemoTransactionWith("Vietcombank", 50_000L, "TIEN CAFE SANG")
        }
        btnQuickMockMb.setOnClickListener {
            executeDemoTransactionWith("MB Bank", 200_000L, "TIEN HANG BAN 4")
        }
        btnQuickMockTcb.setOnClickListener {
            executeDemoTransactionWith("Techcombank", 1_500_000L, "THANH TOAN DON HANG #882")
        }
        btnQuickMockRandom.setOnClickListener {
            val banks = listOf("Vietcombank", "MB Bank", "Techcombank", "ACB", "VPBank", "BIDV")
            val amounts = listOf(35_000L, 80_000L, 120_000L, 250_000L, 450_000L, 750_000L, 1_200_000L, 3_500_000L)
            val memos = listOf("TIEN AN TRUA", "CHUYEN KHOAN MUA HANG", "TIEN DICH VU POS", "THANH TOAN TIEN PHONG", "THANH TOAN CAFE")
            val bank = banks.random()
            val amount = amounts.random()
            val memo = memos.random()
            executeDemoTransactionWith(bank, amount, memo)
        }

        // History Export CSV & Clear Actions
        btnExportHistoryCsv.setOnClickListener {
            exportHistoryToCsv()
        }
        btnClearHistoryReceiver.setOnClickListener {
            inboxRepository.clearAll(configStore.trustedNowMs())
            realTransactions.clear()
            renderTransactionsList()
            updatePosShiftTotal()
            Toast.makeText(this, "Đã xóa sạch lịch sử giao dịch", Toast.LENGTH_SHORT).show()
        }


        // Battery Optimization & Keep-Alive
        btnIgnoreBatteryOptimization.setOnClickListener {
            requestIgnoreBatteryOptimization()
        }
        btnOpenAutostartSettings.setOnClickListener {
            openAutostartSettings()
        }
    }

    private fun selectCandidateMode(mode: AppMode) {
        candidateMode = mode
        cardChoosePos.setBackgroundResource(if (mode == AppMode.POS) R.drawable.bg_card_selected else R.drawable.bg_card_surface)
        cardChooseSender.setBackgroundResource(if (mode == AppMode.SENDER) R.drawable.bg_card_selected else R.drawable.bg_card_surface)
        cardChooseReceiver.setBackgroundResource(if (mode == AppMode.RECEIVER) R.drawable.bg_card_selected else R.drawable.bg_card_surface)

        rbSelectPos.isChecked = (mode == AppMode.POS)
        rbSelectSender.isChecked = (mode == AppMode.SENDER)
        rbSelectReceiver.isChecked = (mode == AppMode.RECEIVER)
    }

    private fun showModeChooserScreen() {
        screenModeChooser.visibility = View.VISIBLE
        screenPos.visibility = View.GONE
        screenSender.visibility = View.GONE
        screenReceiver.visibility = View.GONE
        screenSetup.visibility = View.GONE
        screenDemoLab.visibility = View.GONE
        selectCandidateMode(currentMode)
    }

    private fun activateSavedMode(mode: AppMode) {
        currentMode = mode
        configStore.activeMode = mode
        configStore.syncRuntimeConfigToDb(dbHelper)
        screenModeChooser.visibility = View.GONE

        // Configure tab label
        when (mode) {
            AppMode.POS -> {
                tabActiveMode.text = "🏪 THU NGÂN (POS)"
                txtModeBadge.text = "POS"
                txtSettingsCurrentMode.text = "🏪 POS THU NGÂN"
                if (configStore.ntfyChannelTopic.isNotBlank() && configStore.ntfyAesKey.isNotBlank()) {
                    NtfyReceiverService.startService(this)
                }
            }
            AppMode.SENDER -> {
                tabActiveMode.text = "📡 MÁY ĐỌC (SENDER)"
                txtModeBadge.text = "SENDER"
                txtSettingsCurrentMode.text = "📡 SENDER NGÂN HÀNG"
                NtfyReceiverService.stopService(this)
            }
            AppMode.RECEIVER -> {
                tabActiveMode.text = "📥 BÁO ÂM (RECEIVER)"
                txtModeBadge.text = "RECEIVER"
                txtSettingsCurrentMode.text = "📥 RECEIVER TỪ XA"
                if (configStore.ntfyChannelTopic.isNotBlank() && configStore.ntfyAesKey.isNotBlank()) {
                    NtfyReceiverService.startService(this)
                }
            }
            else -> {
                tabActiveMode.text = "🏪 THU NGÂN (POS)"
                txtModeBadge.text = "POS"
                txtSettingsCurrentMode.text = "🏪 POS THU NGÂN"
            }
        }
        updateNtfyStatusUi()

        showActiveModeScreen()
    }


    enum class NavTab {
        DASHBOARD,
        HISTORY,
        INFO,
        SETTINGS
    }

    private var activeNavTab = NavTab.DASHBOARD

    private fun selectNavTab(tab: NavTab) {
        activeNavTab = tab

        val activeBg = R.drawable.bg_tab_nav_active
        val inactiveBg = R.drawable.bg_tab_nav_inactive
        val activeColor = Color.parseColor("#38BDF8")
        val inactiveColor = getColor(R.color.color_text_secondary)

        tabNavDashboard.setBackgroundResource(if (tab == NavTab.DASHBOARD) activeBg else inactiveBg)
        tabNavDashboard.setTextColor(if (tab == NavTab.DASHBOARD) activeColor else inactiveColor)
        TextViewCompat.setCompoundDrawableTintList(
            tabNavDashboard,
            ColorStateList.valueOf(if (tab == NavTab.DASHBOARD) activeColor else inactiveColor)
        )

        tabNavHistory.setBackgroundResource(if (tab == NavTab.HISTORY) activeBg else inactiveBg)
        tabNavHistory.setTextColor(if (tab == NavTab.HISTORY) activeColor else inactiveColor)
        TextViewCompat.setCompoundDrawableTintList(
            tabNavHistory,
            ColorStateList.valueOf(if (tab == NavTab.HISTORY) activeColor else inactiveColor)
        )

        tabNavInfo.setBackgroundResource(if (tab == NavTab.INFO) activeBg else inactiveBg)
        tabNavInfo.setTextColor(if (tab == NavTab.INFO) activeColor else inactiveColor)

        tabNavSettings.setBackgroundResource(if (tab == NavTab.SETTINGS) activeBg else inactiveBg)
        tabNavSettings.setTextColor(if (tab == NavTab.SETTINGS) activeColor else inactiveColor)
        TextViewCompat.setCompoundDrawableTintList(
            tabNavSettings,
            ColorStateList.valueOf(if (tab == NavTab.SETTINGS) activeColor else inactiveColor)
        )

        if (tab == NavTab.SETTINGS) {
            tabActiveMode.setBackgroundResource(inactiveBg)
            tabActiveMode.setTextColor(inactiveColor)
            tabSetup.setBackgroundResource(activeBg)
            tabSetup.setTextColor(activeColor)
        } else {
            tabActiveMode.setBackgroundResource(activeBg)
            tabActiveMode.setTextColor(activeColor)
            tabSetup.setBackgroundResource(inactiveBg)
            tabSetup.setTextColor(inactiveColor)
        }

        screenModeChooser.visibility = View.GONE
        screenPos.visibility = View.GONE
        screenSender.visibility = View.GONE
        screenReceiver.visibility = View.GONE
        screenInfo.visibility = View.GONE
        screenSetup.visibility = View.GONE
        screenDemoLab.visibility = View.GONE

        when (tab) {
            NavTab.DASHBOARD -> {
                if (currentMode == AppMode.SENDER) {
                    screenSender.visibility = View.VISIBLE
                    refreshSenderTelemetry()
                } else {
                    screenPos.visibility = View.VISIBLE
                }
                checkSystemPermissions()
            }
            NavTab.HISTORY -> {
                screenReceiver.visibility = View.VISIBLE
                loadRealTransactionsFromDatabase()
            }
            NavTab.INFO -> {
                screenInfo.visibility = View.VISIBLE
                refreshInfoScreen()
                checkSystemPermissions()
            }
            NavTab.SETTINGS -> {
                screenSetup.visibility = View.VISIBLE
                updateNtfyStatusUi()
                checkSystemPermissions()
            }
        }
    }

    private fun openMessengerPopupFromRealData(autoExpand: Boolean) {
        // Đợt 24: popup từ dữ liệu thật không lấy tin mẫu DEMO mới nhất.
        val latest = runCatching {
            inboxRepository.getRecentEvents(20, realOnly = true).firstOrNull()
        }.getOrNull()
        overlayController.showMessengerChatHead(
            amountMinor = latest?.amountMinor ?: 0L,
            bankLabel = latest?.bankLabel ?: "BridgeNotiBank",
            memo = latest?.memo?.takeIf { it.isNotBlank() } ?: "Chưa có giao dịch nào",
            txId = latest?.eventId ?: "---",
            observedAt = latest?.observedAt ?: 0L,
            autoExpand = autoExpand,
            autoCollapseMs = if (autoExpand) PosOverlayController.AUTO_COLLAPSE_MS else 0L,
            // Đợt 31: số tiền/tài khoản theo đúng giao dịch thật mới nhất.
            formattedAmount = latest?.let {
                AmountFormatter.formatCredit(it.amountMinor.toString(), it.currency, it.scale)
            },
            accountMasked = latest?.accountMasked ?: ""
        ) {
            audioPlayer.playRaw(useAlarmStream = configStore.useAlarmAudio)
        }
    }

    /** Đợt 31: nút Cửa Sổ Nổi luôn hiện đúng trạng thái đã lưu. */
    private fun updateOverlayToggleUi() {
        overlayEnabled = configStore.overlayEnabled
        btnToggleOverlay.text = if (overlayEnabled) "Cửa Sổ Nổi: BẬT" else "Cửa Sổ Nổi: TẮT"
        btnToggleOverlay.setTextColor(
            getColor(if (overlayEnabled) R.color.color_inflow_green else R.color.color_danger)
        )
    }

    private fun setupChatPopupControls() {
        btnPreviewChatPopup.setOnClickListener {
            showChatPopupPreviewDialog()
        }

        btnOpenPopupInApp.setOnClickListener {
            if (Settings.canDrawOverlays(this)) {
                openMessengerPopupFromRealData(autoExpand = false)
                Toast.makeText(this, "Đã mở bong bóng nổi trên màn hình!", Toast.LENGTH_SHORT).show()
            } else {
                requestOverlayPermission()
            }
        }

        btnSwitchToPopupMode.setOnClickListener {
            if (Settings.canDrawOverlays(this)) {
                openMessengerPopupFromRealData(autoExpand = true)
                Toast.makeText(this, "Đang chuyển sang bong bóng nổi...", Toast.LENGTH_SHORT).show()
                moveTaskToBack(true)
            } else {
                requestOverlayPermission()
            }
        }

        btnDismissFloatingOverlay.setOnClickListener {
            overlayController.removeMessengerOverlay()
            Toast.makeText(this, "Đã tắt bong bóng nổi trên màn hình!", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showChatPopupPreviewDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_chat_popup_preview, null)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()

        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val btnDismiss = dialogView.findViewById<Button>(R.id.btnDismissPreviewPopup)
        val btnReplay = dialogView.findViewById<Button>(R.id.btnPreviewReplayChime)
        val btnOpenOverlay = dialogView.findViewById<Button>(R.id.btnPreviewOpenFloatingOverlay)

        btnDismiss.setOnClickListener { dialog.dismiss() }
        btnReplay.setOnClickListener {
            audioPlayer.playRaw(useAlarmStream = configStore.useAlarmAudio)
            Toast.makeText(this, "🔔 Ting Ting!", Toast.LENGTH_SHORT).show()
        }
        btnOpenOverlay.setOnClickListener {
            dialog.dismiss()
            if (Settings.canDrawOverlays(this)) {
                openMessengerPopupFromRealData(autoExpand = true)
                moveTaskToBack(true)
            } else {
                requestOverlayPermission()
            }
        }

        dialog.show()
    }

    private fun requestOverlayPermission() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
        Toast.makeText(this, "Vui lòng cấp quyền Hiển thị trên các ứng dụng khác", Toast.LENGTH_LONG).show()
    }

    private fun getNextDayName(dayOfWeek: Int): String {
        return when (dayOfWeek) {
            Calendar.MONDAY -> "Thứ Ba"
            Calendar.TUESDAY -> "Thứ Tư"
            Calendar.WEDNESDAY -> "Thứ Năm"
            Calendar.THURSDAY -> "Thứ Sáu"
            Calendar.FRIDAY -> "Thứ Bảy"
            Calendar.SATURDAY -> "Chủ Nhật"
            Calendar.SUNDAY -> "Thứ Hai"
            else -> "Hôm sau"
        }
    }

    private fun setupQuietHoursScheduler() {
        val daysMap = listOf(
            chipDayMon to Calendar.MONDAY,
            chipDayTue to Calendar.TUESDAY,
            chipDayWed to Calendar.WEDNESDAY,
            chipDayThu to Calendar.THURSDAY,
            chipDayFri to Calendar.FRIDAY,
            chipDaySat to Calendar.SATURDAY,
            chipDaySun to Calendar.SUNDAY
        )

        for ((chip, day) in daysMap) {
            chip.setOnClickListener {
                currentQuietEditingDay = day
                updateQuietHoursActiveDayUI()
            }
        }

        swQuietHoursSetting.setOnCheckedChangeListener { _, _ ->
            updateQuietHoursSummaryText()
        }

        swSelectedDayEnabled.setOnCheckedChangeListener { _, isChecked ->
            perDayQuietSchedules[currentQuietEditingDay]?.enabled = isChecked
            updateQuietHoursActiveDayUI()
            updateQuietHoursSummaryText()
        }

        btnSelectStartTime.setOnClickListener {
            val sched = perDayQuietSchedules[currentQuietEditingDay] ?: return@setOnClickListener
            val h = sched.startMinute / 60
            val m = sched.startMinute % 60
            TimePickerDialog(this, { _, hourOfDay, minute ->
                sched.startMinute = hourOfDay * 60 + minute
                updateQuietHoursActiveDayUI()
                updateQuietHoursSummaryText()
            }, h, m, true).show()
        }

        btnSelectEndTime.setOnClickListener {
            val sched = perDayQuietSchedules[currentQuietEditingDay] ?: return@setOnClickListener
            // Đợt 14: end 1440 (00:00 hết ngày) mở picker ở 00:00.
            val h = (sched.endMinute % 1440) / 60
            val m = sched.endMinute % 60
            TimePickerDialog(this, { _, hourOfDay, minute ->
                sched.endMinute = hourOfDay * 60 + minute
                updateQuietHoursActiveDayUI()
                updateQuietHoursSummaryText()
            }, h, m, true).show()
        }

        btnCopyTimeToAllDays.setOnClickListener {
            val currentSched = perDayQuietSchedules[currentQuietEditingDay] ?: return@setOnClickListener
            for ((_, s) in perDayQuietSchedules) {
                s.startMinute = currentSched.startMinute
                s.endMinute = currentSched.endMinute
            }
            updateQuietHoursActiveDayUI()
            updateQuietHoursSummaryText()
            Toast.makeText(this, "Đã sao chép khung giờ (${formatQuietMinute(currentSched.startMinute)} - ${formatQuietMinute(currentSched.endMinute)}) cho tất cả các ngày!", Toast.LENGTH_SHORT).show()
        }

        btnSaveQuietHours.setOnClickListener {
            saveQuietHoursToDb()
        }

        loadQuietHoursFromDb()
    }

    private fun updateQuietHoursActiveDayUI() {
        val sched = perDayQuietSchedules[currentQuietEditingDay] ?: return

        txtSelectedDayTitle.text = "🗓️ Cấu Hình ${sched.dayName} (${sched.dayShort})"
        swSelectedDayEnabled.isChecked = sched.enabled

        btnSelectStartTime.text = "🕒 Bắt đầu: ${formatQuietMinute(sched.startMinute)}"

        // Đợt 14: end 00:00/1440 là hết ngày, không phải qua đêm; start ==
        // end là khung rỗng (coi như tắt) — nói rõ trên giao diện.
        val normalizedEnd = com.bridgenotibank.app.receiver.QuietHoursRules
            .normalizeEndMinute(sched.endMinute)
        val isOvernight = sched.startMinute > normalizedEnd
        val isEmptyWindow = sched.startMinute == normalizedEnd
        if (isOvernight) {
            val nextDay = getNextDayName(sched.dayOfWeek)
            btnSelectEndTime.text = "🕒 Kết thúc: ${formatQuietMinute(sched.endMinute)} (hôm sau)"
            txtOvernightBadge.visibility = View.VISIBLE
            txtOvernightBadge.text = "🌙 Kéo dài qua đêm: từ ${formatQuietMinute(sched.startMinute)} đến ${formatQuietMinute(sched.endMinute)} hôm sau ($nextDay)"
        } else {
            btnSelectEndTime.text = "🕒 Kết thúc: ${formatQuietMinute(sched.endMinute)}"
            if (isEmptyWindow) {
                txtOvernightBadge.visibility = View.VISIBLE
                txtOvernightBadge.text = "⚪ Bắt đầu = kết thúc: khung này coi như tắt (không im lặng). Muốn im lặng cả ngày đặt 00:00 → 00:00."
            } else {
                txtOvernightBadge.visibility = View.GONE
            }
        }

        val daysMap = listOf(
            chipDayMon to Calendar.MONDAY,
            chipDayTue to Calendar.TUESDAY,
            chipDayWed to Calendar.WEDNESDAY,
            chipDayThu to Calendar.THURSDAY,
            chipDayFri to Calendar.FRIDAY,
            chipDaySat to Calendar.SATURDAY,
            chipDaySun to Calendar.SUNDAY
        )

        for ((chip, day) in daysMap) {
            val s = perDayQuietSchedules[day]
            val isEditing = (day == currentQuietEditingDay)
            val isEnabled = s?.enabled == true

            if (isEditing) {
                chip.setBackgroundResource(R.drawable.bg_shimmer_btn)
                chip.setTextColor(Color.WHITE)
            } else if (isEnabled) {
                chip.setBackgroundResource(R.drawable.bg_weekday_chip_active)
                chip.setTextColor(Color.WHITE)
            } else {
                chip.setBackgroundResource(R.drawable.bg_weekday_chip_inactive)
                chip.setTextColor(getColor(R.color.color_text_secondary))
            }
        }
    }

    private fun updateQuietHoursSummaryText() {
        val isMasterOn = swQuietHoursSetting.isChecked
        val sb = StringBuilder()
        if (isMasterOn) {
            sb.append("📋 Lịch im lặng đang bật theo từng ngày:\n")
        } else {
            sb.append("📋 [Đang tắt toàn bộ] Lịch cấu hình từng ngày:\n")
        }

        val orderedDays = listOf(
            Calendar.MONDAY, Calendar.TUESDAY, Calendar.WEDNESDAY,
            Calendar.THURSDAY, Calendar.FRIDAY, Calendar.SATURDAY, Calendar.SUNDAY
        )

        for (day in orderedDays) {
            val s = perDayQuietSchedules[day] ?: continue
            val startStr = formatQuietMinute(s.startMinute)
            val endStr = formatQuietMinute(s.endMinute)
            val isOvernight = s.startMinute > com.bridgenotibank.app.receiver.QuietHoursRules
                .normalizeEndMinute(s.endMinute)
            val nextDaySuffix = if (isOvernight) " (hôm sau)" else ""
            val statusIcon = if (s.enabled) "🟢" else "⚪ (Tắt)"
            sb.append("• ${s.dayShort}: $startStr ➔ $endStr$nextDaySuffix $statusIcon\n")
        }

        txtQuietHoursSummary.text = sb.toString().trimEnd()
    }

    private fun loadQuietHoursFromDb() {
        perDayQuietSchedules.clear()
        perDayQuietSchedules[Calendar.MONDAY] = DayQuietSchedule(Calendar.MONDAY, "Thứ Hai", "T2", 23 * 60, 16 * 60, true)
        perDayQuietSchedules[Calendar.TUESDAY] = DayQuietSchedule(Calendar.TUESDAY, "Thứ Ba", "T3", 22 * 60, 7 * 60, true)
        perDayQuietSchedules[Calendar.WEDNESDAY] = DayQuietSchedule(Calendar.WEDNESDAY, "Thứ Tư", "T4", 22 * 60, 7 * 60, true)
        perDayQuietSchedules[Calendar.THURSDAY] = DayQuietSchedule(Calendar.THURSDAY, "Thứ Năm", "T5", 22 * 60, 7 * 60, true)
        perDayQuietSchedules[Calendar.FRIDAY] = DayQuietSchedule(Calendar.FRIDAY, "Thứ Sáu", "T6", 22 * 60, 7 * 60, true)
        perDayQuietSchedules[Calendar.SATURDAY] = DayQuietSchedule(Calendar.SATURDAY, "Thứ Bảy", "T7", 23 * 60, 11 * 60, true)
        perDayQuietSchedules[Calendar.SUNDAY] = DayQuietSchedule(Calendar.SUNDAY, "Chủ Nhật", "CN", 22 * 60, 7 * 60, true)

        val intervals = quietHoursScheduler.getIntervals(currentMode)
        if (intervals.isNotEmpty()) {
            swQuietHoursSetting.isChecked = intervals.any { it.enabled }
            for (iv in intervals) {
                perDayQuietSchedules[iv.dayOfWeek]?.let {
                    it.startMinute = iv.startMinute
                    it.endMinute = iv.endMinute
                    it.enabled = iv.enabled
                }
            }
        } else {
            swQuietHoursSetting.isChecked = true
        }

        currentQuietEditingDay = Calendar.MONDAY
        updateQuietHoursActiveDayUI()
        updateQuietHoursSummaryText()
    }

    /** Hiển thị phút trong ngày; 1440 (hết ngày) hiện 00:00 như time picker. */
    private fun formatQuietMinute(minute: Int): String {
        val normalized = minute % 1440
        return String.format(Locale.getDefault(), "%02d:%02d", normalized / 60, normalized % 60)
    }

    private fun saveQuietHoursToDb() {
        val masterEnabled = swQuietHoursSetting.isChecked
        // Đợt 4: SENDER cũng có lịch im lặng (chỉ tắt chuông/TTS tại máy).
        // Đợt 14: lưu nguyên tử cả 3 mode — validate/chuẩn hóa (end 00:00
        // -> 1440) trước, một transaction; lỗi thì lịch cũ giữ nguyên,
        // không còn xóa lịch rồi crash/ghi dở dang.
        val targetModes = listOf(AppMode.SENDER, AppMode.POS, AppMode.RECEIVER)
        val schedules = targetModes.associateWith { mode ->
            perDayQuietSchedules.values.map { sched ->
                QuietHoursInterval(
                    mode = mode,
                    dayOfWeek = sched.dayOfWeek,
                    startMinute = sched.startMinute,
                    endMinute = sched.endMinute,
                    enabled = masterEnabled && sched.enabled
                )
            }
        }
        val saveFailed = !quietHoursScheduler.replaceSchedules(schedules)
        if (!saveFailed) {
            // Đồng bộ trạng thái UI với giá trị đã chuẩn hóa trong DB.
            for ((_, sched) in perDayQuietSchedules) {
                sched.endMinute = com.bridgenotibank.app.receiver.QuietHoursRules
                    .normalizeEndMinute(sched.endMinute)
            }
        }
        updateQuietHoursActiveDayUI()
        updateQuietHoursSummaryText()
        Toast.makeText(
            this,
            if (saveFailed) "Lưu lịch im lặng thất bại, vui lòng thử lại"
            else "Đã lưu lịch im lặng (Sender chỉ tắt chuông/TTS tại máy, vẫn gửi ntfy/Telegram)",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun setupInfoScreenControls() {
        btnInfoGrantNoti.setOnClickListener { openNotificationListenerSettings() }
        btnInfoGrantOverlay.setOnClickListener { requestOverlayPermission() }
        btnInfoGrantBattery.setOnClickListener { requestIgnoreBatteryOptimization() }
        btnInfoTestConnectivity.setOnClickListener {
            refreshInfoScreen()
            Toast.makeText(this, "Đã kiểm tra kết nối & quyền hệ thống!", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshInfoScreen() {
        val rawAndroidId = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) ?: "DEVICE"
        val fallbackId = "BR-POS-" + rawAndroidId.take(8).uppercase(Locale.getDefault())
        val deviceIdStr = configStore.deviceId.ifBlank { fallbackId }
        txtInfoDeviceId.text = "Mã thiết bị: $deviceIdStr"
        txtInfoAppMode.text = "Chế độ hiện tại: ${currentMode.name} (Chính thức)"
        val pkgInfo = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        val vName = pkgInfo?.versionName ?: "0.1.0"
        val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkgInfo?.longVersionCode ?: 1L else @Suppress("DEPRECATION") (pkgInfo?.versionCode?.toLong() ?: 1L)
        txtInfoAppVersion.text = "Phiên bản: $vName (Build $vCode)"

        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val isOnline = cm?.activeNetworkInfo?.isConnectedOrConnecting == true
        txtInfoNetworkState.text = if (isOnline) "Mạng kết nối: Trực tuyến (Online)" else "Mạng kết nối: Ngoại tuyến (Offline)"
        txtInfoNetworkState.setTextColor(if (isOnline) getColor(R.color.color_inflow_green) else getColor(R.color.color_danger))

        val notiGranted = isNotificationListenerEnabled()
        if (notiGranted) {
            txtInfoNotiStatus.text = "Đã cấp quyền"
            txtInfoNotiStatus.setTextColor(getColor(R.color.color_inflow_green))
            btnInfoGrantNoti.text = "Đã Bật"
            btnInfoGrantNoti.setBackgroundResource(R.drawable.bg_btn_secondary)
        } else {
            txtInfoNotiStatus.text = "Chưa cấp quyền"
            txtInfoNotiStatus.setTextColor(getColor(R.color.color_danger))
            btnInfoGrantNoti.text = "Cấp Quyền"
            btnInfoGrantNoti.setBackgroundResource(R.drawable.bg_btn_primary)
        }

        val overlayGranted = Settings.canDrawOverlays(this)
        if (overlayGranted) {
            txtInfoOverlayStatus.text = "Đã cấp quyền"
            txtInfoOverlayStatus.setTextColor(getColor(R.color.color_inflow_green))
            btnInfoGrantOverlay.text = "Đã Bật"
            btnInfoGrantOverlay.setBackgroundResource(R.drawable.bg_btn_secondary)
        } else {
            txtInfoOverlayStatus.text = "Chưa cấp quyền"
            txtInfoOverlayStatus.setTextColor(getColor(R.color.color_warning))
            btnInfoGrantOverlay.text = "Cấp Quyền"
            btnInfoGrantOverlay.setBackgroundResource(R.drawable.bg_btn_primary)
        }

        val batteryIgnored = isBatteryOptimizationIgnored()
        if (batteryIgnored) {
            txtInfoBatteryStatus.text = "Đã tối ưu"
            txtInfoBatteryStatus.setTextColor(getColor(R.color.color_inflow_green))
            btnInfoGrantBattery.text = "Đã Tối Ưu"
            btnInfoGrantBattery.setBackgroundResource(R.drawable.bg_btn_secondary)
        } else {
            txtInfoBatteryStatus.text = "Chưa tắt tối ưu pin"
            txtInfoBatteryStatus.setTextColor(getColor(R.color.color_warning))
            btnInfoGrantBattery.text = "Tối Ưu"
            btnInfoGrantBattery.setBackgroundResource(R.drawable.bg_btn_primary)
        }

        deliveryQueue.expireOverdue(configStore.trustedNowMs())
        val failedNtfy = deliveryQueue.countByChannelStatus(DeliveryChannel.NTFY, DeliveryStatus.FAILED)
        val failedTelegram = deliveryQueue.countByChannelStatus(DeliveryChannel.TELEGRAM, DeliveryStatus.FAILED)
        val pendingDelivery = deliveryQueue.countByStatus(DeliveryStatus.PENDING)
        txtInfoWorkerStatus.text = "Hàng đợi gửi: $pendingDelivery chờ • Lỗi ntfy: $failedNtfy • Lỗi Telegram: $failedTelegram"
        txtInfoWorkerStatus.setTextColor(
            getColor(if (failedNtfy + failedTelegram > 0) R.color.color_danger else R.color.color_text_secondary)
        )
        val tgTarget = configStore.telegramGroupId.ifBlank { configStore.telegramTargetUserId }
        txtInfoTelegramStatus.text = if (tgTarget.isNotBlank()) "Telegram Bot: Đã cấu hình (Target: $tgTarget)" else "Telegram Bot: Chưa cấu hình ID nhận tin"
    }

    private fun showActiveModeScreen() {
        selectNavTab(NavTab.DASHBOARD)
    }

    private fun showSettingsScreen() {
        selectNavTab(NavTab.SETTINGS)
    }

    private fun showDemoLabScreen() {
        screenModeChooser.visibility = View.GONE
        screenPos.visibility = View.GONE
        screenSender.visibility = View.GONE
        screenReceiver.visibility = View.GONE
        screenSetup.visibility = View.GONE
        screenDemoLab.visibility = View.VISIBLE
        renderSimulationHistory()
    }

    private fun checkSystemPermissions() {
        // 1. Notification Listener Permission
        val notiEnabled = isNotificationListenerEnabled()
        if (notiEnabled) {
            txtStatusPermNotiSender.text = getString(R.string.perm_status_granted)
            txtStatusPermNotiSender.setTextColor(getColor(R.color.color_inflow_green))
            btnGrantNotiSender.text = "Đã Bật"
            btnGrantNotiSender.setBackgroundResource(R.drawable.bg_btn_secondary)

            txtSettingsNotiPermStatus.text = getString(R.string.perm_status_granted)
            txtSettingsNotiPermStatus.setTextColor(getColor(R.color.color_inflow_green))
            btnSettingsGrantNoti.text = "Đã Bật"
            btnSettingsGrantNoti.setBackgroundResource(R.drawable.bg_btn_secondary)
        } else {
            txtStatusPermNotiSender.text = getString(R.string.perm_status_denied)
            txtStatusPermNotiSender.setTextColor(getColor(R.color.color_danger))
            btnGrantNotiSender.text = getString(R.string.perm_btn_grant)
            btnGrantNotiSender.setBackgroundResource(R.drawable.bg_btn_primary)

            txtSettingsNotiPermStatus.text = getString(R.string.perm_status_denied)
            txtSettingsNotiPermStatus.setTextColor(getColor(R.color.color_danger))
            btnSettingsGrantNoti.text = getString(R.string.perm_btn_grant)
            btnSettingsGrantNoti.setBackgroundResource(R.drawable.bg_btn_primary)
        }

        // 2. Battery Optimization
        val batteryIgnored = isBatteryOptimizationIgnored()
        if (batteryIgnored) {
            txtStatusPermBatterySender.text = getString(R.string.perm_battery_ignored)
            txtStatusPermBatterySender.setTextColor(getColor(R.color.color_inflow_green))
            btnIgnoreBatterySender.text = "Đã Tối Ưu"
            btnIgnoreBatterySender.setBackgroundResource(R.drawable.bg_btn_secondary)

            txtSettingsBatteryStatus.text = getString(R.string.perm_battery_ignored)
            txtSettingsBatteryStatus.setTextColor(getColor(R.color.color_inflow_green))
            btnSettingsIgnoreBattery.text = "Đã Tối Ưu"
            btnSettingsIgnoreBattery.setBackgroundResource(R.drawable.bg_btn_secondary)
        } else {
            txtStatusPermBatterySender.text = getString(R.string.perm_battery_not_ignored)
            txtStatusPermBatterySender.setTextColor(getColor(R.color.color_warning))
            btnIgnoreBatterySender.text = getString(R.string.perm_btn_ignore_battery)
            btnIgnoreBatterySender.setBackgroundResource(R.drawable.bg_btn_primary)

            txtSettingsBatteryStatus.text = getString(R.string.perm_battery_not_ignored)
            txtSettingsBatteryStatus.setTextColor(getColor(R.color.color_warning))
            btnSettingsIgnoreBattery.text = getString(R.string.perm_btn_ignore_battery)
            btnSettingsIgnoreBattery.setBackgroundResource(R.drawable.bg_btn_primary)
        }

        // 3. Overlay
        swPermOverlay.isChecked = Settings.canDrawOverlays(this)
        checkBatteryOptimizationStatus()

        // Smart Permissions & Battery Alert Banner for POS Cashier Screen
        if (::bannerPermissionsAlert.isInitialized) {
            if (!notiEnabled) {
                bannerPermissionsAlert.visibility = View.VISIBLE
                txtAlertBannerMessage.text = "Chưa cấp quyền đọc thông báo ngân hàng"
                btnAlertBannerAction.text = "Cấp Quyền"
                btnAlertBannerAction.setOnClickListener { openNotificationListenerSettings() }
            } else if (!batteryIgnored) {
                bannerPermissionsAlert.visibility = View.VISIBLE
                txtAlertBannerMessage.text = "Chưa tắt tối ưu pin (nguy cơ bị ngắt ngầm)"
                btnAlertBannerAction.text = "Tắt Tối Ưu"
                btnAlertBannerAction.setOnClickListener { requestIgnoreBatteryOptimization() }
            } else {
                bannerPermissionsAlert.visibility = View.GONE
            }
        }

        if (::screenInfo.isInitialized) {
            refreshInfoScreen()
        }
    }

    private fun isNotificationListenerEnabled(): Boolean {
        val cn = ComponentName(this, BankNotificationListenerService::class.java)
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
        return flat != null && flat.contains(cn.flattenToString())
    }

    private fun openNotificationListenerSettings() {
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            Toast.makeText(this, "Tìm 'BridgeNotiBank' và gạt BẬT cho phép đọc thông báo", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Không thể mở cài đặt: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun isBatteryOptimizationIgnored(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun requestIgnoreBatteryOptimization() {
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (e: Exception) {
            runCatching {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }

    private fun isPackageInstalled(packageName: String): Boolean {
        return try {
            packageManager.getApplicationInfo(packageName, 0)
            true
        } catch (e: Exception) {
            false
        }
    }

    private fun getInstalledPackageNames(): Set<String> {
        val set = mutableSetOf<String>()
        try {
            val list = packageManager.getInstalledPackages(0)
            for (p in list) {
                set.add(p.packageName.lowercase())
            }
        } catch (_: Exception) {}

        for (defaultBank in BankNotificationParser.DEFAULT_BANK_APPS) {
            val pkg = defaultBank.packageName
            if (pkg.lowercase() !in set) {
                if (isPackageInstalled(pkg)) {
                    set.add(pkg.lowercase())
                }
            }
        }
        return set
    }

    // Cài đặt tách page: bấm một mục mở riêng page đó, không
    // mở rộng/thu hẹp accordion nữa.
    private var openSettingsPageContainerId: Int? = null

    private fun settingsCategories() = listOf(
        Triple(R.id.headerCategoryBankApps, R.id.containerCategoryBankApps, R.id.iconChevronBankApps),
        Triple(R.id.headerCategoryAudio, R.id.containerCategoryAudio, R.id.iconChevronAudio),
        Triple(R.id.headerCategoryQuietHours, R.id.containerCategoryQuietHours, R.id.iconChevronQuietHours),
        Triple(R.id.headerCategorySync, R.id.containerCategorySync, R.id.iconChevronSync),
        Triple(R.id.headerCategoryTelegram, R.id.containerCategoryTelegram, R.id.iconChevronTelegram),
        Triple(R.id.headerCategorySystem, R.id.containerCategorySystem, R.id.iconChevronSystem),
        Triple(R.id.headerCategoryManagement, R.id.containerCategoryManagement, R.id.iconChevronManagement)
    )

    private fun setupSettingsAccordion() {
        for ((headerId, containerId, iconId) in settingsCategories()) {
            findViewById<View>(containerId)?.visibility = View.GONE
            findViewById<ImageView>(iconId)
                ?.setImageResource(R.drawable.ic_chevron_right)
            findViewById<View>(headerId)?.setOnClickListener {
                openSettingsPage(containerId)
            }
        }
        findViewById<Button>(R.id.btnSettingsPageBack)
            ?.setOnClickListener { closeSettingsPage() }
    }

    private fun openSettingsPage(containerId: Int) {
        openSettingsPageContainerId = containerId
        for ((headerId, cid, _) in settingsCategories()) {
            findViewById<View>(headerId)?.visibility =
                if (cid == containerId) View.VISIBLE else View.GONE
            findViewById<View>(cid)?.visibility =
                if (cid == containerId) View.VISIBLE else View.GONE
        }
        findViewById<View>(R.id.btnSettingsPageBack)?.visibility =
            View.VISIBLE
    }

    private fun closeSettingsPage() {
        openSettingsPageContainerId = null
        for ((headerId, cid, _) in settingsCategories()) {
            findViewById<View>(cid)?.visibility = View.GONE
            // Mục theo chế độ máy: Sender mới thấy BankApps/Telegram.
            val modeHidden = currentMode != AppMode.SENDER &&
                (headerId == R.id.headerCategoryBankApps ||
                    headerId == R.id.headerCategoryTelegram)
            findViewById<View>(headerId)?.visibility =
                if (modeHidden) View.GONE else View.VISIBLE
        }
        findViewById<View>(R.id.btnSettingsPageBack)?.visibility =
            View.GONE
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (openSettingsPageContainerId != null) {
            closeSettingsPage()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun isBankEnabled(
        packageName: String,
        allowedInDb: Set<String> = dbHelper.getAllowedPackages()
    ): Boolean = !dbHelper.isPackageUserDisabled(packageName) && packageName in allowedInDb

    private fun setupBankAppsWhitelist() {
        renderBankAppList()

        btnEnableAllBankApps.setOnClickListener {
            val installedPkgSet = getInstalledPackageNames()
            val matched = BankNotificationParser.DEFAULT_BANK_APPS.filter { it.packageName.lowercase() in installedPkgSet }
            for (app in matched) {
                dbHelper.setPackageAllowed(app.packageName, app.displayName, true)
                dbHelper.setPackageUserDisabled(app.packageName, false)
            }
            renderBankAppList()
            Toast.makeText(this, "Đã bật tất cả ngân hàng đã cài", Toast.LENGTH_SHORT).show()
        }

        btnDisableAllBankApps.setOnClickListener {
            val installedPkgSet = getInstalledPackageNames()
            val matched = BankNotificationParser.DEFAULT_BANK_APPS.filter { it.packageName.lowercase() in installedPkgSet }
            for (app in matched) {
                dbHelper.setPackageAllowed(app.packageName, app.displayName, false)
                dbHelper.setPackageUserDisabled(app.packageName, true)
            }
            renderBankAppList()
            Toast.makeText(this, "Đã tắt tất cả ngân hàng", Toast.LENGTH_SHORT).show()
        }

        btnPickInstalledApp.setOnClickListener {
            showInstalledAppsPickerDialog()
        }

        btnAddCustomPackage.setOnClickListener {
            val pkg = edtCustomPackage.text.toString().trim()
            if (pkg.isNotBlank()) {
                val resolvedName = try {
                    val appInfo = packageManager.getApplicationInfo(pkg, 0)
                    packageManager.getApplicationLabel(appInfo).toString()
                } catch (e: Exception) {
                    "App Tùy Chỉnh ($pkg)"
                }
                dbHelper.setPackageAllowed(pkg, resolvedName, true)
                dbHelper.setPackageUserDisabled(pkg, false)
                edtCustomPackage.setText("")
                renderBankAppList()
                Toast.makeText(this, "Đã thêm $resolvedName vào danh sách", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun renderBankAppList() {
        layoutBankAppsListContainer.removeAllViews()
        val installedPkgSet = getInstalledPackageNames()
        val allowedInDb = dbHelper.getAllowedPackages()

        // 1. Matched default banks: Only if installed on phone
        val matchedApps = mutableListOf<BankAppItem>()
        for (defaultBank in BankNotificationParser.DEFAULT_BANK_APPS) {
            if (defaultBank.packageName.lowercase() in installedPkgSet) {
                matchedApps.add(defaultBank)
            }
        }

        // 2. Custom or user-added apps from DB that are installed
        val existingPkgSet = matchedApps.map { it.packageName.lowercase() }.toSet()
        for (pkg in allowedInDb) {
            if (pkg.lowercase() !in existingPkgSet) {
                val isInstalled = pkg.lowercase() in installedPkgSet || isPackageInstalled(pkg)
                if (!isInstalled) continue
                val resolvedName = try {
                    val appInfo = packageManager.getApplicationInfo(pkg, 0)
                    packageManager.getApplicationLabel(appInfo).toString()
                } catch (e: Exception) {
                    "App ($pkg)"
                }
                matchedApps.add(
                    BankAppItem(
                        packageName = pkg,
                        displayName = resolvedName,
                        bankLabel = resolvedName,
                        shortCode = resolvedName.take(3).uppercase()
                    )
                )
            }
        }

        // Active count: only those enabled
        var enabledCount = 0
        for (app in matchedApps) {
            if (isBankEnabled(app.packageName, allowedInDb)) enabledCount++
        }
        updateBankAppsCount(enabledCount)

        if (matchedApps.isEmpty()) {
            val emptyCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_card_surface)
                setPadding(40, 40, 40, 40)
                gravity = Gravity.CENTER
            }
            val txtEmpty = TextView(this).apply {
                text = "📱 Chưa phát hiện ứng dụng ngân hàng nào cài trên máy.\nChạm 'Chọn Ứng Dụng Đã Cài Trên Máy' để chọn ứng dụng cần theo dõi."
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 12f
                gravity = Gravity.CENTER
            }
            emptyCard.addView(txtEmpty)
            layoutBankAppsListContainer.addView(emptyCard)
            return
        }

        val inflater = LayoutInflater.from(this)
        for (app in matchedApps) {
            val itemView = inflater.inflate(R.layout.layout_bank_app_item, layoutBankAppsListContainer, false)
            val imgIcon = itemView.findViewById<ImageView>(R.id.imgBankAppIcon)
            val txtBadge = itemView.findViewById<TextView>(R.id.txtBankAppBadge)
            val txtName = itemView.findViewById<TextView>(R.id.txtBankAppName)
            val txtPackage = itemView.findViewById<TextView>(R.id.txtBankAppPackage)
            val txtRegexStatus = itemView.findViewById<TextView>(R.id.txtBankAppRegexStatus)
            val txtHistoryBadge = itemView.findViewById<TextView>(R.id.txtBankAppHistoryBadge)
            val swToggle = itemView.findViewById<Switch>(R.id.swBankAppToggle)
            val btnRegex = itemView.findViewById<Button>(R.id.btnBankAppConfigRegex)
            val btnHistory = itemView.findViewById<Button>(R.id.btnBankAppHistoryAndAI)

            try {
                val appIcon = packageManager.getApplicationIcon(app.packageName)
                imgIcon.setImageDrawable(appIcon)
                imgIcon.visibility = View.VISIBLE
                txtBadge.visibility = View.GONE
            } catch (e: Exception) {
                imgIcon.visibility = View.GONE
                txtBadge.visibility = View.VISIBLE
                txtBadge.text = app.shortCode
            }

            txtName.text = app.displayName
            txtPackage.text = app.packageName

            val customRegex = dbHelper.getCustomRegex(app.packageName)
            if (customRegex != null && customRegex.amountRegex.isNotBlank()) {
                txtRegexStatus.text = "⚡ Regex: Tuỳ chỉnh"
                txtRegexStatus.setTextColor(Color.parseColor("#10B981"))
            } else {
                txtRegexStatus.text = "⚙️ Regex: Mặc định"
                txtRegexStatus.setTextColor(Color.parseColor("#38BDF8"))
            }

            val rawNotifs = dbHelper.getRawNotifications(app.packageName, 100)
            if (txtHistoryBadge != null) {
                txtHistoryBadge.text = "📜 ${rawNotifs.size} thông báo"
                txtHistoryBadge.setTextColor(Color.parseColor(if (rawNotifs.isNotEmpty()) "#10B981" else "#94A3B8"))
            }

            swToggle.isChecked = isBankEnabled(app.packageName, allowedInDb)
            swToggle.setOnCheckedChangeListener { _, isChecked ->
                dbHelper.setPackageAllowed(app.packageName, app.displayName, isChecked)
                dbHelper.setPackageUserDisabled(app.packageName, !isChecked)
                val refreshedAllowed = dbHelper.getAllowedPackages()
                var count = 0
                for (a in matchedApps) {
                    if (isBankEnabled(a.packageName, refreshedAllowed)) count++
                }
                updateBankAppsCount(count)
            }

            itemView.setOnClickListener {
                showBankAppDetailDialog(app)
            }
            btnRegex?.setOnClickListener {
                showBankAppDetailDialog(app)
            }
            btnHistory?.setOnClickListener {
                showBankAppDetailDialog(app)
            }

            layoutBankAppsListContainer.addView(itemView)
        }
    }

    private fun showInstalledAppsPickerDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_installed_apps_picker, null)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val edtSearch = dialogView.findViewById<EditText>(R.id.edtSearchInstalledApp)
        val listView = dialogView.findViewById<ListView>(R.id.listInstalledApps)
        val txtCount = dialogView.findViewById<TextView>(R.id.txtPickerAppCount)
        val btnClose = dialogView.findViewById<Button>(R.id.btnPickerClose)
        val btnDone = dialogView.findViewById<Button>(R.id.btnPickerDone)

        val pm = packageManager
        val installedAppsRaw = try {
            pm.getInstalledApplications(PackageManager.GET_META_DATA)
        } catch (e: Exception) {
            emptyList()
        }

        val allItems = mutableListOf<InstalledAppPickerItem>()
        val allowedSet = dbHelper.getAllowedPackages().toMutableSet()

        for (appInfo in installedAppsRaw) {
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val isUpdated = (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            val isAllowed = appInfo.packageName in allowedSet
            if (!isSystem || isUpdated || isAllowed) {
                val label = pm.getApplicationLabel(appInfo).toString()
                val pkg = appInfo.packageName
                val icon = try { pm.getApplicationIcon(appInfo) } catch (e: Exception) { null }
                allItems.add(InstalledAppPickerItem(pkg, label, icon, isAllowed))
            }
        }
        allItems.sortBy { it.appName.lowercase() }

        var displayItems = ArrayList(allItems)
        txtCount.text = "Tìm thấy ${allItems.size} ứng dụng đã cài trên máy"

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = displayItems.size
            override fun getItem(position: Int): Any = displayItems[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val view = convertView ?: LayoutInflater.from(this@MainActivity)
                    .inflate(R.layout.item_installed_app_picker, parent, false)
                val item = displayItems[position]

                val imgIcon = view.findViewById<ImageView>(R.id.imgPickerAppIcon)
                val txtName = view.findViewById<TextView>(R.id.txtPickerAppName)
                val txtPkg = view.findViewById<TextView>(R.id.txtPickerPackageName)
                val btnToggle = view.findViewById<Button>(R.id.btnPickerAddToggle)

                txtName.text = item.appName
                txtPkg.text = item.packageName
                if (item.icon != null) {
                    imgIcon.setImageDrawable(item.icon)
                    imgIcon.visibility = View.VISIBLE
                } else {
                    imgIcon.visibility = View.INVISIBLE
                }

                if (item.isAllowed) {
                    btnToggle.text = "✓ Đã Bật"
                    btnToggle.setBackgroundResource(R.drawable.bg_btn_secondary)
                    btnToggle.setTextColor(Color.parseColor("#10B981"))
                } else {
                    btnToggle.text = "+ Thêm"
                    btnToggle.setBackgroundResource(R.drawable.bg_btn_primary)
                    btnToggle.setTextColor(Color.WHITE)
                }

                fun toggleState() {
                    item.isAllowed = !item.isAllowed
                    dbHelper.setPackageAllowed(item.packageName, item.appName, item.isAllowed)
                    dbHelper.setPackageUserDisabled(item.packageName, !item.isAllowed)
                    if (item.isAllowed) {
                        allowedSet.add(item.packageName)
                        Toast.makeText(this@MainActivity, "Đã bật theo dõi: ${item.appName}", Toast.LENGTH_SHORT).show()
                    } else {
                        allowedSet.remove(item.packageName)
                        Toast.makeText(this@MainActivity, "Đã tắt theo dõi: ${item.appName}", Toast.LENGTH_SHORT).show()
                    }
                    notifyDataSetChanged()
                    renderBankAppList()
                }

                btnToggle.setOnClickListener { toggleState() }
                view.setOnClickListener { toggleState() }
                return view
            }
        }
        listView.adapter = adapter

        edtSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim()?.lowercase() ?: ""
                displayItems = if (query.isEmpty()) {
                    ArrayList(allItems)
                } else {
                    ArrayList(allItems.filter {
                        it.appName.lowercase().contains(query) || it.packageName.lowercase().contains(query)
                    })
                }
                adapter.notifyDataSetChanged()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        btnClose.setOnClickListener { dialog.dismiss() }
        btnDone.setOnClickListener { dialog.dismiss() }

        dialog.show()
    }

    private fun extractJsonPayload(raw: String): String {
        var str = raw.trim()
        if (str.startsWith("```")) {
            val firstNl = str.indexOf('\n')
            if (firstNl != -1) str = str.substring(firstNl + 1)
            val lastFence = str.lastIndexOf("```")
            if (lastFence != -1) str = str.substring(0, lastFence)
        }
        val startBrace = str.indexOf('{')
        val endBrace = str.lastIndexOf('}')
        if (startBrace != -1 && endBrace > startBrace) {
            str = str.substring(startBrace, endBrace + 1)
        }
        return str.trim()
    }

    private fun showBankAppDetailDialog(app: BankAppItem) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_bank_app_detail, null)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val imgIcon = dialogView.findViewById<ImageView>(R.id.imgDetailAppIcon)
        val txtBadge = dialogView.findViewById<TextView>(R.id.txtDetailAppBadge)
        val txtName = dialogView.findViewById<TextView>(R.id.txtDetailAppName)
        val txtPackage = dialogView.findViewById<TextView>(R.id.txtDetailAppPackage)
        val swToggle = dialogView.findViewById<Switch>(R.id.swDetailAppToggle)
        val btnClose = dialogView.findViewById<Button>(R.id.btnDetailClose)

        val txtHistoryCount = dialogView.findViewById<TextView>(R.id.txtDetailHistoryCount)
        val btnCopyAllHistory = dialogView.findViewById<Button>(R.id.btnDetailCopyAllHistory)
        val btnCopyPromptAi = dialogView.findViewById<Button>(R.id.btnDetailCopyPromptAi)
        val btnGenerateSample = dialogView.findViewById<Button>(R.id.btnDetailGenerateSample)
        val layoutHistoryContainer = dialogView.findViewById<LinearLayout>(R.id.layoutDetailHistoryContainer)
        val layoutHistoryEmpty = dialogView.findViewById<LinearLayout>(R.id.layoutDetailHistoryEmpty)

        val txtRegexStatus = dialogView.findViewById<TextView>(R.id.txtDetailRegexActiveStatus)
        val edtJson = dialogView.findViewById<EditText>(R.id.edtDetailCustomJson)
        val btnPasteJson = dialogView.findViewById<Button>(R.id.btnDetailPasteJson)
        val btnTest = dialogView.findViewById<Button>(R.id.btnDetailTestExtraction)
        val btnSave = dialogView.findViewById<Button>(R.id.btnDetailSaveConfig)
        val txtResult = dialogView.findViewById<TextView>(R.id.txtDetailTestResult)
        val btnReset = dialogView.findViewById<Button>(R.id.btnDetailResetConfig)

        // 1. Header
        txtName.text = app.displayName
        txtPackage.text = app.packageName
        try {
            val icon = packageManager.getApplicationIcon(app.packageName)
            imgIcon.setImageDrawable(icon)
            imgIcon.visibility = View.VISIBLE
            txtBadge.visibility = View.GONE
        } catch (e: Exception) {
            imgIcon.visibility = View.GONE
            txtBadge.visibility = View.VISIBLE
            txtBadge.text = app.shortCode
        }

        swToggle.isChecked = isBankEnabled(app.packageName)
        swToggle.setOnCheckedChangeListener { _, isChecked ->
            dbHelper.setPackageAllowed(app.packageName, app.displayName, isChecked)
            dbHelper.setPackageUserDisabled(app.packageName, !isChecked)
            renderBankAppList()
        }
        btnClose.setOnClickListener { dialog.dismiss() }

        fun isBankEnabledCheck() = isBankEnabled(app.packageName)

        // Đợt 27: tin mẫu regex giả lập, chỉ sống trong hộp thoại này.
        var generatedSampleText: String? = null

        fun formatConfigJson(amt: String, memo: String, tx: String): String {
            val obj = JSONObject()
            obj.put("amountRegex", amt)
            obj.put("memoRegex", memo)
            obj.put("txIdRegex", tx)
            return obj.toString(2)
        }

        fun updateRegexStatusLabel() {
            val currentRegex = dbHelper.getCustomRegex(app.packageName)
            if (currentRegex != null && currentRegex.amountRegex.isNotBlank()) {
                txtRegexStatus.text = "⚡ Tuỳ chỉnh"
                txtRegexStatus.setTextColor(Color.parseColor("#10B981"))
            } else {
                txtRegexStatus.text = "⚙️ Mặc định"
                txtRegexStatus.setTextColor(Color.parseColor("#38BDF8"))
            }
        }
        updateRegexStatusLabel()

        // 2. Notification History
        val dateFormat = SimpleDateFormat("HH:mm:ss dd/MM", Locale.getDefault())
        fun refreshHistoryList() {
            layoutHistoryContainer.removeAllViews()
            layoutHistoryContainer.addView(layoutHistoryEmpty)

            val rawNotifs = dbHelper.getRawNotifications(app.packageName, 30)
            txtHistoryCount.text = "${rawNotifs.size} tin"

            if (rawNotifs.isEmpty()) {
                layoutHistoryEmpty.visibility = View.VISIBLE
            } else {
                layoutHistoryEmpty.visibility = View.GONE
                val inflater = LayoutInflater.from(this@MainActivity)
                for (notif in rawNotifs) {
                    val rowView = inflater.inflate(R.layout.item_raw_notification_history, layoutHistoryContainer, false)
                    val txtTime = rowView.findViewById<TextView>(R.id.txtRawNotifTime)
                    val txtTitle = rowView.findViewById<TextView>(R.id.txtRawNotifTitle)
                    val txtBody = rowView.findViewById<TextView>(R.id.txtRawNotifBody)
                    val btnCopy = rowView.findViewById<Button>(R.id.btnCopySingleNotif)

                    txtTime.text = dateFormat.format(Date(notif.postTime))
                    txtTitle.text = notif.title.ifBlank { "(Không có tiêu đề)" }
                    val bodyContent = "${notif.text} ${notif.bigText}".trim()
                    txtBody.text = bodyContent.ifBlank { "(Nội dung trống)" }

                    val fullContent = "${notif.title}\n$bodyContent".trim()

                    btnCopy.setOnClickListener {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Bank Notification", fullContent))
                        Toast.makeText(this@MainActivity, "Đã sao chép thông báo!", Toast.LENGTH_SHORT).show()
                    }

                    rowView.setOnClickListener {
                        val parsedJson = try {
                            val obj = JSONObject(extractJsonPayload(edtJson.text.toString().trim()))
                            Triple(obj.optString("amountRegex"), obj.optString("memoRegex"), obj.optString("txIdRegex"))
                        } catch (e: Exception) {
                            null
                        }
                        if (parsedJson != null) {
                            val (amtRegex, memoRegex, txRegex) = parsedJson
                            val (amt, memo, tx) = BankNotificationParser.testRegexOnSample(fullContent, amtRegex, memoRegex, txRegex)
                            if (amt != null) {
                                txtResult.text = "✅ Khớp trên tin này:\n• Số tiền: $amt\n• Lời nhắn: ${memo ?: "(không có)"}\n• Mã GD: ${tx ?: "(không có)"}"
                                txtResult.setTextColor(Color.parseColor("#10B981"))
                            } else {
                                txtResult.text = "❌ Chưa khớp số tiền trên tin này với regex hiện tại!"
                                txtResult.setTextColor(Color.parseColor("#EF4444"))
                            }
                        }
                    }

                    layoutHistoryContainer.addView(rowView)
                }
            }
        }
        refreshHistoryList()

        // 3. Action Buttons
        btnCopyAllHistory.setOnClickListener {
            val rawNotifs = dbHelper.getRawNotifications(app.packageName, 30)
            if (rawNotifs.isEmpty()) {
                Toast.makeText(this, "Chưa có thông báo nào được lưu từ app này!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val sb = StringBuilder()
            sb.append("Lịch sử thông báo từ ${app.displayName} (${app.packageName}):\n\n")
            for ((idx, notif) in rawNotifs.withIndex()) {
                sb.append("[${idx + 1}] ${dateFormat.format(Date(notif.postTime))}\n")
                sb.append("Tiêu đề: ${notif.title}\n")
                sb.append("Nội dung: ${notif.text} ${notif.bigText}\n")
                sb.append("----------------------------------------\n")
            }
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("All Notification History", sb.toString()))
            Toast.makeText(this, "Đã sao chép ${rawNotifs.size} thông báo!", Toast.LENGTH_SHORT).show()
        }

        btnCopyPromptAi.setOnClickListener {
            val rawNotifs = dbHelper.getRawNotifications(app.packageName, 10)
            val historySection = if (rawNotifs.isNotEmpty()) {
                rawNotifs.mapIndexed { idx, n ->
                    "Mẫu ${idx + 1}:\nTiêu đề: ${n.title}\nNội dung: ${n.text} ${n.bigText}"
                }.joinToString("\n\n")
            } else {
                "Ví dụ mẫu:\nTiêu đề: Biến động số dư\nNội dung: TK 123456789 +500,000VND vao 10:15 28/11. ND: NGUYEN VAN A chuyen tien. GD 987654"
            }

            val prompt = """
Tôi cần cấu hình regex trích xuất biến động số dư cho ngân hàng: ${app.displayName} (gói: ${app.packageName}).
Dưới đây là các thông báo thực tế nhận được:

$historySection

Hãy phân tích các thông báo trên và xuất ra DUY NHẤT một khối mã JSON (không kèm văn bản giải thích thừa) theo đúng định dạng sau:
```json
{
  "amountRegex": "<regex tìm số tiền biến động>",
  "memoRegex": "<regex tìm lời nhắn/nội dung chuyển khoản>",
  "txIdRegex": "<regex tìm mã giao dịch nếu có>"
}
```
Yêu cầu:
- amountRegex phải bắt được nhóm số tiền (VD: +50,000VND hoặc +100.000d).
- memoRegex phải bắt được lời nhắn của người chuyển.
- Chỉ xuất JSON.
            """.trimIndent()

            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("AI Regex Prompt", prompt))
            Toast.makeText(this, "🤖 Đã copy Prompt AI! Dán ngay vào Gemini/Claude để lấy JSON", Toast.LENGTH_LONG).show()
        }

        btnGenerateSample.setOnClickListener {
            // Đợt 27: tin mẫu regex chỉ giữ trong bộ nhớ hộp thoại,
            // KHÔNG ghi vào raw_notifications thật nữa — trước đây nó
            // lẫn vào lịch sử/đếm/copy/prompt AI như thông báo thật
            // của ngân hàng và che tin thật gần nhất khi test regex.
            generatedSampleText =
                "Biến động số dư\nTK 123456789 +250,000VND vao 12:30. ND: Khach chuyen tien mua hang. GD 883921"
            txtResult.text = "🧪 Đã tạo tin mẫu giả lập (chỉ trong hộp thoại này, không lưu vào lịch sử thật). Bấm 'Thử Nghiệm Ngay' để kiểm tra."
            txtResult.setTextColor(Color.parseColor("#F59E0B"))
            Toast.makeText(this, "Đã tạo tin mẫu giả lập!", Toast.LENGTH_SHORT).show()
        }

        // 4. JSON Editor
        val currentRegex = dbHelper.getCustomRegex(app.packageName)
        val initialAmount = currentRegex?.amountRegex?.ifBlank { null } ?: BankNotificationParser.DEFAULT_AMOUNT_REGEX
        val initialMemo = currentRegex?.memoRegex?.ifBlank { null } ?: BankNotificationParser.DEFAULT_MEMO_REGEX
        val initialTxId = currentRegex?.txIdRegex?.ifBlank { null } ?: BankNotificationParser.DEFAULT_TXID_REGEX
        edtJson.setText(formatConfigJson(initialAmount, initialMemo, initialTxId))

        fun parseJsonFromEditor(): Triple<String, String, String>? {
            val raw = edtJson.text.toString().trim()
            if (raw.isBlank()) return null
            return try {
                val cleaned = extractJsonPayload(raw)
                val obj = JSONObject(cleaned)
                val amt = obj.optString("amountRegex", "").trim()
                val memo = obj.optString("memoRegex", "").trim()
                val tx = obj.optString("txIdRegex", "").trim()
                Triple(amt, memo, tx)
            } catch (e: Exception) {
                null
            }
        }

        btnPasteJson.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clipText = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
            if (clipText.isNullOrBlank()) {
                Toast.makeText(this, "Bộ nhớ tạm đang trống!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            try {
                val cleaned = extractJsonPayload(clipText)
                val obj = JSONObject(cleaned)
                val amt = obj.optString("amountRegex", "").trim()
                val memo = obj.optString("memoRegex", "").trim()
                val tx = obj.optString("txIdRegex", "").trim()

                if (amt.isBlank() && memo.isBlank() && tx.isBlank()) {
                    Toast.makeText(this, "JSON không chứa amountRegex hoặc memoRegex!", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }

                edtJson.setText(formatConfigJson(
                    amt.ifBlank { BankNotificationParser.DEFAULT_AMOUNT_REGEX },
                    memo.ifBlank { BankNotificationParser.DEFAULT_MEMO_REGEX },
                    tx.ifBlank { BankNotificationParser.DEFAULT_TXID_REGEX }
                ))
                txtResult.text = "✅ Đã dán JSON thành công từ Clipboard!"
                txtResult.setTextColor(Color.parseColor("#10B981"))
                Toast.makeText(this, "Đã dán JSON thành công!", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Không thể đọc JSON: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }

        btnTest.setOnClickListener {
            val parsed = parseJsonFromEditor()
            if (parsed == null) {
                txtResult.text = "❌ Lỗi cú pháp JSON! Vui lòng kiểm tra lại cấu trúc JSON."
                txtResult.setTextColor(Color.parseColor("#EF4444"))
                return@setOnClickListener
            }
            val (amtRegex, memoRegex, txRegex) = parsed
            val latestNotifs = dbHelper.getRawNotifications(app.packageName, 1)
            val sampleText = generatedSampleText ?: if (latestNotifs.isNotEmpty()) {
                val r = latestNotifs.first()
                "${r.title}\n${r.text} ${r.bigText}".trim()
            } else {
                "TK 123456789 +500,000VND vao 14:30. ND: NGUYEN VAN A chuyen tien. GD 883921"
            }

            val (amt, memo, tx) = BankNotificationParser.testRegexOnSample(sampleText, amtRegex, memoRegex, txRegex)
            if (amt != null) {
                txtResult.text = "✅ Khớp thành công trên thông báo gần nhất:\n• Số tiền: $amt\n• Lời nhắn: ${memo ?: "(không tìm thấy)"}\n• Mã GD: ${tx ?: "(không tìm thấy)"}"
                txtResult.setTextColor(Color.parseColor("#10B981"))
            } else {
                txtResult.text = "❌ Không tìm thấy số tiền phù hợp với regex trong JSON!"
                txtResult.setTextColor(Color.parseColor("#EF4444"))
            }
        }

        btnSave.setOnClickListener {
            val parsed = parseJsonFromEditor()
            if (parsed == null) {
                Toast.makeText(this, "Lỗi cú pháp JSON! Vui lòng kiểm tra lại.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val (amt, memo, tx) = parsed

            val testAmt = runCatching { amt.toRegex() }
            if (testAmt.isFailure) {
                Toast.makeText(this, "Lỗi regex số tiền: ${testAmt.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            dbHelper.saveCustomRegex(
                CustomAppRegexConfig(
                    packageName = app.packageName,
                    amountRegex = amt,
                    memoRegex = memo,
                    txIdRegex = tx
                )
            )
            updateRegexStatusLabel()
            renderBankAppList()
            Toast.makeText(this, "Đã lưu cấu hình trích xuất cho ${app.displayName}!", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        btnReset.setOnClickListener {
            dbHelper.deleteCustomRegex(app.packageName)
            edtJson.setText(formatConfigJson(
                BankNotificationParser.DEFAULT_AMOUNT_REGEX,
                BankNotificationParser.DEFAULT_MEMO_REGEX,
                BankNotificationParser.DEFAULT_TXID_REGEX
            ))
            updateRegexStatusLabel()
            txtResult.text = "Đã khôi phục regex mặc định của hệ thống."
            txtResult.setTextColor(Color.parseColor("#94A3B8"))
            renderBankAppList()
            Toast.makeText(this, "Đã khôi phục regex mặc định", Toast.LENGTH_SHORT).show()
        }

        dialog.show()
    }

    private fun showCustomRegexDialog(app: BankAppItem) {
        showBankAppDetailDialog(app)
    }

    private fun showAppNotificationHistoryDialog(app: BankAppItem) {
        showBankAppDetailDialog(app)
    }

    private fun updateBankAppsCount(count: Int) {
        txtBankAppsCount.text = "Đang bật: $count app"
    }

    private fun setupTelegramTemplateSection() {
        val initialTemplate = configStore.telegramMessageTemplate
        edtTelegramMessageTemplate.setText(initialTemplate)
        updateTelegramLivePreview(initialTemplate)

        edtTelegramMessageTemplate.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val currentText = s?.toString().orEmpty()
                configStore.telegramMessageTemplate = currentText
                updateTelegramLivePreview(currentText)
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        btnResetTelegramTemplate.setOnClickListener {
            val def = AppConfigStore.DEFAULT_TELEGRAM_TEMPLATE
            edtTelegramMessageTemplate.setText(def)
            configStore.telegramMessageTemplate = def
            updateTelegramLivePreview(def)
            Toast.makeText(this, "Đã khôi phục mẫu mặc định", Toast.LENGTH_SHORT).show()
        }

        btnTestTelegramTemplate.setOnClickListener {
            sendTestTelegramMessageWithTemplate()
        }

        swTelegramEnabled.setOnCheckedChangeListener { _, isChecked ->
            configStore.telegramEnabled = isChecked
        }

        btnSaveTelegramWorker.setOnClickListener {
            val botToken = edtTelegramBotToken.text.toString().trim()
            val targetUserId = edtTelegramTargetUserId.text.toString().trim()
            val groupId = edtTelegramGroupId.text.toString().trim().takeIf { it.isNotBlank() }
            val topicId = edtTelegramTopicId.text.toString().trim().takeIf { it.isNotBlank() }
            val enabled = swTelegramEnabled.isChecked

            if (botToken.isBlank() || targetUserId.isBlank()) {
                Toast.makeText(this, "Vui lòng nhập Bot Token và Target User ID", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (!configStore.saveTelegramBotToken(botToken)) {
                txtTelegramResult.visibility = View.VISIBLE
                txtTelegramResult.text = "Không lưu được Bot Token: Keystore lỗi, token chưa được lưu. Vui lòng thử lại."
                txtTelegramResult.setTextColor(getColor(R.color.color_danger))
                Toast.makeText(this, "Lưu Bot Token thất bại (Keystore lỗi)", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            configStore.telegramTargetUserId = targetUserId
            configStore.telegramGroupId = groupId ?: ""
            configStore.telegramTopicId = topicId ?: ""
            configStore.telegramEnabled = enabled
            // Đợt 2: cấu hình Telegram chỉ lưu cục bộ, không đồng bộ Worker.
            txtTelegramResult.visibility = View.VISIBLE
            txtTelegramResult.text = "Đã lưu cài đặt Telegram trên máy này"
            txtTelegramResult.setTextColor(getColor(R.color.color_inflow_green))
            Toast.makeText(this, "Đã lưu cài đặt Telegram", Toast.LENGTH_SHORT).show()
        }

        btnTestTelegram.setOnClickListener {
            val botToken = edtTelegramBotToken.text.toString().trim()
            val targetUserId = edtTelegramTargetUserId.text.toString().trim()
            val topicId = edtTelegramTopicId.text.toString().trim().takeIf { it.isNotBlank() }

            if (botToken.isBlank() || targetUserId.isBlank()) {
                Toast.makeText(this, "Vui lòng nhập Bot Token và Chat ID để gửi test", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            txtTelegramResult.visibility = View.VISIBLE
            txtTelegramResult.text = "Đang gửi tin nhắn kết nối thử nghiệm..."
            txtTelegramResult.setTextColor(getColor(R.color.color_brand_blue))

            TelegramClient.sendMessageAsync(
                botToken = botToken,
                targetChatId = targetUserId,
                topicId = topicId,
                text = "🔔 <b>BridgeNotiBank:</b> Kết nối Telegram thành công!\nHệ thống sẵn sàng gửi biến động số dư tức thời."
            ) { success, msg ->
                runOnUiThread {
                    txtTelegramResult.text = msg
                    txtTelegramResult.setTextColor(getColor(if (success) R.color.color_inflow_green else R.color.color_danger))
                }
            }
        }
    }

    private fun updateTelegramLivePreview(template: String) {
        val sampleTime = SimpleDateFormat("HH:mm:ss dd/MM/yyyy", Locale.getDefault()).format(Date())
        val preview = configStore.formatTelegramMessage(
            amount = "250.000 đ",
            bank = "MB Bank",
            memo = "BAN 12 TO PHO DAC BIET",
            txId = "MB88991122",
            time = sampleTime
        )
        // Convert basic HTML tags for display preview
        txtTelegramTemplatePreview.text = android.text.Html.fromHtml(preview.replace("\n", "<br/>"), android.text.Html.FROM_HTML_MODE_LEGACY)
    }

    private fun sendTestTelegramMessageWithTemplate() {
        val botToken = edtTelegramBotToken.text.toString().trim()
        val targetChatId = edtTelegramTargetUserId.text.toString().trim()
        val topicId = edtTelegramTopicId.text.toString().trim().takeIf { it.isNotBlank() }

        if (botToken.isBlank() || targetChatId.isBlank()) {
            Toast.makeText(this, "Vui lòng điền Bot Token và Chat ID trước khi gửi test", Toast.LENGTH_SHORT).show()
            return
        }

        val sampleTime = SimpleDateFormat("HH:mm:ss dd/MM/yyyy", Locale.getDefault()).format(Date())
        // Đợt 27: tin mẫu cấu hình Telegram gắn nhãn giả lập rõ ràng,
        // không trông như giao dịch thật trong chat.
        val formattedMsg = "🧪 [GIẢ LẬP] Tin mẫu kiểm tra mẫu tin nhắn\n" +
            configStore.formatTelegramMessage(
            amount = "250.000 đ",
            bank = "MB Bank",
            memo = "BAN 12 TO PHO DAC BIET (TEST)",
            txId = "TX" + UUID.randomUUID().toString().take(8).uppercase(),
            time = sampleTime
        )

        txtTelegramResult.visibility = View.VISIBLE
        txtTelegramResult.text = "Đang gửi tin nhắn mẫu đến Telegram..."
        txtTelegramResult.setTextColor(getColor(R.color.color_brand_blue))

        TelegramClient.sendMessageAsync(
            botToken = botToken,
            targetChatId = targetChatId,
            topicId = topicId,
            text = formattedMsg
        ) { success, msg ->
            runOnUiThread {
                txtTelegramResult.text = msg
                txtTelegramResult.setTextColor(getColor(if (success) R.color.color_inflow_green else R.color.color_danger))
                if (success) {
                    Toast.makeText(this, "Đã gửi tin nhắn mẫu thành công!", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun populateSettingsFields() {
        swTingTingAudio.isChecked = configStore.tingtingEnabled
        swTtsVoice.isChecked = configStore.ttsEnabled
        swAlarmChannel.isChecked = configStore.useAlarmAudio
        updateSoundButtonsState()
        updateTtsRateButtonsState()
        edtTtsTemplateVi.setText(configStore.ttsTemplateFirst)
        edtTtsTemplateEn.setText(configStore.ttsTemplateSecond)
        updateTtsCustomState()


        swTelegramEnabled.isChecked = configStore.telegramEnabled
        edtTelegramBotToken.setText(configStore.telegramBotToken)
        edtTelegramTargetUserId.setText(configStore.telegramTargetUserId)
        edtTelegramGroupId.setText(configStore.telegramGroupId)
        edtTelegramTopicId.setText(configStore.telegramTopicId)


        checkBatteryOptimizationStatus()
    }

    private fun updateSoundButtonsState() {
        if (configStore.tingtingEnabled) {
            btnSoundToggle.text = "Chuông: BẬT"
            btnSoundToggle.setTextColor(getColor(R.color.color_inflow_green))
            btnSoundToggle.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_bell, 0, 0, 0)
        } else {
            btnSoundToggle.text = "Chuông: TẮT"
            btnSoundToggle.setTextColor(getColor(R.color.color_danger))
            btnSoundToggle.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_bell_off, 0, 0, 0)
        }

        if (configStore.ttsEnabled) {
            btnTtsToggle.text = "Giọng đọc: BẬT"
            btnTtsToggle.setTextColor(getColor(R.color.color_inflow_green))
            btnTtsToggle.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_voice, 0, 0, 0)
        } else {
            btnTtsToggle.text = "Giọng đọc: TẮT"
            btnTtsToggle.setTextColor(getColor(R.color.color_danger))
            btnTtsToggle.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_voice_off, 0, 0, 0)
        }
    }

    private fun updateTtsRateButtonsState() {
        val rate = configStore.ttsSpeechRate
        val slowActive = rate < 0.95f
        val fastActive = rate > 1.05f
        val normalActive = !slowActive && !fastActive

        val applyStyle: (Button, Boolean) -> Unit = { btn, active ->
            btn.setBackgroundResource(if (active) R.drawable.bg_btn_primary else R.drawable.bg_btn_secondary)
            btn.setTextColor(getColor(if (active) R.color.color_white else R.color.color_text_primary))
        }
        applyStyle(btnTtsRateSlow, slowActive)
        applyStyle(btnTtsRateNormal, normalActive)
        applyStyle(btnTtsRateFast, fastActive)
        refreshTtsEngineStatus()
    }

    private fun ttsLanguageLabel(tag: String): String {
        val locale = java.util.Locale.forLanguageTag(tag)
        val name = locale.getDisplayName(java.util.Locale("vi"))
        return if (name.isBlank()) tag else "$name ($tag)"
    }

    /** Chọn ngôn ngữ TTS từ danh sách engine Google TTS hỗ trợ. */
    private fun showTtsLanguagePicker(first: Boolean) {
        val tags = ttsPlayer.availableLanguageTags()
        val labels = (if (first) emptyList() else listOf("Tắt ngôn ngữ 2")) +
            tags.map { ttsLanguageLabel(it) }
        AlertDialog.Builder(this)
            .setTitle(if (first) "Ngôn ngữ đọc 1" else "Ngôn ngữ đọc 2")
            .setItems(labels.toTypedArray()) { _, which ->
                if (!first && which == 0) {
                    configStore.ttsSecondLanguageTag = null
                } else {
                    val tag = tags[if (first) which else which - 1]
                    if (first) {
                        configStore.ttsFirstLanguageTag = tag
                        configStore.ttsTemplateFirst =
                            com.bridgenotibank.app.audio.TtsSpeechPlan
                                .defaultTemplateFor(tag)
                        edtTtsTemplateVi.setText(configStore.ttsTemplateFirst)
                    } else {
                        configStore.ttsSecondLanguageTag = tag
                        configStore.ttsTemplateSecond =
                            com.bridgenotibank.app.audio.TtsSpeechPlan
                                .defaultTemplateFor(tag)
                        edtTtsTemplateEn.setText(configStore.ttsTemplateSecond)
                    }
                }
                updateTtsCustomState()
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    /** Đợt 13: trạng thái nút ngôn ngữ/cao độ + cảnh báo mẫu câu. */
    private fun updateTtsCustomState() {
        val applyStyle: (Button, Boolean) -> Unit = { btn, active ->
            btn.setBackgroundResource(if (active) R.drawable.bg_btn_primary else R.drawable.bg_btn_secondary)
            btn.setTextColor(getColor(if (active) R.color.color_white else R.color.color_text_primary))
        }
        val first = configStore.ttsFirstLanguageTag
        val second = configStore.ttsSecondLanguageTag
        applyStyle(btnTtsLangVi, first == "vi-VN" && second == null)
        applyStyle(btnTtsLangEn, first == "en-US" && second == null)
        applyStyle(btnTtsLangViEn, first == "vi-VN" && second == "en-US")
        applyStyle(btnTtsLangEnVi, first == "en-US" && second == "vi-VN")
        findViewById<Button>(R.id.btnTtsLangFirst)?.text =
            "Ngôn ngữ 1: " + ttsLanguageLabel(first)
        findViewById<Button>(R.id.btnTtsLangSecond)?.text =
            "Ngôn ngữ 2: " + (second?.let { ttsLanguageLabel(it) } ?: "Tắt")
        val pitch = configStore.ttsPitch
        applyStyle(btnTtsPitchLow, pitch < 0.95f)
        applyStyle(btnTtsPitchNormal, pitch in 0.95f..1.05f)
        applyStyle(btnTtsPitchHigh, pitch > 1.05f)
        updateTtsTemplateWarning()
        refreshTtsEngineStatus()
    }

    private fun updateTtsTemplateWarning() {
        val txt = findViewById<TextView>(R.id.txtTtsTemplateWarning) ?: return
        val viError = com.bridgenotibank.app.audio.TtsSpeechPlan
            .validateTemplate(edtTtsTemplateVi.text.toString())
        val enError = com.bridgenotibank.app.audio.TtsSpeechPlan
            .validateTemplate(edtTtsTemplateEn.text.toString())
        val warnings = listOfNotNull(
            viError?.let { "Mẫu ngôn ngữ 1: $it — sẽ dùng mẫu mặc định" },
            enError?.let { "Mẫu ngôn ngữ 2: $it — sẽ dùng mẫu mặc định" }
        )
        if (warnings.isEmpty()) {
            txt.visibility = android.view.View.GONE
        } else {
            txt.text = "⚠️ " + warnings.joinToString("\n⚠️ ")
            txt.visibility = android.view.View.VISIBLE
        }
    }

    private fun refreshTtsEngineStatus() {
        val txt = findViewById<TextView>(R.id.txtTtsEngineStatus) ?: return
        val btn = findViewById<Button>(R.id.btnGoogleTtsAction) ?: return
        val installed = com.bridgenotibank.app.audio.AppTtsPlayer.isGoogleTtsInstalled(this)
        val langNote = when {
            ttsPlayer.isReady() && !ttsPlayer.isVietnameseSupported() ->
                "\n⚠️ Thiếu dữ liệu giọng tiếng Việt trên máy"
            ttsPlayer.isReady() && !ttsPlayer.isEnglishSupported() ->
                "\n⚠️ Thiếu dữ liệu giọng tiếng Anh trên máy; câu tiếng Anh sẽ bị bỏ, tiếng Việt vẫn đọc"
            else -> ""
        }
        if (installed) {
            txt.text = "🟢 Engine: Google TTS (${com.bridgenotibank.app.audio.AppTtsPlayer.GOOGLE_TTS_PACKAGE})$langNote"
            txt.setTextColor(getColor(R.color.color_inflow_green))
            btn.text = "⚙️ Mở Cài Đặt TTS Hệ Thống"
        } else {
            txt.text = "⚠️ Chưa cài Google TTS (${com.bridgenotibank.app.audio.AppTtsPlayer.GOOGLE_TTS_PACKAGE}) — máy Samsung cần cài để đọc tiếng Việt"
            txt.setTextColor(getColor(R.color.color_warning))
            btn.text = "⬇️ Cài Google TTS (Play Store)"
        }
    }

    private fun openOrInstallGoogleTts() {
        val pkg = com.bridgenotibank.app.audio.AppTtsPlayer.GOOGLE_TTS_PACKAGE
        if (com.bridgenotibank.app.audio.AppTtsPlayer.isGoogleTtsInstalled(this)) {
            runCatching {
                startActivity(Intent("com.android.settings.TTS_SETTINGS"))
            }.onFailure {
                startActivity(Intent(android.provider.Settings.ACTION_SETTINGS))
            }
        } else {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")))
            }.onFailure {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg")))
            }
        }
    }

    private fun refreshSenderTelemetry() {
        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val startOfTodayMs = cal.timeInMillis
        val todayForwardedCount = inboxRepository.countForwardedSince(startOfTodayMs)
        deliveryQueue.expireOverdue(configStore.trustedNowMs())
        val pendingCount = deliveryQueue.countByStatus(DeliveryStatus.PENDING)
        val failedCount = deliveryQueue.countByStatus(DeliveryStatus.FAILED)
        txtSenderOutboxCount.text = "$todayForwardedCount GD"
        txtSenderPendingCount.text = if (failedCount > 0) {
            "$pendingCount chờ • $failedCount lỗi"
        } else {
            "$pendingCount GD"
        }
        txtSenderPendingCount.setTextColor(
            getColor(if (failedCount > 0) R.color.color_danger else R.color.color_text_primary)
        )
    }

    private fun loadRealTransactionsFromDatabase() {
        // Đợt 4: giữ lịch sử 30 ngày, prune tối đa 1 lần/ngày, lỗi có log
        // thay vì xóa lịch sử thật quá 2 ngày mỗi lần load và nuốt lỗi.
        // Đợt 20: giờ tin được trước, guard mốc prune đợt 17 vẫn là lớp hai.
        val nowMs = configStore.trustedNowMs()
        if (com.bridgenotibank.app.inbox.InboxPrunePolicy.isDue(configStore.lastInboxPruneMs, nowMs)) {
            runCatching {
                val deleted = inboxRepository.pruneOlderThan(
                    com.bridgenotibank.app.inbox.InboxPrunePolicy.cutoffMs(
                        configStore.lastInboxPruneMs, nowMs
                    ),
                    // Đợt 26: mốc tombstone theo giờ tin được.
                    nowMs = nowMs
                )
                // Đợt 18: lưu mốc đã chặn nhảy giờ, không lưu nowMs thô —
                // đồng hồ nhảy +1 năm rồi đúng lại không làm prune
                // ngừng chạy cả năm.
                configStore.lastInboxPruneMs =
                    com.bridgenotibank.app.inbox.InboxPrunePolicy.trustedNowMs(
                        configStore.lastInboxPruneMs, nowMs
                    )
                if (deleted > 0) {
                    android.util.Log.i("MainActivity", "Pruned $deleted inbox events older than 30 days")
                }
            }.onFailure {
                android.util.Log.w("MainActivity", "Inbox prune failed: ${it.message}")
            }
        }

        // Đợt 27: lịch sử thật loại hẳn dòng mẫu/giả lập cũ — demo
        // không còn lẫn vào danh sách, hero card hay tìm kiếm thật.
        val storedEvents = inboxRepository.getRecentEvents(100, realOnly = true)
        realTransactions.clear()

        val timeFormat = SimpleDateFormat("HH:mm dd/MM", Locale.getDefault())
        for (event in storedEvents) {
            val timeStr = timeFormat.format(Date(event.observedAt))
            val relativeStr = getRelativeTimeSpan(event.observedAt)
            // Đợt 18: TEST- là tin mẫu (kể cả dòng cũ đã lưu trước đợt này).
            val isDemo = event.senderId == "DEMO-STATION" ||
                event.sourcePackage == "com.bank.demo" ||
                com.bridgenotibank.app.inbox.TestEventPolicy.isTestEvent(event.eventId)
            realTransactions.add(
                UiTransaction(
                    id = event.eventId,
                    bank = if (isDemo) "[DEMO] ${event.bankLabel}" else event.bankLabel,
                    amount = event.amountMinor,
                    time = timeStr,
                    relative = relativeStr,
                    memo = event.memo ?: "Chuyển khoản thanh toán",
                    isDemo = isDemo,
                    observedAt = event.observedAt
                )
            )
        }

        filterTransactions(currentSearchQuery)
        updatePosShiftTotal()
    }

    private fun setupDateFilterButtons() {
        val btnAll = findViewById<Button>(R.id.btnDateFilterAll)
        val btnToday = findViewById<Button>(R.id.btnDateFilterToday)
        val btnYesterday = findViewById<Button>(R.id.btnDateFilterYesterday)

        val updateStyles = {
            val apply: (Button?, Boolean) -> Unit = { btn, active ->
                btn?.setBackgroundResource(if (active) R.drawable.bg_btn_primary else R.drawable.bg_btn_secondary)
                btn?.setTextColor(getColor(if (active) R.color.color_white else R.color.color_text_primary))
            }
            apply(btnAll, selectedDateFilter == "ALL")
            apply(btnToday, selectedDateFilter == "TODAY")
            apply(btnYesterday, selectedDateFilter == "YESTERDAY")
        }

        btnAll?.setOnClickListener {
            selectedDateFilter = "ALL"
            updateStyles()
            filterTransactions(currentSearchQuery)
        }
        btnToday?.setOnClickListener {
            selectedDateFilter = "TODAY"
            updateStyles()
            filterTransactions(currentSearchQuery)
        }
        btnYesterday?.setOnClickListener {
            selectedDateFilter = "YESTERDAY"
            updateStyles()
            filterTransactions(currentSearchQuery)
        }
        updateStyles()
    }

    private fun filterTransactions(query: String) {
        currentSearchQuery = query
        val q = query.trim().lowercase()

        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val startOfTodayMs = cal.timeInMillis
        val startOfYesterdayMs = startOfTodayMs - (24L * 60L * 60L * 1000L)

        val filtered = realTransactions.filter { tx ->
            val dateMatches = when (selectedDateFilter) {
                "TODAY" -> tx.observedAt >= startOfTodayMs
                "YESTERDAY" -> tx.observedAt in startOfYesterdayMs until startOfTodayMs
                else -> true
            }
            val queryMatches = q.isBlank() ||
                tx.bank.lowercase().contains(q) ||
                tx.memo.lowercase().contains(q) ||
                tx.amount.toString().contains(q) ||
                formatVnd(tx.amount).contains(q)
            dateMatches && queryMatches
        }
        renderTransactionsList(filtered)
    }

    private fun renderTransactionsList(listToRender: List<UiTransaction> = realTransactions) {
        posTxContainer.removeAllViews()
        receiverTxContainer.removeAllViews()
        senderRecentTxContainer.removeAllViews()

        if (listToRender.isEmpty()) {
            emptyStatePos.visibility = View.VISIBLE
            emptyStateReceiver.visibility = View.VISIBLE
            // Đợt 27: reset hero khi danh sách rỗng — trước đây xóa
            // lịch sử/tìm không thấy vẫn để hero giao dịch cũ (kể cả
            // demo) hiện như giao dịch thật mới nhất.
            txtPosHeroAmount.text = "+0 đ"
            txtPosHeroBankTime.text = "Chưa có giao dịch thật"
            txtPosHeroMemo.text = ""
            return
        }

        emptyStatePos.visibility = View.GONE
        emptyStateReceiver.visibility = View.GONE

        val inflater = LayoutInflater.from(this)
        for (tx in listToRender) {
            val itemView = inflater.inflate(R.layout.item_transaction, posTxContainer, false)
            val txtBank = itemView.findViewById<TextView>(R.id.txtItemBank)
            val txtTime = itemView.findViewById<TextView>(R.id.txtItemTime)
            val txtAmount = itemView.findViewById<TextView>(R.id.txtItemAmount)
            val txtMemo = itemView.findViewById<TextView>(R.id.txtItemMemo)

            txtBank.text = tx.bank
            txtTime.text = "${tx.time} (${tx.relative})"
            txtAmount.text = "+${formatVnd(tx.amount)}"
            txtMemo.text = tx.memo

            itemView.setOnClickListener {
                showTransactionDetailDialog(tx)
            }

            posTxContainer.addView(itemView)

            // Receiver duplicate item
            val receiverItem = inflater.inflate(R.layout.item_transaction, receiverTxContainer, false)
            receiverItem.findViewById<TextView>(R.id.txtItemBank).text = tx.bank
            receiverItem.findViewById<TextView>(R.id.txtItemTime).text = "${tx.time} (${tx.relative})"
            receiverItem.findViewById<TextView>(R.id.txtItemAmount).text = "+${formatVnd(tx.amount)}"
            receiverItem.findViewById<TextView>(R.id.txtItemMemo).text = tx.memo
            receiverItem.setOnClickListener { showTransactionDetailDialog(tx) }
            receiverTxContainer.addView(receiverItem)

            // Sender recent item
            val senderItem = inflater.inflate(R.layout.item_transaction, senderRecentTxContainer, false)
            senderItem.findViewById<TextView>(R.id.txtItemBank).text = tx.bank
            senderItem.findViewById<TextView>(R.id.txtItemTime).text = "${tx.time} (${tx.relative})"
            senderItem.findViewById<TextView>(R.id.txtItemAmount).text = "+${formatVnd(tx.amount)}"
            senderItem.findViewById<TextView>(R.id.txtItemMemo).text = tx.memo
            senderItem.setOnClickListener { showTransactionDetailDialog(tx) }
            senderRecentTxContainer.addView(senderItem)
        }

        // Update Hero Card in POS
        val latest = listToRender.first()
        txtPosHeroAmount.text = "+${formatVnd(latest.amount)}"
        txtPosHeroBankTime.text = "${latest.bank} • ${latest.time}"
        txtPosHeroMemo.text = latest.memo
    }

    private fun updatePosShiftTotal() {
        // Đợt 26: tổng hôm nay tính bằng SQL SUM/COUNT từ đầu ngày,
        // loại demo. Trước đây cộng danh sách nạp tối đa 100 dòng
        // không lọc ngày nên lẫn hôm qua và thiếu khi quá 100 GD.
        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val totals = runCatching {
            inboxRepository.sumForwardedSince(cal.timeInMillis)
        }.getOrNull()
        val summaryStr = if (totals != null) {
            "${formatVnd(totals.totalMinor)} (${totals.count} GD)"
        } else {
            val realOnly = realTransactions.filterNot { it.isDemo }
                .filter { it.observedAt >= cal.timeInMillis }
            "${formatVnd(realOnly.sumOf { it.amount })} (${realOnly.size} GD)"
        }
        txtPosShiftTotal.text = summaryStr
        txtReceiverSummary.text = "Tổng nhận hôm nay: $summaryStr"
    }

    private fun showTransactionDetailDialog(tx: UiTransaction) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_transaction_detail, null)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()

        dialogView.findViewById<TextView>(R.id.txtDialogAmount).text = "+${formatVnd(tx.amount)}"
        dialogView.findViewById<TextView>(R.id.txtDialogBankTime).text = "${tx.bank} • ${tx.time}"
        dialogView.findViewById<TextView>(R.id.txtDialogMemo).text = tx.memo
        dialogView.findViewById<TextView>(R.id.txtDialogTxId).text = "Mã GD: ${tx.id}"
        dialogView.findViewById<Button>(R.id.btnDialogClose).setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun executeDemoTransaction() {
        val amount = edtDemoAmount.text.toString().toLongOrNull() ?: 250_000L
        val memo = edtDemoMemo.text.toString().trim().ifEmpty { "BAN 12 TO PHO DAC BIET" }
        val bank = selectedDemoBank
        executeDemoTransactionWith(bank, amount, memo)
    }

    private fun executeDemoTransactionWith(bank: String, amount: Long, memo: String) {
        runSimulation(
            scenario = com.bridgenotibank.app.sim.SimulationScenario.CREDIT,
            bank = bank,
            amount = amount,
            memo = memo
        )
    }

    /** Giờ yên lặng của mode hiện tại có đang chặn tiếng giả lập không. */
    private fun isSimulationQuiet(): Boolean =
        runCatching { quietHoursScheduler.isQuietNow(currentMode) }.getOrDefault(false)

    /**
     * Đợt 27: chạy một kịch bản giả lập cách ly tuyệt đối. Chỉ ghi
     * vào bộ nhớ phiên test và phát báo tại máy này (thông báo/chuông/
     * TTS/banner gắn nhãn [GIẢ LẬP], tôn trọng giờ yên lặng). Không
     * persist inbox, không hàng đợi gửi, không ntfy/Telegram, không
     * dedupe thật, không cursor — dữ liệu thật không đổi một byte.
     */
    private fun runSimulation(
        scenario: com.bridgenotibank.app.sim.SimulationScenario,
        bank: String,
        amount: Long,
        memo: String,
        simKey: String = com.bridgenotibank.app.sim.SimulationPolicy.newSimulationId()
    ) {
        val quiet = isSimulationQuiet()
        val wantsAlert = scenario !=
            com.bridgenotibank.app.sim.SimulationScenario.REMINDER
        val alerted = wantsAlert && !quiet
        val note = when {
            scenario == com.bridgenotibank.app.sim.SimulationScenario.REMINDER ->
                "Thông báo nhắc lại: im lặng hoàn toàn, không báo, không cộng gì — đúng như Sender thật."
            quiet ->
                "Giờ yên lặng đang chặn tiếng: chỉ hiện thông báo im lặng [GIẢ LẬP]."
            scenario == com.bridgenotibank.app.sim.SimulationScenario.DUPLICATE_REPOST ->
                "Đăng lại trùng: bị nhận diện trùng trong phiên giả lập, không báo lần hai."
            else ->
                "Đã báo tại máy này. Không gửi đi, không vào lịch sử/tổng thật."
        }
        val event = com.bridgenotibank.app.sim.SimulationEvent(
            simId = com.bridgenotibank.app.sim.SimulationPolicy.newSimulationId(),
            simKey = simKey,
            scenario = scenario,
            bankLabel = bank,
            amountMinor = amount,
            memo = memo,
            createdAtMs = System.currentTimeMillis(),
            alerted = alerted,
            note = note
        )
        when (val outcome =
            com.bridgenotibank.app.sim.SimulationSessionStore.shared.record(event)) {
            is com.bridgenotibank.app.sim.SimulationOutcome.Invalid -> {
                Toast.makeText(this, "⚠️ ${outcome.reason}", Toast.LENGTH_LONG).show()
                return
            }
            is com.bridgenotibank.app.sim.SimulationOutcome.DuplicateBlocked -> {
                Toast.makeText(
                    this,
                    "🔁 [GIẢ LẬP] Đăng lại trùng — không báo lần hai, không cộng thêm",
                    Toast.LENGTH_SHORT
                ).show()
                renderSimulationHistory()
                return
            }
            is com.bridgenotibank.app.sim.SimulationOutcome.Recorded -> Unit
        }

        if (scenario == com.bridgenotibank.app.sim.SimulationScenario.REMINDER) {
            Toast.makeText(
                this,
                "🔕 [GIẢ LẬP] Thông báo nhắc lại: im lặng, không gửi, không chuông",
                Toast.LENGTH_SHORT
            ).show()
            renderSimulationHistory()
            return
        }

        val displayEvent = event.toDisplayEvent()
        val tingEnabled = configStore.tingtingEnabled
        val ttsEnabled = configStore.ttsEnabled
        runCatching {
            when {
                quiet -> overlayController.postFallbackNotification(displayEvent, silent = true)
                tingEnabled || ttsEnabled ->
                    overlayController.postFallbackNotification(displayEvent, headsUpSilent = true)
                else -> overlayController.postFallbackNotification(displayEvent)
            }
        }
        if (alerted) {
            // Đợt 27: giả lập không cắt chuông thật đang kêu, không
            // chen/evict câu TTS thật trong hàng đợi — đang bận thì
            // chỉ hiện thông báo [GIẢ LẬP], không phát tiếng.
            if (audioPlayer.isPlaying() || ttsPlayer.isBusy()) {
                Toast.makeText(
                    this,
                    "🧪 [GIẢ LẬP] Đang có chuông/TTS thật phát — giả lập chỉ hiện thông báo, không chen tiếng",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                announceTransaction(amount, "Giả lập $bank")
            }
            // Không mở popup/bubble giả lập: tránh ghi đè overlay
            // đang hiện giao dịch thật (thông báo đã đủ để test).
            Toast.makeText(
                this,
                "🧪 [GIẢ LẬP] Đã nhận: +${formatVnd(amount)} từ $bank (chỉ tại máy này)",
                Toast.LENGTH_SHORT
            ).show()
        } else {
            Toast.makeText(
                this,
                "🌙 [GIẢ LẬP] Giờ yên lặng đang chặn tiếng — chỉ hiện thông báo im lặng",
                Toast.LENGTH_SHORT
            ).show()
        }
        renderSimulationHistory()
        // Tính lại tổng thật để thấy rõ giả lập không làm nó đổi.
        updatePosShiftTotal()
    }

    /** Đợt 27: kiểm parser bằng text dán vào — chỉ đọc, không lưu/gửi. */
    private fun runSimulationParserCheck() {
        val text = edtSimParserText.text.toString()
        val pkg = BankNotificationParser.DEFAULT_BANK_APPS
            .firstOrNull { it.bankLabel == selectedDemoBank }?.packageName
            ?: "com.mbmobile"
        val custom = runCatching { dbHelper.getCustomRegex(pkg) }.getOrNull()
        val verdict = com.bridgenotibank.app.sim.SimulationParserCheck
            .evaluate(text, pkg, custom)
        txtSimParserResult.text = when (verdict) {
            is com.bridgenotibank.app.sim.SimulationParserCheck.Verdict.Credit ->
                "✅ App sẽ nhận là TIỀN VỀ: +${formatVnd(verdict.amountMinor)} từ " +
                    "${verdict.bankLabel}. Nội dung: ${verdict.memo}" +
                    if (verdict.txId.isNotBlank()) ". Mã GD: ${verdict.txId}" else "" +
                    ". (Kiểm tra giả lập: không lưu, không gửi, không chuông.)"
            is com.bridgenotibank.app.sim.SimulationParserCheck.Verdict.BlockedByOtpGate ->
                "⛔ ${verdict.reason}"
            is com.bridgenotibank.app.sim.SimulationParserCheck.Verdict.Ignored ->
                "⏭️ ${verdict.reason}"
        }
    }

    /**
     * Đợt 28: gửi tin test qua Telegram thật theo lựa chọn rõ ràng.
     * Gắn [Test] + #Test, không mã nhắc giao dịch thật, không vào
     * hàng đợi/lịch sử gửi thật, không ghi dedupe; ghi vào phiên
     * giả lập phía gửi để xóa sạch được.
     */
    private fun sendSimulationTelegramTest() {
        val botToken = configStore.telegramBotToken.trim()
        val targetChatId = configStore.telegramTargetUserId.trim()
        if (botToken.isBlank() || targetChatId.isBlank()) {
            Toast.makeText(
                this,
                "Chưa cấu hình Telegram (Bot Token + Chat ID) trong Cài đặt",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val amount = edtDemoAmount.text.toString().toLongOrNull()?.takeIf { it > 0L } ?: 50_000L
        val memo = edtDemoMemo.text.toString().trim()
            .ifEmpty { "Kiểm tra đường truyền Telegram đầu-cuối" }
        val timeFormatted = SimpleDateFormat("HH:mm:ss dd/MM/yyyy", Locale.getDefault())
            .format(Date())
        val text = com.bridgenotibank.app.sim.TestChannelMessage.telegramText(
            bankLabel = selectedDemoBank,
            amountFormatted = formatVnd(amount),
            memo = memo,
            timeFormatted = timeFormatted
        )
        Toast.makeText(this, "Đang gửi [Test] #Test qua Telegram...", Toast.LENGTH_SHORT).show()
        TelegramClient.sendMessageAsync(
            botToken = botToken,
            targetChatId = targetChatId,
            topicId = configStore.telegramTopicId.trim().takeIf { it.isNotBlank() },
            text = text
        ) { success, msg ->
            runOnUiThread {
                if (success) {
                    com.bridgenotibank.app.sim.SimulationSessionStore.shared.record(
                        com.bridgenotibank.app.sim.SimulationEvent(
                            simId = com.bridgenotibank.app.sim.SimulationPolicy.newSimulationId(),
                            simKey = com.bridgenotibank.app.sim.SimulationPolicy.newSimulationId(),
                            scenario = com.bridgenotibank.app.sim.SimulationScenario.CHANNEL_TEST,
                            bankLabel = selectedDemoBank,
                            amountMinor = amount,
                            memo = com.bridgenotibank.app.sim.TestChannelMessage.labeledMemo(memo),
                            createdAtMs = System.currentTimeMillis(),
                            alerted = false,
                            note = "Đã gửi test qua Telegram [Test] #Test. " +
                                "Không vào hàng đợi/lịch sử gửi thật."
                        )
                    )
                    renderSimulationHistory()
                }
                Toast.makeText(
                    this,
                    if (success) "✅ Đã gửi [Test] #Test qua Telegram!" else "❌ Gửi test Telegram thất bại: $msg",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    /** Danh sách phiên giả lập + trạng thái cách ly trong khu vực test. */
    private fun renderSimulationHistory() {
        if (!::simHistoryContainer.isInitialized) return
        val store = com.bridgenotibank.app.sim.SimulationSessionStore.shared
        val legacyCount = runCatching { inboxRepository.countTestEvents() }.getOrDefault(0)
        txtSimStatus.text = buildString {
            append("Phiên giả lập: ${store.size()} mục (chỉ trong bộ nhớ, thoát app là hết). ")
            if (legacyCount > 0) {
                append("Còn $legacyCount tin mẫu cũ của bản trước trong lịch sử — bấm nút xóa sạch ở dưới để dọn. ")
            }
            if (isSimulationQuiet()) {
                append("🌙 Giờ yên lặng đang bật: tiếng giả lập bị chặn như giao dịch thật. ")
            }
            val pairedCount = runCatching { pairedDeviceStore.activeDevices().size }
                .getOrDefault(0)
            append(
                "Kênh thật (chỉ khi bấm nút gửi test): ntfy tới $pairedCount máy đã ghép; " +
                    if (configStore.telegramBotToken.isNotBlank() &&
                        configStore.telegramTargetUserId.isNotBlank()
                    ) {
                        "Telegram đã cấu hình."
                    } else {
                        "Telegram chưa cấu hình."
                    }
            )
        }
        simHistoryContainer.removeAllViews()
        val items = store.list()
        if (items.isEmpty()) {
            simHistoryContainer.addView(TextView(this).apply {
                text = "Chưa có mục giả lập nào trong phiên này."
                setTextColor(getColor(R.color.color_text_secondary))
                textSize = 12f
            })
            return
        }
        val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        for (item in items) {
            simHistoryContainer.addView(TextView(this).apply {
                text = "[GIẢ LẬP] ${timeFormat.format(Date(item.createdAtMs))} " +
                    "${item.bankLabel} +${formatVnd(item.amountMinor)} • ${item.memo}\n" +
                    (if (item.alerted) "🔔 Đã báo tại máy này. " else "🔕 Không phát tiếng. ") +
                    item.note
                setTextColor(getColor(R.color.color_text_primary))
                textSize = 12f
                setPadding(0, 6, 0, 6)
            })
        }
    }

    private fun checkBatteryOptimizationStatus() {
        if (!::txtBatteryOptimizationBadge.isInitialized) return
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val isIgnoring = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            powerManager?.isIgnoringBatteryOptimizations(packageName) ?: false
        } else {
            true
        }

        if (isIgnoring) {
            txtBatteryOptimizationBadge.text = "🟢 ĐÃ BẢO VỆ"
            txtBatteryOptimizationBadge.setTextColor(getColor(R.color.color_inflow_green))
            txtBatteryOptimizationBadge.setBackgroundResource(R.drawable.bg_badge_success)
            txtBatteryOptimizationDesc.text = "Ứng dụng đã được cấp quyền chạy ngầm không giới hạn. Dịch vụ sẵn sàng lắng nghe thông báo 24/7."
            btnIgnoreBatteryOptimization.text = "Đã Tắt Tối Ưu"
            btnIgnoreBatteryOptimization.isEnabled = false
        } else {
            txtBatteryOptimizationBadge.text = "🟡 CHƯA TỐI ƯU"
            txtBatteryOptimizationBadge.setTextColor(getColor(R.color.color_danger))
            txtBatteryOptimizationBadge.setBackgroundResource(R.drawable.bg_badge_neutral)
            txtBatteryOptimizationDesc.text = "Cần tắt tối ưu pin để hệ điều hành không ngắt app khi màn hình tắt hoặc khi máy ở chế độ Doze."
            btnIgnoreBatteryOptimization.text = "⚡ Tắt Tối Ưu Pin"
            btnIgnoreBatteryOptimization.isEnabled = true
        }
    }

    private fun openAutostartSettings() {
        val intents = listOf(
            Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
            Intent().setComponent(ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")),
            Intent().setComponent(ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity")),
            Intent().setComponent(ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")),
            Intent().setComponent(ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")),
            Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity")),
            Intent().setComponent(ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity")),
            Intent().setComponent(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            }
        )

        var opened = false
        for (intent in intents) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
                opened = true
                Toast.makeText(this, "Đang mở màn hình quản lý tự khởi chạy...", Toast.LENGTH_SHORT).show()
                break
            } catch (_: Exception) {
            }
        }

        if (!opened) {
            Toast.makeText(this, "Vui lòng bật 'Tự khởi chạy' (Autostart) trong Cài đặt ứng dụng của máy.", Toast.LENGTH_LONG).show()
        }
    }

    private fun exportHistoryToCsv() {
        // Đợt 27: xuất bằng query real-only riêng, không qua danh
        // sách UI cap 100 dòng (dòng mẫu cũ từng đẩy giao dịch thật
        // khỏi bản xuất).
        val exportList = runCatching { inboxRepository.exportRealEvents() }
            .getOrDefault(emptyList())
        if (exportList.isEmpty()) {
            Toast.makeText(this, "Chưa có giao dịch thật nào để xuất!", Toast.LENGTH_SHORT).show()
            return
        }

        val timeFormat = SimpleDateFormat("HH:mm dd/MM/yyyy", Locale.getDefault())
        val sb = StringBuilder()
        sb.append("Thời gian,Ngân hàng,Số tiền,Nội dung,Mã GD\n")
        for (tx in exportList) {
            val cleanBank = tx.bankLabel.replace(",", " ")
            val cleanMemo = (tx.memo ?: "").replace(",", " ").replace("\n", " ")
            val timeStr = timeFormat.format(Date(tx.observedAt))
            sb.append("\"$timeStr\",\"${cleanBank}\",${tx.amountMinor},\"${cleanMemo}\",\"${tx.eventId}\"\n")
        }

        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("BridgeNotiBank_Report", sb.toString())
        clipboard.setPrimaryClip(clip)

        Toast.makeText(
            this,
            "📋 Đã sao chép ${exportList.size} giao dịch định dạng CSV vào bộ nhớ tạm!",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun announceTransaction(amount: Long, bankLabel: String, forceAnnounce: Boolean = false) {
        val playChime = configStore.tingtingEnabled || forceAnnounce
        val playTts = configStore.ttsEnabled || forceAnnounce

        val useAlarm = configStore.useAlarmAudio
        if (playChime) {
            audioPlayer.playRaw(useAlarmStream = useAlarm)
        }
        if (playTts) {
            if (playChime) {
                mainHandler.postDelayed({
                    ttsPlayer.speakCreditPayment(amount, bankLabel, useAlarmStream = useAlarm)
                }, 450L)
            } else {
                ttsPlayer.speakCreditPayment(amount, bankLabel, useAlarmStream = useAlarm)
            }
        }
    }

    /**
     * Tin mẫu kết nối: gửi riêng tới từng máy đang ghép bằng topic/khóa
     * riêng của máy đó (đợt 5). Chưa có máy nào ghép v4 thì báo rõ,
     * không gửi qua kênh dùng chung cũ.
     */
    private fun sendNtfyConnectedSample(
        amountMinor: Long = 50_000L,
        bankLabel: String = "BridgeNotiBank",
        memo: String = "Kết nối thành công! Kiểm tra chuông & TTS",
        silentSuccessToast: Boolean = false,
        onlyDeviceId: String? = null,
        // Đợt 28: gửi từ khu vực test thì ghi vào phiên giả lập phía
        // gửi (xóa sạch được), không vào lịch sử/hàng đợi thật.
        recordInSimulation: Boolean = false
    ) {
        val serverUrl = configStore.ntfyServerUrl.ifBlank { NtfyClient.DEFAULT_SERVER_URL }
        val targets = runCatching { pairedDeviceStore.activeDevices() }
            .getOrDefault(emptyList())
            .filter { onlyDeviceId == null || it.deviceId == onlyDeviceId }
        if (targets.isEmpty()) {
            if (!silentSuccessToast) {
                Toast.makeText(
                    this,
                    "Chưa có máy nào ghép khóa riêng. Hãy bấm 'Tạo QR / Mã Ghép Nối' và ghép máy phụ trước!",
                    Toast.LENGTH_LONG
                ).show()
            }
            return
        }

        Thread {
            var sent = 0
            var lastError: String? = null
            for (device in targets) {
                try {
                    val aesKey = pairedDeviceStore.aesKeyBase64For(device)
                    if (aesKey.isNullOrBlank()) {
                        lastError = "Không đọc được khóa riêng của ${device.deviceName}"
                        continue
                    }
                    val now = System.currentTimeMillis()
                    // Đợt 28: tin test qua ntfy bắt buộc [Test] + #Test
                    // trong nội dung và cờ test trong payload mã hóa.
                    val fields = com.bridgenotibank.app.sim.TestChannelMessage
                        .ntfyPayload(bankLabel, amountMinor, memo)
                    val payload = JSONObject().apply {
                        put("eventId", fields.eventId)
                        put("bank", fields.bank)
                        put("amountMinor", fields.amountMinor)
                        put("memo", fields.memo)
                        put("txId", fields.txId)
                        put("test", fields.test)
                        put("label", fields.label)
                        put("hashtag", fields.hashtag)
                        put("timestamp", now)
                        put("sourcePackage", packageName)
                    }.toString()
                    val cipherText = CryptoHelper.encrypt(
                        payload, Base64Compat.decode(aesKey)
                    )
                    val result = NtfyClient.publish(
                        baseUrl = serverUrl,
                        topic = device.channelTopic,
                        message = cipherText,
                        noCache = true,
                        firebase = false,
                        title = null,
                        priority = 4
                    )
                    if (result.isSuccess) {
                        sent++
                    } else {
                        lastError = result.exceptionOrNull()?.message
                    }
                } catch (e: Exception) {
                    lastError = e.message
                }
            }
            if (recordInSimulation && sent > 0) {
                com.bridgenotibank.app.sim.SimulationSessionStore.shared.record(
                    com.bridgenotibank.app.sim.SimulationEvent(
                        simId = com.bridgenotibank.app.sim.SimulationPolicy.newSimulationId(),
                        simKey = com.bridgenotibank.app.sim.SimulationPolicy.newSimulationId(),
                        scenario = com.bridgenotibank.app.sim.SimulationScenario.CHANNEL_TEST,
                        bankLabel = bankLabel,
                        amountMinor = amountMinor,
                        memo = com.bridgenotibank.app.sim.TestChannelMessage.labeledMemo(memo),
                        createdAtMs = System.currentTimeMillis(),
                        alerted = false,
                        note = "Đã gửi test qua ntfy tới $sent/${targets.size} máy đã ghép " +
                            "[Test] #Test. Máy nhận báo có nhãn, không cộng tổng/lịch sử thật."
                    )
                )
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    if (recordInSimulation) renderSimulationHistory()
                    when {
                        sent == targets.size -> {
                            if (!silentSuccessToast) {
                                Toast.makeText(
                                    this,
                                    "✅ Đã gửi [Test] #Test tới $sent máy đã ghép!",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                        sent > 0 -> Toast.makeText(
                            this,
                            "⚠️ Gửi được $sent/${targets.size} máy. Lỗi gần nhất: $lastError",
                            Toast.LENGTH_LONG
                        ).show()
                        else -> Toast.makeText(
                            this,
                            "❌ Gửi tin mẫu thất bại: $lastError",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }.start()
    }

    private fun setupDemoBankButtons() {
        val banks = listOf(
            btnQuickMb to "MB Bank",
            btnQuickVcb to "Vietcombank",
            btnQuickTcb to "Techcombank",
            btnQuickAcb to "ACB"
        )
        for ((btn, bankName) in banks) {
            btn.setOnClickListener {
                selectedDemoBank = bankName
                for ((b, _) in banks) {
                    b.setBackgroundResource(R.drawable.bg_btn_secondary)
                    b.setTextColor(getColor(R.color.color_text_primary))
                }
                btn.setBackgroundResource(R.drawable.bg_btn_primary)
                btn.setTextColor(getColor(R.color.color_white))
            }
        }
    }

    private fun setupDemoAmountChips() {
        val chips = listOf(
            chipAmount50k to 50_000L,
            chipAmount250k to 250_000L,
            chipAmount500k to 500_000L,
            chipAmount1200k to 1_200_000L
        )
        for ((chip, amt) in chips) {
            chip.setOnClickListener {
                edtDemoAmount.setText(amt.toString())
                for ((c, _) in chips) {
                    c.setBackgroundResource(R.drawable.bg_btn_secondary)
                    c.setTextColor(getColor(R.color.color_text_secondary))
                }
                chip.setBackgroundResource(R.drawable.bg_btn_primary)
                chip.setTextColor(getColor(R.color.color_white))
            }
        }
    }

    private fun formatVnd(amount: Long): String {
        return CurrencyUtils.formatVnd(amount)
    }

    private fun getRelativeTimeSpan(timestamp: Long): String {
        val diff = (System.currentTimeMillis() - timestamp).coerceAtLeast(0L)
        val seconds = diff / 1000
        val minutes = seconds / 60
        val hours = minutes / 60
        val days = hours / 24

        return when {
            seconds < 60 -> "Vừa xong"
            minutes < 60 -> "$minutes phút trước"
            hours < 24 -> "$hours giờ trước"
            else -> "$days ngày trước"
        }
    }

    private fun updateNtfyStatusUi() {
        if (!::cardSettingsSenderSection.isInitialized || !::cardSettingsReceiverSection.isInitialized) return
        val topic = configStore.ntfyChannelTopic.trim()
        val hasKey = configStore.ntfyAesKey.isNotBlank()
        val isPaired = topic.isNotBlank() && hasKey

        val rawAndroidId = Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) ?: "DEVICE"
        val devModel = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
        val devOs = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        val currentServerUrl = configStore.ntfyServerUrl.ifBlank { NtfyClient.DEFAULT_SERVER_URL }

        // 1. Strict Mode Visibility Separation
        if (currentMode == AppMode.SENDER) {
            cardSettingsSenderSection.visibility = View.VISIBLE
            cardSettingsReceiverSection.visibility = View.GONE
            if (openSettingsPageContainerId == null) {
                findViewById<View>(R.id.headerCategoryBankApps)?.visibility = View.VISIBLE
                findViewById<View>(R.id.headerCategoryTelegram)?.visibility = View.VISIBLE
            }
        } else {
            cardSettingsSenderSection.visibility = View.GONE
            cardSettingsReceiverSection.visibility = View.VISIBLE
            // Đợt 4: hiện card máy chủ ntfy ở RECEIVER/POS để dùng server tự host.
            findViewById<View>(R.id.cardReceiverNtfyServer)?.visibility = View.VISIBLE
            if (openSettingsPageContainerId == null) {
                findViewById<View>(R.id.headerCategoryBankApps)?.visibility = View.GONE
                findViewById<View>(R.id.containerCategoryBankApps)?.visibility = View.GONE
                findViewById<View>(R.id.headerCategoryTelegram)?.visibility = View.GONE
                findViewById<View>(R.id.containerCategoryTelegram)?.visibility = View.GONE
            }
        }

        // 2. Populate Sender Machine Information & Channel Status
        val senderDeviceIdStr = configStore.deviceId.ifBlank { "BR-SND-" + rawAndroidId.take(8).uppercase(Locale.getDefault()) }
        val notiEnabled = isNotificationListenerEnabled()
        val batteryIgnored = isBatteryOptimizationIgnored()

        if (::txtSenderDeviceInfo.isInitialized) {
            txtSenderDeviceInfo.text = "📱 Thiết bị: $devModel • $devOs\n🔑 Mã máy: $senderDeviceIdStr"
        }
        if (::txtSenderPermDetails.isInitialized) {
            val notiStr = if (notiEnabled) "🟢 Đã cấp quyền đọc thông báo" else "🔴 Chưa cấp quyền đọc thông báo"
            val batStr = if (batteryIgnored) "🟢 Đã tắt tối ưu pin (Chạy ngầm liên tục)" else "⚠️ Chưa tắt tối ưu pin (Có thể bị hệ thống ngắt)"
            txtSenderPermDetails.text = "$notiStr\n$batStr"
        }
        // Đợt 5: mỗi máy một topic/khóa riêng; kênh dùng chung cũ (topic
        // trong cấu hình Sender) đã ngừng phát, chỉ còn để cảnh báo ghép lại.
        val pairedDevices = runCatching { pairedDeviceStore.allDevices() }
            .getOrDefault(emptyList())
        val activeDevices = pairedDevices.filter { it.isActive }
        if (::txtSenderChannelDetails.isInitialized) {
            val legacyWarning = if (topic.isNotBlank() && activeDevices.isEmpty()) {
                "\n⚠️ Kênh dùng chung cũ đã ngừng: hãy cập nhật máy phụ lên bản mới " +
                    "và ghép lại từng máy bằng QR hoặc mã 8 ký tự để nhận khóa riêng."
            } else {
                ""
            }
            txtSenderChannelDetails.text =
                "📡 Đang phát riêng cho ${activeDevices.size} máy đã ghép (mỗi máy một kênh + khóa riêng)" +
                    "\n🔒 Chuẩn bảo mật: AES-256-GCM (Khóa riêng 256-bit từng máy)" +
                    "\n🌐 Máy chủ truyền tin: $currentServerUrl" + legacyWarning +
                    com.bridgenotibank.app.sync.NtfyServerUrlPolicy.warningLine(currentServerUrl)
        }
        if (::txtSenderPairingChannelInfo.isInitialized) {
            txtSenderPairingChannelInfo.text =
                "Máy đang nhận: ${activeDevices.size} | Mỗi máy một khóa riêng AES-256-GCM"
        }
        if (::txtPairedDevicesList.isInitialized) {
            txtPairedDevicesList.text = if (pairedDevices.isEmpty()) {
                "📱 Thiết bị đã ghép: chưa có"
            } else {
                val fmt = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
                "📱 Thiết bị đã ghép (${pairedDevices.size}):\n" +
                    pairedDevices.joinToString("\n") { d ->
                        val state = when {
                            d.isActive -> "🟢 đang nhận (khóa riêng)"
                            d.channelTopic.isBlank() || d.aesKeyEnc.isBlank() ->
                                "⚠️ kênh chung cũ — cần ghép lại QR/mã để nhận khóa riêng"
                            else -> "⚠️ cần ghép lại (đã đổi khóa)"
                        }
                        "• ${d.deviceName} (${d.deviceId}) — ${fmt.format(Date(d.pairedAtMs))} — $state"
                    }
            }
        }
        configStore.lastSecretError?.let { secretError ->
            if (::txtSenderChannelDetails.isInitialized && currentMode == AppMode.SENDER) {
                txtSenderChannelDetails.text =
                    txtSenderChannelDetails.text.toString() + "\n⚠️ $secretError"
            }
        }
        if (::edtNtfyServerUrlSender.isInitialized && !edtNtfyServerUrlSender.hasFocus()) {
            edtNtfyServerUrlSender.setText(configStore.ntfyServerUrl)
        }

        // 3. Populate Receiver / POS Machine Information & Pairing Status
        val roleName = if (currentMode == AppMode.POS) "POS THU NGÂN" else "BÁO ÂM TỪ XA"
        if (::txtBadgeReceiverRole.isInitialized) {
            txtBadgeReceiverRole.text = roleName
        }
        if (::txtReceiverDeviceInfo.isInitialized) {
            val rxDevId = configStore.deviceId.ifBlank { "BR-POS-" + rawAndroidId.take(8).uppercase(Locale.getDefault()) }
            txtReceiverDeviceInfo.text = "🖥️ Thiết bị: $devModel • $devOs\n🔑 Mã máy: $rxDevId • Vai trò: $roleName"
        }
        if (::txtReceiverAudioStatus.isInitialized) {
            val overlayStr = if (Settings.canDrawOverlays(this)) "🟢 Cửa sổ nổi: Đã cấp" else "⚪ Cửa sổ nổi: Chưa bật"
            val audioStr = if (configStore.tingtingEnabled) "🟢 Chuông TingTing: Bật" else "⚪ Chuông TingTing: Tắt"
            val ttsStr = if (configStore.ttsEnabled) "🟢 Giọng đọc TTS: Bật" else "⚪ Giọng đọc TTS: Tắt"
            txtReceiverAudioStatus.text = "$overlayStr • $audioStr • $ttsStr"
        }

        if (::cardReceiverPairedStatus.isInitialized && ::cardReceiverUnpairedGuide.isInitialized) {
            if (isPaired) {
                cardReceiverPairedStatus.visibility = View.VISIBLE
                cardReceiverUnpairedGuide.visibility = View.GONE
                if (::txtReceiverPairedDetails.isInitialized) {
                    // Đợt 5: kênh chung cũ phải ghép lại v4; cảnh báo rõ,
                    // không treo và không tự cấp khóa mới âm thầm.
                    val legacyWarning = if (configStore.hasLegacySharedChannel) {
                        "\n⚠️ Đang dùng kênh dùng chung cũ: máy chính bản mới không còn phát " +
                            "qua kênh này. Hãy cập nhật app trên máy chính rồi bấm " +
                            "'Quét QR Ghép Lại' để nhận khóa riêng của máy này."
                    } else {
                        ""
                    }
                    txtReceiverPairedDetails.text =
                        "📡 Kênh nhận riêng của máy này: $topic" +
                            "\n🔒 Mã hóa: AES-256-GCM (khóa riêng đã lưu)" +
                            "\n🌐 Máy chủ ntfy: $currentServerUrl" +
                            "\n⚡ Dịch vụ nền: NtfyReceiverService đang nhận dữ liệu" +
                            legacyWarning +
                            com.bridgenotibank.app.sync.NtfyServerUrlPolicy.warningLine(currentServerUrl)
                }
            } else {
                cardReceiverPairedStatus.visibility = View.GONE
                cardReceiverUnpairedGuide.visibility = View.VISIBLE
                if (::txtNtfyPairingStatus.isInitialized) {
                    txtNtfyPairingStatus.text = "⚠️ Chưa kết nối: Mở app trên Máy Chủ (Sender) -> Bấm 'Tạo QR / Mã Ghép Nối' -> Quét QR bằng nút trên, hoặc nhập mã 8 ký tự."
                    txtNtfyPairingStatus.setTextColor(getColor(R.color.color_text_secondary))
                }
            }
        }
        if (::edtNtfyServerUrlReceiver.isInitialized && !edtNtfyServerUrlReceiver.hasFocus()) {
            edtNtfyServerUrlReceiver.setText(configStore.ntfyServerUrl)
        }

        // 4. Update POS Alert Banner
        if (::bannerPosPairingAlert.isInitialized) {
            if (currentMode == AppMode.POS && !isPaired) {
                bannerPosPairingAlert.visibility = View.VISIBLE
            } else {
                bannerPosPairingAlert.visibility = View.GONE
            }
        }
    }

    /**
     * Đổi khóa toàn bộ: xoay topic/khóa riêng của mọi máy đã ghép, mọi máy
     * phải ghép lại. Muốn ngắt một máy thì dùng thu hồi từng máy.
     */
    private fun rotateAllDeviceKeys() {
        val devices = runCatching { pairedDeviceStore.allDevices() }.getOrDefault(emptyList())
        if (devices.isEmpty()) {
            // Chưa có máy nào: chỉ xóa kênh dùng chung cũ nếu còn.
            configStore.ntfyChannelTopic = ""
            configStore.ntfyAesKey = ""
            updateNtfyStatusUi()
            Toast.makeText(
                this,
                "Chưa có máy nào đã ghép. Hãy tạo QR / mã để ghép máy phụ.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val rotated = runCatching { pairedDeviceStore.rotateAllDeviceKeys() }.getOrDefault(0)
        // Kênh dùng chung cũ không còn dùng nữa.
        configStore.ntfyChannelTopic = ""
        configStore.ntfyAesKey = ""
        updateNtfyStatusUi()
        Toast.makeText(
            this,
            if (rotated == devices.size) {
                "Đã đổi khóa cho $rotated máy. Từng máy hãy ghép lại bằng QR hoặc mã 8 ký tự mới."
            } else {
                "Đổi khóa được $rotated/${devices.size} máy (Keystore lỗi ở máy còn lại). " +
                    "Máy đã đổi khóa cần ghép lại."
            },
            Toast.LENGTH_LONG
        ).show()
    }

    /**
     * Sổ thiết bị: chọn một máy để thu hồi riêng hoặc đổi khóa riêng.
     * Thu hồi một máy chỉ xóa topic/khóa của máy đó và hủy các dòng gửi
     * còn chờ của máy đó; máy còn lại nhận bình thường, không ghép lại.
     */
    private fun showRevokePairedDeviceDialog() {
        val devices = runCatching { pairedDeviceStore.allDevices() }.getOrDefault(emptyList())
        if (devices.isEmpty()) {
            Toast.makeText(this, "Chưa có thiết bị nào đã ghép", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = devices.map { d ->
            val state = when {
                d.isActive -> "đang nhận"
                d.channelTopic.isBlank() || d.aesKeyEnc.isBlank() -> "kênh chung cũ, cần ghép lại"
                else -> "cần ghép lại"
            }
            "${d.deviceName} (${d.deviceId}) — $state"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Thiết bị đã ghép (${devices.size})")
            .setItems(labels) { _, which ->
                val target = devices[which]
                AlertDialog.Builder(this)
                    .setTitle(target.deviceName)
                    .setMessage(
                        "Mã máy: ${target.deviceId}\n\n" +
                            "• Thu hồi: xóa kênh + khóa riêng của máy này, máy này " +
                            "không nhận được giao dịch nữa. Các máy còn lại nhận bình thường.\n" +
                            "• Đổi khóa riêng: máy này phải ghép lại bằng QR/mã mới nhận tiếp, " +
                            "các máy còn lại không bị ảnh hưởng."
                    )
                    .setPositiveButton("Thu hồi máy này") { _, _ ->
                        runCatching {
                            pairedDeviceStore.revokeDevice(target.deviceId)
                            deliveryQueue.cancelPendingForDevice(target.deviceId)
                        }
                        updateNtfyStatusUi()
                        Toast.makeText(
                            this,
                            "Đã thu hồi ${target.deviceName}. Các máy còn lại vẫn nhận bình thường.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    .setNeutralButton("Đổi khóa riêng") { _, _ ->
                        val ok = runCatching {
                            pairedDeviceStore.rotateDeviceKey(target.deviceId)
                        }.getOrDefault(false)
                        if (ok) {
                            runCatching {
                                deliveryQueue.cancelPendingForDevice(target.deviceId)
                            }
                        }
                        updateNtfyStatusUi()
                        Toast.makeText(
                            this,
                            if (ok) {
                                "Đã đổi khóa riêng của ${target.deviceName}. " +
                                    "Máy đó hãy ghép lại bằng QR hoặc mã 8 ký tự."
                            } else {
                                "Đổi khóa thất bại: Keystore lỗi, khóa cũ vẫn giữ nguyên."
                            },
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    .setNegativeButton("Hủy", null)
                    .show()
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    /**
     * Phiên ghép đôi v4 trên máy Sender: hiện QR (mỗi QR một máy) + mã
     * 8 ký tự dự phòng trong cùng dialog. Máy phụ xin ghép vẫn phải được
     * bấm Chấp nhận mới được cấp topic/khóa riêng của chính máy đó.
     */
    private fun showSenderPairingDialog() {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_sender_pairing, null, false)
        val imgPairingQr = dialogView.findViewById<ImageView>(R.id.imgPairingQr)
        val txtPairingOtp = dialogView.findViewById<TextView>(R.id.txtPairingOtp)
        val txtPairingCountdown = dialogView.findViewById<TextView>(R.id.txtPairingCountdown)
        val txtPairingStatus = dialogView.findViewById<TextView>(R.id.txtPairingStatus)
        val txtPairingDevices = dialogView.findViewById<TextView>(R.id.txtPairingDevices)
        val txtPairingServerInfo = dialogView.findViewById<TextView>(R.id.txtPairingServerInfo)
        val btnRegeneratePairingOtp = dialogView.findViewById<Button>(R.id.btnRegeneratePairingOtp)
        val btnCopyPairingOtp = dialogView.findViewById<Button>(R.id.btnCopyPairingOtp)
        val btnClosePairingDialog = dialogView.findViewById<Button>(R.id.btnClosePairingDialog)

        var currentOtp = ""
        // Đợt 15: yêu cầu đang chờ trong phiên này (nonce -> deviceId)
        // để cảnh báo khi hai yêu cầu trùng mã máy.
        val pendingPairingRequests = mutableMapOf<String, String>()
        val serverDisplay = configStore.ntfyServerUrl.ifBlank { NtfyClient.DEFAULT_SERVER_URL }
        val senderName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
        txtPairingServerInfo?.text =
            "🌐 Máy chủ ntfy: $serverDisplay — mỗi máy phụ được cấp khóa riêng sau khi bạn bấm Chấp nhận"

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .setCancelable(false)
            .create()

        senderPairingDialog?.dismiss()
        senderPairingDialog = dialog

        fun startNewHostSession() {
            pendingPairingRequests.clear()
            activeHostPairingHandle?.cancel()
            activeHostPairingHandle = NtfyPairingManager.startHostSession(
                baseUrl = serverDisplay,
                senderName = senderName,
                provisionDevice = { request ->
                    // Cấp + lưu topic/khóa riêng của máy này trước khi gửi GRANT.
                    runCatching {
                        pairedDeviceStore.provisionDevice(
                            deviceId = request.deviceId,
                            deviceName = request.deviceName,
                            nonce = request.nonce
                        )
                    }.getOrNull()
                },
                onCodeReady = { otp, qrPayload, _ ->
                    if (isFinishing || isDestroyed) return@startHostSession
                    currentOtp = otp
                    txtPairingOtp.text = if (otp.length == 8) {
                        "${otp.take(4)} ${otp.takeLast(4)}"
                    } else {
                        otp
                    }
                    val qrBitmap = QrCodeBitmap.create(qrPayload)
                    if (qrBitmap != null) {
                        imgPairingQr?.setImageBitmap(qrBitmap)
                        imgPairingQr?.visibility = View.VISIBLE
                    } else {
                        imgPairingQr?.visibility = View.GONE
                    }
                    txtPairingStatus.text =
                        "🟢 Đang mở phòng chờ. Máy phụ quét QR (1 QR cho 1 máy) hoặc nhập mã 8 ký tự, bạn bấm Chấp nhận mới cấp khóa riêng."
                    txtPairingStatus.setTextColor(getColor(R.color.color_inflow_green))
                },
                onTick = { secondsRemaining ->
                    if (isFinishing || isDestroyed) return@startHostSession
                    val mins = secondsRemaining / 60
                    val secs = secondsRemaining % 60
                    txtPairingCountdown.text = "⏳ Hiệu lực còn: %02d:%02d".format(mins, secs)
                    txtPairingCountdown.setTextColor(getColor(R.color.color_warning))
                },
                onPairingRequest = { request ->
                    if (isFinishing || isDestroyed) return@startHostSession
                    val via = if (request.method == PairingMethod.QR) "quét QR" else "nhập mã 8 ký tự"
                    txtPairingStatus.text =
                        "📱 ${request.deviceName} đang xin ghép đôi ($via), chờ bạn xác nhận..."
                    txtPairingStatus.setTextColor(getColor(R.color.color_warning))
                    // Đợt 15: mã máy đã có trong sổ ghép hoặc trùng yêu
                    // cầu đang chờ khác thì cảnh báo rõ chấp nhận = thay
                    // khóa máy cũ, tránh giả deviceId chiếm kênh.
                    val warning = PairingWarningPolicy.warningFor(
                        deviceId = request.deviceId,
                        pairedDeviceIds = runCatching {
                            pairedDeviceStore.allDevices().map { it.deviceId }
                        }.getOrDefault(emptyList()),
                        otherPendingDeviceIds = pendingPairingRequests
                            .filterKeys { it != request.nonce }.values
                    )
                    pendingPairingRequests[request.nonce] = request.deviceId
                    AlertDialog.Builder(this)
                        .setTitle(
                            if (warning != null) "⚠️ Thiết bị xin ghép đôi — cảnh báo thay khóa"
                            else "Thiết bị xin ghép đôi"
                        )
                        .setMessage(
                            "${request.deviceName}\nMã máy: ${request.deviceId}\nCách ghép: $via\n\n" +
                                (if (warning != null) "$warning\n\n" else "") +
                                "Chỉ chấp nhận nếu đây đúng là máy POS/máy phụ của bạn. " +
                                "Chấp nhận sẽ cấp kênh + khóa riêng cho máy này."
                        )
                        .setPositiveButton("Chấp nhận") { _, _ ->
                            pendingPairingRequests.remove(request.nonce)
                            val ok = activeHostPairingHandle?.approvePairing(request.nonce) == true
                            txtPairingStatus.text = if (ok) {
                                "✅ Đã chấp nhận ${request.deviceName}, đang cấp khóa riêng..."
                            } else {
                                "⚠️ Yêu cầu đã hết hạn, hãy để máy phụ gửi lại"
                            }
                        }
                        .setNegativeButton("Từ chối") { _, _ ->
                            pendingPairingRequests.remove(request.nonce)
                            activeHostPairingHandle?.rejectPairing(request.nonce)
                            txtPairingStatus.text = "🚫 Đã từ chối ${request.deviceName}"
                            txtPairingStatus.setTextColor(getColor(R.color.color_danger))
                        }
                        .setCancelable(false)
                        .show()
                },
                onDevicePaired = { request, totalPaired ->
                    if (isFinishing || isDestroyed) return@startHostSession
                    // Đã có máy ghép khóa riêng: kênh dùng chung cũ trên
                    // máy Sender không còn vai trò gì, xóa để hết cảnh báo.
                    configStore.ntfyChannelTopic = ""
                    configStore.ntfyAesKey = ""
                    updateNtfyStatusUi()
                    txtPairingDevices.text = "📱 Đã ghép nối thành công trong phiên này: $totalPaired thiết bị"
                    txtPairingStatus.text = "✅ Đã cấp khóa riêng cho ${request.deviceName} (${request.deviceId})"
                    txtPairingStatus.setTextColor(getColor(R.color.color_inflow_green))
                    Toast.makeText(this, "${request.deviceName} đã ghép nối thành công!", Toast.LENGTH_SHORT).show()
                    mainHandler.postDelayed({
                        sendNtfyConnectedSample(
                            amountMinor = 10_000L,
                            bankLabel = "BridgeNotiBank",
                            memo = "Kết nối thành công! Máy nhận đã sẵn sàng",
                            silentSuccessToast = true,
                            onlyDeviceId = request.deviceId
                        )
                    }, 1500L)
                },
                onLegacyDeviceDetected = {
                    if (isFinishing || isDestroyed) return@startHostSession
                    txtPairingStatus.text =
                        "⚠️ Phát hiện máy phụ bản cũ đang cố ghép. Hãy cập nhật app trên máy phụ lên bản mới nhất rồi ghép lại bằng QR hoặc mã 8 ký tự — bản cũ không được cấp khóa."
                    txtPairingStatus.setTextColor(getColor(R.color.color_danger))
                },
                onError = { errMsg ->
                    if (isFinishing || isDestroyed) return@startHostSession
                    txtPairingStatus.text = "⚠️ $errMsg"
                    txtPairingStatus.setTextColor(getColor(R.color.color_danger))
                },
                onSessionExpired = {
                    if (isFinishing || isDestroyed) return@startHostSession
                    txtPairingCountdown.text = "⚠️ QR và mã đã hết hạn (10 phút)"
                    txtPairingCountdown.setTextColor(getColor(R.color.color_danger))
                    txtPairingStatus.text = "Phòng chờ đã đóng. Bấm 'Đổi Mã Ngẫu Nhiên Khác' để mở phiên mới."
                },
                onQrConsumed = {
                    if (isFinishing || isDestroyed) return@startHostSession
                    // Mỗi phiên QR một máy: đóng phiên, muốn thêm máy mở phiên mới.
                    activeHostPairingHandle?.cancel()
                    activeHostPairingHandle = null
                    txtPairingCountdown.text = "✅ QR đã dùng xong"
                    txtPairingStatus.text =
                        "QR này đã cấp cho một máy và không dùng lại được. " +
                            "Muốn ghép thêm máy, bấm 'Đổi Mã Ngẫu Nhiên Khác' để tạo QR mới."
                    txtPairingStatus.setTextColor(getColor(R.color.color_inflow_green))
                }
            )
        }

        startNewHostSession()

        btnRegeneratePairingOtp.setOnClickListener {
            startNewHostSession()
            Toast.makeText(this, "Đã tạo QR và mã mới!", Toast.LENGTH_SHORT).show()
        }

        btnCopyPairingOtp.setOnClickListener {
            if (currentOtp.isNotBlank()) {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = ClipData.newPlainText("Pairing Code", currentOtp)
                clipboard.setPrimaryClip(clip)
                Toast.makeText(this, "Đã sao chép mã ghép nối", Toast.LENGTH_SHORT).show()
            }
        }

        btnClosePairingDialog.setOnClickListener {
            activeHostPairingHandle?.cancel()
            activeHostPairingHandle = null
            dialog.dismiss()
            senderPairingDialog = null
        }

        dialog.setOnDismissListener {
            activeHostPairingHandle?.cancel()
            activeHostPairingHandle = null
            senderPairingDialog = null
        }

        if (!isFinishing && !isDestroyed) {
            dialog.show()
        }
    }

    private fun submitClientPairing() {
        val code = CryptoHelper.normalizePairingCode(edtPairingCode.text.toString())
        if (code.length != 8 || !code.all { it.isLetterOrDigit() }) {
            Toast.makeText(this, "Vui lòng nhập đúng mã ghép nối 8 ký tự từ máy chính, hoặc quét QR", Toast.LENGTH_SHORT).show()
            return
        }
        startClientHandshake(NtfyPairingManager.ClientPairingMethod.Code(code))
    }

    /**
     * Quét QR ghép đôi: xin quyền camera đúng lúc bấm nút; bị từ chối thì
     * báo rõ và vẫn còn đường nhập mã 8 ký tự.
     */
    private fun startQrScanPairing() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA_QR)
            return
        }
        launchQrScanner()
    }

    private fun launchQrScanner() {
        runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(
                Intent(this, QrScanActivity::class.java),
                REQUEST_SCAN_QR
            )
        }.onFailure {
            Toast.makeText(
                this,
                "Không mở được camera quét QR. Hãy nhập mã 8 ký tự để ghép đôi.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CAMERA_QR) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                launchQrScanner()
            } else {
                AlertDialog.Builder(this)
                    .setTitle("Chưa có quyền camera")
                    .setMessage(
                        "App cần quyền camera để quét QR ghép đôi. Bạn vẫn ghép được " +
                            "bằng cách nhập mã 8 ký tự hiển thị trên máy chính."
                    )
                    .setPositiveButton("Đã Hiểu") { d, _ -> d.dismiss() }
                    .show()
                if (::edtPairingCode.isInitialized) edtPairingCode.requestFocus()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_SCAN_QR) return
        val error = data?.getStringExtra(QrScanActivity.EXTRA_QR_ERROR)
        if (!error.isNullOrBlank()) {
            Toast.makeText(this, error, Toast.LENGTH_LONG).show()
            return
        }
        if (resultCode != Activity.RESULT_OK) return
        val qrText = data?.getStringExtra(QrScanActivity.EXTRA_QR_TEXT).orEmpty()
        when (val parsed = QrPairingPayload.parse(qrText, System.currentTimeMillis())) {
            is QrPairingPayload.ParseResult.Ok -> {
                // Đợt 23: quét QR xong phải xác nhận trên máy nhận
                // trước khi xin ghép. Tên máy chính trong QR không xác
                // thực được (sanitize để hiển thị), và đã có kênh ghép
                // cũ thì cảnh báo rõ ghép mới sẽ ghi đè — quét nhầm QR
                // máy khác không còn âm thầm chuyển máy nhận sang nghe
                // máy lạ, ngừng nhận giao dịch thật.
                val senderLabel = PairingIdentityPolicy
                    .sanitizeDeviceName(parsed.payload.senderName)
                val alreadyPaired = configStore.ntfyChannelTopic.isNotBlank()
                AlertDialog.Builder(this)
                    .setTitle("Xác nhận ghép đôi bằng QR")
                    .setMessage(
                        "QR này xin ghép máy này với máy chính: $senderLabel\n" +
                            "Máy chủ ntfy: ${parsed.payload.serverUrl}\n\n" +
                            (if (alreadyPaired) {
                                "⚠️ Máy này ĐÃ ghép với một máy chính. Ghép tiếp sẽ thay " +
                                    "kênh + khóa hiện tại, máy chính cũ sẽ không còn gửi " +
                                    "được giao dịch tới máy này nữa.\n\n"
                            } else {
                                ""
                            }) +
                            "Chỉ tiếp tục nếu QR này đúng là của máy chính của bạn. " +
                            "Sau đó vẫn cần bấm Chấp nhận trên máy chính mới cấp khóa."
                    )
                    .setPositiveButton("Tiếp tục ghép") { _, _ ->
                        startClientHandshake(
                            NtfyPairingManager.ClientPairingMethod.Qr(parsed.payload)
                        )
                    }
                    .setNegativeButton("Hủy") { d, _ -> d.dismiss() }
                    .show()
            }
            is QrPairingPayload.ParseResult.Error -> {
                AlertDialog.Builder(this)
                    .setTitle("Không ghép được bằng QR này")
                    .setMessage(parsed.message)
                    .setPositiveButton("Đã Hiểu") { d, _ -> d.dismiss() }
                    .show()
            }
        }
    }

    private fun startClientHandshake(method: NtfyPairingManager.ClientPairingMethod) {
        val density = resources.displayMetrics.density
        val padH = (24 * density).toInt()
        val padV = (16 * density).toInt()

        val progressView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padV, padH, padV)
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.bg_card_surface)
        }
        val progressBar = ProgressBar(this).apply {
            isIndeterminate = true
        }
        val txtProgressStatus = TextView(this).apply {
            text = "Đang kết nối tới ntfy và bắt tay với máy chính..."
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 13f
            setPadding(0, padV, 0, 0)
            gravity = Gravity.CENTER
        }
        progressView.addView(progressBar)
        progressView.addView(txtProgressStatus)

        clientProgressDialog?.dismiss()

        val progressDialog = AlertDialog.Builder(this)
            .setView(progressView)
            .setCancelable(true)
            .setOnCancelListener {
                activeClientPairingHandle?.cancel()
                activeClientPairingHandle = null
                clientProgressDialog = null
            }
            .setNegativeButton("Hủy") { d, _ ->
                activeClientPairingHandle?.cancel()
                activeClientPairingHandle = null
                d.dismiss()
                clientProgressDialog = null
            }
            .create()

        clientProgressDialog = progressDialog

        if (!isFinishing && !isDestroyed) {
            progressDialog.show()
        }

        activeClientPairingHandle?.cancel()
        activeClientPairingHandle = NtfyPairingManager.performClientHandshake(
            baseUrl = configStore.ntfyServerUrl.ifBlank { NtfyClient.DEFAULT_SERVER_URL },
            method = method,
            deviceId = configStore.deviceId,
            deviceName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}",
            onStatus = { status ->
                if (!isFinishing && !isDestroyed) {
                    txtProgressStatus.text = status
                }
            },
            // Đợt 23: lưu khóa/kênh đồng bộ trước khi máy phụ gửi ACK
            // (chạy trên stream thread, SharedPreferences thread-safe).
            // Khóa lưu fail thì không ghi đè kênh cũ và trả false để
            // không ACK — máy chính không báo thành công giả.
            persistGrant = { channelTopic, aesKeyBase64, serverUrl ->
                if (!configStore.saveNtfyAesKey(aesKeyBase64)) {
                    false
                } else {
                    configStore.ntfyChannelTopic = channelTopic
                    configStore.ntfyServerUrl = serverUrl
                    configStore.ntfyEnabled = true
                    configStore.pairingProtocolVersion =
                        CryptoHelper.PAIRING_PROTOCOL_VERSION
                    // Kênh riêng mới: bỏ cursor của kênh cũ để không lỡ giao dịch.
                    configStore.ntfyLastSyncId = ""
                    true
                }
            },
            onSuccess = { channelTopic, _, _ ->
                activeClientPairingHandle = null
                if (clientProgressDialog?.isShowing == true) {
                    clientProgressDialog?.dismiss()
                }
                clientProgressDialog = null

                // Start NtfyReceiverService immediately
                NtfyReceiverService.startService(this@MainActivity)

                if (!isFinishing && !isDestroyed) {
                    if (::edtPairingCode.isInitialized) edtPairingCode.setText("")
                    updateNtfyStatusUi()

                    AlertDialog.Builder(this)
                        .setTitle("🎉 Ghép Đôi Thành Công!")
                        .setMessage("Đã nhận kênh + khóa riêng của máy này.\n\nKênh nhận tin: $channelTopic\nMã hóa bảo mật: AES-256-GCM\n\nMáy này đang tự động lắng nghe giao dịch trực tiếp trong nền.")
                        .setPositiveButton("Bắt Đầu Sử Dụng") { d, _ -> d.dismiss() }
                        .show()
                }
            },
            onError = { err ->
                activeClientPairingHandle = null
                if (clientProgressDialog?.isShowing == true) {
                    clientProgressDialog?.dismiss()
                }
                clientProgressDialog = null

                if (!isFinishing && !isDestroyed) {
                    AlertDialog.Builder(this)
                        .setTitle("Ghép Đôi Thất Bại")
                        .setMessage(err)
                        .setPositiveButton("Thử Lại") { d, _ -> d.dismiss() }
                        .show()
                }
            }
        )
    }

    // ============================================================
    // Đợt 19: Quản lí & phiên bản + tự động kiểm tra cập nhật
    // ============================================================

    private var updatingManagementUi = false

    private fun setupManagementSection() {
        findViewById<Button>(R.id.btnCheckAppUpdate)?.setOnClickListener {
            checkAndInstallAppUpdate()
        }
        findViewById<Button>(R.id.btnInstallPendingUpdate)?.setOnClickListener {
            // Đợt 25: cài bản đã tải sẵn (khôi phục sau recreate/
            // process death/hủy trình cài đặt). Chỉ cài khi bấm.
            installPendingUpdate()
        }
        findViewById<Button>(R.id.btnDownloadUpdate)?.setOnClickListener {
            // Đợt 24: kiểm tra TƯƠI trước khi tải. Trước đây nút này
            // tải theo versionCode/apkName đã lưu: ci-latest đã ra bản
            // mới hơn thì APK tải về không khớp code đã lưu, bị chặn
            // cài, bấm Tải lại vẫn dùng số cũ -> vòng lặp chết. Nay
            // check lại version.json rồi tải đúng bản mới nhất.
            downloadUpdateAfterFreshCheck()
        }
        findViewById<Switch>(R.id.swAutoUpdateCheck)?.setOnCheckedChangeListener { _, checked ->
            if (updatingManagementUi) return@setOnCheckedChangeListener
            configStore.autoUpdateCheckEnabled = checked
            runCatching { AppUpdateChecker.syncAutoCheckSchedule(applicationContext) }
            Toast.makeText(
                this,
                if (checked) {
                    "Đã bật tự động kiểm tra cập nhật (không tự cài)"
                } else {
                    "Đã tắt tự động kiểm tra cập nhật; kiểm tra thủ công vẫn dùng được"
                },
                Toast.LENGTH_SHORT
            ).show()
            refreshManagementUi()
        }
        findViewById<Button>(R.id.btnManagementDevices)?.setOnClickListener {
            expandSettingsCategory(
                R.id.containerCategorySync, R.id.iconChevronSync, R.id.txtPairedDevicesList
            )
        }
        findViewById<Button>(R.id.btnManagementDelivery)?.setOnClickListener {
            selectNavTab(NavTab.HISTORY)
        }
        findViewById<Button>(R.id.btnManagementPermissions)?.setOnClickListener {
            openFirstMissingPermission()
        }
    }

    /** Mở Cài đặt, bung khu vực Quản lí và cuộn tới đó (từ thông báo). */
    private fun openManagementSection() {
        selectNavTab(NavTab.SETTINGS)
        expandSettingsCategory(
            R.id.containerCategoryManagement,
            R.id.iconChevronManagement,
            R.id.headerCategoryManagement
        )
        refreshManagementUi()
    }

    private fun expandSettingsCategory(containerId: Int, iconId: Int, scrollToId: Int) {
        selectNavTab(NavTab.SETTINGS)
        openSettingsPage(containerId)
        val target = findViewById<View>(scrollToId) ?: return
        target.post {
            target.requestRectangleOnScreen(
                android.graphics.Rect(0, 0, target.width, target.height), true
            )
        }
    }

    private fun missingPermissions(): List<Pair<String, () -> Unit>> {
        val missing = mutableListOf<Pair<String, () -> Unit>>()
        if (!isNotificationListenerEnabled()) {
            missing += "đọc thông báo ngân hàng" to { openNotificationListenerSettings() }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            missing += "hiện thông báo" to {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
            }
        }
        if (!Settings.canDrawOverlays(this)) {
            missing += "cửa sổ nổi" to {
                runCatching {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
            }
        }
        if (!isBatteryOptimizationIgnored()) {
            missing += "tắt tối ưu pin" to { requestIgnoreBatteryOptimization() }
        }
        return missing
    }

    private fun openFirstMissingPermission() {
        val missing = missingPermissions()
        if (missing.isEmpty()) {
            Toast.makeText(this, "Quyền quan trọng đã đủ", Toast.LENGTH_SHORT).show()
            expandSettingsCategory(
                R.id.containerCategorySystem, R.id.iconChevronSystem, R.id.headerCategorySystem
            )
        } else {
            missing.first().second.invoke()
        }
    }

    /**
     * Đổ số liệu thật vào khu vực Quản lí: phiên bản, thiết bị đã ghép,
     * hàng đợi gửi, quyền còn thiếu, dung lượng dữ liệu, trạng thái
     * cập nhật đã biết. Không bịa số: ngày build không có nguồn thật
     * nên hiện ngày cài/cập nhật lần cuối từ PackageManager, ghi rõ.
     */
    private fun refreshManagementUi() {
        if (!::configStore.isInitialized) return
        val fmt = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
        val pkgInfo = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        val commit = AppUpdatePolicy.commitFromVersionName(BuildConfig.VERSION_NAME)
        val modeLabel = when (currentMode) {
            AppMode.SENDER -> "Sender (máy chính)"
            AppMode.RECEIVER -> "Receiver (báo âm từ xa)"
            AppMode.POS -> "POS thu ngân"
            AppMode.STOPPED -> "Đã dừng"
        }
        findViewById<TextView>(R.id.txtAppVersionInfo)?.text = buildString {
            append("Phiên bản: ${BuildConfig.VERSION_NAME}")
            append("\nMã build (versionCode): ${BuildConfig.VERSION_CODE}")
            if (commit != null) append("\nMã commit: $commit")
            append("\nGói ứng dụng: ${BuildConfig.APPLICATION_ID}")
            append("\nAndroid của máy: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            append("\nChế độ hiện tại: $modeLabel")
            append("\nGiao thức ghép đôi: v${CryptoHelper.PAIRING_PROTOCOL_VERSION}")
            pkgInfo?.let {
                append("\nCài/cập nhật lần cuối: ${fmt.format(Date(it.lastUpdateTime))}")
            }
        }

        val devices = runCatching { pairedDeviceStore.allDevices() }.getOrDefault(emptyList())
        val activeDevices = devices.filter { it.isActive }
        val deviceLine = if (currentMode == AppMode.SENDER) {
            if (devices.isEmpty()) {
                "📱 Thiết bị đã ghép: chưa có"
            } else {
                "📱 Thiết bị đã ghép: ${devices.size} " +
                    "(${activeDevices.size} đang nhận, " +
                    "${devices.size - activeDevices.size} cần ghép lại)"
            }
        } else {
            val paired = configStore.ntfyChannelTopic.isNotBlank() &&
                configStore.ntfyAesKey.isNotBlank()
            when {
                configStore.hasLegacySharedChannel ->
                    "📱 Ghép đôi: kênh dùng chung cũ — cần ghép lại QR/mã"
                paired ->
                    "📱 Ghép đôi: đã ghép khóa riêng " +
                        "(giao thức v${configStore.pairingProtocolVersion})"
                else -> "📱 Ghép đôi: chưa ghép với máy chính"
            }
        }
        runCatching { deliveryQueue.expireOverdue(configStore.trustedNowMs()) }
        val pending = runCatching { deliveryQueue.countByStatus(DeliveryStatus.PENDING) }
            .getOrDefault(0)
        val failed = runCatching { deliveryQueue.countByStatus(DeliveryStatus.FAILED) }
            .getOrDefault(0)
        val missing = missingPermissions()
        val dbBytes = listOf("", "-wal", "-shm").sumOf { suffix ->
            runCatching {
                getDatabasePath("bridgenotibank.db$suffix").length()
            }.getOrDefault(0L)
        }
        findViewById<TextView>(R.id.txtManagementSummary)?.text = buildString {
            append(deviceLine)
            append("\n📨 Hàng đợi gửi: $pending đang chờ • $failed FAILED")
            append(
                if (missing.isEmpty()) {
                    "\n🔐 Quyền quan trọng: đã đủ"
                } else {
                    "\n🔐 Quyền còn thiếu: " + missing.joinToString(", ") { it.first }
                }
            )
            AppUpdatePolicy.formatBytes(dbBytes)?.let {
                append("\n💾 Dữ liệu lịch sử/cấu hình: $it")
            }
        }
        findViewById<Button>(R.id.btnManagementPermissions)?.text =
            if (missing.isEmpty()) "🔐 Quyền: Đã Đủ" else "🔐 Cấp Quyền Còn Thiếu (${missing.size})"

        val knownCode = configStore.lastKnownRemoteVersionCode
        val knownName = configStore.lastKnownRemoteVersionName
        val hasNewer = knownCode > BuildConfig.VERSION_CODE
        val statusView = findViewById<TextView>(R.id.txtUpdateStatus)
        if (statusView != null && !configStore.isUpdateDownloadBusy) {
            statusView.text = when {
                hasNewer -> {
                    val size = AppUpdatePolicy.formatBytes(
                        configStore.lastKnownRemoteApkSizeBytes.takeIf { it > 0L }
                    )?.let { " ($it)" } ?: ""
                    "🆕 Có bản mới: $knownName (Code $knownCode)$size. " +
                        "Bấm Tải & Cài khi sẵn sàng — app không tự cài."
                }
                knownCode > 0 ->
                    "✅ Đang ở phiên bản mới nhất (${BuildConfig.VERSION_NAME})."
                else -> "Chưa kiểm tra cập nhật."
            }
        }
        findViewById<Button>(R.id.btnDownloadUpdate)?.visibility =
            if (hasNewer) View.VISIBLE else View.GONE
        // Đợt 25: khôi phục lượt cài đã tải. Đã cài xong/file mất/
        // quá hạn/hỏng thì dọn trạng thái (+ file); còn dùng được
        // thì hiện nút Cài Bản Đã Tải, không tự cài.
        val pendingInstallState = configStore.pendingInstall
        val pendingDecision = PendingInstallPolicy.decide(
            pending = pendingInstallState,
            installedVersionCode = BuildConfig.VERSION_CODE,
            fileExists = pendingInstallState?.let { java.io.File(it.apkPath).exists() } ?: false,
            nowMs = System.currentTimeMillis()
        )
        val pendingBtn = findViewById<Button>(R.id.btnInstallPendingUpdate)
        if (pendingInstallState != null && pendingDecision == PendingInstallPolicy.Decision.RESTORE) {
            pendingBtn?.visibility = View.VISIBLE
            pendingBtn?.text =
                "📦 Cài Bản Đã Tải ${pendingInstallState.versionName} (Code ${pendingInstallState.versionCode})"
            if (statusView != null && !configStore.isUpdateDownloadBusy) {
                statusView.text =
                    "📦 Đã tải sẵn ${pendingInstallState.versionName} (Code ${pendingInstallState.versionCode}) " +
                        "và kiểm SHA-256 xong. Bấm Cài Bản Đã Tải khi sẵn sàng — app không tự cài."
            }
        } else {
            pendingBtn?.visibility = View.GONE
            if (pendingInstallState != null &&
                pendingDecision != PendingInstallPolicy.Decision.NONE
            ) {
                configStore.clearPendingInstall()
                if (pendingDecision != PendingInstallPolicy.Decision.CLEAR_FILE_MISSING) {
                    runCatching { java.io.File(pendingInstallState.apkPath).delete() }
                }
            }
        }
        findViewById<TextView>(R.id.txtManagementHeaderTitle)?.text =
            if (hasNewer) "7. Quản Lí & Phiên Bản ●" else "7. Quản Lí & Phiên Bản"
        if (::tabNavSettings.isInitialized) {
            tabNavSettings.text = if (hasNewer) "Cài Đặt ●" else "Cài Đặt"
        }
        val lastCheck = configStore.lastUpdateCheckMs
        findViewById<TextView>(R.id.txtLastUpdateCheck)?.text =
            if (lastCheck > 0L) {
                "Kiểm tra lần cuối: ${fmt.format(Date(lastCheck))}" +
                    if (configStore.autoUpdateCheckEnabled) {
                        " • tự kiểm tra khi mở app (tối thiểu 6 giờ/lần) + hằng ngày"
                    } else {
                        " • tự kiểm tra đang tắt"
                    }
            } else {
                "Kiểm tra lần cuối: chưa có"
            }
        updatingManagementUi = true
        findViewById<Switch>(R.id.swAutoUpdateCheck)?.isChecked =
            configStore.autoUpdateCheckEnabled
        updatingManagementUi = false
    }

    /**
     * Kiểm tra cập nhật thủ công: hiện trạng thái đang kiểm tra, kết quả
     * rõ ba trường hợp (mới nhất / có bản mới kèm dung lượng / lỗi mạng
     * thử lại được). Chỉ tải/cài khi Lộc bấm, qua luồng SHA-256 đợt 6.
     */
    private fun checkAndInstallAppUpdate() {
        val btn = findViewById<Button>(R.id.btnCheckAppUpdate)
        val statusView = findViewById<TextView>(R.id.txtUpdateStatus)
        btn?.isEnabled = false
        btn?.text = "⏳ Đang kiểm tra bản cập nhật..."
        statusView?.text = "⏳ Đang kiểm tra bản cập nhật trên GitHub Releases..."

        Thread {
            val result = AppUpdateChecker.performCheck(applicationContext)
            runOnUiThread {
                btn?.isEnabled = true
                btn?.text = "🔄 Kiểm Tra Cập Nhật"
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    is AppUpdateChecker.CheckResult.Success -> {
                        val remote = result.remote
                        refreshManagementUi()
                        when (AppUpdatePolicy.compare(remote, BuildConfig.VERSION_CODE)) {
                            AppUpdatePolicy.Comparison.NEWER -> {
                                val size = AppUpdatePolicy.formatBytes(remote.apkSizeBytes)
                                    ?.let { "\nDung lượng APK: $it" } ?: ""
                                AlertDialog.Builder(this)
                                    .setTitle("🆕 Có bản cập nhật mới!")
                                    .setMessage(
                                        "Hiện tại: ${BuildConfig.VERSION_NAME} " +
                                            "(Code ${BuildConfig.VERSION_CODE})" +
                                            "\nMới nhất: ${remote.versionName} " +
                                            "(Code ${remote.versionCode})$size" +
                                            "\n\nTải và cài đặt ngay?"
                                    )
                                    .setPositiveButton("Tải & Cài Đặt") { _, _ ->
                                        downloadAndInstallApk(
                                            AppUpdateChecker.RELEASE_BASE,
                                            remote.apkName,
                                            remote.versionCode,
                                            remote.versionName
                                        )
                                    }
                                    .setNegativeButton("Để Sau", null)
                                    .show()
                            }
                            else -> Toast.makeText(
                                this,
                                "✅ Đang ở phiên bản mới nhất (${BuildConfig.VERSION_NAME})",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    is AppUpdateChecker.CheckResult.Failure -> {
                        statusView?.text =
                            "⚠️ Không kiểm tra được cập nhật: ${result.message}. " +
                                "Kiểm tra mạng rồi bấm Kiểm Tra Cập Nhật để thử lại."
                        refreshManagementUi()
                        // refreshManagementUi ghi lại trạng thái đã biết; giữ
                        // thông báo lỗi của lần kiểm tra này ở trên cùng.
                        statusView?.text =
                            "⚠️ Không kiểm tra được cập nhật: ${result.message}. " +
                                "Kiểm tra mạng rồi bấm Kiểm Tra Cập Nhật để thử lại."
                        Toast.makeText(
                            this,
                            "Không kiểm tra được cập nhật: ${result.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }.start()
    }

    /**
     * Đợt 6: tải + kiểm chứng fail-closed rồi mới mở installer.
     * Thứ tự: tải `<apkName>.sha256` cùng release ci-latest và parse
     * đúng 64 hex -> tải APK -> SHA-256 phải khớp -> APK archive phải
     * đúng applicationId và versionCode mới hơn bản đang cài (khớp
     * version.json). Thiếu/sai bất kỳ bước nào: xóa file đã tải, báo
     * lỗi nhìn thấy, không mở installer. Nút cập nhật được khôi phục ở
     * mọi đường ra.
     */
    /**
     * Đợt 24: nút Tải & Cài kiểm tra tươi trước khi tải (xem listener
     * btnDownloadUpdate). Check lỗi thì báo rõ và dừng — không tải theo
     * số đã lưu cũ. Không còn bản mới hơn thì làm mới UI + báo.
     */
    private fun downloadUpdateAfterFreshCheck() {
        val downloadBtn = findViewById<Button>(R.id.btnDownloadUpdate)
        val statusView = findViewById<TextView>(R.id.txtUpdateStatus)
        downloadBtn?.isEnabled = false
        statusView?.text = "⏳ Đang kiểm tra bản cập nhật mới nhất trước khi tải..."
        Thread {
            val result = AppUpdateChecker.performCheck(applicationContext)
            runOnUiThread {
                downloadBtn?.isEnabled = true
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    is AppUpdateChecker.CheckResult.Success -> {
                        val remote = result.remote
                        refreshManagementUi()
                        if (AppUpdatePolicy.compare(
                                remote, BuildConfig.VERSION_CODE
                            ) == AppUpdatePolicy.Comparison.NEWER
                        ) {
                            downloadAndInstallApk(
                                AppUpdateChecker.RELEASE_BASE,
                                remote.apkName,
                                remote.versionCode,
                                remote.versionName
                            )
                        } else {
                            Toast.makeText(
                                this,
                                "✅ Đang ở phiên bản mới nhất (${BuildConfig.VERSION_NAME})",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    is AppUpdateChecker.CheckResult.Failure -> {
                        statusView?.text =
                            "⚠️ Không kiểm tra được cập nhật: ${result.message}. " +
                                "Kiểm tra mạng rồi bấm Tải & Cài để thử lại."
                        Toast.makeText(
                            this,
                            "Không kiểm tra được cập nhật: ${result.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }.start()
    }

    private fun downloadAndInstallApk(
        releaseBase: String,
        apkName: String,
        remoteCode: Int,
        versionName: String
    ) {
        // Đợt 20: chặn tải chồng nhau từ hai đường vào/activity mới.
        if (!updateDownloadInProgress.compareAndSet(false, true)) {
            Toast.makeText(
                this,
                "Đang tải một bản cập nhật khác, chờ xong rồi thử lại",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val btn = findViewById<Button>(R.id.btnCheckAppUpdate)
        val downloadBtn = findViewById<Button>(R.id.btnDownloadUpdate)
        val statusView = findViewById<TextView>(R.id.txtUpdateStatus)
        btn?.isEnabled = false
        downloadBtn?.isEnabled = false
        btn?.text = "⬇️ Đang tải bản cập nhật ($versionName)..."
        statusView?.text =
            "⬇️ Đang tải $versionName và kiểm SHA-256 trước khi mở trình cài đặt..."
        // Đợt 19: cờ đang tải/cài để tự kiểm tra không chạy chồng.
        configStore.updateDownloadStartedMs = System.currentTimeMillis()

        Thread {
            val updatesDir = java.io.File(cacheDir, "updates").apply { mkdirs() }
            // Đợt 20: đích duy nhất theo phiên bản/thời điểm + dọn file
            // tải cũ sót lại quá 1 giờ, không dùng nhầm file của lần trước.
            val downloadNowMs = System.currentTimeMillis()
            val pendingBeforeDownload = configStore.pendingInstall
            updatesDir.listFiles()?.forEach { stale ->
                // Đợt 25: không xóa file đang chờ cài dù quá 1 giờ.
                if (!PendingInstallPolicy.isPendingFile(
                        stale.absolutePath, pendingBeforeDownload
                    ) && AppUpdateVerifier.isStaleUpdateFile(
                        stale.name, stale.lastModified(), downloadNowMs
                    )
                ) {
                    runCatching { stale.delete() }
                }
            }
            val apkFile = java.io.File(
                updatesDir,
                AppUpdateVerifier.updateApkFileName(remoteCode, downloadNowMs)
            )
            try {
                // apkName đã validate ở bước kiểm tra; validate lại ở đây
                // để hàm này tự an toàn dù được gọi từ đường khác.
                val safeApkName = AppUpdateVerifier.validApkName(apkName)
                    ?: throw IllegalStateException(
                        "Tên file APK không hợp lệ, đã chặn cập nhật"
                    )

                val expectedHash = AppUpdateVerifier.parseSha256File(
                    downloadUpdateText("$releaseBase/$safeApkName.sha256")
                ) ?: throw IllegalStateException(
                    "Không đọc được checksum SHA-256 của bản cập nhật, đã chặn cài đặt"
                )

                downloadUpdateFile("$releaseBase/$safeApkName", apkFile)

                val actualHash = apkFile.inputStream().use {
                    AppUpdateVerifier.sha256Hex(it)
                }
                if (!AppUpdateVerifier.hashesMatch(expectedHash, actualHash)) {
                    throw IllegalStateException(
                        "Checksum SHA-256 không khớp, đã chặn cài đặt"
                    )
                }

                verifyDownloadedApkArchive(apkFile, remoteCode)?.let { error ->
                    throw IllegalStateException(error)
                }

                // Đợt 25: lưu bền lượt cài chờ TRƯỚC khi mở trình cài
                // đặt. Recreate/process death/hủy cài đặt thì mở lại
                // app còn nút Cài Bản Đã Tải, không phải tải lại.
                val previousPending = configStore.pendingInstall
                // Đợt 26: kiểm kết quả commit() — lưu bền lỗi thì
                // vẫn mở installer ngay nhưng báo rõ là hủy cài sẽ
                // phải tải lại, không tưởng đã có nút Cài Bản Đã Tải.
                val pendingSaved = configStore.savePendingInstall(
                    PendingInstall(
                        apkPath = apkFile.absolutePath,
                        versionCode = remoteCode,
                        versionName = versionName,
                        sha256 = expectedHash,
                        savedAtMs = System.currentTimeMillis()
                    )
                )
                if (previousPending != null &&
                    previousPending.apkPath != apkFile.absolutePath
                ) {
                    runCatching { java.io.File(previousPending.apkPath).delete() }
                }

                configStore.updateDownloadStartedMs = 0L
                runOnUiThread {
                    btn?.isEnabled = true
                    downloadBtn?.isEnabled = true
                    btn?.text = "🔄 Kiểm Tra Cập Nhật"
                    statusView?.text = if (pendingSaved) {
                        "✅ Đã tải và kiểm SHA-256 xong, đang mở trình cài đặt $versionName."
                    } else {
                        "⚠️ Đã tải xong nhưng không lưu được trạng thái chờ cài " +
                            "(lỗi ghi bộ nhớ). Đang mở trình cài đặt; nếu hủy cài " +
                            "thì cần tải lại."
                    }
                    // Đợt 25: activity đã bị tạo lại thì không mở
                    // installer từ activity cũ; lượt cài chờ đã lưu
                    // bền, activity mới hiện nút Cài Bản Đã Tải.
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (!openApkInstaller(apkFile)) {
                        statusView?.text =
                            "⚠️ Không mở được trình cài đặt. " +
                                if (pendingSaved) {
                                    "Bản đã tải còn giữ — bấm Cài Bản Đã Tải để thử lại."
                                } else {
                                    "Hãy bấm Tải & Cài để thử lại."
                                }
                    }
                }
            } catch (e: Exception) {
                // Fail-closed: không để lại file tải dở/sai checksum cho
                // lần sau hay đường cài nào khác nhặt lên.
                runCatching { if (apkFile.exists()) apkFile.delete() }
                configStore.updateDownloadStartedMs = 0L
                runOnUiThread {
                    btn?.isEnabled = true
                    downloadBtn?.isEnabled = true
                    btn?.text = "🔄 Kiểm Tra Cập Nhật"
                    statusView?.text =
                        "⚠️ Lỗi tải bản cập nhật: ${e.message}. Bấm Tải & Cài để thử lại."
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this, "Lỗi tải bản cập nhật: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                updateDownloadInProgress.set(false)
            }
        }.start()
    }

    /** Kiểm archive APK: đúng applicationId + versionCode mới hơn/mới khớp. Null = đạt. */
    private fun verifyDownloadedApkArchive(
        apkFile: java.io.File,
        remoteCode: Int
    ): String? {
        val archiveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)
        }
        val archiveVersionCode = archiveInfo?.let { info ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
        }
        return when (val decision = AppUpdateVerifier.decideArchive(
            archivePackageName = archiveInfo?.packageName,
            archiveVersionCode = archiveVersionCode,
            expectedPackageName = BuildConfig.APPLICATION_ID,
            installedVersionCode = BuildConfig.VERSION_CODE.toLong(),
            remoteVersionCode = remoteCode.toLong()
        )) {
            is AppUpdateVerifier.ArchiveDecision.Reject ->
                "APK cập nhật không hợp lệ: ${decision.reason}, đã chặn cài đặt"
            AppUpdateVerifier.ArchiveDecision.Accept -> null
        }
    }

    /**
     * Đợt 26: mở trình cài đặt có bọc lỗi — thiếu app cài đặt/FileProvider
     * lỗi không được crash app; trả false + toast để caller báo rõ,
     * bản đã tải vẫn còn cho nút Cài Bản Đã Tải.
     */
    private fun openApkInstaller(apkFile: java.io.File): Boolean {
        val opened = runCatching {
            val apkUri = androidx.core.content.FileProvider.getUriForFile(
                this,
                "${BuildConfig.APPLICATION_ID}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(installIntent)
            true
        }.getOrDefault(false)
        if (!opened) {
            Toast.makeText(
                this,
                "Không mở được trình cài đặt trên máy này. " +
                    "Bản đã tải còn giữ, thử lại bằng nút Cài Bản Đã Tải.",
                Toast.LENGTH_LONG
            ).show()
        }
        return opened
    }

    /**
     * Đợt 25: cài bản đã tải sẵn. Kiểm lại SHA-256 đã lưu + archive
     * trước khi mở trình cài đặt (file có thể bị sửa/xóa trong lúc
     * chờ); sai thì xóa file + dọn trạng thái, báo rõ, không cài.
     */
    private fun installPendingUpdate() {
        val pending = configStore.pendingInstall
        val decision = PendingInstallPolicy.decide(
            pending = pending,
            installedVersionCode = BuildConfig.VERSION_CODE,
            fileExists = pending?.let { java.io.File(it.apkPath).exists() } ?: false,
            nowMs = System.currentTimeMillis()
        )
        if (pending == null || decision != PendingInstallPolicy.Decision.RESTORE) {
            refreshManagementUi()
            Toast.makeText(
                this,
                "Bản đã tải không còn dùng được, hãy kiểm tra cập nhật lại",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        if (!updateDownloadInProgress.compareAndSet(false, true)) {
            Toast.makeText(
                this,
                "Đang tải một bản cập nhật khác, chờ xong rồi thử lại",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val statusView = findViewById<TextView>(R.id.txtUpdateStatus)
        statusView?.text = "⏳ Đang kiểm lại bản đã tải ${pending.versionName} trước khi cài..."
        Thread {
            try {
                val apkFile = java.io.File(pending.apkPath)
                val actualHash = apkFile.inputStream().use {
                    AppUpdateVerifier.sha256Hex(it)
                }
                if (!AppUpdateVerifier.hashesMatch(pending.sha256, actualHash)) {
                    throw IllegalStateException(
                        "Checksum SHA-256 của bản đã tải không khớp, đã chặn cài đặt"
                    )
                }
                verifyDownloadedApkArchive(apkFile, pending.versionCode)?.let { error ->
                    throw IllegalStateException(error)
                }
                runOnUiThread {
                    statusView?.text =
                        "✅ Bản đã tải ${pending.versionName} kiểm xong, đang mở trình cài đặt."
                    if (!isFinishing && !isDestroyed && !openApkInstaller(apkFile)) {
                        statusView?.text =
                            "⚠️ Không mở được trình cài đặt. Bản đã tải còn giữ — " +
                                "bấm Cài Bản Đã Tải để thử lại."
                    }
                }
            } catch (e: Exception) {
                // Fail-closed: file hỏng/sai checksum không để lại.
                runCatching { java.io.File(pending.apkPath).delete() }
                configStore.clearPendingInstall()
                runOnUiThread {
                    refreshManagementUi()
                    statusView?.text =
                        "⚠️ Bản đã tải không dùng được: ${e.message}. " +
                            "Bấm Kiểm Tra Cập Nhật để tải lại."
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(
                            this,
                            "Bản đã tải không dùng được: ${e.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } finally {
                updateDownloadInProgress.set(false)
            }
        }.start()
    }

    /** Tải text nhỏ (file .sha256) từ release; HTTP lỗi là lỗi rõ. */
    private fun downloadUpdateText(url: String): String {
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
        }
        if (conn.responseCode !in 200..299) {
            throw IllegalStateException(
                "Tải checksum SHA-256 thất bại (HTTP ${conn.responseCode})"
            )
        }
        return conn.inputStream.use {
            AppUpdateVerifier.readTextCapped(it, AppUpdateVerifier.MAX_CHECKSUM_BYTES)
        }
    }

    /** Tải APK xuống [dest]; HTTP lỗi là lỗi rõ, file dở do caller xóa. */
    private fun downloadUpdateFile(url: String, dest: java.io.File) {
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            instanceFollowRedirects = true
        }
        if (conn.responseCode !in 200..299) {
            throw IllegalStateException("Tải APK thất bại (HTTP ${conn.responseCode})")
        }
        conn.inputStream.use { input ->
            dest.outputStream().use { output ->
                // Đợt 16: trần 50 MB, vượt là lỗi rõ + caller xóa file dở.
                AppUpdateVerifier.copyCapped(
                    input, output, AppUpdateVerifier.MAX_APK_BYTES
                )
            }
        }
    }
}
