package com.bridgenotibank.app.pos

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.bridgenotibank.app.AmountFormatter
import com.bridgenotibank.app.inbox.InboxEvent
import com.bridgenotibank.app.inbox.InboxRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Đợt 9: gắn view overlay an toàn. Trước đây shared view được gán
 * TRƯỚC addView trong runCatching: addView lỗi (quyền overlay bị thu
 * hồi giữa chừng, window token chết...) để lại view ma non-null không
 * gắn vào WindowManager — banner/bubble chết lặng vĩnh viễn vì các
 * lần sau đều tưởng view đã có. Nay [onAttached] (gán shared view)
 * chỉ chạy sau khi addView thành công; lỗi thì [onFailed] reset null
 * (+ fallback notification ở caller có event) để lần sau thử lại.
 */
object OverlayAttach {

    fun tryAttach(
        add: () -> Unit,
        onAttached: () -> Unit,
        onFailed: () -> Unit
    ): Boolean = try {
        add()
        onAttached()
        true
    } catch (e: Exception) {
        onFailed()
        false
    }
}

/**
 * 2-Tier POS Overlay Manager tailored for low-RAM Android 7+ (minSdk 24) terminals.
 * Ticket 15:
 * - Tier 1: Hot-replacing FLAG_NOT_FOCUSABLE Banner (no amount-based color coding, 10s auto-dismiss).
 * - Tier 2: Tap-to-open Floating Detail Card with "Đóng" and "Lịch sử 50 GD" view.
 * - Fallback: High-priority System Notification if overlay permission is missing.
 */
