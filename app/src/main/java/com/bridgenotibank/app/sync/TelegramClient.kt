package com.bridgenotibank.app.sync

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

/**
 * Client Telegram Bot API trực tiếp (không qua Worker).
 * [sendMessage] đồng bộ, trả mã HTTP + retry_after để hàng đợi giao hàng
 * phân loại lỗi; [sendMessageAsync] cho nút gửi thử trên UI.
 */
object TelegramClient {

    private val executor = Executors.newFixedThreadPool(2)

    data class SendResult(
        val httpCode: Int?,
        val body: String,
        val error: String?,
        val retryAfterMs: Long? = null
    ) {
        val isSuccess: Boolean get() = error == null
    }

    fun sendMessage(
        botToken: String,
        targetChatId: String,
        topicId: String?,
        text: String
    ): SendResult {
        val cleanToken = botToken.trim()
        val cleanChatId = targetChatId.trim()
        if (cleanToken.isBlank() || cleanChatId.isBlank()) {
            return SendResult(400, "", "Thiếu Bot Token hoặc Chat ID")
        }
        // Đợt 16: message_thread_id của Bot API là Integer. Gửi dạng
        // String như trước có thể bị server trả 400 vĩnh viễn (mất tin
        // Telegram dù cấu hình topic đúng). Topic không phải số thì báo
        // lỗi cấu hình rõ ràng thay vì gửi đi rồi FAILED khó hiểu, và
        // không tự bỏ topic (tin sẽ rơi vào luồng chung sai đích).
        val threadId = parseThreadId(topicId)
        if (!topicId.isNullOrBlank() && threadId == null) {
            return SendResult(
                400, "",
                "Topic ID Telegram không hợp lệ (phải là số): ${topicId.trim()}"
            )
        }
        return try {
            val endpoint = "https://api.telegram.org/bot$cleanToken/sendMessage"
            val json = JSONObject().apply {
                put("chat_id", cleanChatId)
                put("text", text)
                put("parse_mode", "HTML")
                if (threadId != null) {
                    put("message_thread_id", threadId)
                }
            }
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 8_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            conn.outputStream.use { out ->
                out.write(json.toString().toByteArray(StandardCharsets.UTF_8))
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.let {
                BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).use { r -> r.readText() }
            }.orEmpty()
            conn.disconnect()
            if (code in 200..299 && isOkBody(body)) {
                SendResult(code, body, null)
            } else if (code in 200..299) {
                // Đợt 22: HTTP 2xx chưa đủ — proxy/captive portal trả
                // 200 HTML, hoặc body ok=false, trước đây bị mark SENT
                // sai trạng thái. Coi như lỗi tạm thời (502) để hàng
                // đợi retry trong cửa sổ 30 phút.
                SendResult(
                    httpCode = 502,
                    body = body,
                    error = "Telegram trả HTTP $code nhưng không xác nhận ok: " +
                        descriptionOf(body).replace(cleanToken, "***")
                )
            } else {
                SendResult(
                    httpCode = code,
                    body = body,
                    error = "Telegram API lỗi (HTTP $code): " +
                        descriptionOf(body).replace(cleanToken, "***"),
                    retryAfterMs = parseRetryAfterMs(body)
                )
            }
        } catch (e: Exception) {
            // Đợt 22: thông điệp exception có thể chứa endpoint gồm bot
            // token (URL dị dạng) — redact trước khi lưu last_error/UI.
            val message = (e.localizedMessage ?: e.message ?: e.javaClass.simpleName)
                .replace(cleanToken, "***")
            SendResult(null, "", "Lỗi kết nối Telegram: $message")
        }
    }

    fun sendMessageAsync(
        botToken: String,
        targetChatId: String,
        topicId: String?,
        text: String,
        onResult: (success: Boolean, message: String) -> Unit
    ) {
        executor.execute {
            val result = sendMessage(botToken, targetChatId, topicId, text)
            if (result.isSuccess) {
                onResult(true, "Đã gửi tin nhắn Telegram thành công! Hãy kiểm tra ứng dụng Telegram.")
            } else {
                onResult(false, result.error ?: "Gửi Telegram thất bại")
            }
        }
    }

    /** Đợt 22: Bot API thành công thật khi body JSON có ok=true. */
    internal fun isOkBody(body: String): Boolean = runCatching {
        JSONObject(body).optBoolean("ok", false)
    }.getOrDefault(false)

    /** Topic ID hợp lệ là số nguyên dương; rỗng/không số -> null. */
    internal fun parseThreadId(topicId: String?): Long? =
        topicId?.trim()?.toLongOrNull()?.takeIf { it > 0 }

    /** Telegram trả parameters.retry_after (giây) khi 429. */
    internal fun parseRetryAfterMs(body: String): Long? = runCatching {
        val seconds = JSONObject(body)
            .optJSONObject("parameters")
            ?.optLong("retry_after", -1L) ?: -1L
        if (seconds > 0) seconds * 1000L else null
    }.getOrNull()

    private fun descriptionOf(body: String): String = runCatching {
        JSONObject(body).optString("description", body)
    }.getOrDefault(body)
}
