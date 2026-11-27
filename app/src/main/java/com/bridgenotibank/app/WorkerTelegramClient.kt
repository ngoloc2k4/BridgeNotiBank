package com.bridgenotibank.app

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors

/**
 * Asynchronous HTTP client for Cloudflare Worker & Telegram Integration.
 */
object WorkerTelegramClient {

    private val executor = Executors.newFixedThreadPool(2)

    data class TelegramConfigPayload(
        val botToken: String,
        val targetUserId: String,
        val groupId: String?,
        val topicId: String?,
        val enabled: Boolean
    )

    fun testWorkerConnection(
        workerUrl: String,
        token: String,
        onResult: (success: Boolean, message: String) -> Unit
    ) {
        executor.execute {
            try {
                val cleanUrl = workerUrl.trim().trimEnd('/')
                if (cleanUrl.isBlank()) {
                    onResult(false, "Vui lòng nhập địa chỉ Worker URL")
                    return@execute
                }
                val endpoint = "$cleanUrl/api/v1/health"
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 6_000
                    readTimeout = 6_000
                    if (token.isNotBlank()) {
                        setRequestProperty("Authorization", "Bearer ${token.trim()}")
                    }
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.let {
                    BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).use { r -> r.readText() }
                }.orEmpty()
                conn.disconnect()

                if (code in 200..299) {
                    onResult(true, "Kết nối thành công (HTTP $code): Worker hoạt động bình thường")
                } else {
                    onResult(false, "Lỗi HTTP $code: $body")
                }
            } catch (e: Exception) {
                onResult(false, "Không thể kết nối: ${e.localizedMessage ?: e.message}")
            }
        }
    }

    fun saveTelegramConfigToWorker(
        workerUrl: String,
        token: String,
        payload: TelegramConfigPayload,
        onResult: (success: Boolean, message: String) -> Unit
    ) {
        executor.execute {
            try {
                val cleanUrl = workerUrl.trim().trimEnd('/')
                if (cleanUrl.isBlank()) {
                    onResult(false, "Worker URL trống, không thể lưu lên Worker")
                    return@execute
                }
                val endpoint = "$cleanUrl/api/v1/telegram/config"
                val json = JSONObject().apply {
                    put("botToken", payload.botToken)
                    put("targetUserId", payload.targetUserId)
                    if (!payload.groupId.isNullOrBlank()) put("groupId", payload.groupId)
                    if (!payload.topicId.isNullOrBlank()) put("topicId", payload.topicId)
                    put("enabled", payload.enabled)
                }

                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    if (token.isNotBlank()) {
                        setRequestProperty("Authorization", "Bearer ${token.trim()}")
                    }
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

                if (code in 200..299) {
                    onResult(true, "Đã lưu cấu hình Telegram lên Worker thành công")
                } else {
                    onResult(false, "Worker từ chối (HTTP $code): $body")
                }
            } catch (e: Exception) {
                onResult(false, "Lỗi kết nối Worker: ${e.localizedMessage ?: e.message}")
            }
        }
    }

    fun sendDirectTelegramTest(
        botToken: String,
        targetChatId: String,
        topicId: String?,
        text: String,
        onResult: (success: Boolean, message: String) -> Unit
    ) {
        executor.execute {
            try {
                val cleanToken = botToken.trim()
                val cleanChatId = targetChatId.trim()
                if (cleanToken.isBlank() || cleanChatId.isBlank()) {
                    onResult(false, "Thiếu Bot Token hoặc Chat ID")
                    return@execute
                }

                val endpoint = "https://api.telegram.org/bot$cleanToken/sendMessage"
                val json = JSONObject().apply {
                    put("chat_id", cleanChatId)
                    put("text", text)
                    put("parse_mode", "HTML")
                    if (!topicId.isNullOrBlank()) {
                        put("message_thread_id", topicId.trim())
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

                if (code in 200..299) {
                    onResult(true, "Đã gửi tin nhắn Telegram thành công! Hãy kiểm tra ứng dụng Telegram.")
                } else {
                    onResult(false, "Telegram API lỗi (HTTP $code): $body")
                }
            } catch (e: Exception) {
                onResult(false, "Lỗi kết nối Telegram: ${e.localizedMessage ?: e.message}")
            }
        }
    }
}
