package com.bridgenotibank.app.crypto

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure Kotlin Base64 compatible helper with zero Android/JVM runner dependencies.
 * Works seamlessly across Android 7.0+ (minSdk 24) and plain JUnit test runners.
 */
object Base64Compat {
    private const val TABLE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun encodeToString(bytes: ByteArray): String {
        val sb = StringBuilder((bytes.size * 4 + 2) / 3)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else -1
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else -1

            val triple = (b0 shl 16) or ((if (b1 >= 0) b1 else 0) shl 8) or (if (b2 >= 0) b2 else 0)

            sb.append(TABLE[(triple ushr 18) and 0x3F])
            sb.append(TABLE[(triple ushr 12) and 0x3F])
            if (b1 >= 0) sb.append(TABLE[(triple ushr 6) and 0x3F]) else sb.append('=')
            if (b2 >= 0) sb.append(TABLE[triple and 0x3F]) else sb.append('=')
            i += 3
        }
        return sb.toString()
    }

    fun decode(str: String): ByteArray {
        var clean = str.filter { it in TABLE || it == '=' }
        val rem = clean.length % 4
        if (rem != 0) {
            clean += "=".repeat(4 - rem)
        }
        val len = clean.length
        if (len == 0) return ByteArray(0)
        var pad = 0
        if (len > 0 && clean[len - 1] == '=') pad++
        if (len > 1 && clean[len - 2] == '=') pad++
        val outLen = ((len * 3) / 4 - pad).coerceAtLeast(0)
        val out = ByteArray(outLen)
        var srcIdx = 0
        var dstIdx = 0
        while (srcIdx + 3 < len) {
            val c0 = TABLE.indexOf(clean[srcIdx])
            val c1 = TABLE.indexOf(clean[srcIdx + 1])
            val c2 = if (clean[srcIdx + 2] == '=') -1 else TABLE.indexOf(clean[srcIdx + 2])
            val c3 = if (clean[srcIdx + 3] == '=') -1 else TABLE.indexOf(clean[srcIdx + 3])
            val triple = ((if (c0 >= 0) c0 else 0) shl 18) or
                         ((if (c1 >= 0) c1 else 0) shl 12) or
                         ((if (c2 >= 0) c2 else 0) shl 6) or
                         (if (c3 >= 0) c3 else 0)
            if (dstIdx < outLen) out[dstIdx++] = ((triple ushr 16) and 0xFF).toByte()
            if (c2 >= 0 && dstIdx < outLen) out[dstIdx++] = ((triple ushr 8) and 0xFF).toByte()
            if (c3 >= 0 && dstIdx < outLen) out[dstIdx++] = (triple and 0xFF).toByte()
            srcIdx += 4
        }
        return out
    }
}

/**
 * Serverless P2P Crypto & Pairing helper for BridgeNotiBank.
 * Implements AES-256-GCM authenticated encryption and ephemeral key derivation.
 */
object CryptoHelper {
    /** Phiên bản giao thức ghép đôi hiện tại (đợt 5: QR + khóa riêng từng máy). */
    const val PAIRING_PROTOCOL_VERSION = 4
    const val PAIRING_KDF_ITERATIONS = 150_000
    private const val PAIRING_CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
    private const val GCM_IV_LENGTH = 12
    private const val GCM_TAG_LENGTH_BITS = 128

