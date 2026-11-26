package vn.bridgenotibank.prototype

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Switch
import org.json.JSONObject
import java.util.UUID

/** Manual secret entry; screen capture/autofill/saved-state disabled for credential fields. */
class CloudSettingsActivity : Activity() {
    private val app get() = application as BridgeApp
    private lateinit var layout: LinearLayout
    private lateinit var status: TextView
    private fun field(label: Int, secret: Boolean = false, multiline: Boolean = false): EditText {
        layout.addView(TextView(this).apply { setText(label) })
        return EditText(this).apply {
            isSaveEnabled = false
            inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT
            if (multiline) { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE; maxLines = 5 }
            if (secret) transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
            if (Build.VERSION.SDK_INT >= 26) importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            this@CloudSettingsActivity.layout.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
    }
    private fun button(label: Int, action: () -> Unit) { layout.addView(Button(this).apply { setText(label); setOnClickListener { action() } }) }
    private fun button(label: String, action: () -> Unit) { layout.addView(Button(this).apply { text = label; setOnClickListener { action() } }) }
    private fun work(action: () -> String) {
        app.io.execute {
            val result = runCatching(action).getOrElse { getString(R.string.setup_failed) }
            runOnUiThread { if (!isDestroyed) status.text = result }
        }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 64, 24, 40) }
        setContentView(ScrollView(this).apply { addView(layout) })
        status = TextView(this); layout.addView(status)
        val endpoint = field(R.string.worker_url)
        val recipient = field(R.string.recipient_credential, true)
        val project = field(R.string.firebase_project)
        val appId = field(R.string.firebase_app_id)
        val apiKey = field(R.string.firebase_api_key, true)
        val sender = field(R.string.firebase_sender_id)
        button(R.string.save_receiver) {
            val value = JSONObject().put("url", endpoint.text.toString()).put("credential", recipient.text.toString())
                .put("projectId", project.text.toString()).put("appId", appId.text.toString()).put("apiKey", apiKey.text.toString()).put("senderId", sender.text.toString())
            work {
                value.put("url", CloudApi.base(value.getString("url")))
                require(value.getString("credential").length in 32..256)
                require(listOf("projectId", "appId", "apiKey", "senderId").all { value.getString(it).isNotBlank() })
                app.vault.put("receiver", value.toString())
                app.settings.edit().remove("cursor").apply()
                FirebaseRuntime.register(app) { ok -> runOnUiThread { if (!isDestroyed) status.setText(if (ok) R.string.registered else R.string.setup_failed) } }
                getString(R.string.registering)
            }
        }
        button(R.string.sync_history) {
            val intent = Intent(this, ReceiveService::class.java).putExtra("kind", "sync").putExtra("epoch", app.modes.epoch())
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        }
        layout.addView(TextView(this).apply { text = "/health chỉ kiểm tra Worker và sự hiện diện cấu hình; không xác minh FCM/Telegram hoặc gửi event." })
        button("Kiểm tra kết nối Worker") {
            val workerUrl = endpoint.text.toString()
            work {
                val health = CloudApi.request(CloudApi.base(workerUrl) + "/health", "")
                require(health.optInt("version") == 1)
                "Worker online · có cấu hình FCM=${health.optBoolean("configured")} · có cấu hình Telegram archive=${health.optBoolean("archiveConfigured")}"
            }
        }
        layout.addView(TextView(this).apply { setText(R.string.admin_section) })
        val account = field(R.string.cloudflare_account)
        val script = field(R.string.worker_name)
        val cloudflareToken = field(R.string.cloudflare_api_token, true)
        val admin = field(R.string.admin_credential, true)
        val serviceAccount = field(R.string.service_account_json, true, true)
        layout.addView(android.widget.TextView(this).apply { text = "Telegram: nhập bot token và ID Group để backup tháng. Bot cần quyền gửi file trong Group." })
        val botToken = android.widget.EditText(this).apply { hint = "Telegram bot token"; isSaveEnabled = false; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; this@CloudSettingsActivity.layout.addView(this) }
        val chatId = android.widget.EditText(this).apply { hint = "Telegram Group ID"; isSaveEnabled = false; this@CloudSettingsActivity.layout.addView(this) }
        val realtime = Switch(this).apply { text = "Gửi Telegram realtime ngoài backup tháng"; isChecked = app.settings.getBoolean("telegramRealtime", false); this@CloudSettingsActivity.layout.addView(this) }
        val testApi = Switch(this).apply { text = "Bật endpoint test giả (không có dữ liệu ngân hàng thật)"; isChecked = app.settings.getBoolean("allowTestApi", false); this@CloudSettingsActivity.layout.addView(this) }
        button(R.string.install_server_secrets) {
            val accountValue = account.text.toString(); val scriptValue = script.text.toString()
            val cfValue = cloudflareToken.text.toString(); val adminValue = admin.text.toString(); val saValue = serviceAccount.text.toString()
            val botValue = botToken.text.toString(); val chatValue = chatId.text.toString(); val realtimeValue = realtime.isChecked.toString(); val testApiValue = testApi.isChecked.toString()
            work {
                require(accountValue.matches(Regex("[a-f0-9]{32}")) && scriptValue.matches(Regex("[a-z0-9-]{3,63}")) && adminValue.length >= 32)
                val sa = JSONObject(saValue); require(sa.has("private_key") && sa.has("client_email") && sa.has("project_id"))
                val url = "https://api.cloudflare.com/client/v4/accounts/$accountValue/workers/scripts/$scriptValue/secrets"
                val secrets = mutableListOf("ADMIN_TOKEN" to adminValue, "FCM_SERVICE_ACCOUNT" to saValue,
                    "ALLOW_TEST_API" to testApiValue, "TELEGRAM_REALTIME" to realtimeValue,
                    "PUSH_VARIANT" to app.settings.getString("pushVariant", "B"),
                    "PUSH_PRIORITY" to app.settings.getString("pushPriority", "high"),
                    "TELEGRAM_DISABLED" to (if (botValue.matches(Regex("[0-9]{5,16}:[A-Za-z0-9_-]{20,100}")) && chatValue.matches(Regex("-?[0-9]{1,20}"))) "false" else "true"))
                if (botValue.isNotBlank() || chatValue.isNotBlank()) {
                    require(botValue.matches(Regex("[0-9]{5,16}:[A-Za-z0-9_-]{20,100}")) && chatValue.matches(Regex("-?[0-9]{1,20}")))
                    secrets.add("TELEGRAM_BOT_TOKEN" to botValue); secrets.add("TELEGRAM_CHAT_ID" to chatValue)
                }
                for ((name, text) in secrets) {
                    val result = CloudApi.request(url, cfValue, "PUT", JSONObject().put("name", name).put("text", text).put("type", "secret_text"))
                    check(result.optBoolean("success"))
                }
                app.settings.edit().putBoolean("allowTestApi", testApiValue == "true").putBoolean("telegramRealtime", realtimeValue == "true").apply()
                runOnUiThread { if (!isDestroyed) { cloudflareToken.text.clear(); serviceAccount.text.clear(); botToken.text.clear() } }
                getString(R.string.server_configured)
            }
        }
        val deviceId = field(R.string.device_id)
        button(R.string.create_recipient) {
            val url = endpoint.text.toString(); val token = admin.text.toString(); val id = deviceId.text.toString(); val credential = recipient.text.toString()
            work {
                CloudApi.request(CloudApi.base(url) + "/v0/admin/devices", token, "POST", JSONObject().put("id", id).put("credential", credential))
                getString(R.string.device_created)
            }
        }
        layout.addView(TextView(this).apply { text = "Ca A/B chỉ gửi event TEST giả: TEST bank · 150,000 VND · credit; cần bật endpoint TEST. Event mẫu tự hết hạn và không vào archive ngân hàng." })
        val priority = Switch(this).apply { setText(R.string.high_priority); isChecked = true; this@CloudSettingsActivity.layout.addView(this) }
        button(R.string.send_a) { sendSynthetic(endpoint.text.toString(), admin.text.toString(), "A", priority.isChecked) }
        button(R.string.send_b) { sendSynthetic(endpoint.text.toString(), admin.text.toString(), "B", priority.isChecked) }
    }
    private fun sendSynthetic(url: String, admin: String, variant: String, high: Boolean) {
        work {
            val event = JSONObject().put("eventId", UUID.randomUUID().toString()).put("bankLabel", "TEST bank")
                .put("amountMinor", "150000").put("currency", "VND").put("scale", 0).put("direction", "credit")
            val result = CloudApi.request(CloudApi.base(url) + "/v0/admin/events", admin, "POST", JSONObject().put("event", event).put("variant", variant).put("priority", if (high) "high" else "normal"))
            if (result.optBoolean("stored")) getString(R.string.cloud_stored) else getString(R.string.setup_failed)
        }
    }
}
