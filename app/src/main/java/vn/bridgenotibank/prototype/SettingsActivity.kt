package vn.bridgenotibank.prototype
import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.WindowManager
import android.widget.*
import org.json.JSONObject

class SettingsActivity : Activity() {
    private val app get() = application as BridgeApp
    private lateinit var layout: LinearLayout
    private lateinit var status: TextView
    private val maximumProfile = 32768
    private fun text(s: String) { layout.addView(TextView(this).apply { text = s }) }
    private fun field(label: String, value: String = "", secret: Boolean = false, multi: Boolean = false): EditText {
        text(label)
        return EditText(this).apply {
            setText(value); isSaveEnabled = false
            inputType = InputType.TYPE_CLASS_TEXT or (if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else if (multi) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
            if (Build.VERSION.SDK_INT >= 26) importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (multi) { minLines = 4; maxLines = 10 }; this@SettingsActivity.layout.addView(this)
        }
    }
    private fun button(label: String, action: () -> Unit) { layout.addView(Button(this).apply { text = label; setOnClickListener { action() } }) }
    private fun work(action: () -> String) { app.io.execute { val result = runCatching(action).getOrDefault("Không thành công. Kiểm tra cấu hình/kết nối."); runOnUiThread { if (!isDestroyed) status.text = result } } }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state); window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20, 64, 20, 32) }
        setContentView(ScrollView(this).apply { addView(layout) }); status = TextView(this); layout.addView(status)
        text("Chỉ một chế độ hoạt động. POS không tạo TTS. Lịch sử giao dịch chỉ trên cloud.")
        button(if (app.modes.enabled()) "Tạm dừng toàn bộ" else "Tiếp tục chế độ đã chọn") {
            app.settings.edit().putBoolean("paused", app.modes.enabled()).commit(); app.modes.switch(app.modes.mode()); recreate()
        }
        val modes = RadioGroup(this)
        Mode.entries.forEach { mode -> modes.addView(RadioButton(this).apply { id = mode.ordinal + 100; text = when(mode) { Mode.SEND -> "Gửi"; Mode.RECEIVE -> "Nhận"; Mode.POS -> "POS" }; isChecked = app.modes.mode() == mode }) }
        layout.addView(modes)
        modes.setOnCheckedChangeListener { _, id -> app.modes.switch(Mode.entries[id - 100]); recreate() }
        val mode = app.modes.mode()
        layout.addView(Switch(this).apply { text = "Ting Ting (${mode.name})"; isChecked = app.settings.getBoolean("sound_${mode.name}", true); setOnCheckedChangeListener { _, v -> app.settings.edit().putBoolean("sound_${mode.name}", v).apply() } })
        if (mode != Mode.POS) layout.addView(Switch(this).apply { text = "Đọc TTS tiếng Việt"; isChecked = app.settings.getBoolean("tts_${mode.name}", false); setOnCheckedChangeListener { _, v -> app.settings.edit().putBoolean("tts_${mode.name}", v).apply(); if (!v) Speech.stop() } })
        button("Thử Ting Ting") { Chime.play() }
        if (mode == Mode.POS) {
            layout.addView(Switch(this).apply { text = "Popup phía dưới"; isChecked = app.settings.getBoolean("popupBottom", false); setOnCheckedChangeListener { _, v -> app.settings.edit().putBoolean("popupBottom", v).apply() } })
            val seconds = field("Thời lượng popup 2–15 giây", app.settings.getInt("popupSeconds", 5).toString())
            button("Lưu popup") { val n = seconds.text.toString().toIntOrNull(); if (n != null && n in 2..15) app.settings.edit().putInt("popupSeconds", n).apply() }
        }
        if (mode == Mode.SEND) sender()
        else receiver()
        button("Xuất profile không có credential") { startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, "bridge-profile.json"), 10) }
        button("Nhập profile không có credential") { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/json").addCategory(Intent.CATEGORY_OPENABLE), 11) }
        button("Quản trị: cấp máy, Telegram backup và phục hồi") { startActivity(Intent(this, AdminActivity::class.java)) }
        button("Cấu hình Firebase/Cloudflare thủ công") { startActivity(Intent(this, CloudSettingsActivity::class.java)) }
    }
    private fun sender() {
        button("Cấp quyền đọc notification") { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        text("Âm ngân hàng gốc được quản lý trong cài đặt notification của Android/ngân hàng; app không tự tắt âm đó.")
        val existing = runCatching { JSONObject(app.vault.get("sender")) }.getOrDefault(JSONObject())
        val url = field("Worker HTTPS", existing.optString("url")); val token = field("Credential máy Gửi", secret = true)
        button("Lưu máy Gửi") { val u = url.text.toString(); val t = token.text.toString(); work {
            require(t.length in 32..256); app.vault.put("sender", JSONObject().put("url", CloudApi.base(u)).put("credential", t).toString()); "Đã lưu trong Keystore."
        } }
        button("Gửi lại hàng đợi hôm nay") { Recovery.startSender(app) }
        val installed = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { "${it.loadLabel(packageManager)}: ${it.activityInfo.packageName}" }.distinct().sorted().take(100)
        text("App hiện có (chỉ package ghi trong rule mới được đọc):\n" + installed.joinToString("\n"))
        text("Rule RE2/J: đúng một capture amount; currency/scale/direction cố định, không tự đoán. Chưa có preset ngân hàng được chứng minh bằng mẫu thật.")
        val rules = field("JSON rule", app.settings.getString("rules", "[]")!!, multi = true)
        button("Kiểm tra và lưu rule") { val raw = rules.text.toString(); work { RuleStore.decode(raw); app.settings.edit().putString("rules", raw).apply(); "Đã lưu rule và allowlist." } }
        val sample = field("Thử notification trong RAM (không lưu)", multi = true)
        button("Thử parser, không gửi") { val input = sample.text.toString(); val raw = rules.text.toString(); work {
            require(input.length <= 8192)
            if (BankParser.sensitive(input)) "Đã loại nội dung xác thực."
            else "Số rule match hợp lệ: " + RuleStore.decode(raw).count { BankParser.parse(it, input) != null }
        } }
    }
    private var historyCursor = 0L
    private fun receiver() {
        button("Về đầu lịch sử cloud") { historyCursor = 0L; status.text = "Đã đặt lại trang." }
        button("Đồng bộ event thiếu (không đọc lại âm)") { Recovery.sync(app) }
        text("Ghép máy: quản trị tạo mã trên máy Gửi/cấu hình cloud. Credential riêng được sinh trên máy này.")
        val url = field("Worker HTTPS để ghép"); val code = field("Mã ghép một lần", secret = true)
        button("Ghép máy bằng mã") { val u = url.text.toString(); val c = code.text.toString(); work {
            val credential = java.util.UUID.randomUUID().toString() + java.util.UUID.randomUUID().toString()
            val result = CloudApi.request(CloudApi.base(u) + "/v1/pair/redeem", "", "POST", JSONObject().put("code", c).put("credential", credential).put("id", java.util.UUID.randomUUID().toString()))
            val old = runCatching { JSONObject(app.vault.get("receiver")) }.getOrDefault(JSONObject())
            old.put("url", CloudApi.base(u)).put("credential", credential); app.vault.put("receiver", old.toString()); app.settings.edit().remove("cursor").apply()
            val pendingId = result.getString("deviceId")
            app.settings.edit().putString("pendingDeviceId", pendingId).apply()
            "${result.optString("state")}. ID cần gửi quản trị xác nhận: $pendingId. Sau xác nhận, nhập Firebase trong cấu hình cloud."
        } }
        button("Lịch sử D1: trang kế tiếp 25 event, chỉ RAM") { work {
            val config = JSONObject(app.vault.get("receiver")); val response = CloudApi.request(config.getString("url") + "/v1/device/history?after=$historyCursor", config.getString("credential"))
            val events = response.getJSONArray("events")
            historyCursor = response.getLong("cursor")
            (0 until events.length()).joinToString("\n") { val event = EventCodec.decode(events.getJSONObject(it).toString()); "${event.bankLabel}: ${event.displayAmount()}" }.ifEmpty { "Chưa có giao dịch." }
        } }
    }
    @Deprecated("Framework result API retained for minimal API 24 dependencies")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        work {
            if (requestCode == 10) {
                val profile = JSONObject().put("version", 1).put("rules", org.json.JSONArray(app.settings.getString("rules", "[]"))).put("popupSeconds", app.settings.getInt("popupSeconds", 5)).put("popupBottom", app.settings.getBoolean("popupBottom", false))
                contentResolver.openOutputStream(uri, "wt")!!.use { it.write(profile.toString(2).toByteArray()) }; "Đã xuất profile, không có khóa."
            } else {
                val bytes = contentResolver.openInputStream(uri)!!.use { input -> val buffer = java.io.ByteArrayOutputStream(); val block = ByteArray(2048); while (true) { val n = input.read(block); if (n < 0) break; require(buffer.size() + n <= maximumProfile); buffer.write(block, 0, n) }; buffer.toByteArray() }
                val profile = JSONObject(String(bytes, Charsets.UTF_8)); require(profile.getInt("version") == 1)
                require(profile.keys().asSequence().all { it in listOf("version", "rules", "popupSeconds", "popupBottom") })
                val raw = profile.getJSONArray("rules").toString(); RuleStore.decode(raw)
                val seconds = profile.getInt("popupSeconds"); require(seconds in 2..15)
                app.settings.edit().putString("rules", raw).putInt("popupSeconds", seconds).putBoolean("popupBottom", profile.getBoolean("popupBottom")).apply(); "Đã nhập profile."
            }
        }
    }
}