// Đợt 24: open để test cổng overlayEnabled của PosCoordinator.
open class PosOverlayController(
    rawContext: Context,
    private val inboxRepo: InboxRepository? = null
) {
    // Đợt 31: view/timer dùng chung ở companion sống theo process;
    // chỉ giữ applicationContext để không giữ service/activity đã hủy.
    private val context: Context = rawContext.applicationContext
    companion object {
        const val BANNER_TIMEOUT_MS: Long = 10_000L // 10s auto-dismiss
        const val AUTO_COLLAPSE_MS: Long = 5_000L // 5s auto-collapse popup to bubble

        /** notifId ổn định theo eventId: cùng giao dịch không nhân bản thông báo. */
        fun notificationIdForEvent(eventId: String): Int =
            10_000 + (eventId.hashCode() and 0x3FFFFFFF)
        private const val CHANNEL_ID = "pos_transaction_alerts_v3"
        private const val SILENT_CHANNEL_ID = "pos_transaction_alerts_silent"
        // Đợt 18: heads-up nhưng không tiếng, khi TingTing/TTS là nguồn tiếng.
        private const val HEADS_UP_SILENT_CHANNEL_ID = "pos_transaction_alerts_heads_up_silent"

        // Process-wide shared overlay state so MainActivity & NtfyReceiverService
        // can NEVER stack duplicate bubbles or popups on screen.
        private var sharedTier1View: View? = null
        private var sharedTier1Title: TextView? = null
        private var sharedTier1Subtitle: TextView? = null
        private var sharedTier2View: View? = null
        private var sharedMessengerBubbleView: View? = null
        private var sharedMessengerChatWindowView: View? = null
        private var sharedBubbleLayoutParams: WindowManager.LayoutParams? = null
        private var sharedChatWindowLayoutParams: WindowManager.LayoutParams? = null
        private var savedPopupX: Int? = null
        private var savedPopupY: Int? = null

        // Đợt 20: state đi kèm view dùng chung cũng phải dùng chung.
        // Trước đây mỗi controller (MainActivity + NtfyReceiverService)
        // giữ last*/activeEvent/isChatWindowExpanded riêng: controller
        // này hot-replace banner thì click listener của controller kia
        // mở chi tiết giao dịch cũ, popup hiện số tiền/memo của lần
        // trước. Timer cũng riêng từng instance nên removeCallbacks
        // không hủy được timer của controller kia — banner/popup bị
        // đóng sớm bởi timer cũ. Nay state + runnable timer ở companion
        // trên handler dùng chung để hủy chéo được.
        private val sharedMainHandler = Handler(Looper.getMainLooper())
        // Runnable timer dùng chung (postDelayed kèm token cần API 28,
        // minSdk 24): controller nào hẹn giờ thì nhận làm chủ timer,
        // controller kia removeCallbacks đúng runnable này là hủy được.
        private var timerOwner: PosOverlayController? = null
        private val sharedDismissTier1Runnable = Runnable {
            timerOwner?.removeTier1Banner()
        }
        private val sharedHideSnippetRunnable = Runnable {
            sharedMessengerBubbleView
                ?.findViewById<View>(com.bridgenotibank.app.R.id.bubbleSnippetCard)
                ?.visibility = View.GONE
        }
        private val sharedAutoCollapseRunnable = Runnable {
            timerOwner?.collapseMessengerChatWindow()
        }
        private var sharedLastAmountMinor: Long = 0L
        private var sharedLastBankLabel: String = "BridgeNotiBank"
        private var sharedLastMemo: String = "Chưa có giao dịch nào"
        private var sharedLastTxId: String = "---"
        private var sharedLastObservedAt: Long = 0L
        private var sharedLastReplayAudio: (() -> Unit)? = null
        private var sharedIsChatWindowExpanded: Boolean = false
        private var sharedActiveEvent: InboxEvent? = null
        // Đợt 24: tin mẫu DEMO phải mang nhãn trên bubble/popup/banner,
        // không hiện như tiền thật; state dùng chung như các last* khác.
        private var sharedLastIsDemo: Boolean = false
        // Đợt 31: nhãn đúng loại tin ([GIẢ LẬP]/[DEMO]/"") + số tiền đã
        // định dạng theo currency/scale của giao dịch, badge chưa xem,
        // và trạng thái hẹn tự đóng để thả tay hẹn lại được.
        private var sharedLastLabelPrefix: String = ""
        private var sharedLastFormattedAmount: String = ""
        private var sharedLastAccountMasked: String = ""
        private var sharedHasUnseenTx: Boolean = false
        private var sharedAutoCollapseArmed: Boolean = false
        private var sharedAutoCollapseMs: Long = 0L
        // Đợt 24: đếm tin im lặng cho thông báo tóm tắt gộp.
        private var sharedSilentCount: Int = 0
        private var sharedLastSilentMs: Long = 0L
    }

    private val mainHandler = sharedMainHandler
    private val windowManager = context.applicationContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val notificationManager = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private var tier1View: View?
        get() = sharedTier1View
        set(value) { sharedTier1View = value }
    private var tier1Title: TextView?
        get() = sharedTier1Title
        set(value) { sharedTier1Title = value }
    private var tier1Subtitle: TextView?
        get() = sharedTier1Subtitle
        set(value) { sharedTier1Subtitle = value }

    private var tier2View: View?
        get() = sharedTier2View
        set(value) { sharedTier2View = value }
    private var messengerBubbleView: View?
        get() = sharedMessengerBubbleView
        set(value) { sharedMessengerBubbleView = value }
    private var messengerChatWindowView: View?
        get() = sharedMessengerChatWindowView
        set(value) { sharedMessengerChatWindowView = value }
    private var bubbleLayoutParams: WindowManager.LayoutParams?
        get() = sharedBubbleLayoutParams
        set(value) { sharedBubbleLayoutParams = value }
    private var chatWindowLayoutParams: WindowManager.LayoutParams?
        get() = sharedChatWindowLayoutParams
        set(value) { sharedChatWindowLayoutParams = value }
    private var lastAmountMinor: Long
        get() = sharedLastAmountMinor
        set(value) { sharedLastAmountMinor = value }
    private var lastBankLabel: String
        get() = sharedLastBankLabel
        set(value) { sharedLastBankLabel = value }
    private var lastMemo: String
        get() = sharedLastMemo
        set(value) { sharedLastMemo = value }
    private var lastTxId: String
        get() = sharedLastTxId
        set(value) { sharedLastTxId = value }
    private var lastObservedAt: Long
        get() = sharedLastObservedAt
        set(value) { sharedLastObservedAt = value }
    private var lastReplayAudio: (() -> Unit)?
        get() = sharedLastReplayAudio
        set(value) { sharedLastReplayAudio = value }
    private var isChatWindowExpanded: Boolean
        get() = sharedIsChatWindowExpanded
        set(value) { sharedIsChatWindowExpanded = value }
    private var lastIsDemo: Boolean
        get() = sharedLastIsDemo
        set(value) { sharedLastIsDemo = value }
    private var lastLabelPrefix: String
        get() = sharedLastLabelPrefix
        set(value) { sharedLastLabelPrefix = value }
    private var lastFormattedAmount: String
        get() = sharedLastFormattedAmount
        set(value) { sharedLastFormattedAmount = value }
    private var lastAccountMasked: String
        get() = sharedLastAccountMasked
        set(value) { sharedLastAccountMasked = value }
    private var hasUnseenTx: Boolean
        get() = sharedHasUnseenTx
        set(value) { sharedHasUnseenTx = value }
    private val hideSnippetRunnable = sharedHideSnippetRunnable
    private val autoCollapseRunnable = sharedAutoCollapseRunnable

    private fun claimTimers() {
        timerOwner = this
    }
    private var activeEvent: InboxEvent?
        get() = sharedActiveEvent
        set(value) { sharedActiveEvent = value }

    private val dismissTier1Runnable = sharedDismissTier1Runnable

    init {
        createNotificationChannel()
    }

    open fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    open fun showOrReplaceBanner(event: InboxEvent) {
        if (!canDrawOverlays()) {
            // Coordinator đã post notification + chuông rồi; đây chỉ là
            // bản cập nhật cùng notifId, không kêu lại.
            postFallbackNotification(event, headsUpSilent = true)
            return
        }

        mainHandler.post {
            // Never stack a second Tier-1 banner if the Messenger bubble/popup is already active
            if (messengerBubbleView != null || messengerChatWindowView != null) {
                showNewTransactionPopup(event, lastReplayAudio)
                return@post
            }
            activeEvent = event
            val formatted = AmountFormatter.formatCredit(
                event.amountMinor.toString(),
                event.currency,
                event.scale
            )
            // Đợt 24: banner tin mẫu mang nhãn [DEMO] như lịch sử.
            val demoPrefix = demoLabelPrefix(event)
            val titleText = "$demoPrefix${event.bankLabel}  $formatted"
            val subText = "#${event.serverSequence} • ${event.accountMasked} • Chạm để xem chi tiết"

            mainHandler.removeCallbacks(dismissTier1Runnable)

            // Đợt 9: view ma (non-null nhưng không gắn) tự lành: bỏ qua,
            // tạo banner mới thay vì hot-replace vào view không hiện.
            if (tier1View != null && tier1View?.parent == null) {
                tier1View = null
                tier1Title = null
                tier1Subtitle = null
            }
            val existing = tier1View
            if (existing != null) {
                // Hot-replace content in place without creating new window
                tier1Title?.text = titleText
                tier1Subtitle?.text = subText
                claimTimers()
                mainHandler.postDelayed(dismissTier1Runnable, BANNER_TIMEOUT_MS)
                return@post
            }

            // Create Tier-1 Banner (neutral dark slate background, no amount-based color coding)
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                // Đợt 31: bo góc + viền nhẹ, không còn thanh vuông sát mép.
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.parseColor("#1E293B"))
                    cornerRadius = dp(16).toFloat()
                    setStroke(dp(1), Color.parseColor("#334155"))
                }
                val padH = dp(16)
                val padV = dp(12)
                setPadding(padH, padV, padH, padV)
                elevation = dp(6).toFloat()
            }

            val titleView = TextView(context).apply {
                text = titleText
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setTypeface(typeface, Typeface.BOLD)
                // Đợt 31: tên ngân hàng dài không đẩy banner cao vô hạn.
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            val subtitleView = TextView(context).apply {
                text = subText
                setTextColor(Color.parseColor("#CBD5E1"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }

            container.addView(titleView)
            container.addView(subtitleView)
            container.setOnClickListener {
                mainHandler.removeCallbacks(dismissTier1Runnable)
                removeTier1Banner()
                activeEvent?.let { ev -> showTier2DetailCard(ev) }
            }

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                // Đợt 31: chừa lề hai bên + dưới thanh trạng thái.
                width = (context.resources.displayMetrics.widthPixels - dp(24))
                    .coerceAtLeast(dp(200))
                y = dp(36)
            }

            OverlayAttach.tryAttach(
                add = { windowManager.addView(container, params) },
                onAttached = {
                    tier1Title = titleView
                    tier1Subtitle = subtitleView
                    tier1View = container
                    claimTimers()
                    mainHandler.postDelayed(dismissTier1Runnable, BANNER_TIMEOUT_MS)
                },
                onFailed = {
                    tier1View = null
                    tier1Title = null
                    tier1Subtitle = null
                    postFallbackNotification(event, headsUpSilent = true)
                }
            )
        }
    }

    fun removeTier1Banner() {
        mainHandler.post {
            mainHandler.removeCallbacks(dismissTier1Runnable)
            tier1View?.let { view ->
                runCatching { windowManager.removeView(view) }
            }
            tier1View = null
            tier1Title = null
            tier1Subtitle = null
        }
    }

    fun showTier2DetailCard(event: InboxEvent) {
        if (!canDrawOverlays()) {
            postFallbackNotification(event)
            return
        }

        mainHandler.post {
            // Gỡ đồng bộ ngay trong runnable này: removeTier2DetailCard() post
            // thêm runnable sẽ chạy SAU khi card mới được add và tự đóng nó.
            removeTier2DetailCardInternal()

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#0F172A")) // Dark Slate 900
                val pad = dp(16)
                setPadding(pad, pad, pad, pad)
                elevation = dp(12).toFloat()
            }

            val formatted = AmountFormatter.formatCredit(
                event.amountMinor.toString(),
                event.currency,
                event.scale
            )
            val sdf = SimpleDateFormat("HH:mm:ss dd/MM/yyyy", Locale.getDefault())
            val dateStr = sdf.format(Date(event.observedAt))

            val tvHeader = TextView(context).apply {
                // Đợt 27: tier-2 cũng mang nhãn mẫu/giả lập như banner.
                text = "${demoLabelPrefix(event)}Chi Tiết Giao Dịch #${event.serverSequence}"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTypeface(typeface, Typeface.BOLD)
            }
            val tvAmount = TextView(context).apply {
                text = "${demoLabelPrefix(event)}$formatted"
                setTextColor(Color.parseColor("#38BDF8")) // Light Blue accent
                setTextSize(
                    TypedValue.COMPLEX_UNIT_SP,
                    PopupDisplayPolicy.amountTextSizeSp(text.toString())
                )
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                setPadding(0, dp(6), 0, dp(6))
            }
            val tvBank = TextView(context).apply {
                text = "Ngân hàng: ${demoLabelPrefix(event)}${event.bankLabel}"
                setTextColor(Color.parseColor("#E2E8F0"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            }
            val tvAccount = TextView(context).apply {
                text = "Tài khoản: ${event.accountMasked}"
                setTextColor(Color.parseColor("#E2E8F0"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            }
            val tvTime = TextView(context).apply {
                text = "Thời gian: $dateStr"
                setTextColor(Color.parseColor("#94A3B8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            }
            val tvMemo = TextView(context).apply {
                text = if (!event.memo.isNullOrBlank()) "Nội dung: ${event.memo}" else "Nội dung: (trống)"
                setTextColor(Color.parseColor("#CBD5E1"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                // Đợt 31: nội dung rất dài không đẩy nút Đóng ra khỏi màn hình.
                maxLines = 6
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(0, dp(4), 0, dp(10))
            }

            val buttonRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            val btnHistory = Button(context).apply {
                text = "Lịch sử 50 GD"
                setBackgroundColor(Color.parseColor("#334155"))
                setTextColor(Color.WHITE)
                setOnClickListener {
                    showHistoryList(event.recipientId)
                }
            }

            val btnClose = Button(context).apply {
                text = "Đóng"
                setBackgroundColor(Color.parseColor("#475569"))
                setTextColor(Color.WHITE)
                setOnClickListener {
                    removeTier2DetailCard()
                }
            }

            val p = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(4), 0, dp(4), 0)
            }
            buttonRow.addView(btnHistory, p)
            buttonRow.addView(btnClose, p)

            card.addView(tvHeader)
            card.addView(tvAmount)
            card.addView(tvBank)
            card.addView(tvAccount)
            card.addView(tvTime)
            card.addView(tvMemo)
            card.addView(buttonRow)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
                val screenW = context.resources.displayMetrics.widthPixels
                width = (screenW * 0.90).toInt().coerceAtMost(dp(420))
            }

            OverlayAttach.tryAttach(
                add = { windowManager.addView(card, params) },
                onAttached = { tier2View = card },
                onFailed = {
                    tier2View = null
                    postFallbackNotification(event)
                }
            )
        }
    }

    fun removeTier2DetailCard() {
        mainHandler.post { removeTier2DetailCardInternal() }
    }

    /** Chỉ gọi trên main thread. */
    private fun removeTier2DetailCardInternal() {
        tier2View?.let { view ->
            runCatching { windowManager.removeView(view) }
        }
        tier2View = null
    }

    /**
     * Shows a Facebook Messenger-style floating circular Chat Head ("Bong bóng nổi")
     * with snap-to-edge dragging, unread badge indicator, snippet toast preview,
     * and expandable floating chat window.
     */
    private fun syncFromLatestRealEvent() {
        // Đợt 24: chỉ đồng bộ tin THẬT mới nhất. Trước đây lấy tin mới
        // nhất bất kể demo: gửi thử xong bubble hiện số tiền mẫu như
        // tiền thật và che mất giao dịch thật trước đó.
        val latest = runCatching {
            inboxRepo?.getRecentEvents(20, realOnly = true)?.firstOrNull()
        }.getOrNull() ?: return
        lastAmountMinor = latest.amountMinor
        lastBankLabel = latest.bankLabel
        lastMemo = latest.memo?.takeIf { it.isNotBlank() } ?: "Chuyển khoản thanh toán"
        lastTxId = latest.eventId
        lastObservedAt = latest.observedAt
        lastIsDemo = false
        lastLabelPrefix = ""
        lastAccountMasked = latest.accountMasked
        lastFormattedAmount = AmountFormatter.formatCredit(
            latest.amountMinor.toString(), latest.currency, latest.scale
        )
    }

    /** Đợt 27: hủy thông báo của một sự kiện (dọn giả lập khỏi khay). */
    fun cancelNotificationForEvent(eventId: String) {
        runCatching { notificationManager.cancel(notificationIdForEvent(eventId)) }
    }

    /** Đợt 27: đưa trạng thái bubble về giao dịch thật mới nhất. */
    fun resetToLatestRealEvent() {
        syncFromLatestRealEvent()
    }

    /** Tin mẫu/giả lập: mọi dấu hiệu không phải dữ liệu thật (đợt 27). */
    private fun isDemoEvent(event: InboxEvent): Boolean =
        com.bridgenotibank.app.inbox.TestEventPolicy.isTestRow(
            event.eventId, event.senderId, event.sourcePackage
        )

    /** Nhãn bề mặt: giả lập ghi [GIẢ LẬP], mẫu cũ ghi [DEMO], thật không nhãn. */
    private fun demoLabelPrefix(event: InboxEvent): String =
        PopupDisplayPolicy.labelPrefix(
            isSimulation = com.bridgenotibank.app.sim.SimulationPolicy.isSimulationEvent(
                event.eventId, event.senderId, event.sourcePackage
            ),
            isTest = isDemoEvent(event)
        )

    fun showNewTransactionPopup(
        event: InboxEvent,
        onReplayAudio: (() -> Unit)? = null
    ) {
        // Đợt 31: giao dịch mới không xếp chồng lên banner/thẻ chi
        // tiết cũ; thiếu quyền overlay thì cập nhật thông báo thường
        // (cùng notifId, không kêu lại) thay vì mất lặng.
        removeTier1Banner()
        removeTier2DetailCard()
        if (!canDrawOverlays()) {
            postFallbackNotification(event, headsUpSilent = true)
            return
        }
        showMessengerChatHead(
            amountMinor = event.amountMinor,
            bankLabel = event.bankLabel,
            memo = event.memo?.takeIf { it.isNotBlank() } ?: "Chuyển khoản thanh toán",
            txId = event.eventId,
            observedAt = event.observedAt,
            autoExpand = true,
            autoCollapseMs = AUTO_COLLAPSE_MS,
            onReplayAudio = onReplayAudio,
            isDemo = isDemoEvent(event),
            labelPrefix = demoLabelPrefix(event),
            formattedAmount = AmountFormatter.formatCredit(
                event.amountMinor.toString(), event.currency, event.scale
            ),
            accountMasked = event.accountMasked,
            isNewTransaction = true,
            fallbackEvent = event
        )
    }

    fun showMessengerChatHead(
        amountMinor: Long = 0L,
        bankLabel: String = lastBankLabel,
        memo: String = lastMemo,
        txId: String = lastTxId,
        observedAt: Long = lastObservedAt,
        autoExpand: Boolean = false,
        autoCollapseMs: Long = 0L,
        isDemo: Boolean = false,
        labelPrefix: String = if (isDemo) "[DEMO] " else "",
        formattedAmount: String? = null,
        accountMasked: String = "",
        // Đợt 31: chỉ giao dịch vừa tới mới hiện snippet/badge; hiện
        // bubble thụ động (rời app, mở tay) không báo lại tiền cũ.
        isNewTransaction: Boolean = false,
        fallbackEvent: InboxEvent? = null,
        // onReplayAudio ở cuối để trailing lambda ở caller cũ còn đúng.
        onReplayAudio: (() -> Unit)? = null
    ) {
        if (!canDrawOverlays()) return

        if (amountMinor <= 0L) {
            syncFromLatestRealEvent()
        } else {
            lastAmountMinor = amountMinor
            lastBankLabel = bankLabel
            lastMemo = memo
            lastTxId = txId
            lastIsDemo = isDemo
            lastLabelPrefix = labelPrefix
            lastAccountMasked = accountMasked
            lastFormattedAmount = formattedAmount
                ?: "+${com.bridgenotibank.app.util.CurrencyUtils.formatVnd(amountMinor)}"
            if (observedAt > 0L) lastObservedAt = observedAt
        }
        if (isNewTransaction) hasUnseenTx = true
        if (onReplayAudio != null) {
            lastReplayAudio = onReplayAudio
        }

        mainHandler.post {
            ensureMessengerBubbleView()
            // Đợt 24: xoay màn hình xong bubble có thể nằm ngoài mép
            // mới; kẹp lại trong màn hình mỗi lần hiện.
            clampBubbleIntoScreen()

            // Đợt 31: badge chỉ khi có giao dịch chưa xem; snippet chỉ
            // cho giao dịch vừa tới, không hiện lại tiền cũ khi rời app.
            messengerBubbleView?.let { root ->
                val badge = root.findViewById<TextView>(com.bridgenotibank.app.R.id.txtBubbleBadge)
                badge?.visibility = if (
                    PopupDisplayPolicy.shouldShowBadge(hasUnseenTx, isChatWindowExpanded)
                ) View.VISIBLE else View.GONE
                badge?.text = "₫"

                val snippetCard = root.findViewById<View>(com.bridgenotibank.app.R.id.bubbleSnippetCard)
                val txtAmount = root.findViewById<TextView>(com.bridgenotibank.app.R.id.txtSnippetAmount)
                val txtBankMemo = root.findViewById<TextView>(com.bridgenotibank.app.R.id.txtSnippetBankMemo)

                if (PopupDisplayPolicy.shouldShowSnippet(isNewTransaction, lastAmountMinor)) {
                    txtAmount?.text = "$lastLabelPrefix$lastFormattedAmount"
                    txtBankMemo?.text = "$lastLabelPrefix$lastBankLabel • ${if (lastMemo.isNotBlank()) lastMemo else "Nhận tiền"}"
                    snippetCard?.visibility = View.VISIBLE
                    mainHandler.removeCallbacks(hideSnippetRunnable)
                    claimTimers()
                    mainHandler.postDelayed(hideSnippetRunnable, AUTO_COLLAPSE_MS)
                } else {
                    snippetCard?.visibility = View.GONE
                    mainHandler.removeCallbacks(hideSnippetRunnable)
                }
            }

            if (autoExpand || isChatWindowExpanded) {
                expandMessengerChatWindow(
                    amountMinor = lastAmountMinor,
                    bankLabel = lastBankLabel,
                    memo = lastMemo,
                    txId = lastTxId,
                    observedAt = lastObservedAt,
                    autoCollapseMs = autoCollapseMs,
                    onReplayAudio = lastReplayAudio,
                    fallbackEvent = fallbackEvent
                )
            }
        }
    }

    private fun ensureMessengerBubbleView() {
        // Đợt 9: view ma không gắn thì bỏ, tạo lại.
        if (messengerBubbleView != null && messengerBubbleView?.parent == null) {
            messengerBubbleView = null
            bubbleLayoutParams = null
        }
        if (messengerBubbleView != null) return

        val inflater = LayoutInflater.from(context)
        val root = inflater.inflate(com.bridgenotibank.app.R.layout.layout_messenger_bubble, null)
        val chatHead = root.findViewById<View>(com.bridgenotibank.app.R.id.chatHeadContainer)
        val snippetCard = root.findViewById<View>(com.bridgenotibank.app.R.id.bubbleSnippetCard)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(16)
            y = dp(160)
        }
        setupBubbleTouchListener(root, chatHead)

        snippetCard?.setOnClickListener {
            toggleMessengerChatWindow()
        }

        root.findViewById<View>(com.bridgenotibank.app.R.id.btnDismissBubble)?.setOnClickListener {
            removeMessengerOverlay()
        }

        OverlayAttach.tryAttach(
            add = { windowManager.addView(root, params) },
            onAttached = {
                bubbleLayoutParams = params
                messengerBubbleView = root
            },
            onFailed = {
                messengerBubbleView = null
                bubbleLayoutParams = null
            }
        )
    }

    private fun setupBubbleTouchListener(bubbleRoot: View, chatHead: View) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        chatHead.setOnTouchListener { _, event ->
            val params = bubbleLayoutParams ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - initialTouchX
                    val dy = event.rawY - initialTouchY
                    // Đợt 31: ngưỡng kéo theo touch slop hệ thống,
                    // 10px cứng trên màn mật độ cao biến chạm thành kéo.
                    val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
                    if (Math.hypot(dx.toDouble(), dy.toDouble()) > slop) {
                        isDragging = true
                    }
                    // Đợt 24: kẹp trong màn hình, không kéo mất bubble
                    // ra ngoài mép không chạm lại được.
                    val metrics = context.resources.displayMetrics
                    params.x = OverlayClampPolicy.clamp(
                        (initialX + dx).toInt(), metrics.widthPixels - dp(64)
                    )
                    params.y = OverlayClampPolicy.clamp(
                        (initialY + dy).toInt(), metrics.heightPixels - dp(64)
                    )
                    runCatching { windowManager.updateViewLayout(bubbleRoot, params) }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    // Đợt 24: hệ thống hủy cử chỉ (cuộc gọi, vuốt hệ
                    // thống) — snap như thả tay nhưng không mở popup.
                    if (isDragging) {
                        val screenWidth = context.resources.displayMetrics.widthPixels
                        val snapLeft = dp(8)
                        val snapRight = screenWidth - dp(74)
                        val centerX = params.x + dp(30)
                        params.x = if (centerX < screenWidth / 2) snapLeft else snapRight
                        runCatching { windowManager.updateViewLayout(bubbleRoot, params) }
                    }
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = event.rawX - initialTouchX
                    val dy = event.rawY - initialTouchY
                    val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
                    if (!isDragging || Math.hypot(dx.toDouble(), dy.toDouble()) < slop) {
                        toggleMessengerChatWindow()
                    } else {
                        val screenWidth = context.resources.displayMetrics.widthPixels
                        val snapLeft = dp(8)
                        val snapRight = screenWidth - dp(74)
                        val centerX = params.x + dp(30)
                        params.x = if (centerX < screenWidth / 2) snapLeft else snapRight
                        runCatching { windowManager.updateViewLayout(bubbleRoot, params) }
                    }
                    true
                }
                else -> false
            }
        }
    }

    /** Đợt 24: kẹp bubble đang hiện vào trong màn hình hiện tại. */
    private fun clampBubbleIntoScreen() {
        val root = messengerBubbleView ?: return
        val params = bubbleLayoutParams ?: return
        val metrics = context.resources.displayMetrics
        val clampedX = OverlayClampPolicy.clamp(params.x, metrics.widthPixels - dp(64))
        val clampedY = OverlayClampPolicy.clamp(params.y, metrics.heightPixels - dp(64))
        if (clampedX != params.x || clampedY != params.y) {
            params.x = clampedX
            params.y = clampedY
            runCatching { windowManager.updateViewLayout(root, params) }
        }
    }

    fun toggleMessengerChatWindow() {
        if (isChatWindowExpanded) {
            collapseMessengerChatWindow()
        } else {
            // Đợt 31: chạm bubble/snippet mở đúng giao dịch đang hiện;
            // chỉ đồng bộ giao dịch thật mới nhất khi chưa có gì hiện.
            // Trước đây luôn đồng bộ lại nên snippet [GIẢ LẬP] chạm vào
            // lại mở giao dịch thật cũ khác hẳn.
            if (lastAmountMinor <= 0L) syncFromLatestRealEvent()
            expandMessengerChatWindow(
                lastAmountMinor,
                lastBankLabel,
                lastMemo,
                lastTxId,
                lastObservedAt,
                0L,
                lastReplayAudio
            )
        }
    }

    fun expandMessengerChatWindow(
        amountMinor: Long = lastAmountMinor,
        bankLabel: String = lastBankLabel,
        memo: String = lastMemo,
        txId: String = lastTxId,
        observedAt: Long = lastObservedAt,
        autoCollapseMs: Long = 0L,
        onReplayAudio: (() -> Unit)? = null,
        fallbackEvent: InboxEvent? = null
    ) {
        if (!canDrawOverlays()) {
            // Đợt 31: quyền overlay mất giữa chừng thì thông báo
            // thường thay popup, không mất lặng.
            fallbackEvent?.let { postFallbackNotification(it, headsUpSilent = true) }
            return
        }
        if (onReplayAudio != null) {
            lastReplayAudio = onReplayAudio
        }

        mainHandler.post {
            mainHandler.removeCallbacks(autoCollapseRunnable)
            ensureMessengerBubbleView()
            messengerBubbleView?.findViewById<View>(com.bridgenotibank.app.R.id.txtBubbleBadge)?.visibility = View.GONE
            messengerBubbleView?.findViewById<View>(com.bridgenotibank.app.R.id.bubbleSnippetCard)?.visibility = View.GONE

            // Đợt 9: view ma không gắn thì bỏ, tạo lại.
            if (messengerChatWindowView != null && messengerChatWindowView?.parent == null) {
                messengerChatWindowView = null
                chatWindowLayoutParams = null
            }
            if (messengerChatWindowView == null) {
                val inflater = LayoutInflater.from(context)
                val windowRoot = inflater.inflate(com.bridgenotibank.app.R.layout.layout_messenger_chat_window, null)

                val screenW = context.resources.displayMetrics.widthPixels
                val popupWidth = PopupDisplayPolicy.popupWidthPx(screenW, dp(340), dp(12))
                val defaultX = ((screenW - popupWidth) / 2).coerceAtLeast(dp(12))
                val defaultY = dp(80)
                val params = WindowManager.LayoutParams(
                    popupWidth,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    overlayWindowType(),
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    // Đợt 24: tọa độ lưu từ chiều màn hình cũ có thể
                    // nằm ngoài màn hình hiện tại sau khi xoay.
                    val metrics = context.resources.displayMetrics
                    x = OverlayClampPolicy.clamp(
                        savedPopupX ?: defaultX, metrics.widthPixels - popupWidth
                    )
                    y = OverlayClampPolicy.clamp(
                        savedPopupY ?: defaultY, metrics.heightPixels - dp(120)
                    )
                }
                setupPopupDragListener(windowRoot, params)

                windowRoot.findViewById<Button>(com.bridgenotibank.app.R.id.btnMessengerOpenApp)?.setOnClickListener {
                    openFullApp()
                }
                windowRoot.findViewById<Button>(com.bridgenotibank.app.R.id.btnMessengerMinimize)?.setOnClickListener {
                    collapseMessengerChatWindow()
                }
                windowRoot.findViewById<Button>(com.bridgenotibank.app.R.id.btnMessengerClose)?.setOnClickListener {
                    removeMessengerOverlay()
                }
                windowRoot.findViewById<Button>(com.bridgenotibank.app.R.id.btnMessengerCollapseToBubble)?.setOnClickListener {
                    collapseMessengerChatWindow()
                }
                windowRoot.findViewById<Button>(com.bridgenotibank.app.R.id.btnMessengerCloseAll)?.setOnClickListener {
                    // Đợt 31: "Tắt Nổi" tắt thật cửa sổ nổi (trước đây
                    // chỉ gỡ view, giao dịch sau/rời app lại hiện).
                    // Bật lại trong Cài đặt > Cửa Sổ Nổi; thông báo
                    // thường + chuông vẫn hoạt động.
                    runCatching {
                        com.bridgenotibank.app.AppConfigStore(context).overlayEnabled = false
                    }
                    removeMessengerOverlay()
                    runCatching {
                        android.widget.Toast.makeText(
                            context,
                            "Đã tắt cửa sổ nổi — bật lại trong Cài đặt",
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                    }
                }
                windowRoot.findViewById<Button>(com.bridgenotibank.app.R.id.btnMessengerReplayChime)?.setOnClickListener {
                    lastReplayAudio?.invoke()
                    rearmAutoCollapse()
                }

                OverlayAttach.tryAttach(
                    add = { windowManager.addView(windowRoot, params) },
                    onAttached = {
                        chatWindowLayoutParams = params
                        messengerChatWindowView = windowRoot
                    },
                    onFailed = {
                        messengerChatWindowView = null
                        chatWindowLayoutParams = null
                        // Đợt 31: gắn popup lỗi (quyền bị thu hồi...)
                        // thì thông báo thường thay thế, cùng notifId
                        // không kêu lại.
                        fallbackEvent?.let {
                            postFallbackNotification(it, headsUpSilent = true)
                        }
                    }
                )
            } else {
                // Đợt 31: popup đang hiện mà xoay màn hình/đổi kích
                // thước thì bề rộng + tọa độ cũ có thể tràn mép mới
                // (nút đóng bị cắt). Kẹp lại mỗi lần hiện giao dịch.
                reclampChatWindow()
            }

            messengerChatWindowView?.let { v ->
                // Đợt 31: nhãn đúng loại tin ([GIẢ LẬP]/[DEMO]) và số
                // tiền theo currency/scale của giao dịch; cỡ chữ giảm
                // theo độ dài để số tiền lớn luôn nằm một dòng.
                v.findViewById<TextView>(com.bridgenotibank.app.R.id.txtChatHeaderTitle)?.text =
                    "$lastLabelPrefix$bankLabel Thu Ngân"
                v.findViewById<TextView>(com.bridgenotibank.app.R.id.txtIncomingMsgAvatar)?.text =
                    bankLabel.take(3).uppercase()

                val formatted = when {
                    amountMinor > 0L && lastFormattedAmount.isNotBlank() ->
                        "$lastLabelPrefix$lastFormattedAmount"
                    amountMinor > 0L ->
                        "$lastLabelPrefix+${com.bridgenotibank.app.util.CurrencyUtils.formatVnd(amountMinor)}"
                    else -> "0 đ"
                }
                v.findViewById<TextView>(com.bridgenotibank.app.R.id.txtMessengerAmount)?.apply {
                    text = formatted
                    setTextSize(
                        TypedValue.COMPLEX_UNIT_SP,
                        PopupDisplayPolicy.amountTextSizeSp(formatted)
                    )
                }
                v.findViewById<TextView>(com.bridgenotibank.app.R.id.txtMessengerMemo)?.text =
                    if (memo.isNotBlank()) "📝 $memo" else "📝 Chuyển khoản thanh toán"

                val sdf = SimpleDateFormat("HH:mm:ss dd/MM/yyyy", Locale.getDefault())
                val timeStr = if (observedAt > 0L) sdf.format(Date(observedAt)) else "—"
                val accountPart = if (lastAccountMasked.isNotBlank()) {
                    " • TK $lastAccountMasked"
                } else {
                    ""
                }
                v.findViewById<TextView>(com.bridgenotibank.app.R.id.txtMessengerTxIdAndTime)?.text =
                    "🕐 $timeStr$accountPart\n🔖 Mã GD: ${PopupDisplayPolicy.shortTxId(txId)}"
            }

            // Đợt 9: chỉ coi là đang mở khi view gắn thật; addView lỗi
            // thì lần giao dịch sau expand lại từ đầu.
            isChatWindowExpanded = messengerChatWindowView != null
            sharedAutoCollapseArmed = isChatWindowExpanded && autoCollapseMs > 0L
            sharedAutoCollapseMs = autoCollapseMs
            if (sharedAutoCollapseArmed) {
                claimTimers()
                mainHandler.postDelayed(autoCollapseRunnable, autoCollapseMs)
            }
            // Mở tay (không hẹn tự đóng) = người dùng đang xem: hết
            // chưa xem. Tự mở theo giao dịch mới thì giữ chưa xem để
            // thu nhỏ xong badge nhắc lại.
            if (isChatWindowExpanded && autoCollapseMs <= 0L) {
                hasUnseenTx = false
            }
        }
    }

    private fun setupPopupDragListener(windowRoot: View, params: WindowManager.LayoutParams) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        windowRoot.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    // Cancel auto-collapse while the user is interacting/moving the popup
                    mainHandler.removeCallbacks(autoCollapseRunnable)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val metrics = context.resources.displayMetrics
                    val maxX = (metrics.widthPixels - windowRoot.width).coerceAtLeast(0)
                    val maxY = (metrics.heightPixels - windowRoot.height).coerceAtLeast(0)
                    params.x = (initialX + (event.rawX - initialTouchX)).toInt().coerceIn(0, maxX)
                    params.y = (initialY + (event.rawY - initialTouchY)).toInt().coerceIn(0, maxY)
                    savedPopupX = params.x
                    savedPopupY = params.y
                    runCatching { windowManager.updateViewLayout(windowRoot, params) }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    // Đợt 31: thả tay/hủy cử chỉ thì hẹn tự đóng lại
                    // nếu popup đang hẹn; trước đây chạm một lần là
                    // hủy hẹn vĩnh viễn, popup kẹt trên màn hình.
                    savedPopupX = params.x
                    savedPopupY = params.y
                    rearmAutoCollapse()
                    true
                }
                else -> false
            }
        }
    }

    /** Hẹn lại tự đóng popup sau tương tác, nếu đang trong chế độ hẹn. */
    private fun rearmAutoCollapse() {
        val delay = PopupDisplayPolicy.rearmDelayMs(
            sharedAutoCollapseArmed, sharedAutoCollapseMs
        ) ?: return
        if (!isChatWindowExpanded) return
        mainHandler.removeCallbacks(autoCollapseRunnable)
        claimTimers()
        mainHandler.postDelayed(autoCollapseRunnable, delay)
    }

    /** Kẹp popup đang hiện vào màn hình hiện tại (xoay/đổi kích thước). */
    private fun reclampChatWindow() {
        val root = messengerChatWindowView ?: return
        val params = chatWindowLayoutParams ?: return
        val metrics = context.resources.displayMetrics
        val width = PopupDisplayPolicy.popupWidthPx(
            metrics.widthPixels, dp(340), dp(12)
        )
        val height = if (root.height > 0) root.height else dp(280)
        val clampedX = OverlayClampPolicy.clamp(params.x, metrics.widthPixels - width)
        val clampedY = OverlayClampPolicy.clamp(params.y, metrics.heightPixels - height)
        if (params.width != width || clampedX != params.x || clampedY != params.y) {
            params.width = width
            params.x = clampedX
            params.y = clampedY
            savedPopupX = clampedX
            savedPopupY = clampedY
            runCatching { windowManager.updateViewLayout(root, params) }
        }
    }

    private fun openFullApp() {
        removeMessengerOverlay()
        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        if (launchIntent != null) {
            runCatching { context.startActivity(launchIntent) }
        }
    }

    fun collapseMessengerChatWindow() {
        mainHandler.post { collapseMessengerChatWindowInternal() }
    }

    /** Chỉ gọi trên main thread. */
    private fun collapseMessengerChatWindowInternal() {
        mainHandler.removeCallbacks(autoCollapseRunnable)
        sharedAutoCollapseArmed = false
        messengerChatWindowView?.let { v ->
            runCatching { windowManager.removeView(v) }
        }
        messengerChatWindowView = null
        chatWindowLayoutParams = null
        isChatWindowExpanded = false
        // Đợt 31: thu nhỏ xong badge chưa xem hiện lại trên bubble
        // (trước đây mở popup tắt badge, thu nhỏ không trả lại).
        messengerBubbleView
            ?.findViewById<TextView>(com.bridgenotibank.app.R.id.txtBubbleBadge)
            ?.visibility = if (
                PopupDisplayPolicy.shouldShowBadge(hasUnseenTx, popupExpanded = false)
            ) View.VISIBLE else View.GONE
    }

    fun removeMessengerOverlay() {
        mainHandler.post {
            // Đợt 31: gỡ đồng bộ trong một runnable; trước đây collapse
            // post thêm runnable nên popup còn treo một nhịp sau khi
            // bubble đã mất và dễ chen với lần hiện kế tiếp.
            collapseMessengerChatWindowInternal()
            messengerBubbleView?.let { b ->
                runCatching { windowManager.removeView(b) }
            }
            messengerBubbleView = null
            bubbleLayoutParams = null
            mainHandler.removeCallbacks(hideSnippetRunnable)
            // Không giữ lambda chuông của service/activity đã hủy.
            lastReplayAudio = null
            if (timerOwner === this) timerOwner = null
        }
    }

    /**
     * Backward-compatible delegation to Messenger Chat Head + Floating Window
     */
    fun showChatSessionPopup(
        amountMinor: Long,
        bankLabel: String,
        memo: String,
        txId: String,
        onReplayAudio: (() -> Unit)? = null
    ) {
        showMessengerChatHead(
            amountMinor = amountMinor,
            bankLabel = bankLabel,
            memo = memo,
            txId = txId,
            autoExpand = true,
            onReplayAudio = onReplayAudio
        )
    }

    fun removeChatSessionPopup() {
        collapseMessengerChatWindow()
    }

    private fun showHistoryList(recipientId: String) {
        if (inboxRepo == null) return
        mainHandler.post {
            removeTier2DetailCardInternal()

            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#0F172A"))
                val pad = dp(14)
                setPadding(pad, pad, pad, pad)
            }

            val title = TextView(context).apply {
                text = "Lịch Sử 50 Giao Dịch Gần Nhất"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, 0, 0, dp(8))
            }
            container.addView(title)

            val scrollView = ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(300)
                )
            }
            val listLayout = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }

            val history = inboxRepo.getEvents(recipientId, 50, realOnly = true)
            if (history.isEmpty()) {
                val emptyTv = TextView(context).apply {
                    text = "Chưa có giao dịch nào được lưu."
                    setTextColor(Color.parseColor("#94A3B8"))
                }
                listLayout.addView(emptyTv)
            } else {
                val sdf = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                for (ev in history) {
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, dp(4), 0, dp(4))
                    }
                    val tvLeft = TextView(context).apply {
                        val amount = AmountFormatter.formatCredit(
                            ev.amountMinor.toString(),
                            ev.currency,
                            ev.scale
                        )
                        text = "#${ev.serverSequence} ${ev.bankLabel}  $amount"
                        setTextColor(Color.WHITE)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                        setTypeface(typeface, Typeface.BOLD)
                    }
                    val tvRight = TextView(context).apply {
                        text = sdf.format(Date(ev.observedAt))
                        setTextColor(Color.parseColor("#94A3B8"))
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    }
                    val lpLeft = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    row.addView(tvLeft, lpLeft)
                    row.addView(tvRight)
                    listLayout.addView(row)
                }
            }
            scrollView.addView(listLayout)
            container.addView(scrollView)

            val btnClose = Button(context).apply {
                text = "Đóng"
                setBackgroundColor(Color.parseColor("#475569"))
                setTextColor(Color.WHITE)
                setOnClickListener {
                    removeTier2DetailCard()
                }
            }
            container.addView(btnClose)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.CENTER
                val screenW = context.resources.displayMetrics.widthPixels
                width = (screenW * 0.90).toInt().coerceAtMost(dp(440))
            }

            OverlayAttach.tryAttach(
                add = { windowManager.addView(container, params) },
                onAttached = { tier2View = container },
                onFailed = { tier2View = null }
            )
        }
    }

    /**
     * Đợt 26: trả true chỉ khi thông báo thật sự được hệ thống
     * nhận hiển thị. Thiếu POST_NOTIFICATIONS hoặc kênh bị tắt
     * (IMPORTANCE_NONE) thì Android bỏ lặng không ném lỗi — trước
     * đây coordinator vẫn coi là đã alert và đánh dấu alerted,
     * mất chuông vĩnh viễn. Nay kiểm tra trước và trả false để
     * dòng giữ chưa alerted cho sweep/replay.
     */
    fun postFallbackNotification(event: InboxEvent, silent: Boolean = false, headsUpSilent: Boolean = false): Boolean {
        val formatted = AmountFormatter.formatCredit(
            event.amountMinor.toString(),
            event.currency,
            event.scale
        )
        // Đợt 24: thông báo tin mẫu ghi rõ [DEMO], không như tiền thật.
        val demoPrefix = demoLabelPrefix(event)
        // Đợt 24: tin im lặng (muộn/giờ yên lặng) gộp vào một thông
        // báo tóm tắt duy nhất thay vì mỗi tin một thông báo — replay
        // cũ sau reconnect không còn lũ thông báo trong khay.
        // Đợt 27: tin mẫu/giả lập im lặng không cộng vào bộ đếm và
        // không ghi đè tóm tắt im lặng dùng chung của giao dịch thật.
        val silentDemo = silent && isDemoEvent(event)
        val silentCount = if (silent && !silentDemo) {
            val nowMs = System.currentTimeMillis()
            sharedSilentCount = SilentNotificationPolicy.nextCount(
                sharedSilentCount, sharedLastSilentMs, nowMs
            )
            sharedLastSilentMs = nowMs
            sharedSilentCount
        } else {
            0
        }
        val title = when {
            silentDemo -> "$demoPrefix${event.bankLabel}: $formatted (giờ yên lặng)"
            silent -> SilentNotificationPolicy.summaryTitle(silentCount)
            else -> "$demoPrefix${event.bankLabel}: $formatted"
        }
        val body = when {
            silentDemo -> "Dữ liệu giả lập/mẫu, không vào lịch sử hay tổng thật."
            silent -> "Mới nhất: $demoPrefix${event.bankLabel} $formatted. " +
                "Mở app xem lịch sử đầy đủ."
            else -> event.memo?.takeIf { it.isNotBlank() } ?: "Giao dịch mới #${event.eventId}"
        }
        val notifId = if (silent && !silentDemo) {
            SilentNotificationPolicy.SUMMARY_NOTIFICATION_ID
        } else {
            notificationIdForEvent(event.eventId)
        }

        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = launchIntent?.let {
            android.app.PendingIntent.getActivity(
                context,
                notifId,
                it,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
        }

        val targetChannel = when {
            silent -> SILENT_CHANNEL_ID
            headsUpSilent -> HEADS_UP_SILENT_CHANNEL_ID
            else -> CHANNEL_ID
        }
        val notif = NotificationCompat.Builder(context, targetChannel)
            .setSmallIcon(com.bridgenotibank.app.R.drawable.ic_bell)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(if (silent) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .apply {
                if (silent || headsUpSilent) {
                    setSilent(true)
                } else {
                    setDefaults(NotificationCompat.DEFAULT_ALL)
                }
            }
            // Đợt 18: cùng notifId post lại (attach overlay lỗi) không kêu lần hai.
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .apply { if (contentIntent != null) setContentIntent(contentIntent) }
            .build()

        if (!androidx.core.app.NotificationManagerCompat.from(context)
                .areNotificationsEnabled()
        ) {
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = notificationManager.getNotificationChannel(targetChannel)
            if (channel != null &&
                channel.importance == NotificationManager.IMPORTANCE_NONE
            ) {
                return false
            }
        }
        return runCatching {
            notificationManager.notify(notifId, notif)
            true
        }.getOrDefault(false)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val soundUri = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION)
            val audioAttrs = android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Thông Báo Tiền Về",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Thông báo giao dịch tiền về kèm chuông báo"
                enableVibration(true)
                setSound(soundUri, audioAttrs)
            }
            val silentChannel = NotificationChannel(
                SILENT_CHANNEL_ID,
                "Thông Báo Tiền Về (Im lặng)",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Thông báo giao dịch đến trễ hoặc trong giờ yên lặng"
                setSound(null, null)
                enableVibration(false)
            }
            // Đợt 18: IMPORTANCE_HIGH để còn heads-up, nhưng không tiếng/
            // rung — TingTing/TTS là nguồn báo duy nhất.
            val headsUpSilentChannel = NotificationChannel(
                HEADS_UP_SILENT_CHANNEL_ID,
                "Thông Báo Tiền Về (Chuông app)",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Hiện nổi trên màn hình, tiếng do chuông TingTing/TTS của app phát"
                setSound(null, null)
                enableVibration(false)
            }
            notificationManager.createNotificationChannel(channel)
            notificationManager.createNotificationChannel(silentChannel)
            notificationManager.createNotificationChannel(headsUpSilentChannel)
        }
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }
}
