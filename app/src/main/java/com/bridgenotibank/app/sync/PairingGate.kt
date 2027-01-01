package com.bridgenotibank.app.sync

import com.bridgenotibank.app.crypto.Base64Compat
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
 * Đợt 23: danh tính máy xin ghép là dữ liệu không tin cậy (ai biết topic
 * ghép cũng gửi HELLO được). Tên máy chỉ để hiển thị: bỏ ký tự điều
 * khiển/xuống dòng (chống giả mạo dòng "Mã máy:"/cảnh báo trong dialog
 * duyệt), gộp khoảng trắng, cắt trần để không đẩy cảnh báo thay-khóa
 * xuống dưới. Mã máy là định danh thật (khớp GRANT/sổ ghép) nên không
 * cắt: quá dài hoặc chứa khoảng trắng/ký tự điều khiển thì từ chối
 * HELLO thay vì sửa thành mã khác.
 */
object PairingIdentityPolicy {
    const val MAX_DEVICE_NAME_CHARS = 64
    const val MAX_DEVICE_ID_CHARS = 128

    fun sanitizeDeviceName(raw: String): String {
        val cleaned = raw
            .map { if (it.isISOControl()) ' ' else it }
            .joinToString("")
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.take(MAX_DEVICE_NAME_CHARS).trim()
            .ifBlank { "Thiết bị chưa rõ tên" }
    }

    /** Trả mã máy đã chuẩn hóa, hoặc null nếu HELLO phải bị từ chối. */
    fun validDeviceId(raw: String): String? {
        val id = raw.trim()
        if (id.isEmpty()) return "unknown-device"
        if (id.length > MAX_DEVICE_ID_CHARS) return null
        if (id.any { it.isISOControl() || it.isWhitespace() }) return null
        return id
    }
}

/**
 * Đợt 23: chính sách nối lại stream ghép đôi, thuần để test.
 * - Máy phụ chờ Chấp nhận tối đa 5 phút: stream rớt (lỗi hay đóng êm)
 *   thì nối lại với backoff 1s -> 2s -> 5s (trần), watchdog timeout mới
 *   là nơi báo lỗi cuối, không chết phiên vì rớt mạng thoáng qua.
 * - Máy chính: stream đóng êm nhanh (<5s) lặp lại là server/proxy đóng
 *   tức thì, phải backoff 2s -> 15s (trần) thay vì vòng lặp nóng; stream
 *   sống đủ lâu rồi mới đóng thì nối lại ngay và reset backoff.
 * - Cảnh báo máy bản cũ (HELLO legacy) throttle 1 lần/10s cho cả phiên.
 */
object PairingReconnectPolicy {
    const val CLIENT_INITIAL_BACKOFF_MS = 1_000L
    const val CLIENT_MAX_BACKOFF_MS = 5_000L
    const val HOST_INITIAL_BACKOFF_MS = 2_000L
    const val HOST_MAX_BACKOFF_MS = 15_000L
    const val HOST_QUICK_CLOSE_MS = 5_000L
    const val LEGACY_WARN_THROTTLE_MS = 10_000L

    /** Backoff kế tiếp phía máy phụ sau một lần stream kết thúc. */
    fun nextClientBackoff(currentMs: Long): Long =
        (currentMs * 2).coerceIn(CLIENT_INITIAL_BACKOFF_MS, CLIENT_MAX_BACKOFF_MS)

    /**
     * Phía máy chính: trả (chờ trước khi nối lại, backoff cho lần sau)
     * theo thời lượng stream vừa kết thúc và backoff hiện tại.
     */
    fun hostReconnectDelay(streamDurationMs: Long, currentBackoffMs: Long): Pair<Long, Long> =
        if (streamDurationMs >= HOST_QUICK_CLOSE_MS) {
            0L to HOST_INITIAL_BACKOFF_MS
        } else {
            currentBackoffMs to (currentBackoffMs * 2)
                .coerceIn(HOST_INITIAL_BACKOFF_MS, HOST_MAX_BACKOFF_MS)
        }

