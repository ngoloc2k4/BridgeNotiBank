package com.bridgenotibank.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.bridgenotibank.app.audio.AppTtsPlayer
import com.bridgenotibank.app.audio.TingTingAudioPlayer
import com.bridgenotibank.app.audio.VietnameseCurrencySpeller
import com.bridgenotibank.app.inbox.InboxEvent
import com.bridgenotibank.app.inbox.InboxRepository
import com.bridgenotibank.app.mode.AndroidModeComponentManager
import com.bridgenotibank.app.mode.AppMode
import com.bridgenotibank.app.pos.PosOverlayController
import com.bridgenotibank.app.sender.BankNotificationListenerService
import com.bridgenotibank.app.sender.BankNotificationParser
import com.bridgenotibank.app.sender.OutboxRepository
import com.bridgenotibank.app.sender.OutboxStatus
import com.bridgenotibank.app.storage.BridgeDatabaseHelper
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class UiTransaction(
    val id: String,
    val bank: String,
    val amount: Long,
    val time: String,
    val relative: String,
    val memo: String
)

class MainActivity : Activity() {

    private lateinit var dbHelper: BridgeDatabaseHelper
    private lateinit var inboxRepository: InboxRepository
    private lateinit var outboxRepository: OutboxRepository
    private lateinit var configStore: AppConfigStore
    private lateinit var audioPlayer: TingTingAudioPlayer
    private lateinit var ttsPlayer: AppTtsPlayer
    private lateinit var overlayController: PosOverlayController
    private lateinit var modeComponentManager: AndroidModeComponentManager

    // Header & Navigation
    private lateinit var txtAppTitle: TextView
    private lateinit var txtAppSubtitle: TextView
    private lateinit var txtModeBadge: TextView
    private lateinit var btnHeaderDemo: Button
    private lateinit var btnHeaderSettings: Button
    private lateinit var tabActiveMode: Button
    private lateinit var tabSetup: Button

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
    private lateinit var swAppVcb: Switch
    private lateinit var swAppMb: Switch
    private lateinit var swAppTcb: Switch
    private lateinit var swAppVpb: Switch
    private lateinit var swAppAcb: Switch
    private lateinit var swAppBidv: Switch
    private lateinit var swAppAgribank: Switch
    private lateinit var swAppTpb: Switch
    private lateinit var swAppVietin: Switch
    private lateinit var swAppMomo: Switch
    private lateinit var swAppZalopay: Switch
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
    private lateinit var edtPairingCode: EditText
    private lateinit var btnSubmitPairing: Button

    // Audio & TTS Settings
    private lateinit var swTingTingAudio: Switch
    private lateinit var swTtsVoice: Switch
    private lateinit var swAlarmChannel: Switch
    private lateinit var btnTestAudioAndTts: Button

    // Worker Views
    private lateinit var edtWorkerUrl: EditText
    private lateinit var edtWorkerToken: EditText
    private lateinit var edtDeviceId: EditText
    private lateinit var btnSaveAndTestWorker: Button
    private lateinit var txtWorkerResult: TextView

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
    private lateinit var btnCleanDemoHistory: Button
    private var selectedDemoBank = "MB Bank"

    // Persistent Bottom Bar
    private lateinit var btnSoundToggle: Button
    private lateinit var btnTtsToggle: Button
    private lateinit var btnOpenSettingsNav: Button

