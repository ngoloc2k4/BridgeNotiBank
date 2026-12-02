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
    const val APP_SALT = "BridgeNotiBank_v1_SecretSalt"
    private const val PAIRING_KDF_ROUNDS = 50_000
    private const val PAIRING_CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
    private const val GCM_IV_LENGTH = 12
    private const val GCM_TAG_LENGTH_BITS = 128

    fun sha256(input: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))

    private fun stretchSha256(seed: String, rounds: Int = PAIRING_KDF_ROUNDS): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        var digest = md.digest(seed.toByteArray(Charsets.UTF_8))
        for (i in 1 until rounds) {
            md.reset()
            digest = md.digest(digest)
        }
        return digest
    }

    fun normalizePairingCode(code: String): String =
        code.trim().uppercase().replace("-", "").replace(" ", "")

    fun derivePairTopic(pairingCode: String): String {
        val normalized = normalizePairingCode(pairingCode)
        val hex = stretchSha256("$APP_SALT:TOPIC_V2:$normalized").joinToString("") { "%02x".format(it) }
        return "bnb_p_${hex.take(20)}"
    }

    fun derivePairKey(pairingCode: String, nonce: String): ByteArray {
        val normalized = normalizePairingCode(pairingCode)
        return stretchSha256("$APP_SALT:KEY_V2:$normalized:${nonce.trim()}")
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

    fun generateOtp6(): String = generatePairingCode(8)
}
