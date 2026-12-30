package com.bridgenotibank.app.sender

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.bridgenotibank.app.AppConfigStore
import com.bridgenotibank.app.crypto.Base64Compat
import com.bridgenotibank.app.crypto.CryptoHelper
import com.bridgenotibank.app.storage.BridgeDatabaseHelper
import com.bridgenotibank.app.sync.NtfyClient
import com.bridgenotibank.app.sync.TelegramClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Flush hàng đợi giao hàng ntfy + Telegram.
 *
 * WorkManager chỉ là hẹn giờ: unique work REPLACE với initial delay đúng
 * next_attempt_at sớm nhất trong DB, constraint có mạng, không backoff
 * riêng. Lịch retry do [DeliveryRetryPolicy] quyết định duy nhất.
 */
class DeliveryWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val dbHelper = BridgeDatabaseHelper(applicationContext)
        val repository = DeliveryQueueRepository(dbHelper)
        val config = AppConfigStore(applicationContext)
        val flusher = DeliveryFlusher(
            repository,
            mapOf(
                DeliveryChannel.NTFY to NtfyChannelSender(config),
                DeliveryChannel.TELEGRAM to TelegramChannelSender(config)
            )
        )
        val summary = flusher.flush(System.currentTimeMillis()) { !isStopped }
        Log.i(TAG, "Delivery flush: sent=${summary.sent} retry=${summary.retried} failed=${summary.failed}")
        // Hẹn lần flush tiếp theo đúng next_attempt_at sớm nhất còn lại.
        scheduleNext(applicationContext, repository)
        Result.success()
    }

    companion object {
        private const val TAG = "DeliveryWorker"
        private const val WORK_NAME = "delivery_queue_flush"

        /**
         * Hẹn flush theo dòng PENDING sớm nhất trong DB. Gọi sau enqueue,
         * khi mở app và khi boot. Dòng quá hạn được đánh FAILED ngay cả
         * khi chưa có mạng để UI nhìn thấy.
         */
        fun scheduleNext(context: Context) {
            val repository = DeliveryQueueRepository(BridgeDatabaseHelper(context))
            scheduleNext(context, repository)
        }

        internal fun scheduleNext(context: Context, repository: DeliveryQueueRepository) {
            val now = System.currentTimeMillis()
            repository.expireOverdue(now)
            val earliest = repository.earliestNextAttemptAt() ?: return
            val delayMs = (earliest - now).coerceAtLeast(0L)
            val request = OneTimeWorkRequestBuilder<DeliveryWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}

/** Gửi lại ntfy với cùng eventId: receiver dedupe nên không báo trùng. */
class NtfyChannelSender(private val config: AppConfigStore) : ChannelSender {
    override fun send(item: DeliveryItem): DeliveryResult {
        if (!config.ntfyEnabled) return DeliveryResult.Permanent("Kênh ntfy đã tắt")
        val topic = config.ntfyChannelTopic.trim()
        val aesKey = config.ntfyAesKey.trim()
        if (topic.isBlank() || aesKey.isBlank()) {
            return DeliveryResult.Permanent("Chưa ghép kênh ntfy")
        }
        val payload = JSONObject().apply {
            put("eventId", item.eventId)
            put("bank", item.bankLabel)
            put("amountMinor", item.amountMinor)
            put("memo", item.memo ?: "")
            put("txId", item.txId)
            put("timestamp", item.timestampMs)
            put("sourcePackage", item.sourcePackage)
        }.toString()
        val cipherText = try {
            CryptoHelper.encrypt(payload, Base64Compat.decode(aesKey))
        } catch (e: Exception) {
            return DeliveryResult.Permanent("Khóa ntfy không hợp lệ: ${e.message}")
        }
        val result = NtfyClient.publishDetailed(
            baseUrl = config.ntfyServerUrl.ifBlank { NtfyClient.DEFAULT_SERVER_URL },
            topic = topic,
            message = cipherText,
            noCache = false,
            firebase = false,
            priority = 4
        )
        val code = result.httpCode
            ?: return DeliveryResult.Retryable(result.error ?: "Lỗi kết nối ntfy")
        return DeliveryRetryPolicy.classifyHttp(
            DeliveryChannel.NTFY, code, result.error ?: "HTTP $code"
        )
    }
}

/**
 * Gửi Telegram. Giới hạn đã biết: nếu lần gửi trước đã tới Telegram nhưng
 * response bị mất, gửi lại sẽ trùng một tin — Telegram Bot API không có
 * khóa idempotency phía client.
 */
class TelegramChannelSender(private val config: AppConfigStore) : ChannelSender {
    override fun send(item: DeliveryItem): DeliveryResult {
        if (!config.telegramEnabled) return DeliveryResult.Permanent("Kênh Telegram đã tắt")
        val botToken = config.telegramBotToken.trim()
        val chatId = config.telegramTargetUserId.trim()
        if (botToken.isBlank() || chatId.isBlank()) {
            return DeliveryResult.Permanent("Thiếu Bot Token hoặc Chat ID")
        }
        val timeStr = SimpleDateFormat("HH:mm:ss dd/MM/yyyy", Locale.getDefault())
            .format(Date(item.timestampMs))
        val text = config.formatTelegramMessage(
            amount = BankNotificationParser.formatVnd(item.amountMinor),
            bank = item.bankLabel,
            memo = item.memo ?: "",
            txId = item.txId.ifBlank { "—" },
            time = timeStr
        )
        val result = TelegramClient.sendMessage(
            botToken = botToken,
            targetChatId = chatId,
            topicId = config.telegramTopicId.trim().takeIf { it.isNotBlank() },
            text = text
        )
        val code = result.httpCode
            ?: return DeliveryResult.Retryable(result.error ?: "Lỗi kết nối Telegram")
        return DeliveryRetryPolicy.classifyHttp(
            DeliveryChannel.TELEGRAM, code, result.error ?: "HTTP $code", result.retryAfterMs
        )
    }
}