    // State
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var currentMode = AppMode.POS
    private var overlayEnabled = true
    private val decimalFormat = DecimalFormat("#,###")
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
                    Toast.makeText(this@MainActivity, "🔔 Tiền về: +${formatVnd(amount)} từ $bank", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        dbHelper = BridgeDatabaseHelper(applicationContext)
        dbHelper.seedDefaultBankAppsIfEmpty()
        inboxRepository = InboxRepository(dbHelper)
        outboxRepository = OutboxRepository(dbHelper)
        configStore = AppConfigStore(applicationContext)
        audioPlayer = TingTingAudioPlayer()
        ttsPlayer = AppTtsPlayer(applicationContext)
        overlayController = PosOverlayController(applicationContext)
        modeComponentManager = AndroidModeComponentManager(applicationContext)

        currentMode = configStore.activeMode
        candidateMode = currentMode

        bindViews()
        setupListeners()
        populateSettingsFields()
        setupBankAppsWhitelist()
        setupTelegramTemplateSection()

        // Check whether user has confirmed their mode
        if (!configStore.hasSelectedMode) {
            showModeChooserScreen()
        } else {
            activateSavedMode(currentMode)
        }

        loadRealTransactionsFromDatabase()
        requestNotificationPermissionIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        checkSystemPermissions()
        refreshSenderTelemetry()

        val filter = IntentFilter(BankNotificationListenerService.ACTION_NEW_TRANSACTION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(transactionReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(transactionReceiver, filter)
        }
    }

    override fun onPause() {
        super.onPause()
        runCatching { unregisterReceiver(transactionReceiver) }
    }

    override fun onDestroy() {
        super.onDestroy()
        audioPlayer.stopAll()
        ttsPlayer.shutdown()
        overlayController.removeTier1Banner()
        overlayController.removeTier2DetailCard()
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
        tabPos = findViewById(R.id.tabPos)
        tabReceiver = findViewById(R.id.tabReceiver)
        tabSender = findViewById(R.id.tabSender)

        // Screens
        screenModeChooser = findViewById(R.id.screenModeChooser)
        screenPos = findViewById(R.id.screenPos)
        screenReceiver = findViewById(R.id.screenReceiver)
        screenSender = findViewById(R.id.screenSender)
        screenSetup = findViewById(R.id.screenSetup)
        screenDemoLab = findViewById(R.id.screenDemoLab)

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
        txtPosShiftTotal = findViewById(R.id.txtPosShiftTotal)
        emptyStatePos = findViewById(R.id.emptyStatePos)
        btnPosGoToDemo = findViewById(R.id.btnPosGoToDemo)
        posTxContainer = findViewById(R.id.posTxContainer)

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
        swAppVcb = findViewById(R.id.swAppVcb)
        swAppMb = findViewById(R.id.swAppMb)
        swAppTcb = findViewById(R.id.swAppTcb)
        swAppVpb = findViewById(R.id.swAppVpb)
        swAppAcb = findViewById(R.id.swAppAcb)
        swAppBidv = findViewById(R.id.swAppBidv)
        swAppAgribank = findViewById(R.id.swAppAgribank)
        swAppTpb = findViewById(R.id.swAppTpb)
        swAppVietin = findViewById(R.id.swAppVietin)
        swAppMomo = findViewById(R.id.swAppMomo)
        swAppZalopay = findViewById(R.id.swAppZalopay)
        edtCustomPackage = findViewById(R.id.edtCustomPackage)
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
        edtPairingCode = findViewById(R.id.edtPairingCode)
        btnSubmitPairing = findViewById(R.id.btnSubmitPairing)

        // Audio & TTS
        swTingTingAudio = findViewById(R.id.swTingTingAudio)
        swTtsVoice = findViewById(R.id.swTtsVoice)
        swAlarmChannel = findViewById(R.id.swAlarmChannel)
        btnTestAudioAndTts = findViewById(R.id.btnTestAudioAndTts)

        // Worker
        edtWorkerUrl = findViewById(R.id.edtWorkerUrl)
        edtWorkerToken = findViewById(R.id.edtWorkerToken)
        edtDeviceId = findViewById(R.id.edtDeviceId)
        btnSaveAndTestWorker = findViewById(R.id.btnSaveAndTestWorker)
        txtWorkerResult = findViewById(R.id.txtWorkerResult)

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
        btnCleanDemoHistory = findViewById(R.id.btnCleanDemoHistory)

        // Persistent Bottom Bar
        btnSoundToggle = findViewById(R.id.btnSoundToggle)
        btnTtsToggle = findViewById(R.id.btnTtsToggle)
        btnOpenSettingsNav = findViewById(R.id.btnOpenSettingsNav)
    }

    private fun setupListeners() {
        // Top Nav Tabs
        tabActiveMode.setOnClickListener {
            showActiveModeScreen()
        }
        tabSetup.setOnClickListener {
            showSettingsScreen()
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
            overlayEnabled = !overlayEnabled
            btnToggleOverlay.text = if (overlayEnabled) "Cửa Sổ Nổi: BẬT" else "Cửa Sổ Nổi: TẮT"
            btnToggleOverlay.setTextColor(getColor(if (overlayEnabled) R.color.color_inflow_green else R.color.color_danger))
            Toast.makeText(this, if (overlayEnabled) "Đã bật cửa sổ nổi" else "Đã tắt cửa sổ nổi", Toast.LENGTH_SHORT).show()
        }

        btnReplayChime.setOnClickListener {
            audioPlayer.playRaw(useAlarmStream = configStore.useAlarmAudio)
        }

        // Audio & TTS
        swTingTingAudio.setOnCheckedChangeListener { _, isChecked ->
            configStore.tingtingEnabled = isChecked
            updateSoundButtonsState()
        }
        swTtsVoice.setOnCheckedChangeListener { _, isChecked ->
            configStore.ttsEnabled = isChecked
            updateSoundButtonsState()
        }
        swAlarmChannel.setOnCheckedChangeListener { _, isChecked ->
            configStore.useAlarmAudio = isChecked
        }
        btnTestAudioAndTts.setOnClickListener {
            Toast.makeText(this, "🔔 Chuông TingTing & 🔊 Giọng đọc TTS...", Toast.LENGTH_SHORT).show()
            announceTransaction(250_000L, "MB Bank", forceAnnounce = true)
        }
        btnSoundToggle.setOnClickListener {
            configStore.tingtingEnabled = !configStore.tingtingEnabled
            swTingTingAudio.isChecked = configStore.tingtingEnabled
            updateSoundButtonsState()
        }
        btnTtsToggle.setOnClickListener {
            configStore.ttsEnabled = !configStore.ttsEnabled
            swTtsVoice.isChecked = configStore.ttsEnabled
            updateSoundButtonsState()
        }

        // Worker
        btnSaveAndTestWorker.setOnClickListener {
            val url = edtWorkerUrl.text.toString().trim()
            val token = edtWorkerToken.text.toString().trim()
            val device = edtDeviceId.text.toString().trim()

            configStore.workerUrl = url
            configStore.workerToken = token
            if (device.isNotBlank()) configStore.deviceId = device

            txtWorkerResult.visibility = View.VISIBLE
            txtWorkerResult.text = "Đang kiểm tra kết nối tới Worker..."
            txtWorkerResult.setTextColor(getColor(R.color.color_brand_blue))

            WorkerTelegramClient.testWorkerConnection(url, token) { success, message ->
                runOnUiThread {
                    txtWorkerResult.text = message
                    if (success) {
                        txtWorkerResult.setTextColor(getColor(R.color.color_inflow_green))
                        Toast.makeText(this, "Kết nối Cloudflare Worker OK!", Toast.LENGTH_SHORT).show()
                    } else {
                        txtWorkerResult.setTextColor(getColor(R.color.color_danger))
                    }
                }
            }
        }

        // Pairing Button
        btnSubmitPairing.setOnClickListener {
            val code = edtPairingCode.text.toString().trim()
            if (code.length < 6) {
                Toast.makeText(this, "Vui lòng nhập đủ 6 chữ số ghép đôi", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Đã xác nhận mã ghép đôi!", Toast.LENGTH_SHORT).show()
            }
        }

        btnSenderCreatePairing.setOnClickListener {
            val randomPin = (100000..999999).random().toString()
            AlertDialog.Builder(this)
                .setTitle("Mã Ghép Đôi Thiết Bị (10 Phút)")
                .setMessage("Mã kết nối: $randomPin\n\nNhập mã này trên máy POS hoặc Receiver để hoàn tất ghép nối.")
                .setPositiveButton("Đã Sao Chép") { d, _ -> d.dismiss() }
                .show()
        }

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
            inboxRepository.clearAll()
            realTransactions.clear()
            renderTransactionsList()
            updatePosShiftTotal()
            Toast.makeText(this, "Đã xóa sạch lịch sử giao dịch", Toast.LENGTH_SHORT).show()
        }

        setupDemoBankButtons()
        setupDemoAmountChips()
        btnExecuteDemoTx.setOnClickListener { executeDemoTransaction() }
        btnDemoChimeOnly.setOnClickListener { audioPlayer.playRaw(useAlarmStream = configStore.useAlarmAudio) }
        btnDemoTtsOnly.setOnClickListener {
            val amount = edtDemoAmount.text.toString().toLongOrNull() ?: 250_000L
            val spoken = VietnameseCurrencySpeller.toSpokenWords(amount)
            Toast.makeText(this, "🔊 Đang đọc: Đã nhận $spoken từ $selectedDemoBank", Toast.LENGTH_SHORT).show()
            ttsPlayer.speakCreditPayment(amount, selectedDemoBank)
        }
        btnCleanDemoHistory.setOnClickListener {
            inboxRepository.clearAll()
            realTransactions.clear()
            renderTransactionsList()
            updatePosShiftTotal()
            Toast.makeText(this, "Đã xóa lịch sử thử nghiệm", Toast.LENGTH_SHORT).show()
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
        screenModeChooser.visibility = View.GONE

        // Configure tab label
        when (mode) {
            AppMode.POS -> {
                tabActiveMode.text = "🏪 THU NGÂN (POS)"
                txtModeBadge.text = "POS"
                txtSettingsCurrentMode.text = "🏪 POS THU NGÂN"
            }
            AppMode.SENDER -> {
                tabActiveMode.text = "📡 MÁY ĐỌC (SENDER)"
                txtModeBadge.text = "SENDER"
                txtSettingsCurrentMode.text = "📡 SENDER NGÂN HÀNG"
            }
            AppMode.RECEIVER -> {
                tabActiveMode.text = "📥 BÁO ÂM (RECEIVER)"
                txtModeBadge.text = "RECEIVER"
                txtSettingsCurrentMode.text = "📥 RECEIVER TỪ XA"
            }
            else -> {
                tabActiveMode.text = "🏪 THU NGÂN (POS)"
                txtModeBadge.text = "POS"
                txtSettingsCurrentMode.text = "🏪 POS THU NGÂN"
            }
        }

        showActiveModeScreen()
    }

    private fun showActiveModeScreen() {
        screenModeChooser.visibility = View.GONE
        screenSetup.visibility = View.GONE
        screenDemoLab.visibility = View.GONE

        // Hide all 3 mode screens first
        screenPos.visibility = View.GONE
        screenSender.visibility = View.GONE
        screenReceiver.visibility = View.GONE

        // Show only active mode screen
        when (currentMode) {
            AppMode.SENDER -> {
                screenSender.visibility = View.VISIBLE
                refreshSenderTelemetry()
                checkSystemPermissions()
            }
            AppMode.RECEIVER -> {
                screenReceiver.visibility = View.VISIBLE
            }
            else -> {
                screenPos.visibility = View.VISIBLE
            }
        }

        tabActiveMode.setBackgroundResource(R.drawable.bg_btn_primary)
        tabActiveMode.setTextColor(getColor(R.color.color_white))
        tabSetup.setBackgroundResource(R.drawable.bg_btn_secondary)
        tabSetup.setTextColor(getColor(R.color.color_text_secondary))
    }

    private fun showSettingsScreen() {
        screenModeChooser.visibility = View.GONE
        screenPos.visibility = View.GONE
        screenSender.visibility = View.GONE
        screenReceiver.visibility = View.GONE
        screenDemoLab.visibility = View.GONE
        screenSetup.visibility = View.VISIBLE

        tabActiveMode.setBackgroundResource(R.drawable.bg_btn_secondary)
        tabActiveMode.setTextColor(getColor(R.color.color_text_secondary))
        tabSetup.setBackgroundResource(R.drawable.bg_btn_primary)
        tabSetup.setTextColor(getColor(R.color.color_white))

        checkSystemPermissions()
    }

    private fun showDemoLabScreen() {
        screenModeChooser.visibility = View.GONE
        screenPos.visibility = View.GONE
        screenSender.visibility = View.GONE
        screenReceiver.visibility = View.GONE
        screenSetup.visibility = View.GONE
        screenDemoLab.visibility = View.VISIBLE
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

    private fun setupBankAppsWhitelist() {
        val allowed = dbHelper.getAllowedPackages()
        updateBankAppsCount(allowed.size)

        val switchMap = listOf(
            swAppVcb to ("com.VCB" to "Vietcombank"),
            swAppMb to ("com.mbmobile" to "MB Bank"),
            swAppTcb to ("vn.com.techcombank.bb.app" to "Techcombank"),
            swAppVpb to ("com.vpb.neo" to "VPBank"),
            swAppAcb to ("mobile.acb.com.vn" to "ACB"),
            swAppBidv to ("com.vnpay.bidv" to "BIDV"),
            swAppAgribank to ("com.vnpay.agribank" to "Agribank"),
            swAppTpb to ("com.tpb.mb.gprsandroid" to "TPBank"),
            swAppVietin to ("com.vietinbank.ipay" to "VietinBank"),
            swAppMomo to ("com.mservice.momopay" to "MoMo"),
            swAppZalopay to ("vn.com.vng.zalopay" to "ZaloPay")
        )

        for ((sw, pair) in switchMap) {
            val (pkg, name) = pair
            sw.isChecked = (pkg in allowed)
            sw.setOnCheckedChangeListener { _, isChecked ->
                dbHelper.setPackageAllowed(pkg, name, isChecked)
                updateBankAppsCount(dbHelper.getAllowedPackages().size)
            }
        }

        btnEnableAllBankApps.setOnClickListener {
            for ((sw, pair) in switchMap) {
                sw.isChecked = true
                dbHelper.setPackageAllowed(pair.first, pair.second, true)
            }
            updateBankAppsCount(dbHelper.getAllowedPackages().size)
            Toast.makeText(this, "Đã bật tất cả ngân hàng", Toast.LENGTH_SHORT).show()
        }

        btnDisableAllBankApps.setOnClickListener {
            for ((sw, pair) in switchMap) {
                sw.isChecked = false
                dbHelper.setPackageAllowed(pair.first, pair.second, false)
            }
            updateBankAppsCount(0)
            Toast.makeText(this, "Đã tắt tất cả", Toast.LENGTH_SHORT).show()
        }

        btnAddCustomPackage.setOnClickListener {
            val pkg = edtCustomPackage.text.toString().trim()
            if (pkg.isNotBlank()) {
                dbHelper.setPackageAllowed(pkg, "App Bank Tùy Chỉnh", true)
                edtCustomPackage.setText("")
                updateBankAppsCount(dbHelper.getAllowedPackages().size)
                Toast.makeText(this, "Đã thêm $pkg vào danh sách cho phép", Toast.LENGTH_SHORT).show()
            }
        }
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

            configStore.telegramBotToken = botToken
            configStore.telegramTargetUserId = targetUserId
            configStore.telegramGroupId = groupId ?: ""
            configStore.telegramTopicId = topicId ?: ""
            configStore.telegramEnabled = enabled

            val workerUrl = configStore.workerUrl
            if (workerUrl.isBlank()) {
                Toast.makeText(this, "Đã lưu cài đặt Telegram cục bộ (Worker URL chưa cấu hình)", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            txtTelegramResult.visibility = View.VISIBLE
            txtTelegramResult.text = "Đang đồng bộ cấu hình Telegram lên Worker..."
            txtTelegramResult.setTextColor(getColor(R.color.color_brand_blue))

            val payload = WorkerTelegramClient.TelegramConfigPayload(
                botToken = botToken,
                targetUserId = targetUserId,
                groupId = groupId,
                topicId = topicId,
                enabled = enabled
            )

            WorkerTelegramClient.saveTelegramConfigToWorker(
                workerUrl = workerUrl,
                token = configStore.workerToken,
                payload = payload
            ) { success, message ->
                runOnUiThread {
                    txtTelegramResult.text = message
                    txtTelegramResult.setTextColor(getColor(if (success) R.color.color_inflow_green else R.color.color_danger))
                }
            }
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

            WorkerTelegramClient.sendDirectTelegramTest(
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
        val formattedMsg = configStore.formatTelegramMessage(
            amount = "250.000 đ",
            bank = "MB Bank",
            memo = "BAN 12 TO PHO DAC BIET (TEST)",
            txId = "TX" + UUID.randomUUID().toString().take(8).uppercase(),
            time = sampleTime
        )

        txtTelegramResult.visibility = View.VISIBLE
        txtTelegramResult.text = "Đang gửi tin nhắn mẫu đến Telegram..."
        txtTelegramResult.setTextColor(getColor(R.color.color_brand_blue))

        WorkerTelegramClient.sendDirectTelegramTest(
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

        edtWorkerUrl.setText(configStore.workerUrl)
        edtWorkerToken.setText(configStore.workerToken)
        edtDeviceId.setText(configStore.deviceId)

        swTelegramEnabled.isChecked = configStore.telegramEnabled
        edtTelegramBotToken.setText(configStore.telegramBotToken)
        edtTelegramTargetUserId.setText(configStore.telegramTargetUserId)
        edtTelegramGroupId.setText(configStore.telegramGroupId)
        edtTelegramTopicId.setText(configStore.telegramTopicId)
    }

    private fun updateSoundButtonsState() {
        if (configStore.tingtingEnabled) {
            btnSoundToggle.text = getString(R.string.sound_on)
            btnSoundToggle.setTextColor(getColor(R.color.color_inflow_green))
        } else {
            btnSoundToggle.text = getString(R.string.sound_off)
            btnSoundToggle.setTextColor(getColor(R.color.color_danger))
        }

        if (configStore.ttsEnabled) {
            btnTtsToggle.text = getString(R.string.tts_on)
            btnTtsToggle.setTextColor(getColor(R.color.color_inflow_green))
        } else {
            btnTtsToggle.text = getString(R.string.tts_off)
            btnTtsToggle.setTextColor(getColor(R.color.color_danger))
        }
    }

    private fun refreshSenderTelemetry() {
        val outboxCount = outboxRepository.countByStatus(OutboxStatus.SENT)
        val pendingCount = outboxRepository.countByStatus(OutboxStatus.PENDING)
        txtSenderOutboxCount.text = "$outboxCount GD"
        txtSenderPendingCount.text = "$pendingCount GD"
    }

    private fun loadRealTransactionsFromDatabase() {
        val storedEvents = inboxRepository.getRecentEvents(100)
        realTransactions.clear()

        val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
        for (event in storedEvents) {
            val timeStr = timeFormat.format(Date(event.observedAt))
            val relativeStr = getRelativeTimeSpan(event.observedAt)
            realTransactions.add(
                UiTransaction(
                    id = event.eventId,
                    bank = event.bankLabel,
                    amount = event.amountMinor,
                    time = timeStr,
                    relative = relativeStr,
                    memo = event.memo ?: "Chuyển khoản thanh toán"
                )
            )
        }

        renderTransactionsList()
        updatePosShiftTotal()
    }

    private fun filterTransactions(query: String) {
        val q = query.trim().lowercase()
        if (q.isBlank()) {
            renderTransactionsList(realTransactions)
            return
        }

        val filtered = realTransactions.filter {
            it.bank.lowercase().contains(q) ||
            it.memo.lowercase().contains(q) ||
            it.amount.toString().contains(q) ||
            formatVnd(it.amount).contains(q)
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
        val totalAmount = realTransactions.sumOf { it.amount }
        val count = realTransactions.size
        val summaryStr = "${formatVnd(totalAmount)} ($count GD)"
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
        val now = System.currentTimeMillis()
        val eventId = "DEMO-" + UUID.randomUUID().toString().take(12)

        val inboxEvent = InboxEvent(
            recipientId = "POS-01",
            eventId = eventId,
            serverSequence = now,
            senderId = "DEMO-STATION",
            sourcePackage = "com.bank.demo",
            bankLabel = bank,
            amountMinor = amount,
            accountMasked = "9988",
            memo = memo,
            observedAt = now,
            acceptedAt = now,
            persistedAt = now
        )

        inboxRepository.persistEvent(inboxEvent)
        loadRealTransactionsFromDatabase()
        announceTransaction(amount, bank)

        if (overlayEnabled) {
            overlayController.showOrReplaceBanner(inboxEvent)
        }

        // Forward to Telegram if enabled
        if (configStore.telegramEnabled && configStore.telegramBotToken.isNotBlank()) {
            val timeStr = SimpleDateFormat("HH:mm:ss dd/MM/yyyy", Locale.getDefault()).format(Date(now))
            val msg = configStore.formatTelegramMessage(
                amount = formatVnd(amount),
                bank = bank,
                memo = memo,
                txId = eventId,
                time = timeStr
            )
            WorkerTelegramClient.sendDirectTelegramTest(
                botToken = configStore.telegramBotToken,
                targetChatId = configStore.telegramTargetUserId,
                topicId = configStore.telegramTopicId.takeIf { it.isNotBlank() },
                text = msg
            ) { _, _ -> }
        }

        Toast.makeText(this, "Đã tạo giao dịch thử nghiệm: +${formatVnd(amount)} từ $bank", Toast.LENGTH_SHORT).show()
    }

    private fun announceTransaction(amount: Long, bankLabel: String, forceAnnounce: Boolean = false) {
        val playChime = configStore.tingtingEnabled || forceAnnounce
        val playTts = configStore.ttsEnabled || forceAnnounce

        if (playChime) {
            audioPlayer.playRaw(useAlarmStream = configStore.useAlarmAudio)
        }
        if (playTts) {
            if (playChime) {
                mainHandler.postDelayed({
                    ttsPlayer.speakCreditPayment(amount, bankLabel)
                }, 450L)
            } else {
                ttsPlayer.speakCreditPayment(amount, bankLabel)
            }
        }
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
        return "${decimalFormat.format(amount)} đ"
    }

    private fun getRelativeTimeSpan(timestamp: Long): String {
        val diff = System.currentTimeMillis() - timestamp
        val seconds = diff / 1000
        val minutes = seconds / 60
        val hours = minutes / 60

        return when {
            seconds < 60 -> "Vừa xong"
            minutes < 60 -> "$minutes phút trước"
            hours < 24 -> "$hours giờ trước"
            else -> "Hôm nay"
        }
    }
}
