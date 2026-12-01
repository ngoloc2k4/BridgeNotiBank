package com.bridgenotibank.app.sender

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * OutboxWorker – Gửi các OutboxEvent PENDING lên Cloudflare Worker.
 * Exponential backoff: 30s → 2m → 10m → 30m → 2h (tối đa 5 lần).
 * Ticket 10 – Sender Outbox & WorkManager Retry.
 */
class OutboxWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val workerUrl = inputData.getString(KEY_WORKER_URL) ?: return Result.failure()
        val bearerToken = inputData.getString(KEY_BEARER_TOKEN) ?: return Result.failure()
        val senderId = inputData.getString(KEY_SENDER_ID) ?: return Result.failure()

        val db = com.bridgenotibank.app.storage.BridgeDatabaseHelper(applicationContext)
        val repo = OutboxRepository(db)
        repo.pruneExpired(maxRetries = MAX_RETRIES)
        val events = repo.getPending(limit = 20, maxRetries = MAX_RETRIES)

        if (events.isEmpty()) return Result.success()

        var shouldRetry = false
        for (event in events) {
            try {
                val success = sendEvent(workerUrl, bearerToken, senderId, event)
                if (success != null) {
                    repo.markSent(event.eventId, success)
                } else {
                    val delay = backoffMs(event.retryCount)
                    repo.markFailed(event.eventId, System.currentTimeMillis() + delay)
                    if (event.retryCount + 1 < MAX_RETRIES) {
                        shouldRetry = true
                    }
                }
            } catch (_: Exception) {
                shouldRetry = true
            }
        }

        return if (shouldRetry) Result.retry() else Result.success()
    }

    /** Gửi 1 event lên /api/v1/events. Trả serverSequence nếu OK, null nếu thất bại. */
    private suspend fun sendEvent(
        workerUrl: String,
        bearerToken: String,
        senderId: String,
        event: OutboxEvent
    ): Long? = withContext(Dispatchers.IO) {
        runCatching {
            val body = JSONObject().apply {
                put("eventId", event.eventId)
                put("senderId", senderId)
                put("sourcePackage", event.sourcePackage)
                put("bankLabel", event.bankLabel)
                put("direction", event.direction)
                put("amountMinor", event.amountMinor)
                put("currency", event.currency)
                put("scale", event.scale)
                put("accountMasked", event.accountMasked)
                put("memo", event.memo ?: JSONObject.NULL)
                put("observedAt", event.observedAt)
                put("occurredAt", event.occurredAt ?: JSONObject.NULL)
                put("ruleVersion", event.ruleVersion)
                put("dedupeKey", event.dedupeKey)
                val cfg = com.bridgenotibank.app.AppConfigStore(applicationContext)
                put("skipTelegram", cfg.telegramEnabled && cfg.telegramBotToken.isNotBlank() && cfg.telegramTargetUserId.isNotBlank())
            }.toString().toByteArray(Charsets.UTF_8)

            val cleanBase = workerUrl.trim().trimEnd('/')
            val conn = URL("$cleanBase/api/v1/events").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.setRequestProperty("Authorization", "Bearer $bearerToken")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.doOutput = true
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.outputStream.write(body)

            if (conn.responseCode == 200 || conn.responseCode == 201) {
                val resp = conn.inputStream.bufferedReader().readText()
                val json = JSONObject(resp)
                json.optLong("serverSequence", -1L).takeIf { it >= 0 }
            } else {
                null
            }
        }.getOrNull()
    }

    /** Exponential backoff: 30s, 2m, 10m, 30m, 2h (cap). */
    private fun backoffMs(retryCount: Int): Long = when (retryCount) {
        0 -> 30_000L
        1 -> 2 * 60_000L
        2 -> 10 * 60_000L
        3 -> 30 * 60_000L
        else -> 2 * 60 * 60_000L
    }

    companion object {
        const val KEY_WORKER_URL = "worker_url"
        const val KEY_BEARER_TOKEN = "bearer_token"
        const val KEY_SENDER_ID = "sender_id"
        const val MAX_RETRIES = 5
        private const val WORK_NAME = "outbox_sender"

        /** Enqueue OutboxWorker với constraints mạng. */
        fun enqueue(
            context: Context,
            workerUrl: String,
            bearerToken: String,
            senderId: String
        ) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = OneTimeWorkRequestBuilder<OutboxWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .setInputData(
                    workDataOf(
                        KEY_WORKER_URL to workerUrl,
                        KEY_BEARER_TOKEN to bearerToken,
                        KEY_SENDER_ID to senderId
                    )
                )
                .build()

            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }
    }
}
