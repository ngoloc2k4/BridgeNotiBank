package com.bridgenotibank.app.sync

import org.json.JSONObject

/** Yêu cầu ghép đôi đang chờ Lộc bấm Chấp nhận/Từ chối trên máy Sender. */
data class PairingRequest(
    val nonce: String,
    val deviceId: String,
    val deviceName: String,
    val firstSeenAtMs: Long,
    var lastSeenAtMs: Long,
    var helloCount: Int = 1
)

/**
 * Máy trạng thái ghép đôi đợt 3, thuần Kotlin để test không cần mạng/Android.
 *
 * HELLO đúng mã không còn tự được cấp khóa: nó chỉ tạo yêu cầu chờ.
 * Chỉ approve() mới chuyển sang granted đúng một lần; reject() chặn nonce
 * đó trong suốt phiên. Chống spam: tối đa [maxPending] yêu cầu chờ cùng lúc,
 * tối đa [maxDistinctNonces] nonce khác nhau mỗi phiên, và mỗi nonce gửi
 * HELLO quá [maxHelloPerNonce] lần thì bị giới hạn.
 */
class PairingGate(
    private val sessionExpiresAtMs: Long,
    private val maxPending: Int = 5,
    private val maxDistinctNonces: Int = 20,
    private val maxHelloPerNonce: Int = 30
) {
    enum class HelloDecision {
        /** Yêu cầu mới, cần hiện UI xác nhận. */
        PENDING_NEW,
        /** HELLO lặp của yêu cầu đang chờ, không hiện UI lại. */
        PENDING_DUPLICATE,
        ALREADY_GRANTED,
        REJECTED_BEFORE,
        RATE_LIMITED,
        SESSION_EXPIRED
    }

    private val pending = LinkedHashMap<String, PairingRequest>()
    private val granted = HashMap<String, PairingRequest>()
    private val rejected = HashSet<String>()
    private val seenNonces = HashSet<String>()

    @Synchronized
    fun onHello(
        nonce: String,
        deviceId: String,
        deviceName: String,
        nowMs: Long
    ): Pair<HelloDecision, PairingRequest?> {
        val cleanNonce = nonce.trim()
        if (cleanNonce.isBlank()) return HelloDecision.RATE_LIMITED to null
        if (nowMs >= sessionExpiresAtMs) {
            pending.clear()
            return HelloDecision.SESSION_EXPIRED to null
        }
        granted[cleanNonce]?.let { return HelloDecision.ALREADY_GRANTED to it }
        if (cleanNonce in rejected) return HelloDecision.REJECTED_BEFORE to null
        pending[cleanNonce]?.let { existing ->
            existing.helloCount++
            existing.lastSeenAtMs = nowMs
            return if (existing.helloCount > maxHelloPerNonce) {
                HelloDecision.RATE_LIMITED to existing
            } else {
                HelloDecision.PENDING_DUPLICATE to existing
            }
        }
        if (cleanNonce !in seenNonces && seenNonces.size >= maxDistinctNonces) {
            return HelloDecision.RATE_LIMITED to null
        }
        if (pending.size >= maxPending) return HelloDecision.RATE_LIMITED to null
        seenNonces.add(cleanNonce)
        val request = PairingRequest(
            nonce = cleanNonce,
            deviceId = deviceId.trim().ifBlank { "unknown-device" },
            deviceName = deviceName.trim().ifBlank { "Thiết bị chưa rõ tên" },
            firstSeenAtMs = nowMs,
            lastSeenAtMs = nowMs
        )
        pending[cleanNonce] = request
        return HelloDecision.PENDING_NEW to request
    }

    /** Chấp nhận: trả request đúng một lần, lần sau trả null. */
    @Synchronized
    fun approve(nonce: String, nowMs: Long): PairingRequest? {
        if (nowMs >= sessionExpiresAtMs) {
            pending.clear()
            return null
        }
        val request = pending.remove(nonce.trim()) ?: return null
        granted[request.nonce] = request
        return request
    }

    /** Từ chối: không cấp gì, nonce này không xin lại được trong phiên. */
    @Synchronized
    fun reject(nonce: String): PairingRequest? {
        val request = pending.remove(nonce.trim()) ?: return null
        rejected.add(request.nonce)
        return request
    }

    /** ACK chỉ hợp lệ cho nonce đã được cấp khóa. */
    @Synchronized
    fun onAck(nonce: String): PairingRequest? = granted[nonce.trim()]

    @Synchronized
    fun grantedCount(): Int = granted.size

    @Synchronized
    fun pendingRequests(): List<PairingRequest> = pending.values.toList()

    @Synchronized
    fun expire() {
        pending.clear()
    }
}

/**
 * Định dạng dây giao thức ghép đôi v3:
 * HELLO:v3:<json {nonce,deviceId,deviceName}>, GRANT:v3:<cipher>,
 * ACK:v3:<nonce>, REJECT:v3:<nonce>:<reason>.
 * HELLO/GRANT không có tiền tố v3 là bản cũ.
 */
object PairingProtocol {
    const val PREFIX_HELLO_V3 = "HELLO:v3:"
    const val PREFIX_GRANT_V3 = "GRANT:v3:"
    const val PREFIX_ACK_V3 = "ACK:v3:"
    const val PREFIX_REJECT_V3 = "REJECT:v3:"

    fun helloMessage(nonce: String, deviceId: String, deviceName: String): String {
        val json = JSONObject().apply {
            put("nonce", nonce)
            put("deviceId", deviceId)
            put("deviceName", deviceName)
        }
        return PREFIX_HELLO_V3 + json.toString()
    }

    /** Trả null nếu không phải HELLO v3 hợp lệ (kể cả HELLO bản cũ). */
    fun parseHelloV3(content: String): Triple<String, String, String>? {
        if (!content.startsWith(PREFIX_HELLO_V3)) return null
        return try {
            val obj = JSONObject(content.removePrefix(PREFIX_HELLO_V3))
            val nonce = obj.optString("nonce").trim()
            if (nonce.isBlank()) return null
            Triple(
                nonce,
                obj.optString("deviceId").trim(),
                obj.optString("deviceName").trim()
            )
        } catch (_: Exception) {
            null
        }
    }

    fun isLegacyHello(content: String): Boolean =
        content.startsWith("HELLO:") && !content.startsWith(PREFIX_HELLO_V3)

    fun grantMessage(cipher: String): String = PREFIX_GRANT_V3 + cipher
    fun ackMessage(nonce: String): String = PREFIX_ACK_V3 + nonce
    fun rejectMessage(nonce: String, reason: String): String =
        "$PREFIX_REJECT_V3$nonce:$reason"
}
