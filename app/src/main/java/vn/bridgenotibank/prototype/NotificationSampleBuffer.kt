package vn.bridgenotibank.prototype

import android.os.Handler
import android.os.Looper
data class NotificationSample(val packageName: String, val title: String, val body: String) {
    fun content(): String = listOf(title, body).filter { it.isNotBlank() }.joinToString("\n")
}

class EphemeralNotificationBuffer(private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    enum class Offer { NOT_ARMED, CAPTURED, REJECTED }
    data class Snapshot(val packageName: String?, val remainingMs: Long, val blockedCount: Int, val samples: List<NotificationSample>) {
        val capturing: Boolean get() = packageName != null && remainingMs > 0
    }

    companion object {
        const val MAX_SAMPLES = 5
        const val MAX_DURATION_MS = 10 * 60 * 1000L
        private const val MAX_TITLE_CHARS = 512
        private const val MAX_BODY_CHARS = 4096
    }

    private var targetPackage: String? = null
    private var targetGeneration = -1L
    private var expiresAtMs = 0L
    private var blocked = 0
    private val records = mutableListOf<NotificationSample>()

    @Synchronized fun arm(packageName: String, generation: Long, durationMs: Long = MAX_DURATION_MS) {
        require(packageName.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")))
        require(durationMs in 1_000..MAX_DURATION_MS)
        records.clear()
        blocked = 0
        targetPackage = packageName
        targetGeneration = generation
        expiresAtMs = clockMs() + durationMs
    }

    @Synchronized fun isArmedFor(packageName: String, generation: Long): Boolean {
        expireIfNeeded()
        return targetPackage == packageName && targetGeneration == generation
    }

    @Synchronized fun offer(packageName: String, generation: Long, title: String, body: String): Offer {
        expireIfNeeded()
        if (targetPackage != packageName || targetGeneration != generation) return Offer.NOT_ARMED
        if (title.length > MAX_TITLE_CHARS || body.length > MAX_BODY_CHARS || BankParser.sensitive("$title\n$body")) {
            blocked++
            return Offer.REJECTED
        }
        val safeTitle = readable(title)
        val safeBody = readable(body)
        if (safeTitle.isBlank() && safeBody.isBlank()) {
            blocked++
            return Offer.REJECTED
        }
        if (records.size == MAX_SAMPLES) records.removeAt(0)
        records.add(NotificationSample(packageName, safeTitle, safeBody))
        return Offer.CAPTURED
    }

    @Synchronized fun snapshot(): Snapshot {
        expireIfNeeded()
        val remaining = if (targetPackage == null) 0 else (expiresAtMs - clockMs()).coerceAtLeast(0)
        return Snapshot(targetPackage, remaining, blocked, records.toList())
    }

    @Synchronized fun stop() {
        targetPackage = null
        targetGeneration = -1L
        expiresAtMs = 0
    }

    @Synchronized fun clear() {
        stop()
        blocked = 0
        records.clear()
    }

    private fun expireIfNeeded() {
        if (targetPackage != null && clockMs() >= expiresAtMs) {
            stop()
            records.clear()
        }
    }

    private fun readable(value: String): String = buildString(value.length) {
        value.forEach { char -> append(if (char.isISOControl() && char !in listOf('\n', '\t')) ' ' else char) }
    }
}

object NotificationSamples {
    private val buffer = EphemeralNotificationBuffer()
    private val handler = Handler(Looper.getMainLooper())
    private var cleanup: Runnable? = null
    @Synchronized fun arm(packageName: String, generation: Long) {
        cleanup?.let { handler.removeCallbacks(it) }
        buffer.arm(packageName, generation)
        lateinit var task: Runnable
        task = Runnable {
            synchronized(this) {
                if (cleanup === task) {
                    buffer.clear()
                    cleanup = null
                }
            }
        }
        cleanup = task
        handler.postDelayed(task, EphemeralNotificationBuffer.MAX_DURATION_MS)
    }
    fun isArmedFor(packageName: String, generation: Long) = buffer.isArmedFor(packageName, generation)
    fun offer(packageName: String, generation: Long, title: String, body: String) = buffer.offer(packageName, generation, title, body)
    fun snapshot() = buffer.snapshot()
    fun stop() = buffer.stop()
    @Synchronized fun clear() {
        cleanup?.let { handler.removeCallbacks(it) }
        cleanup = null
        buffer.clear()
    }
}
