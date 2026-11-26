package vn.bridgenotibank.prototype

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.widget.*
import org.json.JSONObject

/** Explicit admin screen. Privileged values are not copied into receiver pairing/profile exports. */
class AdminActivity : Activity() {
    private val app get() = application as BridgeApp
    private lateinit var form: LinearLayout
    private lateinit var status: TextView
    private lateinit var url: EditText
    private lateinit var token: EditText
    private fun field(label: String, secret: Boolean = false, value: String = ""): EditText {
        form.addView(TextView(this).apply { text = label })
        return EditText(this).apply { setText(value); isSaveEnabled = false
            inputType = InputType.TYPE_CLASS_TEXT or if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else 0
            if (Build.VERSION.SDK_INT >= 26) importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            form.addView(this)
        }
    }
    private fun button(label: String, action: () -> Unit) { form.addView(Button(this).apply { text = label; setOnClickListener { action() } }) }
    private fun call(path: String, payload: JSONObject? = null, done: (JSONObject) -> String = { it.toString(2) }) {
        val endpoint = url.text.toString(); val credential = token.text.toString()
        app.io.execute {
            val message = runCatching { done(CloudApi.request(CloudApi.base(endpoint) + path, credential, if (payload == null) "GET" else "POST", payload)) }.getOrDefault("Không thành công. Không có dữ liệu nào được xác nhận xóa.")
            runOnUiThread { if (!isDestroyed) status.text = message }
        }
    }
    override fun onCreate(state: Bundle?) {
        super.onCreate(state); window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20, 64, 20, 32) }
        setContentView(ScrollView(this).apply { addView(form) }); status = TextView(this); form.addView(status)
        url = field("Worker HTTPS"); token = field("Credential quản trị", true)
        button("Tạo mã ghép 10 phút") { call("/v1/admin/pairs", JSONObject()) { "Mã ghép một lần: ${it.getString("code")}\nSau khi máy nhận nhập mã, kiểm tra ID và xác nhận bên dưới." } }
        button("Liệt kê thiết bị để đối chiếu ID") { call("/v1/admin/devices") }
        val id = field("ID máy cần cấp / xác nhận / thu hồi", value = app.settings.getString("pendingDeviceId", "") ?: "")
        val credential = field("Credential riêng 32+ ký tự cho máy mới", true)
        button("Cấp máy Gửi") { call("/v1/admin/devices", JSONObject().put("id", id.text.toString()).put("credential", credential.text.toString()).put("role", "send")) }
        button("Xác nhận máy nhận đang chờ") { call("/v1/admin/approve", JSONObject().put("id", id.text.toString())) }
        button("Thu hồi credential máy") { call("/v1/admin/revoke", JSONObject().put("id", id.text.toString())) }
        button("Xem trạng thái delivery / Telegram / archive") { call("/v1/admin/status") }
        button("Chạy thêm một bước backup tháng cũ") { call("/v1/admin/archive/tick", JSONObject()) }
        form.addView(TextView(this).apply { text = "Restore chỉ dùng file JSON part đã kiểm hash với manifest tải từ Telegram. Không phát lại popup/TTS/push. Dùng D1 trống cho kiểm tra phục hồi." })
        button("Chọn JSON part để restore") { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/json").addCategory(Intent.CATEGORY_OPENABLE), 50) }
        expectedHash = field("SHA-256 của JSON part từ manifest (bắt buộc)")
        button("Tạo D1/Worker mới từ mã đóng gói trong APK") { startActivity(Intent(this, ProvisionActivity::class.java)) }
    }
    private lateinit var expectedHash: EditText
    @Deprecated("API 24 framework document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 50 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return; val sha = expectedHash.text.toString().lowercase()
        if (!sha.matches(Regex("[a-f0-9]{64}"))) { status.text = "Cần hash chính xác trong manifest."; return }
        val endpoint = url.text.toString(); val credential = token.text.toString()
        app.io.execute {
            val message = runCatching {
                val raw = contentResolver.openInputStream(uri)!!.use { stream -> val bytes = stream.readBytesBounded(30000); String(bytes, Charsets.UTF_8) }
                check(DailyOutbox.digest(raw) == sha)
                CloudApi.request(CloudApi.base(endpoint) + "/v1/admin/restore", credential, "POST", JSONObject().put("content", raw).put("sha256", sha)).toString(2)
            }.getOrDefault("Restore không thành công. Kiểm tra hash, file và D1.")
            runOnUiThread { if (!isDestroyed) status.text = message }
        }
    }
}
fun java.io.InputStream.readBytesBounded(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream(); val block = ByteArray(4096)
    while (true) { val n = read(block); if (n < 0) break; require(out.size() + n <= limit); out.write(block, 0, n) }
    return out.toByteArray()
}
