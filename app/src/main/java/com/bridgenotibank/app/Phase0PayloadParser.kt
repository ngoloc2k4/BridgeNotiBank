package com.bridgenotibank.app

import org.json.JSONArray
import org.json.JSONObject

object Phase0PayloadParser {
    private val DIGITS_REGEX = Regex("^\\d+$")

    fun parseFcmData(data: Map<String, String>): FcmProbeMessage? {
        val variant = data["variant"]?.uppercase() ?: return null
        return when (variant) {
            "A" -> {
                val eventId = data["eventId"]?.takeIf { it.isNotBlank() } ?: return null
                val bankLabel = data["bankLabel"]?.takeIf { it.isNotBlank() } ?: return null
                val amountMinor = data["amountMinor"]?.takeIf { DIGITS_REGEX.matches(it) } ?: return null
                val observedAt = data["observedAt"]?.toLongOrNull() ?: return null
                val serverAcceptedAt = data["serverAcceptedAt"]?.toLongOrNull() ?: observedAt
                val serverSequence = data["serverSequence"]?.toLongOrNull() ?: return null
                FcmProbeMessage.VariantA(
                    Phase0Event(
                        serverSequence = serverSequence,
                        eventId = eventId,
                        variant = "A",
                        bankLabel = bankLabel,
                        direction = "credit",
                        amountMinor = amountMinor,
                        currency = data["currency"]?.takeIf { it.isNotBlank() } ?: "VND",
                        scale = data["scale"]?.toIntOrNull() ?: 0,
                        accountMasked = data["accountMasked"]?.takeIf { it.isNotBlank() } ?: "***",
                        observedAt = observedAt,
                        serverAcceptedAt = serverAcceptedAt
                    )
                )
            }

            "B" -> {
                val hintSequence = data["hintSequence"]?.toLongOrNull() ?: return null
                if (hintSequence <= 0L) return null
                FcmProbeMessage.VariantB(hintSequence)
            }

            else -> null
        }
    }

    fun parseSyncResponse(rawJson: String): SyncResponse {
        val root = JSONObject(rawJson)
        val eventsArray = root.optJSONArray("events") ?: JSONArray()
        val parsedEvents = ArrayList<Phase0Event>(eventsArray.length())

        for (i in 0 until eventsArray.length()) {
            val item = eventsArray.optJSONObject(i) ?: continue
            val direction = item.optString("direction", "")
            val amountMinor = item.optString("amountMinor", "")
            val eventId = item.optString("eventId", "")
            if (direction != "credit" || !DIGITS_REGEX.matches(amountMinor) || eventId.isBlank()) {
                continue
            }
            parsedEvents.add(
                Phase0Event(
                    serverSequence = item.getLong("serverSequence"),
                    eventId = eventId,
                    variant = item.optString("variant", "B"),
                    bankLabel = item.optString("bankLabel", "Bank"),
                    direction = direction,
                    amountMinor = amountMinor,
                    currency = item.optString("currency", "VND"),
                    scale = item.optInt("scale", 0),
                    accountMasked = item.optString("accountMasked", "***"),
                    observedAt = item.getLong("observedAt"),
                    serverAcceptedAt = item.getLong("serverAcceptedAt")
                )
            )
        }

        return SyncResponse(
            cursor = root.optLong("cursor", 0L),
            nextCursor = root.optLong("nextCursor", 0L),
            latestSequence = root.optLong("latestSequence", 0L),
            hasMore = root.optBoolean("hasMore", false),
            events = parsedEvents
        )
    }

    fun buildAckJson(telemetry: Phase0AckTelemetry): String {
        val json = JSONObject()
        json.put("deviceId", telemetry.deviceId)
        json.put("eventId", telemetry.eventId)
        if (telemetry.fcmReceivedAt != null) json.put("fcmReceivedAt", telemetry.fcmReceivedAt)
        if (telemetry.dbPersistedAt != null) json.put("dbPersistedAt", telemetry.dbPersistedAt)
        if (telemetry.popupShownAt != null) json.put("popupShownAt", telemetry.popupShownAt)
        json.put("ackSentAt", telemetry.ackSentAt)
        return json.toString()
    }
}