    fun sha256(input: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))

    /** HMAC-SHA256 thô, dùng cho xác thực ACK/REJECT ghép đôi (đợt 21). */
    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /**
     * PBKDF2-HMAC-SHA256 cài tay: SecretKeyFactory "PBKDF2WithHmacSHA256"
     * chỉ có từ API 26, app hỗ trợ minSdk 24. Chỉ cần 1 block (32 byte).
     */
    fun pbkdf2HmacSha256(
        password: ByteArray,
        salt: ByteArray,
        iterations: Int = PAIRING_KDF_ITERATIONS,
        keyLengthBytes: Int = 32
    ): ByteArray {
        require(iterations > 0) { "iterations must be positive" }
        require(keyLengthBytes in 1..32) { "only single-block PBKDF2 output supported" }
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password, "HmacSHA256"))
        mac.update(salt)
        var u = mac.doFinal(byteArrayOf(0, 0, 0, 1)) // block index 1, big-endian
        val result = u.copyOf()
        for (i in 1 until iterations) {
            u = mac.doFinal(u)
            for (j in result.indices) {
                result[j] = (result[j].toInt() xor u[j].toInt()).toByte()
            }
        }
        return result.copyOf(keyLengthBytes)
    }

    fun normalizePairingCode(code: String): String =
        code.trim().uppercase().replace("-", "").replace(" ", "")

    /**
     * Topic ghép đôi bằng mã 8 ký tự: PBKDF2, tiền tố bnb_p3_ (giữ nguyên
     * từ đợt 3 để máy bản cũ gửi HELLO vào đây được phát hiện và báo cập
     * nhật; giao thức trên topic này nay là v4).
     */
    fun derivePairTopic(pairingCode: String): String {
        val normalized = normalizePairingCode(pairingCode)
        val derived = pbkdf2HmacSha256(
            normalized.toByteArray(Charsets.UTF_8),
            "BridgeNotiBank:PAIRING_V3:TOPIC".toByteArray(Charsets.UTF_8)
        )
        val hex = derived.joinToString("") { "%02x".format(it) }
        return "bnb_p3_${hex.take(20)}"
    }

    /**
     * Topic của giao thức cũ (trước đợt 3), chỉ dùng để máy Sender phát hiện
     * máy nhận bản cũ đang cố ghép và báo cập nhật, không cấp khóa qua đây.
     */
    fun deriveLegacyPairTopic(pairingCode: String): String {
        val normalized = normalizePairingCode(pairingCode)
        val md = MessageDigest.getInstance("SHA-256")
        var digest = md.digest("BridgeNotiBank_v1_SecretSalt:TOPIC_V2:$normalized".toByteArray(Charsets.UTF_8))
        for (i in 1 until 50_000) {
            md.reset()
            digest = md.digest(digest)
        }
        val hex = digest.joinToString("") { "%02x".format(it) }
        return "bnb_p_${hex.take(20)}"
    }

    /** Khóa GRANT đường mã 8 ký tự: PBKDF2, salt gắn nonce của thiết bị xin ghép. */
    fun derivePairKey(pairingCode: String, nonce: String): ByteArray {
        val normalized = normalizePairingCode(pairingCode)
        return pbkdf2HmacSha256(
            normalized.toByteArray(Charsets.UTF_8),
            "BridgeNotiBank:PAIRING_V3:KEY:${nonce.trim()}".toByteArray(Charsets.UTF_8)
        )
    }

    /**
     * Encrypts plain text using AES-256-GCM.
     * Prepends 12-byte random IV to the authenticated ciphertext.
     */
    fun encrypt(plainText: String, keyBytes: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val iv = ByteArray(GCM_IV_LENGTH)
        SecureRandom().nextBytes(iv)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        val cipherText = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val combined = iv + cipherText
        return Base64Compat.encodeToString(combined)
    }

    /**
     * Decrypts combined IV + ciphertext using AES-256-GCM.
     * Validates GCM authentication tag automatically.
     */
    fun decrypt(cipherBase64: String, keyBytes: ByteArray): String {
        val combined = Base64Compat.decode(cipherBase64.trim())
        if (combined.size < GCM_IV_LENGTH + 16) {
            throw IllegalArgumentException("Ciphertext too short for AES-GCM")
        }
        val iv = combined.sliceArray(0 until GCM_IV_LENGTH)
        val cipherText = combined.sliceArray(GCM_IV_LENGTH until combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        return String(cipher.doFinal(cipherText), Charsets.UTF_8)
    }

    fun generateRandomNonce(length: Int = 16): String {
        val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
        val sr = SecureRandom()
        return (1..length).map { chars[sr.nextInt(chars.length)] }.joinToString("")
    }

    fun generateRandomKey32(): ByteArray {
        val key = ByteArray(32)
        SecureRandom().nextBytes(key)
        return key
    }

    fun generateRandomChannelTopic(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return "bnb_" + bytes.joinToString("") { "%02x".format(it) }
    }

    fun generatePairingCode(length: Int = 8): String {
        val sr = SecureRandom()
        return (1..length)
            .map { PAIRING_CODE_ALPHABET[sr.nextInt(PAIRING_CODE_ALPHABET.length)] }
            .joinToString("")
    }


    // ------------------------------------------------------------------
    // Đợt 5: QR ghép đôi v4. Bí mật ngẫu nhiên 256-bit trong QR, khóa
    // HELLO/GRANT dẫn bằng HKDF-HMAC-SHA256 (RFC 5869) gắn nonce.
    // ------------------------------------------------------------------

    /** HKDF-HMAC-SHA256 cài tay (không phụ thuộc API level). */
    fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        keyLengthBytes: Int = 32
    ): ByteArray {
        require(keyLengthBytes in 1..255 * 32) { "HKDF output length out of range" }
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        // Extract: PRK = HMAC(salt, IKM); salt rỗng -> 32 byte 0 theo RFC.
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        mac.init(SecretKeySpec(effectiveSalt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        // Expand: T(i) = HMAC(PRK, T(i-1) | info | byte(i))
        val out = ByteArray(keyLengthBytes)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < keyLengthBytes) {
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val take = minOf(t.size, keyLengthBytes - offset)
            System.arraycopy(t, 0, out, offset, take)
            offset += take
            counter++
        }
        return out
    }

    /** Bí mật QR 256-bit (yêu cầu tối thiểu 128-bit). */
    fun generateQrSecret(): ByteArray {
        val secret = ByteArray(32)
        SecureRandom().nextBytes(secret)
        return secret
    }

    /** Topic ghép riêng cho một phiên QR, không suy được từ bí mật. */
    fun generateQrPairTopic(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return "bnb_q4_" + bytes.joinToString("") { "%02x".format(it) }
    }

    fun deriveQrHelloKey(qrSecret: ByteArray, nonce: String): ByteArray =
        hkdfSha256(
            ikm = qrSecret,
            salt = nonce.trim().toByteArray(Charsets.UTF_8),
            info = "BridgeNotiBank:PAIRING_V4:QR_HELLO".toByteArray(Charsets.UTF_8)
        )

    fun deriveQrGrantKey(qrSecret: ByteArray, nonce: String): ByteArray =
        hkdfSha256(
            ikm = qrSecret,
            salt = nonce.trim().toByteArray(Charsets.UTF_8),
            info = "BridgeNotiBank:PAIRING_V4:QR_GRANT".toByteArray(Charsets.UTF_8)
        )

    /** Base64url không padding, an toàn để nhúng vào QR/JSON. */
    fun base64UrlEncode(bytes: ByteArray): String =
        Base64Compat.encodeToString(bytes)
            .replace('+', '-').replace('/', '_').trimEnd('=')

    fun base64UrlDecode(text: String): ByteArray =
        Base64Compat.decode(text.trim().replace('-', '+').replace('_', '/'))
}
