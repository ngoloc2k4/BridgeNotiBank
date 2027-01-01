package com.bridgenotibank.app.sync

import com.bridgenotibank.app.crypto.CryptoHelper
import org.json.JSONObject

/** Đường ghép đôi của một yêu cầu: mã 8 ký tự (dự phòng) hoặc QR v4. */
enum class PairingMethod { CODE, QR }

/** Yêu cầu ghép đôi đang chờ Lộc bấm Chấp nhận/Từ chối trên máy Sender. */
data class PairingRequest(
    val nonce: String,
    val deviceId: String,
    val deviceName: String,
    val firstSeenAtMs: Long,
    var lastSeenAtMs: Long,
    var helloCount: Int = 1,
    val method: PairingMethod = PairingMethod.CODE,
    /** Topic phải publish GRANT/REJECT trả về cho yêu cầu này. */
    val replyTopic: String = ""
)

/**
 * Máy trạng thái ghép đôi, thuần Kotlin để test không cần mạng/Android.
 *
 * HELLO không tự được cấp khóa: nó chỉ tạo yêu cầu chờ. Chỉ approve()
 * mới chuyển sang granted đúng một lần; reject() chặn nonce đó trong
 * suốt phiên. Chống spam: tối đa [maxPending] yêu cầu chờ cùng lúc,
 * tối đa [maxDistinctNonces] nonce khác nhau mỗi phiên, và mỗi nonce gửi
 * HELLO quá [maxHelloPerNonce] lần thì bị giới hạn.
 *
 * Đợt 5: phiên QR đặt [maxGrants] = 1 — QR đã cấp cho một máy thì không
 * dùng lại được cho máy khác (HELLO sau đó bị SESSION_USED), muốn thêm
 * máy phải mở phiên/QR mới. Phiên mã 8 ký tự giữ nguyên nhiều máy.
 */
class PairingGate(
    private val sessionExpiresAtMs: Long,
    private val maxPending: Int = 5,
    private val maxDistinctNonces: Int = 20,
    private val maxHelloPerNonce: Int = 30,
    private val maxGrants: Int = Int.MAX_VALUE
) {
    enum class HelloDecision {
        /** Yêu cầu mới, cần hiện UI xác nhận. */
        PENDING_NEW,
        /** HELLO lặp của yêu cầu đang chờ, không hiện UI lại. */
        PENDING_DUPLICATE,
        ALREADY_GRANTED,
        REJECTED_BEFORE,
        RATE_LIMITED,
        SESSION_EXPIRED,
        /** QR đã cấp cho một máy rồi, không dùng lại được. */
        SESSION_USED
    }

    private val pending = LinkedHashMap<String, PairingRequest>()
    private val granted = HashMap<String, PairingRequest>()
    // Lưu cả request bị từ chối để HELLO lặp còn gửi lại được REJECT
    // đúng topic/method (đợt 7), không chỉ nhớ nonce.
    private val rejected = HashMap<String, PairingRequest>()
    // ACK chỉ nhận lần đầu mỗi nonce (đợt 7): ACK lặp do client retry
    // không kích hoạt onDevicePaired nhiều lần.
    private val acked = HashSet<String>()
    private val seenNonces = HashSet<String>()

    @Synchronized
    fun onHello(
        nonce: String,
        deviceId: String,
        deviceName: String,
        nowMs: Long,
        method: PairingMethod = PairingMethod.CODE,
        replyTopic: String = ""
    ): Pair<HelloDecision, PairingRequest?> {
        val cleanNonce = nonce.trim()
        if (cleanNonce.isBlank()) return HelloDecision.RATE_LIMITED to null
        if (nowMs >= sessionExpiresAtMs) {
            pending.clear()
            return HelloDecision.SESSION_EXPIRED to null
        }
        granted[cleanNonce]?.let { return HelloDecision.ALREADY_GRANTED to it }
        rejected[cleanNonce]?.let { return HelloDecision.REJECTED_BEFORE to it }
        if (granted.size >= maxGrants) return HelloDecision.SESSION_USED to null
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
            lastSeenAtMs = nowMs,
            method = method,
            replyTopic = replyTopic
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
        if (granted.size >= maxGrants) return null
        val request = pending.remove(nonce.trim()) ?: return null
        granted[request.nonce] = request
        // QR một phiên một máy: yêu cầu chờ còn lại hết hiệu lực ngay.
        if (granted.size >= maxGrants) pending.clear()
        return request
    }

    /**
     * Hoàn lại một lượt approve khi provision/Keystore lỗi (đợt 7):
     * request về pending để Lộc bấm Chấp nhận lại, grantedCount và
     * isConsumed trở lại như trước nên QR không bị tiêu hao oan.
     * Chỉ khôi phục chính request này; các request chờ khác đã bị xóa
     * khi đạt maxGrants sẽ HELLO lại và tạo yêu cầu mới nếu phiên còn
     * hạn. Trả false nếu nonce chưa từng được approve.
     */
    @Synchronized
    fun rollbackGrant(nonce: String): Boolean {
        val request = granted.remove(nonce.trim()) ?: return false
        acked.remove(request.nonce)
        pending[request.nonce] = request
        return true
    }

    /** Từ chối: không cấp gì, nonce này không xin lại được trong phiên. */
    @Synchronized
    fun reject(nonce: String): PairingRequest? {
        val request = pending.remove(nonce.trim()) ?: return null
        rejected[request.nonce] = request
        return request
    }

    /**
     * ACK chỉ hợp lệ cho nonce đã được cấp khóa, và chỉ lần đầu tiên
     * (đợt 7): client retry ACK khi publish lỗi, lần lặp trả null để
     * không báo đã ghép nhiều lần.
     */
    @Synchronized
    fun onAck(nonce: String): PairingRequest? {
        val cleanNonce = nonce.trim()
        val request = granted[cleanNonce] ?: return null
        return if (acked.add(cleanNonce)) request else null
    }

    @Synchronized
    fun grantedCount(): Int = granted.size

    /** Phiên đã cấp đủ số máy tối đa (QR: đã dùng). */
    @Synchronized
    fun isConsumed(): Boolean = granted.size >= maxGrants

    @Synchronized
    fun pendingRequests(): List<PairingRequest> = pending.values.toList()

    @Synchronized
    fun expire() {
        pending.clear()
    }
}

