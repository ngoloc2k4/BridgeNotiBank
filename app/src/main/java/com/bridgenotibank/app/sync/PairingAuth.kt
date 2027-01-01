package com.bridgenotibank.app.sync

import com.bridgenotibank.app.crypto.CryptoHelper
import java.security.MessageDigest

/**
 * Đợt 21 (mục 12 review): xác thực ACK/REJECT ghép đôi bằng HMAC.
 *
 * Trước đây ACK:v4:<nonce> và REJECT:v4:<nonce>:<reason> là plaintext
 * trên topic ghép đôi, nonce lộ ngay trong HELLO (mã 8 ký tự: JSON
 * plaintext; QR: envelope). Kẻ biết topic ghép đôi (nghe lén topic,
 * đoán được từ mã yếu, hoặc thấy QR) có thể:
 * - Giả ACK: máy chính tưởng máy phụ đã nhận khóa, báo ghép thành công
 *   trong khi máy phụ thật chưa nhận được gì (và ACK giả tiêu hao lượt
 *   ACK duy nhất của nonce, ACK thật sau đó bị bỏ qua).
 * - Giả REJECT: giết phiên ghép của máy phụ thật (DoS), máy phụ báo
 *   "máy chính đã từ chối" dù Lộc chưa bấm gì.
 *
 * Nay:
 * - ACK gắn HMAC bằng khóa riêng từng thiết bị vừa cấp trong GRANT
 *   (chỉ máy phụ đã giải mã được GRANT mới có khóa này). Máy chính chỉ
 *   nhận ACK HMAC đúng; ACK sai/thiếu HMAC bị bỏ qua, không tiêu hao
 *   nonce, không báo thành công.
 * - REJECT gắn HMAC bằng khóa phiên ghép mà cả hai phía đều dẫn được
 *   nhưng kẻ ngoài không có: mã 8 ký tự -> PBKDF2(mã, nonce) như khóa
 *   GRANT; QR -> HKDF(bí mật QR, nonce) như khóa GRANT QR. Máy phụ chỉ
 *   tin REJECT HMAC đúng; REJECT giả bị bỏ qua và máy phụ chờ tiếp.
 *
 * Cả hai đều dẫn khóa con riêng bằng nhãn miền (domain separation) rồi
 * HMAC trên nội dung ràng buộc loại tin + nonce + deviceId (+ reason
 * với REJECT), nên HMAC của tin này không dùng lại được cho tin khác,
 * nonce khác hay máy khác. So sánh constant-time bằng
 * [MessageDigest.isEqual].
 *
 * Tương thích: ACK/REJECT chỉ xuất hiện trong lúc ghép đôi nên máy đã
 * ghép không bị ảnh hưởng, không phải ghép lại. Ghép đôi mới cần cả hai
 * máy cùng bản đợt 21 trở lên; không chấp nhận ACK/REJECT thiếu HMAC
 * làm đường lùi vì như vậy sửa chữa này vô nghĩa. Thuần Kotlin để test.
 */
object PairingAuth {

    private const val ACK_KEY_LABEL = "BridgeNotiBank:PAIRING_V4:ACK_KEY"
    private const val REJECT_KEY_LABEL = "BridgeNotiBank:PAIRING_V4:REJECT_KEY"

    /** HMAC hex cho ACK, khóa bằng khóa riêng của thiết bị vừa được cấp. */
    fun ackHmacHex(deviceKey: ByteArray, nonce: String, deviceId: String): String =
        hmacHex(deviceKey, ACK_KEY_LABEL, "ACK:v4|${nonce.trim()}|${deviceId.trim()}")

    /** True chỉ khi [presentedHex] đúng HMAC ACK cho nonce/deviceId này. */
    fun verifyAck(
        deviceKey: ByteArray,
        nonce: String,
        deviceId: String,
        presentedHex: String?
    ): Boolean = verify(deviceKey, ACK_KEY_LABEL, "ACK:v4|${nonce.trim()}|${deviceId.trim()}", presentedHex)

    /**
     * HMAC hex cho REJECT, khóa bằng khóa phiên ghép (khóa GRANT dẫn từ
     * mã 8 ký tự hoặc bí mật QR, gắn nonce của máy xin ghép).
     */
    fun rejectHmacHex(
        sessionGrantKey: ByteArray,
        nonce: String,
        deviceId: String,
        reason: String
    ): String = hmacHex(
        sessionGrantKey, REJECT_KEY_LABEL,
        "REJECT:v4|${nonce.trim()}|${deviceId.trim()}|${reason.trim()}"
    )

    /** True chỉ khi [presentedHex] đúng HMAC REJECT cho nonce/deviceId/reason này. */
    fun verifyReject(
        sessionGrantKey: ByteArray,
        nonce: String,
        deviceId: String,
        reason: String,
        presentedHex: String?
    ): Boolean = verify(
        sessionGrantKey, REJECT_KEY_LABEL,
        "REJECT:v4|${nonce.trim()}|${deviceId.trim()}|${reason.trim()}",
        presentedHex
    )

    private fun hmacBytes(key: ByteArray, label: String, message: String): ByteArray {
        val subKey = CryptoHelper.hmacSha256(key, label.toByteArray(Charsets.UTF_8))
        return CryptoHelper.hmacSha256(subKey, message.toByteArray(Charsets.UTF_8))
    }

    private fun hmacHex(key: ByteArray, label: String, message: String): String =
        hmacBytes(key, label, message).joinToString("") { "%02x".format(it) }

    private fun verify(
        key: ByteArray,
        label: String,
        message: String,
        presentedHex: String?
    ): Boolean {
        if (key.isEmpty()) return false
        val presented = decodeHexStrict(presentedHex) ?: return false
        val expected = hmacBytes(key, label, message)
        // Constant-time: không lộ vị trí byte đầu tiên khác nhau.
        return MessageDigest.isEqual(expected, presented)
    }

    /** Chỉ nhận đúng 64 ký tự hex (HMAC-SHA256); dạng khác coi như thiếu/sai. */
    private fun decodeHexStrict(hex: String?): ByteArray? {
        val text = hex?.trim().orEmpty()
        if (text.length != 64) return null
        val out = ByteArray(32)
        var i = 0
        while (i < text.length) {
            val hi = hexValue(text[i]) ?: return null
            val lo = hexValue(text[i + 1]) ?: return null
            out[i / 2] = ((hi shl 4) or lo).toByte()
            i += 2
        }
        return out
    }

    private fun hexValue(c: Char): Int? = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> null
    }
}
