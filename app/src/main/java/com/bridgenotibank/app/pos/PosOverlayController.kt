package com.bridgenotibank.app.pos

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.bridgenotibank.app.Phase0AmountFormatter
import com.bridgenotibank.app.inbox.InboxEvent
import com.bridgenotibank.app.inbox.InboxRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 2-Tier POS Overlay Manager tailored for low-RAM Android 7+ (minSdk 24) terminals.
 * Ticket 15:
 * - Tier 1: Hot-replacing FLAG_NOT_FOCUSABLE Banner (no amount-based color coding, 10s auto-dismiss).
 * - Tier 2: Tap-to-open Floating Detail Card with "Đóng" and "Lịch sử 50 GD" view.
 * - Fallback: High-priority System Notification if overlay permission is missing.
 */
class PosOverlayController(
    private val context: Context,
    private val inboxRepo: InboxRepository? = null
) {
    companion object {
        const val BANNER_TIMEOUT_MS: Long = 10_000L // 10s auto-dismiss
        private const val CHANNEL_ID = "pos_transaction_alerts"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private var tier1View: View? = null
    private var tier1Title: TextView? = null
    private var tier1Subtitle: TextView? = null

    private var tier2View: View? = null
    private var chatPopupView: View? = null
    private var activeEvent: InboxEvent? = null

    private val dismissTier1Runnable = Runnable { removeTier1Banner() }

    init {
        createNotificationChannel()
    }

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    fun showOrReplaceBanner(event: InboxEvent) {
        if (!canDrawOverlays()) {
            postFallbackNotification(event)
            return
        }

        mainHandler.post {
            activeEvent = event
            val formatted = Phase0AmountFormatter.formatCredit(
                event.amountMinor.toString(),
                event.currency,
                event.scale
            )
            val titleText = "${event.bankLabel}  $formatted"
            val subText = "#${event.serverSequence} • ${event.accountMasked} • Chạm để xem chi tiết"

            mainHandler.removeCallbacks(dismissTier1Runnable)

            val existing = tier1View
            if (existing != null) {
                // Hot-replace content in place without creating new window
                tier1Title?.text = titleText
                tier1Subtitle?.text = subText
                mainHandler.postDelayed(dismissTier1Runnable, BANNER_TIMEOUT_MS)
                return@post
            }

            // Create Tier-1 Banner (neutral dark slate background, no amount-based color coding)
            val container = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#1E293B")) // Neutral Slate
                val padH = dp(14)
                val padV = dp(10)
                setPadding(padH, padV, padH, padV)
                elevation = dp(6).toFloat()
            }

            val titleView = TextView(context).apply {
                text = titleText
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTypeface(typeface, Typeface.BOLD)
            }
            val subtitleView = TextView(context).apply {
                text = subText
                setTextColor(Color.parseColor("#CBD5E1"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            }

            container.addView(titleView)
            container.addView(subtitleView)
            container.setOnClickListener {
                mainHandler.removeCallbacks(dismissTier1Runnable)
                removeTier1Banner()
                activeEvent?.let { ev -> showTier2DetailCard(ev) }
            }

            tier1Title = titleView
            tier1Subtitle = subtitleView
            tier1View = container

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
                y = dp(24)
            }

            runCatching {
                windowManager.addView(container, params)
                mainHandler.postDelayed(dismissTier1Runnable, BANNER_TIMEOUT_MS)
            }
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
            removeTier2DetailCard()

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#0F172A")) // Dark Slate 900
                val pad = dp(16)
                setPadding(pad, pad, pad, pad)
                elevation = dp(12).toFloat()
            }

            val formatted = Phase0AmountFormatter.formatCredit(
                event.amountMinor.toString(),
                event.currency,
                event.scale
            )
            val sdf = SimpleDateFormat("HH:mm:ss dd/MM/yyyy", Locale.getDefault())
            val dateStr = sdf.format(Date(event.observedAt))

            val tvHeader = TextView(context).apply {
                text = "Chi Tiết Giao Dịch #${event.serverSequence}"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTypeface(typeface, Typeface.BOLD)
            }
            val tvAmount = TextView(context).apply {
                text = formatted
                setTextColor(Color.parseColor("#38BDF8")) // Light Blue accent
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(6), 0, dp(6))
            }
            val tvBank = TextView(context).apply {
                text = "Ngân hàng: ${event.bankLabel}"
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
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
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

            tier2View = card
            runCatching { windowManager.addView(card, params) }
        }
    }

    fun removeTier2DetailCard() {
        mainHandler.post {
            tier2View?.let { view ->
                runCatching { windowManager.removeView(view) }
            }
            tier2View = null
        }
    }

    /**
     * Shows an interactive Chat-Session style floating popup (Ticket Chat-Popup)
     * displaying avatar, formatted telegram-like speech bubble, and action buttons.
     */
    fun showChatSessionPopup(
        amountMinor: Long,
        bankLabel: String,
        memo: String,
        txId: String,
        onReplayAudio: (() -> Unit)? = null
    ) {
        if (!canDrawOverlays()) return

        mainHandler.post {
            removeChatSessionPopup()

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(com.bridgenotibank.app.R.drawable.bg_chat_popup)
                val padH = dp(16)
                val padV = dp(14)
                setPadding(padH, padV, padH, padV)
                elevation = dp(16).toFloat()
            }

            // Header Row: Bank Avatar / Name + Close Button
            val headerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            val tvBankBadge = TextView(context).apply {
                text = "💬 $bankLabel • TIỀN VỀ"
                setTextColor(Color.parseColor("#38BDF8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTypeface(typeface, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val btnClosePopup = Button(context).apply {
                text = "✕"
                setTextColor(Color.parseColor("#94A3B8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setBackgroundColor(Color.TRANSPARENT)
                setPadding(dp(6), dp(2), dp(6), dp(2))
                minHeight = 0
                minWidth = 0
                setOnClickListener { removeChatSessionPopup() }
            }

            headerRow.addView(tvBankBadge)
            headerRow.addView(btnClosePopup)

            // Chat Bubble Container
            val bubble = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(com.bridgenotibank.app.R.drawable.bg_telegram_bubble)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(8)
                    bottomMargin = dp(8)
                }
                layoutParams = lp
            }

            val formattedAmount = com.bridgenotibank.app.util.CurrencyUtils.formatVnd(amountMinor)
            val tvAmount = TextView(context).apply {
                text = "+$formattedAmount"
                setTextColor(Color.parseColor("#10B981"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
                setTypeface(typeface, Typeface.BOLD)
            }

            val tvMemo = TextView(context).apply {
                text = if (memo.isNotBlank()) "📝 $memo" else "📝 Chuyển khoản thanh toán"
                setTextColor(Color.parseColor("#E2E8F0"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, dp(4), 0, dp(4))
            }

            val sdf = SimpleDateFormat("HH:mm:ss dd/MM", Locale.getDefault())
            val tvTxId = TextView(context).apply {
                text = "🔖 Mã GD: $txId • ${sdf.format(Date())}"
                setTextColor(Color.parseColor("#94A3B8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            }

            bubble.addView(tvAmount)
            bubble.addView(tvMemo)
            bubble.addView(tvTxId)

            // Action Buttons Row
            val actionRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }

            val btnChime = Button(context).apply {
                text = "🔔 Nghe Lại"
                setTextColor(Color.parseColor("#10B981"))
                setBackgroundResource(com.bridgenotibank.app.R.drawable.bg_btn_secondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                minHeight = dp(36)
                setOnClickListener { onReplayAudio?.invoke() }
                layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f).apply {
                    rightMargin = dp(4)
                }
            }

            val btnDismiss = Button(context).apply {
                text = "Ẩn Popup"
                setTextColor(Color.parseColor("#CBD5E1"))
                setBackgroundResource(com.bridgenotibank.app.R.drawable.bg_btn_secondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                minHeight = dp(36)
                setOnClickListener { removeChatSessionPopup() }
                layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f).apply {
                    leftMargin = dp(4)
                }
            }

            actionRow.addView(btnChime)
            actionRow.addView(btnDismiss)

            card.addView(headerRow)
            card.addView(bubble)
            card.addView(actionRow)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(40)
                val screenW = context.resources.displayMetrics.widthPixels
                width = (screenW * 0.92).toInt().coerceAtMost(dp(400))
            }

            chatPopupView = card
            runCatching { windowManager.addView(card, params) }
        }
    }

    fun removeChatSessionPopup() {
        mainHandler.post {
            chatPopupView?.let { view ->
                runCatching { windowManager.removeView(view) }
            }
            chatPopupView = null
        }
    }

    private fun showHistoryList(recipientId: String) {
        if (inboxRepo == null) return
        mainHandler.post {
            removeTier2DetailCard()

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

            val history = inboxRepo.getEvents(recipientId, 50)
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
                        val amount = Phase0AmountFormatter.formatCredit(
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

            tier2View = container
            runCatching { windowManager.addView(container, params) }
        }
    }

    fun postFallbackNotification(event: InboxEvent) {
        val formatted = Phase0AmountFormatter.formatCredit(
            event.amountMinor.toString(),
            event.currency,
            event.scale
        )
        val title = "${event.bankLabel}  $formatted"
        val body = "#${event.serverSequence} • ${event.accountMasked} • ${event.memo ?: ""}".trim()

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()

        runCatching {
            notificationManager.notify(event.serverSequence.toInt().coerceAtLeast(1), notif)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "POS Giao Dịch",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Thông báo giao dịch tiền về cho POS Mode"
                enableVibration(true)
            }
            notificationManager.createNotificationChannel(channel)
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
