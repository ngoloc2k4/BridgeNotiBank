package vn.bridgenotibank.prototype

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Toast
import vn.bridgenotibank.prototype.databinding.ActivityMainBinding
import java.util.UUID

class MainActivity : Activity() {
    private lateinit var binding: ActivityMainBinding
    private val app get() = application as BridgeApp
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        if (Build.VERSION.SDK_INT >= 35) binding.root.setOnApplyWindowInsetsListener { view, insets ->
            view.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom); insets
        }
        val controls = android.widget.Button(this).apply { text = "Chế độ, ngân hàng, âm thanh và ghép máy"; setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) } }
        (binding.root.getChildAt(0) as android.widget.LinearLayout).addView(controls, 1)
        binding.soundEnabled.isChecked = app.settings.getBoolean("sound_${app.modes.mode().name}", true)
        binding.soundEnabled.setOnCheckedChangeListener { _, enabled -> app.settings.edit().putBoolean("sound_${app.modes.mode().name}", enabled).apply() }
        binding.overlayPermission.setOnClickListener { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
        binding.notificationAccess.setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        binding.notificationPermission.visibility = if (Build.VERSION.SDK_INT >= 33) View.VISIBLE else View.GONE
        binding.notificationPermission.setOnClickListener { if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1) }
        binding.cloudSetup.setOnClickListener { startActivity(Intent(this, CloudSettingsActivity::class.java)) }
        binding.testSound.setOnClickListener { Chime.play() }
        binding.testPopup.setOnClickListener {
            val event = BridgeEvent(UUID.randomUUID().toString(), getString(R.string.fake_bank), 150000, "VND", 0, "credit", System.currentTimeMillis())
            app.io.execute {
                val message = runCatching { if (EventReceiver.receive(app, event)) getString(R.string.received, event.eventId.take(8)) else getString(R.string.duplicate) }
                    .getOrElse { getString(R.string.receive_error) }
                runOnUiThread { if (!isDestroyed) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); refresh() } }
            }
        }
    }
    override fun onResume() { super.onResume(); refresh() }
    private fun refresh() {
        val overlay = getString(if (Settings.canDrawOverlays(this)) R.string.allowed else R.string.missing)
        val notify = getString(if (Notifications.allowed(this)) R.string.allowed else R.string.missing)
        val listener = Settings.Secure.getString(contentResolver, "enabled_notification_listeners").orEmpty().split(':').any { it.startsWith("$packageName/") }
        app.io.execute {
            val count = runCatching { app.checkDay(); app.receipts.count(System.currentTimeMillis()) }.getOrDefault(0)
            runOnUiThread { if (!isDestroyed) binding.status.text = "${app.modes.mode().name} / ${if (app.modes.enabled()) "Đang bật" else "Tạm dừng"}\n" + getString(R.string.status, overlay, notify, count, DayPolicy.key(System.currentTimeMillis()), BuildConfig.VERSION_NAME) + "\n" + getString(R.string.notification_access_status, getString(if (listener) R.string.allowed else R.string.missing)) + "\n" + app.settings.getString("cloudStatus", "") }
        }
    }
}
