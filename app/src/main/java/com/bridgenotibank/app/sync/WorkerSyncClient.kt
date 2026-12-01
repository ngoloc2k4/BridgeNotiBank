package com.bridgenotibank.app.sync

import com.bridgenotibank.app.inbox.InboxEvent
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Production Cloudflare Worker client for FCM token registration,
 * cursor-based /api/v1/sync, and /api/v1/ack telemetry.
 */
object WorkerSyncClient {

    fun registerFcmToken(workerUrl: String, bearerToken: String, fcmToken: String): Boolean {
        val base = workerUrl.trim().trimEnd('/')
        if (base.isBlank() || bearerToken.isBlank() || fcmToken.isBlank()) return false
        return runCatching {
            val conn = (URL("$base/api/v1/devices/fcm-token").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Authorization", "Bearer ${bearerToken.trim()}")
                setRequestProperty("Content-Type", "application/json")
            }
            val body = JSONObject().put("fcmToken", fcmToken.trim()).toString().toByteArray(Charsets.UTF_8)
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            conn.disconnect()
            code in 200..299
        }.getOrDefault(false)
    }

    fun syncSince(
        workerUrl: String,
        bearerToken: String,
        cursor: Long,
        recipientId: String,
        limit: Int = 50
    ): Pair<Long, List<InboxEvent>> {
        val base = workerUrl.trim().trimEnd('/')
        val conn = (URL("$base/api/v1/sync?cursor=$cursor&limit=$limit").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Authorization", "Bearer ${bearerToken.trim()}")
        }
        val code = conn.responseCode
        val raw = if (code in 200..299) {
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } else {
            conn.disconnect()
            throw Exception("Worker /api/v1/sync failed with HTTP $code")
        }
        conn.disconnect()

        return parseSyncResponse(raw, cursor, recipientId)
    }

    fun parseSyncResponse(
        raw: String,
        fallbackCursor: Long,
        recipientId: String
    ): Pair<Long, List<InboxEvent>> {
        val root = JSONObject(raw)
        val nextCursor = root.optLong("cursor", fallbackCursor)
        val arr = root.optJSONArray("events") ?: JSONArray()
        val out = ArrayList<InboxEvent>(arr.length())
        val nowMs = System.currentTimeMillis()
        for (i in 0 until arr.length()) {
            try {
                val obj = arr.optJSONObject(i) ?: continue
                val direction = obj.optString("direction", "")
                val amountMinor = obj.optLong("amountMinor", 0L)
                val eventId = obj.optString("eventId", "")
                if (direction != "credit" || amountMinor <= 0L || eventId.isBlank()) continue
                out.add(
                    InboxEvent(
                        recipientId = recipientId,
                        eventId = eventId,
                        serverSequence = obj.optLong("serverSequence", 0L),
                        senderId = obj.optString("senderId", "WORKER-SYNC"),
                        sourcePackage = obj.optString("sourcePackage", "com.bridgenotibank.app"),
                        bankLabel = obj.optString("bankLabel", "Ngân Hàng"),
                        direction = direction,
                        amountMinor = amountMinor,
                        currency = obj.optString("currency", "VND"),
                        scale = obj.optInt("scale", 0),
                        accountMasked = obj.optString("accountMasked", "***"),
                        memo = obj.optString("memo", "").takeIf { it.isNotBlank() && it != "null" },
                        observedAt = obj.optLong("observedAt", nowMs),
                        acceptedAt = obj.optLong("acceptedAt", nowMs),
                        persistedAt = nowMs
                    )
                )
            } catch (_: Exception) {
                continue
            }
        }
        return nextCursor to out
    }

    fun sendAck(
        workerUrl: String,
        bearerToken: String,
        eventId: String,
        serverSequence: Long,
        fcmReceivedAt: Long?,
        dbPersistedAt: Long?,
        ackSentAt: Long
    ): Boolean {
        val base = workerUrl.trim().trimEnd('/')
        if (base.isBlank() || bearerToken.isBlank() || eventId.isBlank()) return false
        return runCatching {
            val conn = (URL("$base/api/v1/ack").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Authorization", "Bearer ${bearerToken.trim()}")
                setRequestProperty("Content-Type", "application/json")
            }
            val payload = JSONObject().apply {
                put("eventId", eventId)
                put("serverSequence", serverSequence)
                if (fcmReceivedAt != null) put("fcmReceivedAt", fcmReceivedAt)
                if (dbPersistedAt != null) put("dbPersistedAt", dbPersistedAt)
                put("ackSentAt", ackSentAt)
            }.toString().toByteArray(Charsets.UTF_8)
            conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            conn.disconnect()
            code in 200..299
        }.getOrDefault(false)
    }
}
