package com.bridgenotibank.app

enum class FcmVariant {
    A,
    B;

    companion object {
        fun fromString(raw: String?): FcmVariant =
            if (raw.equals("B", ignoreCase = true)) B else A
    }
}

data class Phase0Config(
    val workerUrl: String,
    val testToken: String,
    val deviceId: String,
    val variant: FcmVariant,
    val useAlarmAudio: Boolean
)

data class Phase0Event(
    val serverSequence: Long,
    val eventId: String,
    val variant: String,
    val bankLabel: String,
    val direction: String,
    val amountMinor: String,
    val currency: String,
    val scale: Int,
    val accountMasked: String,
    val observedAt: Long,
    val serverAcceptedAt: Long
)

data class Phase0AckTelemetry(
    val deviceId: String,
    val eventId: String,
    val fcmReceivedAt: Long?,
    val dbPersistedAt: Long?,
    val popupShownAt: Long?,
    val ackSentAt: Long
)

data class SyncResponse(
    val cursor: Long,
    val nextCursor: Long,
    val latestSequence: Long,
    val hasMore: Boolean,
    val events: List<Phase0Event>
)

sealed class FcmProbeMessage {
    data class VariantA(val event: Phase0Event) : FcmProbeMessage()
    data class VariantB(val hintSequence: Long) : FcmProbeMessage()
}
