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
import com.bridgenotibank.app.sync.PairedDeviceStore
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
        val deviceStore = PairedDeviceStore(dbHelper, config)
        val flusher = DeliveryFlusher(
            repository,
            mapOf(
                DeliveryChannel.NTFY to NtfyChannelSender(config, deviceStore),
                DeliveryChannel.TELEGRAM to TelegramChannelSender(config)
            )
        )
        // Đợt 22: flush ném lỗi DB thoáng qua (expire/claim/mark) thì
        // vẫn phải hẹn lần sau — trước đây scheduleNext ở cuối không
        // chạy, dòng PENDING nằm im tới lần enqueue/mở app/boot kế
        // tiếp, quá 30 phút thành FAILED dù mạng tốt.
        try {
            // Đợt 20: flush/expire/prune theo giờ đã qua guard nhảy đồng
            // hồ, đồng hồ nhảy xa không giết hàng loạt dòng PENDING.
            val summary = flusher.flush(config.trustedNowMs(), shouldContinue = { !isStopped }, clock = config::trustedNowMs)
            Log.i(TAG, "Delivery flush: sent=${summary.sent} retry=${summary.retried} failed=${summary.failed}")
            // Đợt 6: retention SENT 7 ngày / FAILED 30 ngày ở nền sau
            // flush; lỗi prune chỉ log, không chặn hẹn flush tiếp theo.
            runCatching { repository.pruneTerminal(config.trustedNowMs()) }
                .onSuccess { deleted ->
                    if (deleted > 0) Log.i(TAG, "Pruned $deleted old delivery_queue rows")
                }
                .onFailure { Log.w(TAG, "Delivery queue prune failed: ${it.message}") }
        } catch (e: Exception) {
            Log.e(TAG, "Delivery flush lỗi, vẫn hẹn lần sau", e)
        } finally {
            // Hẹn lần flush tiếp theo đúng next_attempt_at sớm nhất.
            scheduleNext(applicationContext, repository)
            // Đợt 24: đóng helper của lượt worker này — trước đây mỗi
            // lượt flush để lại một SQLiteOpenHelper không đóng.
            runCatching { dbHelper.close() }
        }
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
            // Đợt 24: helper tạo tại đây phải đóng sau khi hẹn xong.
            val helper = BridgeDatabaseHelper(context)
            try {
                scheduleNext(context, DeliveryQueueRepository(helper))
            } finally {
                runCatching { helper.close() }
            }
        }

        internal fun scheduleNext(context: Context, repository: DeliveryQueueRepository) {
            // Đợt 22: scheduleNext không bao giờ ném ra caller — lỗi
            // DB/WorkManager ở đây trước đây nuốt chuông/TTS của giao
            // dịch vừa enqueue (listener) và mất hẹn retry (worker).
            // Lần enqueue/mở app/boot kế tiếp sẽ hẹn lại.
            runCatching {
                scheduleNextOrThrow(context, repository)
            }.onFailure { Log.w(TAG, "Hẹn DeliveryWorker lỗi: ${it.message}") }
        }

        private fun scheduleNextOrThrow(context: Context, repository: DeliveryQueueRepository) {
            // Đợt 22: delay theo cùng hệ giờ tin được với
            // next_attempt_at (listener/flush đều đóng dấu trustedNow
            // từ đợt này). Trước đây delay theo giờ tường: đồng hồ
            // nhảy tiến -> delay 0, worker quay vòng liên tục; nhảy
            // lùi -> retry treo đúng bằng độ lệch, hết cửa sổ 30 phút.
            val trustedNow = AppConfigStore(context).trustedNowMs()
            repository.expireOverdue(trustedNow)
            val earliest = repository.earliestNextAttemptAt() ?: return
            val delayMs = (earliest - trustedNow).coerceAtLeast(0L)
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

/**
 * Gửi ntfy tới đúng một thiết bị bằng topic/khóa riêng của máy đó (đợt 5),
 * cùng eventId nên receiver dedupe, gửi lại không báo trùng. Máy đã thu
 * hồi/đang chờ ghép lại hoặc dòng thuộc kênh dùng chung cũ (deviceId rỗng)
 * thì FAILED rõ ràng, không gửi âm thầm qua kênh cũ.
 */
class NtfyChannelSender(
    private val config: AppConfigStore,
    private val deviceStore: PairedDeviceStore
) : ChannelSender {
    override fun send(item: DeliveryItem): DeliveryResult {
        if (!config.ntfyEnabled) return DeliveryResult.Permanent("Kênh ntfy đã tắt")
        if (item.deviceId.isBlank()) {
            return DeliveryResult.Permanent(
                "Dòng gửi thuộc kênh dùng chung cũ đã ngừng: hãy ghép lại từng máy bằng QR hoặc mã 8 ký tự"
            )
        }
        val device = deviceStore.device(item.deviceId)
            ?: return DeliveryResult.Permanent("Thiết bị đã bị thu hồi")
        if (!device.isActive) {
            return DeliveryResult.Permanent(
                "Thiết bị ${device.deviceName} cần ghép lại để nhận khóa riêng"
            )
        }
        val aesKey = deviceStore.aesKeyBase64For(device)
            ?: return DeliveryResult.Permanent(
                "Không đọc được khóa riêng của ${device.deviceName} (Keystore lỗi), hãy ghép lại máy đó"
            )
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
            return DeliveryResult.Permanent("Khóa riêng của ${device.deviceName} không hợp lệ: ${e.message}")
        }
        val result = NtfyClient.publishDetailed(
            baseUrl = config.ntfyServerUrl.ifBlank { NtfyClient.DEFAULT_SERVER_URL },
            topic = device.channelTopic,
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
        // Đợt 11: luôn gắn mã nhắc suy từ eventId vào cuối tin, kể cả
        // template tùy chỉnh, để máy Sender khớp chính xác tin Telegram
        // trùng/nhắc lại với giao dịch cũ và chỉ đọc lại, không cộng thêm.
        val text = config.formatTelegramMessage(
            amount = BankNotificationParser.formatVnd(item.amountMinor),
            bank = item.bankLabel,
            memo = item.memo ?: "",
            txId = item.txId.ifBlank { "—" },
            time = timeStr
        ) + TelegramReminder.refLineFor(item.eventId)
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
