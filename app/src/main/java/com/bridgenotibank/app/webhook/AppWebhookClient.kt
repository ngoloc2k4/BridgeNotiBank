package com.bridgenotibank.app.webhook

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

/**
 * Asynchronous HTTP client for dispatching bank transaction notifications
 * to custom Webhooks (POS software, ERP systems, Sapo/KiotViet/Haravan bridges, or custom servers).
 */
object AppWebhookClient {

    private val executor = Executors.newFixedThreadPool(2)

    data class WebhookPayload(
        val event: String = "transaction_received",
        val bank: String,
        val amount: Long,
        val memo: String,
        val txId: String,
        val timestamp: Long = System.currentTimeMillis()
    ) {
        fun toJson(): String {
            return JSONObject().apply {
                put("event", event)
                put("bank", bank)
                put("amount", amount)
                put("memo", memo)
                put("txId", txId)
                put("timestamp", timestamp)
            }.toString()
        }
    }

    fun sendWebhookAsync(
        webhookUrl: String,
        secret: String,
        payload: WebhookPayload,
        onResult: ((success: Boolean, statusCode: Int, message: String) -> Unit)? = null
    ) {
        executor.execute {
            try {
                val cleanUrl = webhookUrl.trim()
                val isLocalHttp = cleanUrl.startsWith("http://localhost") ||
                    cleanUrl.startsWith("http://127.") ||
                    cleanUrl.startsWith("http://10.") ||
                    cleanUrl.startsWith("http://192.168.")
                if (cleanUrl.isBlank() || (!cleanUrl.startsWith("https://") && !isLocalHttp)) {
                    onResult?.invoke(false, 0, "URL Webhook phải dùng https:// (hoặc http:// nội bộ LAN)")
                    return@execute
                }

                val conn = (URL(cleanUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("User-Agent", "BridgeNotiBank-Webhook/1.0")
                    if (secret.isNotBlank()) {
                        setRequestProperty("X-Webhook-Secret", secret.trim())
                    }
                }

                val jsonBody = payload.toJson()
                OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { writer ->
                    writer.write(jsonBody)
                    writer.flush()
                }

                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.let {
                    BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).use { r -> r.readText() }
                }.orEmpty()
                conn.disconnect()

                if (code in 200..299) {
                    onResult?.invoke(true, code, "Gửi Webhook thành công (HTTP $code)")
                } else {
                    val preview = if (body.length > 120) body.take(120) + "..." else body
                    onResult?.invoke(false, code, "Máy chủ phản hồi HTTP $code: $preview")
                }
            } catch (e: Exception) {
                onResult?.invoke(false, 0, "Lỗi kết nối Webhook: ${e.localizedMessage ?: e.message}")
            }
        }
    }
}
