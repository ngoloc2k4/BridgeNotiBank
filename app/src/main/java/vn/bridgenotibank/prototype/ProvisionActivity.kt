package vn.bridgenotibank.prototype
import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.widget.*
import org.json.JSONObject

/** Creates new resources only. Existing Worker names are refused to protect unrelated projects. */
class ProvisionActivity : Activity() {
    private val app get() = application as BridgeApp
    override fun onCreate(state: Bundle?) {
        super.onCreate(state); window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20, 64, 20, 32) }
        setContentView(ScrollView(this).apply { addView(form) })
        val status = TextView(this); form.addView(status)
        fun field(label: String, secret: Boolean = false): EditText {
            form.addView(TextView(this).apply { text = label })
            return EditText(this).apply { isSaveEnabled = false; inputType = InputType.TYPE_CLASS_TEXT or if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else 0
                if (Build.VERSION.SDK_INT >= 26) importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                form.addView(this)
            }
        }
        val account = field("Cloudflare account ID"); val token = field("API token chỉ account mới / quyền Workers Scripts + D1", true)
        val worker = field("Tên Worker MỚI, vd bridgenotibank-..."); val database = field("Tên D1 MỚI")
        val dbId = field("D1 ID vừa tạo (chỉ DB mới của project này)")
        val variant = RadioGroup(this)
        val variantA = RadioButton(this).apply { id = android.view.View.generateViewId(); text = "FCM A: event data"; isChecked = true }
        val variantB = RadioButton(this).apply { id = android.view.View.generateViewId(); text = "FCM B: hint rồi lấy từ Worker" }
        variant.addView(variantA); variant.addView(variantB)
        form.addView(variant)
        val high = Switch(this).apply { text = "FCM high priority"; isChecked = true; form.addView(this) }
        val testApi = Switch(this).apply { text = "Cho phép gửi event TEST giả (tắt mặc định)"; isChecked = false; form.addView(this) }
        val telegramRealtime = Switch(this).apply { text = "Telegram realtime (ngoài archive tháng)"; isChecked = false; form.addView(this) }
        val createDb = Button(this).apply { text = "1. Tạo D1 mới" }; form.addView(createDb)
        val deploy = Button(this).apply { text = "2. Áp dụng schema vào D1 mới và tạo Worker mới" }; form.addView(deploy)
        createDb.setOnClickListener {
            val a = account.text.toString(); val t = token.text.toString(); val name = database.text.toString()
            app.io.execute { val message = runCatching {
                require(a.matches(Regex("[a-f0-9]{32}")) && name.matches(Regex("[a-z0-9-]{3,63}")))
                val result = CloudApi.request("https://api.cloudflare.com/client/v4/accounts/$a/d1/database", t, "POST", JSONObject().put("name", name))
                check(result.getBoolean("success")); val id = result.getJSONObject("result").getString("uuid")
                app.settings.edit().putString("createdD1", "$a/$id").apply()
                runOnUiThread { if (!isDestroyed) dbId.setText(id) }; "Đã tạo D1 mới."
            }.getOrDefault("Không tạo được D1. Kiểm tra quyền/token hoặc tên đã tồn tại.")
                runOnUiThread { if (!isDestroyed) status.text = message }
            }
        }
        deploy.setOnClickListener {
            val a = account.text.toString(); val t = token.text.toString(); val name = worker.text.toString(); val id = dbId.text.toString()
            val selected = when (variant.checkedRadioButtonId) {
                variantA.id -> "A"
                variantB.id -> "B"
                else -> return@setOnClickListener
            }
            val priority = if (high.isChecked) "high" else "normal"
            val testApiEnabled = testApi.isChecked
            val telegramRealtimeEnabled = telegramRealtime.isChecked
            app.io.execute { val message = runCatching {
                require(app.settings.getString("createdD1", "") == "$a/$id")
                require(name.matches(Regex("[a-z0-9-]{3,63}")))
                CloudProvision.deploy(app, a, t, name, id, selected, priority, testApiEnabled, telegramRealtimeEnabled)
                runOnUiThread { if (!isDestroyed) token.text.clear() }
                "Đã tạo Worker mới. Tiếp tục màn hình Cloud để nhập ADMIN_TOKEN, Firebase service account và bot Telegram."
            }.getOrDefault("Không triển khai được. Worker không do phiên cấu hình này tạo sẽ bị từ chối; không sửa project cũ.")
                runOnUiThread { if (!isDestroyed) status.text = message }
            }
        }
    }
}