/**
 * Định dạng dây giao thức ghép đôi v4 (đợt 5):
 * - Mã 8 ký tự: HELLO:v4:<json {nonce,deviceId,deviceName}>,
 *   GRANT:v4:<cipher PBKDF2>, ACK:v4:<nonce>, REJECT:v4:<nonce>:<reason>.
 * - QR: HELLO:v4q:<nonce>:<cipher HKDF từ bí mật QR, json như trên>,
 *   GRANT:v4:<cipher HKDF>, ACK/REJECT như trên.
 * HELLO/GRANT v3 hoặc không phiên bản là máy bản cũ: chỉ báo cập nhật,
 * không bao giờ cấp khóa.
 */
object PairingProtocol {
    const val PREFIX_HELLO_V4 = "HELLO:v4:"
    const val PREFIX_HELLO_V4_QR = "HELLO:v4q:"
    const val PREFIX_GRANT_V4 = "GRANT:v4:"
    const val PREFIX_ACK_V4 = "ACK:v4:"
    const val PREFIX_REJECT_V4 = "REJECT:v4:"

    // Tiền tố bản cũ, chỉ để nhận diện và báo cập nhật.
    const val PREFIX_HELLO_V3 = "HELLO:v3:"
    const val PREFIX_GRANT_V3 = "GRANT:v3:"

    fun helloMessage(nonce: String, deviceId: String, deviceName: String): String {
        val json = JSONObject().apply {
            put("nonce", nonce)
            put("deviceId", deviceId)
            put("deviceName", deviceName)
        }
        return PREFIX_HELLO_V4 + json.toString()
    }

    /** Trả null nếu không phải HELLO v4 hợp lệ (kể cả HELLO bản cũ). */
    fun parseHelloV4(content: String): Triple<String, String, String>? {
        if (!content.startsWith(PREFIX_HELLO_V4)) return null
        return parseHelloJson(content.removePrefix(PREFIX_HELLO_V4))
    }

