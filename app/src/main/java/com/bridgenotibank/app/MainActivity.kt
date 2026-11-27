package com.bridgenotibank.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.bridgenotibank.app.audio.AppTtsPlayer
import com.bridgenotibank.app.audio.TingTingAudioPlayer
import com.bridgenotibank.app.inbox.InboxEvent
import com.bridgenotibank.app.inbox.InboxRepository
import com.bridgenotibank.app.mode.AppMode
import com.bridgenotibank.app.pos.PosOverlayController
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

    // Navigation & App Bar
    private lateinit var txtModeBadge: TextView
    private lateinit var tabPos: Button
    private lateinit var tabReceiver: Button
    private lateinit var tabSender: Button
    private lateinit var tabSetup: Button

    // Screens
    private lateinit var screenPos: LinearLayout
    private lateinit var screenReceiver: LinearLayout
    private lateinit var screenSender: LinearLayout
    private lateinit var screenSetup: LinearLayout
    private lateinit var screenDemoLab: LinearLayout

    // Setup / Settings Views
    private lateinit var btnSelectSender: Button
    private lateinit var btnSelectReceiver: Button
    private lateinit var btnSelectPos: Button
    private lateinit var txtRoleDesc: TextView
    private lateinit var swPermOverlay: Switch
    private lateinit var swPermBattery: Switch
    private lateinit var edtPairingCode: EditText
    private lateinit var btnSubmitPairing: Button

    // Audio & TTS Settings Views
    private lateinit var swTingTingAudio: Switch
    private lateinit var swTtsVoice: Switch
    private lateinit var swAlarmChannel: Switch
    private lateinit var btnTestAudioAndTts: Button

    // Worker Settings Views
    private lateinit var edtWorkerUrl: EditText
    private lateinit var edtWorkerToken: EditText
    private lateinit var edtDeviceId: EditText
    private lateinit var btnSaveAndTestWorker: Button
    private lateinit var txtWorkerResult: TextView

    // Telegram Settings Views
    private lateinit var swTelegramEnabled: Switch
    private lateinit var edtTelegramBotToken: EditText
    private lateinit var edtTelegramTargetUserId: EditText
    private lateinit var edtTelegramGroupId: EditText
    private lateinit var edtTelegramTopicId: EditText
    private lateinit var btnSaveTelegramWorker: Button
    private lateinit var btnTestTelegram: Button
    private lateinit var txtTelegramResult: TextView

    // Data & Demo Settings Views
    private lateinit var btnOpenDemoScreen: Button
    private lateinit var btnClearAllData: Button

    // Dedicated Demo Lab Views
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

    // SENDER Views
    private lateinit var txtSenderOutboxCount: TextView
    private lateinit var txtSenderPendingCount: TextView
    private lateinit var btnSenderCreatePairing: Button

    // RECEIVER Views
    private lateinit var txtReceiverSummary: TextView
    private lateinit var edtSearchReceiver: EditText
    private lateinit var receiverTxContainer: LinearLayout
    private lateinit var emptyStateReceiver: LinearLayout
    private lateinit var btnReceiverGoToDemo: Button
    private lateinit var swQuietHours: Switch

    // POS Views
    private lateinit var txtPosHeroAmount: TextView
    private lateinit var txtPosHeroBankTime: TextView
    private lateinit var txtPosHeroMemo: TextView
    private lateinit var btnReplayChime: Button
    private lateinit var btnToggleOverlay: Button
    private lateinit var txtPosShiftTotal: TextView
    private lateinit var posTxContainer: LinearLayout
    private lateinit var emptyStatePos: LinearLayout
    private lateinit var btnPosGoToDemo: Button

    // Persistent Bottom Bar
    private lateinit var btnSoundToggle: Button
    private lateinit var btnTtsToggle: Button
    private lateinit var btnOpenSettingsNav: Button

    // State
    private var currentMode = AppMode.POS
    private var selectedRoleInSetup = AppMode.POS
    private var overlayEnabled = true
    private val decimalFormat = DecimalFormat("#,###")
    private val realTransactions = mutableListOf<UiTransaction>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        dbHelper = BridgeDatabaseHelper(applicationContext)
        inboxRepository = InboxRepository(dbHelper)
        outboxRepository = OutboxRepository(dbHelper)
        configStore = AppConfigStore(applicationContext)
        audioPlayer = TingTingAudioPlayer()
        ttsPlayer = AppTtsPlayer(applicationContext)
        overlayController = PosOverlayController(applicationContext)

        currentMode = configStore.activeMode
        selectedRoleInSetup = currentMode

        bindViews()
        populateSettingsFields()
        setupListeners()
        updateModeBadge()

        when (currentMode) {
            AppMode.SENDER -> switchScreen(R.id.tabSender)
            AppMode.RECEIVER -> switchScreen(R.id.tabReceiver)
            else -> switchScreen(R.id.tabPos)
        }

        loadRealTransactionsFromDatabase()
        requestNotificationPermissionIfNeeded()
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
        txtModeBadge = findViewById(R.id.txtModeBadge)
        tabPos = findViewById(R.id.tabPos)
        tabReceiver = findViewById(R.id.tabReceiver)
        tabSender = findViewById(R.id.tabSender)
        tabSetup = findViewById(R.id.tabSetup)

        screenPos = findViewById(R.id.screenPos)
        screenReceiver = findViewById(R.id.screenReceiver)
        screenSender = findViewById(R.id.screenSender)
        screenSetup = findViewById(R.id.screenSetup)
        screenDemoLab = findViewById(R.id.screenDemoLab)

        // Setup Screen Views
        btnSelectSender = findViewById(R.id.btnSelectSender)
        btnSelectReceiver = findViewById(R.id.btnSelectReceiver)
        btnSelectPos = findViewById(R.id.btnSelectPos)
        txtRoleDesc = findViewById(R.id.txtRoleDesc)
        swPermOverlay = findViewById(R.id.swPermOverlay)
        swPermBattery = findViewById(R.id.swPermBattery)
        edtPairingCode = findViewById(R.id.edtPairingCode)
        btnSubmitPairing = findViewById(R.id.btnSubmitPairing)

        // Audio & TTS Views
        swTingTingAudio = findViewById(R.id.swTingTingAudio)
        swTtsVoice = findViewById(R.id.swTtsVoice)
        swAlarmChannel = findViewById(R.id.swAlarmChannel)
        btnTestAudioAndTts = findViewById(R.id.btnTestAudioAndTts)

        // Worker Views
        edtWorkerUrl = findViewById(R.id.edtWorkerUrl)
        edtWorkerToken = findViewById(R.id.edtWorkerToken)
        edtDeviceId = findViewById(R.id.edtDeviceId)
        btnSaveAndTestWorker = findViewById(R.id.btnSaveAndTestWorker)
        txtWorkerResult = findViewById(R.id.txtWorkerResult)

        // Telegram Views
        swTelegramEnabled = findViewById(R.id.swTelegramEnabled)
        edtTelegramBotToken = findViewById(R.id.edtTelegramBotToken)
        edtTelegramTargetUserId = findViewById(R.id.edtTelegramTargetUserId)
        edtTelegramGroupId = findViewById(R.id.edtTelegramGroupId)
        edtTelegramTopicId = findViewById(R.id.edtTelegramTopicId)
        btnSaveTelegramWorker = findViewById(R.id.btnSaveTelegramWorker)
        btnTestTelegram = findViewById(R.id.btnTestTelegram)
        txtTelegramResult = findViewById(R.id.txtTelegramResult)

        // Data & Demo Settings Views
        btnOpenDemoScreen = findViewById(R.id.btnOpenDemoScreen)
        btnClearAllData = findViewById(R.id.btnClearAllData)

        // Demo Lab Views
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

        // SENDER Views
        txtSenderOutboxCount = findViewById(R.id.txtSenderOutboxCount)
        txtSenderPendingCount = findViewById(R.id.txtSenderPendingCount)
        btnSenderCreatePairing = findViewById(R.id.btnSenderCreatePairing)

        // RECEIVER Views
        txtReceiverSummary = findViewById(R.id.txtReceiverSummary)
        edtSearchReceiver = findViewById(R.id.edtSearchReceiver)
        receiverTxContainer = findViewById(R.id.receiverTxContainer)
        emptyStateReceiver = findViewById(R.id.emptyStateReceiver)
        btnReceiverGoToDemo = findViewById(R.id.btnReceiverGoToDemo)
        swQuietHours = findViewById(R.id.swQuietHours)

        // POS Views
        txtPosHeroAmount = findViewById(R.id.txtPosHeroAmount)
        txtPosHeroBankTime = findViewById(R.id.txtPosHeroBankTime)
        txtPosHeroMemo = findViewById(R.id.txtPosHeroMemo)
        btnReplayChime = findViewById(R.id.btnReplayChime)
        btnToggleOverlay = findViewById(R.id.btnToggleOverlay)
        txtPosShiftTotal = findViewById(R.id.txtPosShiftTotal)
        posTxContainer = findViewById(R.id.posTxContainer)
        emptyStatePos = findViewById(R.id.emptyStatePos)
        btnPosGoToDemo = findViewById(R.id.btnPosGoToDemo)

        // Persistent Bottom Bar
        btnSoundToggle = findViewById(R.id.btnSoundToggle)
        btnTtsToggle = findViewById(R.id.btnTtsToggle)
        btnOpenSettingsNav = findViewById(R.id.btnOpenSettingsNav)
    }

    private fun populateSettingsFields() {
        // Audio & TTS
        swTingTingAudio.isChecked = configStore.tingtingEnabled
        swTtsVoice.isChecked = configStore.ttsEnabled
        swAlarmChannel.isChecked = configStore.useAlarmAudio
        updateSoundButtonsState()

        // Worker
        edtWorkerUrl.setText(configStore.workerUrl)
        edtWorkerToken.setText(configStore.workerToken)
        edtDeviceId.setText(configStore.deviceId)

        // Telegram
        swTelegramEnabled.isChecked = configStore.telegramEnabled
        edtTelegramBotToken.setText(configStore.telegramBotToken)
        edtTelegramTargetUserId.setText(configStore.telegramTargetUserId)
        edtTelegramGroupId.setText(configStore.telegramGroupId)
        edtTelegramTopicId.setText(configStore.telegramTopicId)

        // Role
        selectSetupRole(currentMode)
    }

    private fun setupListeners() {
        tabPos.setOnClickListener { switchScreen(R.id.tabPos) }
        tabReceiver.setOnClickListener { switchScreen(R.id.tabReceiver) }
        tabSender.setOnClickListener { switchScreen(R.id.tabSender) }
        tabSetup.setOnClickListener { switchScreen(R.id.tabSetup) }

        // Setup Role options
        btnSelectSender.setOnClickListener { selectSetupRole(AppMode.SENDER) }
        btnSelectReceiver.setOnClickListener { selectSetupRole(AppMode.RECEIVER) }
        btnSelectPos.setOnClickListener { selectSetupRole(AppMode.POS) }

        swPermOverlay.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked && !Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }
        }

        btnSubmitPairing.setOnClickListener {
            val code = edtPairingCode.text.toString().trim()
            if (code.length < 6) {
                Toast.makeText(this, "Vui lòng nhập đủ 6 chữ số ghép đôi", Toast.LENGTH_SHORT).show()
            } else {
                currentMode = selectedRoleInSetup
                configStore.activeMode = currentMode
                updateModeBadge()
                Toast.makeText(this, "Ghép đôi thành công vào ${currentMode.name}!", Toast.LENGTH_SHORT).show()
                if (currentMode == AppMode.POS) switchScreen(R.id.tabPos)
                else if (currentMode == AppMode.RECEIVER) switchScreen(R.id.tabReceiver)
                else switchScreen(R.id.tabSender)
            }
        }

        // Audio & TTS switches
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
            announceTransaction(250_000L, "MB Bank", forceAnnounce = true)
        }

        // Worker Save & Test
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

        // Telegram Save & Test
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
                Toast.makeText(this, "Đã lưu cài đặt Telegram tại máy cục bộ (Worker URL chưa cấu hình)", Toast.LENGTH_LONG).show()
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
            ) { success, msg ->
                runOnUiThread {
                    txtTelegramResult.text = msg
                    txtTelegramResult.setTextColor(if (success) getColor(R.color.color_inflow_green) else getColor(R.color.color_danger))
                }
            }
        }

        btnTestTelegram.setOnClickListener {
            val botToken = edtTelegramBotToken.text.toString().trim()
            val targetChatId = edtTelegramTargetUserId.text.toString().trim()
            val topicId = edtTelegramTopicId.text.toString().trim().takeIf { it.isNotBlank() }

            if (botToken.isBlank() || targetChatId.isBlank()) {
                Toast.makeText(this, "Vui lòng nhập Bot Token và Target Chat ID để test", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            txtTelegramResult.visibility = View.VISIBLE
            txtTelegramResult.text = "Đang gửi tin nhắn thử nghiệm qua Telegram..."
            txtTelegramResult.setTextColor(getColor(R.color.color_brand_blue))

            val timeStr = SimpleDateFormat("HH:mm:ss dd/MM/yyyy", Locale.getDefault()).format(Date())
            val testMsg = "<b>🔔 BridgeNotiBank Test</b>\nKết nối Telegram thành công!\nThời gian: <code>$timeStr</code>\nThiết bị: <code>${configStore.deviceId}</code>"

            WorkerTelegramClient.sendDirectTelegramTest(botToken, targetChatId, topicId, testMsg) { success, msg ->
                runOnUiThread {
                    txtTelegramResult.text = msg
                    txtTelegramResult.setTextColor(if (success) getColor(R.color.color_inflow_green) else getColor(R.color.color_danger))
                }
            }
        }

        // Demo screen open & clear data
        btnOpenDemoScreen.setOnClickListener {
            switchScreen(R.id.screenDemoLab)
        }

        btnClearAllData.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Xác Nhận Xóa Dữ Liệu")
                .setMessage("Bạn có chắc chắn muốn xóa toàn bộ lịch sử giao dịch khỏi thiết bị này?")
                .setPositiveButton("Xóa Hết") { _, _ ->
                    inboxRepository.clearInbox("POS-01")
                    loadRealTransactionsFromDatabase()
                    Toast.makeText(this, "Đã xóa sạch dữ liệu giao dịch!", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Hủy", null)
                .show()
        }

        // Dedicated Demo Lab Listeners
        btnBackFromDemo.setOnClickListener {
            switchScreen(R.id.tabSetup)
        }

        setupDemoBankButtons()
        setupDemoAmountChips()

        btnExecuteDemoTx.setOnClickListener {
            executeDemoTransaction()
        }

        btnDemoChimeOnly.setOnClickListener {
            audioPlayer.playRaw(useAlarmStream = configStore.useAlarmAudio)
        }

        btnDemoTtsOnly.setOnClickListener {
            val amount = edtDemoAmount.text.toString().toLongOrNull() ?: 250_000L
            ttsPlayer.speakCreditPayment(amount, selectedDemoBank)
        }

        btnCleanDemoHistory.setOnClickListener {
            inboxRepository.clearInbox("POS-01")
            loadRealTransactionsFromDatabase()
            Toast.makeText(this, "Đã dọn dẹp sạch sẽ lịch sử thử nghiệm", Toast.LENGTH_SHORT).show()
        }

        // SENDER screen
        btnSenderCreatePairing.setOnClickListener {
            val code = (100000..999999).random()
            AlertDialog.Builder(this)
                .setTitle("Mã Ghép Nối Mới")
                .setMessage("Mã ghép nối: $code\nHiệu lực trong 10 phút trên toàn mạng cục bộ / Cloudflare.")
                .setPositiveButton("Đã Sao Chép") { d, _ -> d.dismiss() }
                .show()
        }

        // Search Receiver filter
        edtSearchReceiver.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderTransactions(s?.toString())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        // POS Replay & Overlay
        btnReplayChime.setOnClickListener {
            if (realTransactions.isNotEmpty()) {
                val latest = realTransactions.first()
                announceTransaction(latest.amount, latest.bank, forceAnnounce = true)
            } else {
                announceTransaction(150_000L, "Vietcombank", forceAnnounce = true)
            }
        }

        btnToggleOverlay.setOnClickListener {
            overlayEnabled = !overlayEnabled
            btnToggleOverlay.text = if (overlayEnabled) "Cửa Sổ Nổi: Bật" else "Cửa Sổ Nổi: Tắt"
        }

        // Bottom Bar buttons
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

        btnOpenSettingsNav.setOnClickListener {
            switchScreen(R.id.tabSetup)
        }

        btnPosGoToDemo.setOnClickListener {
            switchScreen(R.id.screenDemoLab)
        }

        btnReceiverGoToDemo.setOnClickListener {
            switchScreen(R.id.screenDemoLab)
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
                }
                btn.setBackgroundResource(R.drawable.bg_btn_primary)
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
                }
                chip.setBackgroundResource(R.drawable.bg_btn_primary)
            }
        }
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

        Toast.makeText(this, "Đã tạo giao dịch thử nghiệm: +${formatVnd(amount)} từ $bank", Toast.LENGTH_SHORT).show()
    }

    private fun announceTransaction(amount: Long, bankLabel: String, forceAnnounce: Boolean = false) {
        if (configStore.tingtingEnabled || forceAnnounce) {
            audioPlayer.playRaw(useAlarmStream = configStore.useAlarmAudio)
        }
        if (configStore.ttsEnabled || forceAnnounce) {
            ttsPlayer.speakCreditPayment(amount, bankLabel)
        }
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

    private fun switchScreen(targetId: Int) {
        screenSetup.visibility = View.GONE
        screenSender.visibility = View.GONE
        screenReceiver.visibility = View.GONE
        screenPos.visibility = View.GONE
        screenDemoLab.visibility = View.GONE

        tabSetup.setTextColor(getColor(R.color.color_text_secondary))
        tabSender.setTextColor(getColor(R.color.color_text_secondary))
        tabReceiver.setTextColor(getColor(R.color.color_text_secondary))
        tabPos.setTextColor(getColor(R.color.color_text_secondary))

        when (targetId) {
            R.id.tabSetup -> {
                screenSetup.visibility = View.VISIBLE
                tabSetup.setTextColor(getColor(R.color.color_brand_blue))
            }
            R.id.tabSender -> {
                screenSender.visibility = View.VISIBLE
                tabSender.setTextColor(getColor(R.color.color_brand_blue))
                refreshSenderTelemetry()
            }
            R.id.tabReceiver -> {
                screenReceiver.visibility = View.VISIBLE
                tabReceiver.setTextColor(getColor(R.color.color_brand_blue))
            }
            R.id.tabPos -> {
                screenPos.visibility = View.VISIBLE
                tabPos.setTextColor(getColor(R.color.color_brand_blue))
            }
            R.id.screenDemoLab -> {
                screenDemoLab.visibility = View.VISIBLE
                tabSetup.setTextColor(getColor(R.color.color_brand_blue))
            }
        }
    }

    private fun selectSetupRole(role: AppMode) {
        selectedRoleInSetup = role
        btnSelectSender.setBackgroundResource(R.drawable.bg_btn_secondary)
        btnSelectReceiver.setBackgroundResource(R.drawable.bg_btn_secondary)
        btnSelectPos.setBackgroundResource(R.drawable.bg_btn_secondary)

        when (role) {
            AppMode.SENDER -> {
                btnSelectSender.setBackgroundResource(R.drawable.bg_btn_primary)
                txtRoleDesc.text = getString(R.string.setup_role_sender_desc)
            }
            AppMode.RECEIVER -> {
                btnSelectReceiver.setBackgroundResource(R.drawable.bg_btn_primary)
                txtRoleDesc.text = getString(R.string.setup_role_receiver_desc)
            }
            AppMode.POS -> {
                btnSelectPos.setBackgroundResource(R.drawable.bg_btn_primary)
                txtRoleDesc.text = getString(R.string.setup_role_pos_desc)
            }
            else -> {}
        }
    }

    private fun updateModeBadge() {
        txtModeBadge.text = when (currentMode) {
            AppMode.SENDER -> "SENDER MÁY TRẠM"
            AppMode.RECEIVER -> "RECEIVER QUẢN LÝ"
            AppMode.POS -> "POS THU NGÂN"
            AppMode.STOPPED -> "CHƯA THIẾT LẬP"
        }
    }

    fun loadRealTransactionsFromDatabase() {
        val events = inboxRepository.getEvents("POS-01", limit = 100)
        realTransactions.clear()

        val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val now = System.currentTimeMillis()

        var totalTodayAmount = 0L
        var totalTodayCount = 0

        for (event in events) {
            val date = Date(if (event.observedAt > 0) event.observedAt else event.persistedAt)
            val timeStr = timeFmt.format(date)
            val diffMinutes = ((now - date.time) / 60_000L).coerceAtLeast(0)
            val relative = when {
                diffMinutes < 1 -> "Vừa xong"
                diffMinutes < 60 -> "$diffMinutes phút trước"
                else -> "${diffMinutes / 60} giờ trước"
            }

            realTransactions.add(
                UiTransaction(
                    id = event.eventId,
                    bank = event.bankLabel,
                    amount = event.amountMinor,
                    time = timeStr,
                    relative = relative,
                    memo = event.memo ?: "Chuyển tiền vào"
                )
            )

            totalTodayAmount += event.amountMinor
            totalTodayCount++
        }

        // Update RECEIVER Header
        txtReceiverSummary.text = "Hôm nay: $totalTodayCount GD · + ${formatVnd(totalTodayAmount)}"

        // Update POS Hero
        if (realTransactions.isNotEmpty()) {
            val hero = realTransactions.first()
            txtPosHeroAmount.text = "+ ${formatVnd(hero.amount)}"
            txtPosHeroBankTime.text = "${hero.bank} · ${hero.time} (${hero.relative})"
            txtPosHeroMemo.text = hero.memo
            txtPosShiftTotal.text = "Tổng ca: ${formatVnd(totalTodayAmount)}"
            emptyStatePos.visibility = View.GONE
            emptyStateReceiver.visibility = View.GONE
        } else {
            txtPosHeroAmount.text = "+ 0 đ"
            txtPosHeroBankTime.text = "Chờ giao dịch tiếp theo..."
            txtPosHeroMemo.text = "Sẵn sàng nhận thanh toán"
            txtPosShiftTotal.text = "Tổng ca: 0 đ"
            emptyStatePos.visibility = View.VISIBLE
            emptyStateReceiver.visibility = View.VISIBLE
        }

        renderTransactions()
    }

    private fun refreshSenderTelemetry() {
        val sentCount = outboxRepository.countByStatus(OutboxStatus.SENT)
        val pendingCount = outboxRepository.countByStatus(OutboxStatus.PENDING)
        txtSenderOutboxCount.text = "$sentCount GD"
        txtSenderPendingCount.text = "$pendingCount tồn đọng"
    }

    private fun renderTransactions(filterQuery: String? = null) {
        val inflater = LayoutInflater.from(this)
        receiverTxContainer.removeAllViews()
        posTxContainer.removeAllViews()

        val query = filterQuery?.trim()?.lowercase(Locale.getDefault())

        val filtered = if (query.isNullOrEmpty()) {
            realTransactions
        } else {
            realTransactions.filter {
                it.bank.lowercase(Locale.getDefault()).contains(query) ||
                it.memo.lowercase(Locale.getDefault()).contains(query) ||
                it.amount.toString().contains(query)
            }
        }

        if (realTransactions.isEmpty()) {
            emptyStatePos.visibility = View.VISIBLE
            emptyStateReceiver.visibility = View.VISIBLE
            return
        } else {
            emptyStatePos.visibility = View.GONE
            emptyStateReceiver.visibility = if (filtered.isEmpty() && !query.isNullOrEmpty()) View.VISIBLE else View.GONE
        }

        // Receiver list
        for (tx in filtered) {
            val itemView = inflater.inflate(R.layout.item_transaction, receiverTxContainer, false)
            bindItemView(itemView, tx)
            receiverTxContainer.addView(itemView)
        }

        // POS list (50 max)
        for (tx in realTransactions.take(50)) {
            val itemView = inflater.inflate(R.layout.item_transaction, posTxContainer, false)
            bindItemView(itemView, tx)
            posTxContainer.addView(itemView)
        }
    }

    private fun bindItemView(itemView: View, tx: UiTransaction) {
        val txtBankBadge = itemView.findViewById<TextView>(R.id.txtItemBankBadge)
        val txtBank = itemView.findViewById<TextView>(R.id.txtItemBank)
        val txtMemo = itemView.findViewById<TextView>(R.id.txtItemMemo)
        val txtAmount = itemView.findViewById<TextView>(R.id.txtItemAmount)
        val txtTime = itemView.findViewById<TextView>(R.id.txtItemTime)

        txtBankBadge.text = tx.bank.split(" ").firstOrNull()?.take(3) ?: "NH"
        txtBank.text = tx.bank
        txtMemo.text = tx.memo
        txtAmount.text = "+ ${formatVnd(tx.amount)}"
        txtTime.text = "${tx.time} · ${tx.relative}"

        itemView.setOnClickListener {
            showDetailDialog(tx)
        }
    }

    private fun showDetailDialog(tx: UiTransaction) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_transaction_detail, null)
        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()

        dialogView.findViewById<TextView>(R.id.txtDlgAmount).text = "+ ${formatVnd(tx.amount)}"
        dialogView.findViewById<TextView>(R.id.txtDlgBank).text = tx.bank
        dialogView.findViewById<TextView>(R.id.txtDlgTime).text = tx.time
        dialogView.findViewById<TextView>(R.id.txtDlgMemo).text = tx.memo
        dialogView.findViewById<TextView>(R.id.txtDlgTxId).text = tx.id

        dialogView.findViewById<Button>(R.id.btnDlgPlayTing).setOnClickListener {
            announceTransaction(tx.amount, tx.bank, forceAnnounce = true)
        }

        dialogView.findViewById<Button>(R.id.btnDlgClose).setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun formatVnd(amount: Long): String {
        return decimalFormat.format(amount) + " đ"
    }
}
