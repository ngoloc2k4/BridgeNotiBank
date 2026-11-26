package com.bridgenotibank.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.PixelFormat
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
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class Phase0OverlayController(
    private val context: Context,
    private val audioPlayer: Phase0AudioPlayer,
    private val useAlarmProvider: () -> Boolean
) : Phase0AlertSink {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private var tier1View: View? = null
    private var tier1Title: TextView? = null
    private var tier1Subtitle: TextView? = null
    private var tier2View: View? = null
    private var latestEvent: Phase0Event? = null

    private val dismissTier1Runnable = Runnable { removeTier1Banner() }

    override fun showEventAlert(event: Phase0Event): Long {
        val shownAt = System.currentTimeMillis()
        audioPlayer.playTingTing(useAlarmProvider())
        postFallbackNotification(event)
        mainHandler.post {
            latestEvent = event
            showOrReplaceTier1Banner(event)
        }
        return shownAt
    }

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(context)

    private fun showOrReplaceTier1Banner(event: Phase0Event) {
        if (!canDrawOverlays()) {
            return
        }
        val formattedAmount = Phase0AmountFormatter.formatCredit(
            event.amountMinor,
            event.currency,
            event.scale
        )
        val titleText = "${event.bankLabel}  $formattedAmount"
        val subText = "#${event.serverSequence} • ${event.accountMasked} • Chạm để xem chi tiết"

        mainHandler.removeCallbacks(dismissTier1Runnable)

        val existing = tier1View
        if (existing != null) {
            tier1Title?.text = titleText
            tier1Subtitle?.text = subText
            mainHandler.postDelayed(dismissTier1Runnable, BANNER_TIMEOUT_MS)
            return
        }

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#1E293B"))
            val pad = dp(14)
            setPadding(pad, dp(10), pad, dp(10))
            elevation = dp(6).toFloat()
        }

        val title = TextView(context).apply {
            text = titleText
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val subtitle = TextView(context).apply {
            text = subText
            setTextColor(Color.parseColor("#CBD5E1"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        container.addView(title)
        container.addView(subtitle)
        container.setOnClickListener {
            mainHandler.removeCallbacks(dismissTier1Runnable)
            removeTier1Banner()
            latestEvent?.let { showTier2DetailCard(it) }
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
            y = dp(24)
        }

        runCatching {
            windowManager.addView(container, params)
            tier1View = container
            tier1Title = title
            tier1Subtitle = subtitle
            mainHandler.postDelayed(dismissTier1Runnable, BANNER_TIMEOUT_MS)
        }
    }

    private fun showTier2DetailCard(event: Phase0Event) {
        removeTier2DetailCard()

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            val pad = dp(16)
            setPadding(pad, pad, pad, pad)
            elevation = dp(10).toFloat()
        }

        val amount = Phase0AmountFormatter.formatCredit(event.amountMinor, event.currency, event.scale)
        val timeFmt = SimpleDateFormat("HH:mm:ss dd/MM", Locale.getDefault())
            .format(Date(event.observedAt))

        val heading = TextView(context).apply {
            text = "Chi tiết giao dịch POS (Phase 0)"
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        val body = TextView(context).apply {
            text = buildString {
                appendLine("Ngân hàng: ${event.bankLabel}")
                appendLine("Số tiền: $amount")
                appendLine("Tài khoản: ${event.accountMasked}")
                appendLine("Seq / Variant: #${event.serverSequence} (${event.variant})")
                appendLine("Thời gian: $timeFmt")
                append("Event ID: ${event.eventId}")
            }
            setTextColor(Color.parseColor("#334155"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(8), 0, dp(12))
        }
        val closeBtn = Button(context).apply {
            text = "Đóng"
            setOnClickListener { removeTier2DetailCard() }
        }

        card.addView(heading)
        card.addView(body)
        card.addView(closeBtn)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        runCatching {
            windowManager.addView(card, params)
            tier2View = card
        }
    }

    private fun removeTier1Banner() {
        tier1View?.let { view ->
            runCatching { windowManager.removeViewImmediate(view) }
        }
        tier1View = null
        tier1Title = null
        tier1Subtitle = null
    }

    private fun removeTier2DetailCard() {
        tier2View?.let { view ->
            runCatching { windowManager.removeViewImmediate(view) }
        }
        tier2View = null
    }

    private fun postFallbackNotification(event: Phase0Event) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureNotificationChannel()
        val formatted = Phase0AmountFormatter.formatCredit(event.amountMinor, event.currency, event.scale)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("${event.bankLabel} $formatted")
            .setContentText("Seq #${event.serverSequence} (${event.variant}) • ${event.accountMasked}")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(event.serverSequence.toInt(), notification)
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "BridgeNotiBank Phase 0",
                NotificationManager.IMPORTANCE_HIGH
            )
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun overlayWindowType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    companion object {
        private const val CHANNEL_ID = "phase0_pos_alerts"
        private const val BANNER_TIMEOUT_MS = 10_000L
    }
}