    fun parseHelloJson(json: String): Triple<String, String, String>? {
        return try {
            val obj = JSONObject(json)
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

    /** HELLO QR đã mã hóa: nonce để trống ngoài envelope để dẫn khóa HKDF. */
    fun qrHelloMessage(nonce: String, cipher: String): String =
        "$PREFIX_HELLO_V4_QR$nonce:$cipher"

    /** Trả (nonce, cipher) nếu đúng dạng HELLO QR v4. */
    fun parseQrHello(content: String): Pair<String, String>? {
        if (!content.startsWith(PREFIX_HELLO_V4_QR)) return null
        val rest = content.removePrefix(PREFIX_HELLO_V4_QR)
        val nonce = rest.substringBefore(":").trim()
        val cipher = rest.substringAfter(":", "").trim()
        if (nonce.isBlank() || cipher.isBlank()) return null
        return nonce to cipher
    }

    /** HELLO của máy bản cũ (v3 hoặc không phiên bản): báo cập nhật, không cấp khóa. */
    fun isLegacyHello(content: String): Boolean =
        content.startsWith("HELLO:") &&
            !content.startsWith(PREFIX_HELLO_V4) &&
            !content.startsWith(PREFIX_HELLO_V4_QR)

    /** GRANT của máy chính bản cũ: máy nhận báo cập nhật máy chính. */
    fun isLegacyGrant(content: String): Boolean =
        content.startsWith("GRANT:") && !content.startsWith(PREFIX_GRANT_V4)

    fun grantMessage(cipher: String): String = PREFIX_GRANT_V4 + cipher
    fun ackMessage(nonce: String): String = PREFIX_ACK_V4 + nonce
    fun rejectMessage(nonce: String, reason: String): String =
        "$PREFIX_REJECT_V4$nonce:$reason"
}

/**
 * Nội dung QR ghép đôi v4: "BNBP4:" + base64url(JSON
 * {v,server,topic,secret,exp,sender}). Bí mật ≥128-bit, hạn dùng ngắn,
 * mỗi phiên QR chỉ cấp cho một máy (PairingGate maxGrants = 1).
 */
data class QrPairingPayload(
    val serverUrl: String,
    val pairTopic: String,
    val secret: ByteArray,
    val expiresAtMs: Long,
    val senderName: String
) {
    fun encode(): String {
        val json = JSONObject().apply {
            put("v", CryptoHelper.PAIRING_PROTOCOL_VERSION)
            put("server", serverUrl)
            put("topic", pairTopic)
            put("secret", CryptoHelper.base64UrlEncode(secret))
            put("exp", expiresAtMs)
            put("sender", senderName)
        }.toString()
        return PREFIX + CryptoHelper.base64UrlEncode(json.toByteArray(Charsets.UTF_8))
    }

    fun isExpired(nowMs: Long): Boolean = nowMs >= expiresAtMs

    sealed class ParseResult {
        data class Ok(val payload: QrPairingPayload) : ParseResult()
        data class Error(val message: String) : ParseResult()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QrPairingPayload) return false
        return serverUrl == other.serverUrl && pairTopic == other.pairTopic &&
            secret.contentEquals(other.secret) && expiresAtMs == other.expiresAtMs &&
            senderName == other.senderName
    }

    override fun hashCode(): Int {
        var result = serverUrl.hashCode()
        result = 31 * result + pairTopic.hashCode()
        result = 31 * result + secret.contentHashCode()
        result = 31 * result + expiresAtMs.hashCode()
        result = 31 * result + senderName.hashCode()
        return result
    }

    companion object {
        const val PREFIX = "BNBP4:"
        private val TOPIC_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")
        const val MIN_SECRET_BYTES = 16

        /** Parse + kiểm tra hạn dùng. Không gọi mạng, test được thuần. */
        fun parse(raw: String, nowMs: Long): ParseResult {
            val text = raw.trim()
            if (!text.startsWith(PREFIX)) {
                return ParseResult.Error(
                    "Mã QR không phải mã ghép đôi BridgeNotiBank. " +
                        "Hãy quét QR trên máy chính, hoặc nhập mã 8 ký tự."
                )
            }
            val jsonText = try {
                String(
                    CryptoHelper.base64UrlDecode(text.removePrefix(PREFIX)),
                    Charsets.UTF_8
                )
            } catch (_: Exception) {
                return ParseResult.Error("Mã QR bị hỏng, hãy tạo QR mới trên máy chính rồi quét lại.")
            }
            val obj = try {
                JSONObject(jsonText)
            } catch (_: Exception) {
                return ParseResult.Error("Mã QR bị hỏng, hãy tạo QR mới trên máy chính rồi quét lại.")
            }
            val version = obj.optInt("v", 0)
            if (version != CryptoHelper.PAIRING_PROTOCOL_VERSION) {
                return ParseResult.Error(
                    "Mã QR thuộc phiên bản ghép đôi cũ. Hãy cập nhật app trên " +
                        "cả hai máy lên bản mới nhất rồi tạo QR mới."
                )
            }
            val server = obj.optString("server").trim().trimEnd('/')
            if (!server.startsWith("https://") && !server.startsWith("http://")) {
                return ParseResult.Error("Mã QR thiếu địa chỉ máy chủ ntfy hợp lệ.")
            }
            val topic = obj.optString("topic").trim()
            if (!TOPIC_REGEX.matches(topic)) {
                return ParseResult.Error("Mã QR thiếu kênh ghép đôi hợp lệ.")
            }
            val secret = try {
                CryptoHelper.base64UrlDecode(obj.optString("secret"))
            } catch (_: Exception) {
                ByteArray(0)
            }
            if (secret.size < MIN_SECRET_BYTES) {
                return ParseResult.Error("Mã QR thiếu bí mật ghép đôi hợp lệ.")
            }
            val expiresAtMs = obj.optLong("exp", 0L)
            if (expiresAtMs <= 0L) {
                return ParseResult.Error("Mã QR thiếu hạn dùng hợp lệ.")
            }
            val payload = QrPairingPayload(
                serverUrl = server,
                pairTopic = topic,
                secret = secret,
                expiresAtMs = expiresAtMs,
                senderName = obj.optString("sender").trim()
            )
            if (payload.isExpired(nowMs)) {
                return ParseResult.Error(
                    "Mã QR đã hết hạn. Hãy bấm tạo mã mới trên máy chính rồi quét lại."
                )
            }
            return ParseResult.Ok(payload)
        }
    }
}