    fun shouldWarnLegacy(lastWarnAtMs: Long, nowMs: Long): Boolean =
        lastWarnAtMs <= 0L || nowMs - lastWarnAtMs >= LEGACY_WARN_THROTTLE_MS
}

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

    companion object {
        /** Đợt 23: HELLO lặp 15s/lần; quá mốc này coi như máy đã bỏ phiên. */
        const val STALE_APPROVE_MS = 60_000L
    }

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
        granted[cleanNonce]?.let {
            // Đợt 23: HELLO lặp chứng tỏ máy phụ còn sống; cập nhật
            // lastSeen để rollback sau đó không bị coi là stale.
            it.lastSeenAtMs = nowMs
            return HelloDecision.ALREADY_GRANTED to it
        }
        rejected[cleanNonce]?.let {
            it.lastSeenAtMs = nowMs
            return HelloDecision.REJECTED_BEFORE to it
        }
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
        // Đợt 23: mã máy quá dài/bẩn bị từ chối hẳn (không cắt thành
        // mã khác làm lệch GRANT); tên máy được sanitize để hiển thị.
        val cleanDeviceId = PairingIdentityPolicy.validDeviceId(deviceId)
            ?: return HelloDecision.RATE_LIMITED to null
        seenNonces.add(cleanNonce)
        val request = PairingRequest(
            nonce = cleanNonce,
            deviceId = cleanDeviceId,
            deviceName = PairingIdentityPolicy.sanitizeDeviceName(deviceName),
            firstSeenAtMs = nowMs,
            lastSeenAtMs = nowMs,
            method = method,
            replyTopic = replyTopic
        )
        pending[cleanNonce] = request
        return HelloDecision.PENDING_NEW to request
    }

    /**
     * Chấp nhận: trả request đúng một lần, lần sau trả null.
     *
     * Đợt 23: yêu cầu stale (máy phụ không HELLO lại trong
     * [STALE_APPROVE_MS], HELLO lặp 15s/lần nên máy sống luôn tươi) bị
     * từ chối và xóa khỏi pending: phiên host 10 phút dài hơn thời gian
     * máy phụ chờ 5 phút, approve muộn cho máy đã timeout sẽ tạo thiết
     * bị active trong sổ + tiêu hao QR mà không ai ACK. Xóa khỏi pending
     * để HELLO kế tiếp (nếu máy còn sống) tạo PENDING_NEW hiện dialog
     * lại thay vì im lặng.
     */
    @Synchronized
    fun approve(nonce: String, nowMs: Long): PairingRequest? {
        if (nowMs >= sessionExpiresAtMs) {
            pending.clear()
            return null
        }
        if (granted.size >= maxGrants) return null
        val request = pending[nonce.trim()] ?: return null
        if (nowMs - request.lastSeenAtMs > STALE_APPROVE_MS) {
            pending.remove(request.nonce)
            return null
        }
        pending.remove(request.nonce)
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
    fun rollbackGrant(nonce: String, nowMs: Long = 0L): Boolean {
        val request = granted.remove(nonce.trim()) ?: return false
        acked.remove(request.nonce)
        // Đợt 23: mốc tươi tính từ lúc rollback để Lộc bấm Chấp nhận
        // lại ngay không bị stale-approve chặn oan.
        if (nowMs > request.lastSeenAtMs) request.lastSeenAtMs = nowMs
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

    /**
     * Đợt 21: xem request đã cấp khóa theo nonce mà KHÔNG tiêu hao lượt
     * ACK, để máy chính kiểm HMAC của ACK (PairingAuth) trước khi gọi
     * [onAck]. ACK giả/sai HMAC bị bỏ qua ở bước kiểm, ACK thật sau đó
     * vẫn được nhận.
     */
    @Synchronized
    fun grantedRequest(nonce: String): PairingRequest? = granted[nonce.trim()]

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
 * Định dạng dây giao thức ghép đôi v4 (đợt 5, ACK/REJECT thêm HMAC đợt 21):
 * - Mã 8 ký tự: HELLO:v4:<json {nonce,deviceId,deviceName}>,
 *   GRANT:v4:<cipher PBKDF2>, ACK:v4:<nonce>:<hmac khóa riêng thiết bị>,
 *   REJECT:v4:<nonce>:<reason>:<hmac khóa phiên ghép>.
 * - QR: HELLO:v4q:<nonce>:<cipher HKDF từ bí mật QR, json như trên>,
 *   GRANT:v4:<cipher HKDF>, ACK/REJECT như trên.
 * ACK/REJECT thiếu hoặc sai HMAC bị bỏ qua (xem PairingAuth); ghép đôi
 * mới cần cả hai máy cùng bản đợt 21 trở lên, máy đã ghép không ảnh hưởng.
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

    /** ACK đợt 21: kèm HMAC bằng khóa riêng thiết bị (PairingAuth). */
    fun ackMessage(nonce: String, hmacHex: String): String =
        "$PREFIX_ACK_V4$nonce:$hmacHex"

    /** Trả (nonce, hmacHex) nếu đúng dạng ACK đợt 21; ACK cũ thiếu HMAC -> null. */
    fun parseAck(content: String): Pair<String, String>? {
        if (!content.startsWith(PREFIX_ACK_V4)) return null
        val rest = content.removePrefix(PREFIX_ACK_V4)
        val nonce = rest.substringBefore(":").trim()
        val hmacHex = rest.substringAfter(":", "").trim()
        if (nonce.isBlank() || hmacHex.isBlank()) return null
        return nonce to hmacHex
    }

    /** REJECT đợt 21: kèm HMAC bằng khóa phiên ghép (PairingAuth). */
    fun rejectMessage(nonce: String, reason: String, hmacHex: String): String =
        "$PREFIX_REJECT_V4$nonce:$reason:$hmacHex"

    /**
     * Trả (nonce, reason, hmacHex) nếu đúng dạng REJECT đợt 21; REJECT
     * cũ thiếu HMAC -> null (máy phụ bỏ qua, chờ tiếp thay vì chết phiên).
     */
    fun parseReject(content: String): Triple<String, String, String>? {
        if (!content.startsWith(PREFIX_REJECT_V4)) return null
        val parts = content.removePrefix(PREFIX_REJECT_V4).split(":")
        if (parts.size != 3) return null
        val nonce = parts[0].trim()
        val reason = parts[1].trim()
        val hmacHex = parts[2].trim()
        if (nonce.isBlank() || reason.isBlank() || hmacHex.isBlank()) return null
        return Triple(nonce, reason, hmacHex)
    }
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

/**
 * Đợt 15 (mục 10): cảnh báo trong dialog ghép đôi khi deviceId xin ghép
 * đã có trong sổ ghép hoặc trùng một yêu cầu đang chờ khác. Chấp nhận
 * trong hai trường hợp này nghĩa là thay topic/khóa của máy cũ mang
 * cùng mã: máy cũ thật sẽ ngừng nhận. Ghép lại chính máy cũ là hợp lệ
 * nhưng phải là quyết định có ý thức, không phải bấm nhầm. Thuần Kotlin
 * để test; UI chỉ truyền tập mã đã biết.
 */
object PairingWarningPolicy {

    fun warningFor(
        deviceId: String,
        pairedDeviceIds: Collection<String>,
        otherPendingDeviceIds: Collection<String>
    ): String? {
        val id = deviceId.trim()
        if (id.isBlank()) return null
        val alreadyPaired = pairedDeviceIds.any { it.trim() == id }
        val duplicatePending = otherPendingDeviceIds.any { it.trim() == id }
        return when {
            alreadyPaired && duplicatePending ->
                "⚠️ CẢNH BÁO THAY KHÓA: mã máy này ĐÃ có trong sổ ghép và " +
                    "đang có một yêu cầu khác cùng mã máy chờ xác nhận. " +
                    "Chấp nhận sẽ thay topic + khóa của máy cũ mang mã " +
                    "này, máy cũ đó sẽ ngừng nhận giao dịch. Chỉ chấp " +
                    "nhận nếu đây đúng là máy cũ của bạn đang ghép lại; " +
                    "nếu không, hãy Từ chối."
            alreadyPaired ->
                "⚠️ CẢNH BÁO THAY KHÓA: mã máy này ĐÃ có trong sổ ghép. " +
                    "Chấp nhận sẽ thay topic + khóa của máy cũ mang mã " +
                    "này, máy cũ đó sẽ ngừng nhận giao dịch. Chỉ chấp " +
                    "nhận nếu đây đúng là máy cũ của bạn đang ghép lại; " +
                    "nếu không, hãy Từ chối."
            duplicatePending ->
                "⚠️ CẢNH BÁO: đang có một yêu cầu khác cùng mã máy chờ " +
                    "xác nhận. Chỉ chấp nhận một yêu cầu đúng là máy của " +
                    "bạn; chấp nhận yêu cầu này sẽ thay khóa của yêu cầu " +
                    "kia nếu nó cũng được chấp nhận."
            else -> null
        }
    }
}

/**
 * Đợt 15 (mục 11): validate GRANT v4 phía máy nhận TRƯỚC khi lưu/ACK/
 * báo thành công. Trước đây protocol >4, topic/khóa rỗng hoặc sai,
 * serverUrl sai đều được lưu rồi báo ghép thành công giả, máy nhận im
 * lặng không nhận được gì. Thuần Kotlin để test; GRANT v4 hợp lệ hiện
 * tại (topic bnb_ + 32 hex, khóa AES-256 base64 32 byte, serverUrl
 * http/https, deviceId khớp máy xin ghép) qua nguyên vẹn.
 */
object GrantValidator {

    data class ValidatedGrant(
        val channelTopic: String,
        val aesKeyBase64: String,
        val serverUrl: String
    )

    sealed class Result {
        data class Ok(val grant: ValidatedGrant) : Result()
        data class Error(val message: String) : Result()
    }

    private val TOPIC_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")
    const val AES_KEY_BYTES = 32

    fun validate(
        protocolVersion: Int,
        channelTopic: String?,
        aesKeyBase64: String?,
        serverUrl: String?,
        grantDeviceId: String?,
        expectedDeviceId: String,
        fallbackServerUrl: String
    ): Result {
        if (protocolVersion < CryptoHelper.PAIRING_PROTOCOL_VERSION) {
            return Result.Error(
                "Máy chính đang dùng bản cũ chưa có khóa riêng từng máy. " +
                    "Hãy cập nhật app trên máy chính lên bản mới nhất rồi ghép lại."
            )
        }
        if (protocolVersion > CryptoHelper.PAIRING_PROTOCOL_VERSION) {
            return Result.Error(
                "Máy chính đang dùng bản mới hơn máy này (giao thức ghép " +
                    "đôi v$protocolVersion). Hãy cập nhật app trên máy này " +
                    "lên bản mới nhất rồi ghép lại. Chưa lưu khóa nào."
            )
        }
        val topic = channelTopic?.trim().orEmpty()
        if (!TOPIC_REGEX.matches(topic)) {
            return Result.Error(
                "Khóa máy chính gửi thiếu kênh nhận hợp lệ. Hãy tạo phiên " +
                    "ghép mới trên máy chính rồi thử lại. Chưa lưu khóa nào."
            )
        }
        val key = aesKeyBase64?.trim().orEmpty()
        // Base64Compat.decode lọc ký tự lạ thay vì ném lỗi, nên kiểm tra
        // bảng chữ cái base64 chặt ở đây trước khi giải mã.
        val keyBytes = if (key.isEmpty() || key.length % 4 != 0 ||
            !key.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
        ) {
            ByteArray(0)
        } else try {
            Base64Compat.decode(key)
        } catch (_: Exception) {
            ByteArray(0)
        }
        if (keyBytes.size != AES_KEY_BYTES) {
            return Result.Error(
                "Khóa máy chính gửi không phải khóa AES-256 hợp lệ. Hãy " +
                    "tạo phiên ghép mới trên máy chính rồi thử lại. " +
                    "Chưa lưu khóa nào."
            )
        }
        // serverUrl rỗng thì dùng địa chỉ đang ghép (tương thích GRANT
        // thiếu field); có mà sai dạng thì báo lỗi, không lưu bừa.
        val server = serverUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
            ?: fallbackServerUrl.trim().trimEnd('/')
        if (!isValidServerUrl(server)) {
            return Result.Error(
                "Khóa máy chính gửi kèm địa chỉ máy chủ ntfy không hợp lệ. " +
                    "Hãy kiểm tra địa chỉ ntfy trên máy chính, tạo phiên " +
                    "ghép mới rồi thử lại. Chưa lưu khóa nào."
            )
        }
        val grantedFor = grantDeviceId?.trim().orEmpty()
        if (grantedFor.isNotEmpty() && grantedFor != expectedDeviceId.trim()) {
            return Result.Error(
                "Khóa máy chính gửi không dành cho máy này (mã máy không " +
                    "khớp). Hãy tạo phiên ghép mới trên máy chính rồi thử " +
                    "lại. Chưa lưu khóa nào."
            )
        }
        return Result.Ok(ValidatedGrant(topic, key, server))
    }

    fun isValidServerUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
        val uri = try {
            java.net.URI(trimmed)
        } catch (_: Exception) {
            return false
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") return false
        return !uri.host.isNullOrBlank()
    }
}
