package vn.bridgenotibank.prototype

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.WindowManager
import vn.bridgenotibank.prototype.databinding.PopupEventBinding
import java.util.ArrayDeque

class PopupService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<BridgeEvent>()
    private var card: PopupEventBinding? = null
    private var shownDay: String? = null
    private val manager by lazy { getSystemService(WindowManager::class.java) }
    private val next = Runnable { removeCard(); showNext() }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (Build.VERSION.SDK_INT >= 34) startForeground(101, Notifications.service(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING)
        else startForeground(101, Notifications.service(this))
        val app = application as BridgeApp
        if (app.modes.mode() != Mode.POS || !app.modes.active(intent?.getLongExtra("epoch", -1) ?: -1)) { stopSelf(); return START_NOT_STICKY }
        val event = runCatching { EventCodec.decode(intent?.getStringExtra("event") ?: "") }.getOrNull()
        if (event == null || !Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY }
        if (shownDay != null && shownDay != DayPolicy.key(System.currentTimeMillis())) { queue.clear(); handler.removeCallbacks(next); removeCard() }
        if (queue.size < 5) queue.add(event)
        if (card == null) showNext()
        return START_NOT_STICKY
    }
    private fun showNext() {
        val event = queue.poll()
        if (event == null) { stopSelf(); return }
        if (DayPolicy.key(event.acceptedAt) != DayPolicy.key(System.currentTimeMillis())) { showNext(); return }
        val binding = PopupEventBinding.inflate(LayoutInflater.from(this))
        binding.bank.text = event.bankLabel
        binding.amount.text = getString(if (event.direction == "credit") R.string.incoming else R.string.outgoing, event.displayAmount())
        binding.close.setOnClickListener { handler.removeCallbacks(next); next.run() }
        @Suppress("DEPRECATION")
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val width = (resources.displayMetrics.widthPixels - 24 * resources.displayMetrics.density).toInt().coerceAtMost((340 * resources.displayMetrics.density).toInt())
        val params = WindowManager.LayoutParams(width, WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT)
        params.gravity = (if ((application as BridgeApp).settings.getBoolean("popupBottom", false)) Gravity.BOTTOM else Gravity.TOP) or Gravity.END
        params.y = (32 * resources.displayMetrics.density).toInt()
        try {
            manager.addView(binding.root, params)
            card = binding
            shownDay = DayPolicy.key(System.currentTimeMillis())
            handler.postDelayed(next, minOf((application as BridgeApp).settings.getInt("popupSeconds", 5).coerceIn(2, 15) * 1000L, DayPolicy.millisUntilNextDay(System.currentTimeMillis())))
        } catch (_: RuntimeException) { stopSelf() }
    }
    private fun removeCard() { card?.let { runCatching { manager.removeView(it.root) } }; card = null }
    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        queue.clear(); removeCard()
        super.onDestroy()
    }
}
