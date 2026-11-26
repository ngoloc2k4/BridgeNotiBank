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
import com.bridgenotibank.app.audio.TingTingAudioPlayer
import com.bridgenotibank.app.inbox.InboxEvent
import com.bridgenotibank.app.mode.AppMode
import com.bridgenotibank.app.pos.PosOverlayController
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

    private lateinit var audioPlayer: TingTingAudioPlayer
    private lateinit var overlayController: PosOverlayController

    // App Bar & Navigation Tabs
    private lateinit var txtModeBadge: TextView
    private lateinit var tabSetup: Button
    private lateinit var tabSender: Button
    private lateinit var tabReceiver: Button
    private lateinit var tabPos: Button

    // Screens
    private lateinit var screenSetup: LinearLayout
    private lateinit var screenSender: LinearLayout
    private lateinit var screenReceiver: LinearLayout
    private lateinit var screenPos: LinearLayout

    // Setup Screen Views
    private lateinit var btnSelectSender: Button
    private lateinit var btnSelectReceiver: Button
    private lateinit var btnSelectPos: Button
    private lateinit var txtRoleDesc: TextView
    private lateinit var swPermOverlay: Switch
    private lateinit var swPermBattery: Switch
    private lateinit var edtPairingCode: EditText
    private lateinit var btnSubmitPairing: Button

    // SENDER Views
    private lateinit var txtSenderOutboxCount: TextView
    private lateinit var txtSenderPendingCount: TextView
    private lateinit var btnSenderCreatePairing: Button

    // RECEIVER Views
    private lateinit var txtReceiverSummary: TextView
    private lateinit var edtSearchReceiver: EditText
    private lateinit var receiverTxContainer: LinearLayout
    private lateinit var swQuietHours: Switch

    // POS Views
    private lateinit var txtPosHeroAmount: TextView
    private lateinit var txtPosHeroBankTime: TextView
    private lateinit var txtPosHeroMemo: TextView
    private lateinit var btnReplayChime: Button
    private lateinit var btnToggleOverlay: Button
    private lateinit var txtPosShiftTotal: TextView
    private lateinit var posTxContainer: LinearLayout

    // Persistent Bottom Bar
    private lateinit var btnSoundToggle: Button
    private lateinit var btnTriggerTestTx: Button

    // State
    private var currentMode = AppMode.POS
    private var selectedRoleInSetup = AppMode.POS
    private var isMuted = false
    private var overlayEnabled = true
    private var outboxCount = 52
    private var todayTotalAmount = 15_650_000L
    private var todayTxCount = 45
    private var shiftTotal = 1_480_000L
    private val decimalFormat = DecimalFormat("#,###")

    private val transactions = mutableListOf(
        UiTransaction("FT24328901239", "MB Bank", 350_000L, "18:32:05", "Vừa xong", "BAN 12 TO PHO DAC BIET"),
        UiTransaction("VCB889210441", "Vietcombank", 120_000L, "18:15:20", "17 phút trước", "BAN 04 2 CA PHE SUA"),
        UiTransaction("TCB991823019", "Techcombank", 760_000L, "17:50:11", "42 phút trước", "HOA DON BAN 09"),
        UiTransaction("MB827391024", "MB Bank", 250_000L, "17:22:04", "1 giờ trước", "ORDER 102 COM GA")
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        audioPlayer = TingTingAudioPlayer()
        overlayController = PosOverlayController(applicationContext)

        bindViews()
        setupListeners()
        switchScreen(R.id.tabPos)
        renderTransactions()
        requestNotificationPermissionIfNeeded()
    }

    override fun onDestroy() {
        super.onDestroy()
        audioPlayer.stopAll()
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
        tabSetup = findViewById(R.id.tabSetup)
        tabSender = findViewById(R.id.tabSender)
        tabReceiver = findViewById(R.id.tabReceiver)
        tabPos = findViewById(R.id.tabPos)

        screenSetup = findViewById(R.id.screenSetup)
        screenSender = findViewById(R.id.screenSender)
        screenReceiver = findViewById(R.id.screenReceiver)
        screenPos = findViewById(R.id.screenPos)

        btnSelectSender = findViewById(R.id.btnSelectSender)
        btnSelectReceiver = findViewById(R.id.btnSelectReceiver)
        btnSelectPos = findViewById(R.id.btnSelectPos)
        txtRoleDesc = findViewById(R.id.txtRoleDesc)
        swPermOverlay = findViewById(R.id.swPermOverlay)
        swPermBattery = findViewById(R.id.swPermBattery)
        edtPairingCode = findViewById(R.id.edtPairingCode)
        btnSubmitPairing = findViewById(R.id.btnSubmitPairing)

        txtSenderOutboxCount = findViewById(R.id.txtSenderOutboxCount)
        txtSenderPendingCount = findViewById(R.id.txtSenderPendingCount)
        btnSenderCreatePairing = findViewById(R.id.btnSenderCreatePairing)

        txtReceiverSummary = findViewById(R.id.txtReceiverSummary)
        edtSearchReceiver = findViewById(R.id.edtSearchReceiver)
        receiverTxContainer = findViewById(R.id.receiverTxContainer)
        swQuietHours = findViewById(R.id.swQuietHours)

        txtPosHeroAmount = findViewById(R.id.txtPosHeroAmount)
        txtPosHeroBankTime = findViewById(R.id.txtPosHeroBankTime)
        txtPosHeroMemo = findViewById(R.id.txtPosHeroMemo)
        btnReplayChime = findViewById(R.id.btnReplayChime)
        btnToggleOverlay = findViewById(R.id.btnToggleOverlay)
        txtPosShiftTotal = findViewById(R.id.txtPosShiftTotal)
        posTxContainer = findViewById(R.id.posTxContainer)

        btnSoundToggle = findViewById(R.id.btnSoundToggle)
        btnTriggerTestTx = findViewById(R.id.btnTriggerTestTx)
    }

    private fun setupListeners() {
        tabSetup.setOnClickListener { switchScreen(R.id.tabSetup) }
        tabSender.setOnClickListener { switchScreen(R.id.tabSender) }
        tabReceiver.setOnClickListener { switchScreen(R.id.tabReceiver) }
        tabPos.setOnClickListener { switchScreen(R.id.tabPos) }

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
                updateModeBadge()
                Toast.makeText(this, "Ghép đôi thành công vào ${currentMode.name}!", Toast.LENGTH_SHORT).show()
                if (currentMode == AppMode.POS) switchScreen(R.id.tabPos)
                else if (currentMode == AppMode.RECEIVER) switchScreen(R.id.tabReceiver)
                else switchScreen(R.id.tabSender)
            }
        }

        btnSenderCreatePairing.setOnClickListener {
            val code = (100000..999999).random()
            AlertDialog.Builder(this)
                .setTitle("Mã Ghép Nối Mới")
                .setMessage("Mã ghép nối: $code\nHiệu lực trong 10 phút trên toàn mạng cục bộ / Cloudflare.")
                .setPositiveButton("Đã Sao Chép") { d, _ -> d.dismiss() }
                .show()
        }

        edtSearchReceiver.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                renderTransactions(s?.toString())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        btnReplayChime.setOnClickListener {
            playChimeIfEnabled()
        }

        btnToggleOverlay.setOnClickListener {
            overlayEnabled = !overlayEnabled
            btnToggleOverlay.text = if (overlayEnabled) "Cửa Sổ Nổi: Bật" else "Cửa Sổ Nổi: Tắt"
        }

        btnSoundToggle.setOnClickListener {
            isMuted = !isMuted
            if (isMuted) {
                btnSoundToggle.text = getString(R.string.sound_off)
                btnSoundToggle.setTextColor(getColor(R.color.color_danger))
            } else {
                btnSoundToggle.text = getString(R.string.sound_on)
                btnSoundToggle.setTextColor(getColor(R.color.color_inflow_green))
            }
        }

        btnTriggerTestTx.setOnClickListener {
            triggerSimulatedTransaction()
        }
    }

    private fun switchScreen(activeTabId: Int) {
        screenSetup.visibility = View.GONE
        screenSender.visibility = View.GONE
        screenReceiver.visibility = View.GONE
        screenPos.visibility = View.GONE

        tabSetup.setTextColor(getColor(R.color.color_text_secondary))
        tabSender.setTextColor(getColor(R.color.color_text_secondary))
        tabReceiver.setTextColor(getColor(R.color.color_text_secondary))
        tabPos.setTextColor(getColor(R.color.color_text_secondary))

        when (activeTabId) {
            R.id.tabSetup -> {
                screenSetup.visibility = View.VISIBLE
                tabSetup.setTextColor(getColor(R.color.color_brand_blue))
            }
            R.id.tabSender -> {
                screenSender.visibility = View.VISIBLE
                tabSender.setTextColor(getColor(R.color.color_brand_blue))
            }
            R.id.tabReceiver -> {
                screenReceiver.visibility = View.VISIBLE
                tabReceiver.setTextColor(getColor(R.color.color_brand_blue))
            }
            R.id.tabPos -> {
                screenPos.visibility = View.VISIBLE
                tabPos.setTextColor(getColor(R.color.color_brand_blue))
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

    private fun playChimeIfEnabled() {
        if (!isMuted) {
            audioPlayer.playRaw(useAlarmStream = true)
        }
    }

    private fun triggerSimulatedTransaction() {
        val sampleBanks = listOf("MB Bank", "Vietcombank", "Techcombank", "ACB")
        val sampleAmounts = listOf(80_000L, 150_000L, 280_000L, 350_000L, 450_000L, 850_000L, 1_200_000L)
        val sampleMemos = listOf(
            "BAN 05 2 PHO TAI LAN",
            "ORDER 49 COM TRUA VP",
            "BAN 02 CA PHE MUOI",
            "HOA DON BAN 11",
            "BAN 07 3 TRA SUA"
        )

        val bank = sampleBanks.random()
        val amount = sampleAmounts.random()
        val memo = sampleMemos.random()
        val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val id = "FT" + (1000000000L..9999999999L).random()

        val newTx = UiTransaction(id, bank, amount, timeStr, "Vừa xong", memo)
        transactions.add(0, newTx)

        // Update statistics
        outboxCount++
        shiftTotal += amount
        todayTotalAmount += amount
        todayTxCount++

        // Update SENDER UI
        txtSenderOutboxCount.text = "$outboxCount GD"

        // Update RECEIVER UI
        txtReceiverSummary.text = "Hôm nay: $todayTxCount GD · + ${formatVnd(todayTotalAmount)}"

        // Update POS UI
        txtPosHeroAmount.text = "+ ${formatVnd(amount)}"
        txtPosHeroBankTime.text = "$bank · $timeStr (Vừa xong)"
        txtPosHeroMemo.text = memo
        txtPosShiftTotal.text = "Tổng ca: ${formatVnd(shiftTotal)}"

        renderTransactions()
        playChimeIfEnabled()

        // Trigger Tier-1 Overlay if permitted
        if (overlayEnabled) {
            val now = System.currentTimeMillis()
            val inboxEvent = InboxEvent(
                recipientId = "POS-01",
                eventId = id,
                serverSequence = outboxCount.toLong(),
                senderId = "SENDER-01",
                sourcePackage = "com.bank.app",
                bankLabel = bank,
                amountMinor = amount,
                accountMasked = "9988",
                memo = memo,
                observedAt = now,
                acceptedAt = now,
                persistedAt = now
            )
            overlayController.showOrReplaceBanner(inboxEvent)
        }
    }

    private fun renderTransactions(filterQuery: String? = null) {
        val inflater = LayoutInflater.from(this)
        receiverTxContainer.removeAllViews()
        posTxContainer.removeAllViews()

        val query = filterQuery?.trim()?.lowercase(Locale.getDefault())

        val filtered = if (query.isNullOrEmpty()) {
            transactions
        } else {
            transactions.filter {
                it.bank.lowercase(Locale.getDefault()).contains(query) ||
                it.memo.lowercase(Locale.getDefault()).contains(query) ||
                it.amount.toString().contains(query)
            }
        }

        // Populate Receiver List
        for (tx in filtered) {
            val itemView = inflater.inflate(R.layout.item_transaction, receiverTxContainer, false)
            bindItemView(itemView, tx)
            receiverTxContainer.addView(itemView)
        }

        // Populate POS List (Up to 50 items)
        for (tx in transactions.take(50)) {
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
        txtTime.text = tx.relative

        itemView.setOnClickListener {
            showDetailDialog(tx)
        }
    }

    private fun showDetailDialog(tx: UiTransaction) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_transaction_detail, null)
        val txtAmount = dialogView.findViewById<TextView>(R.id.txtDialogAmount)
        val txtBankTime = dialogView.findViewById<TextView>(R.id.txtDialogBankTime)
        val txtMemo = dialogView.findViewById<TextView>(R.id.txtDialogMemo)
        val txtTxId = dialogView.findViewById<TextView>(R.id.txtDialogTxId)
        val btnClose = dialogView.findViewById<Button>(R.id.btnDialogClose)

        txtAmount.text = "+ ${formatVnd(tx.amount)}"
        txtBankTime.text = "${tx.bank} · ${tx.time}"
        txtMemo.text = tx.memo
        txtTxId.text = tx.id

        val dialog = AlertDialog.Builder(this)
            .setView(dialogView)
            .create()

        btnClose.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    private fun formatVnd(amount: Long): String {
        return decimalFormat.format(amount) + " đ"
    }
}
