package com.bridgenotibank.app.sender

/**
 * OutboxEvent – Sự kiện credit chờ gửi lên Worker.
 * Ticket 10 – Sender Outbox.
 */
data class OutboxEvent(
    val eventId: String,
    val senderId: String,
    val sourcePackage: String,
    val bankLabel: String,
    val direction: String = "credit",
    val amountMinor: Long,
    val currency: String,
    val scale: Int,
    val accountMasked: String,
    val memo: String?,
    val observedAt: Long,
    val occurredAt: Long?,
    val ruleVersion: Int,
    val dedupeKey: String,
    val status: OutboxStatus = OutboxStatus.PENDING,
    val retryCount: Int = 0,
    val nextAttemptAt: Long = 0L,
    val serverSequence: Long? = null,
    val createdAt: Long,
    val sentAt: Long? = null
)

enum class OutboxStatus { PENDING, SENT, FAILED, DEAD }
