package com.bridgenotibank.app.inbox

/**
 * Model representing an incoming transaction event persisted in the local SQLite inbox.
 * Ticket 14 & Ticket 15: Durable SQLite persistence for Receiver & POS modes.
 */
data class InboxEvent(
    val recipientId: String,
    val eventId: String,
    val serverSequence: Long,
    val senderId: String,
    val sourcePackage: String,
    val bankLabel: String,
    val direction: String = "credit",
    val amountMinor: Long,
    val currency: String = "VND",
    val scale: Int = 0,
    val accountMasked: String,
    val memo: String? = null,
    val observedAt: Long,
    val acceptedAt: Long,
    val persistedAt: Long,
    val ackedAt: Long? = null,
    // Đợt 25: thời điểm alert thật sự phát (hoặc quyết định im lặng
    // LATE/quiet-hours). Null = đã persist nhưng chưa alert, replay
    // phải alert lại thay vì Duplicate mất chuông.
    val alertedAt: Long? = null
)
