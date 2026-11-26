package com.bridgenotibank.app

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

class Phase0WorkerClient(
    private val workerUrl: String,
    private val testToken: String
) : Phase0Transport {

    private val baseUrl = workerUrl.trim().trimEnd('/')

    override fun syncSince(cursor: Long): SyncResponse {
        val raw = request("GET", "$baseUrl/phase0/sync?cursor=$cursor&limit=50", null)
        return Phase0PayloadParser.parseSyncResponse(raw)
    }

    override fun sendAck(telemetry: Phase0AckTelemetry): Boolean {
        return try {
            request("POST", "$baseUrl/phase0/ack", Phase0PayloadParser.buildAckJson(telemetry))
            true
        } catch (_: Exception) {
            false
        }
    }

    fun triggerSynthetic(variant: FcmVariant, count: Int, fcmToken: String?): String {
        val body = JSONObject().apply {
            put("variant", variant.name)
            put("count", count)
            put("bankLabel", "TPBank")
            put("amountMinor", "150000")
            if (!fcmToken.isNullOrBlank()) {
                put("fcmToken", fcmToken)
            }
        }
        return request("POST", "$baseUrl/phase0/trigger", body.toString())
    }

    fun fetchReport(): String = request("GET", "$baseUrl/phase0/report", null)

    private fun request(method: String, targetUrl: String, jsonBody: String?): String {
        val conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = 10_000
            setRequestProperty("Authorization", "Bearer $testToken")
            setRequestProperty("Content-Type", "application/json")
        }
        return try {
            if (jsonBody != null) {
                conn.doOutput = true
                conn.outputStream.use { out ->
                    out.write(jsonBody.toByteArray(StandardCharsets.UTF_8))
                }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.let {
                BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).use { r -> r.readText() }
            }.orEmpty()
            if (code !in 200..299) {
                error("HTTP $code: $text")
            }
            text
        } finally {
            conn.disconnect()
        }
    }
}
