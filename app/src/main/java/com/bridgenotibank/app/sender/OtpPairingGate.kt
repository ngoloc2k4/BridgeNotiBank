package com.bridgenotibank.app.sender

import com.bridgenotibank.app.storage.SettingsStore
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * OtpPairingGate – Sinh và xác minh OTP 6 chữ số cho quá trình Pairing.
 * - OTP có TTL 10 phút.
 * - Lưu hash SHA-256 của OTP vào settings table (không lưu plain text).
 * - Constant-time compare để tránh timing attack.
 * Ticket 12 – One-Time Pairing Code & Approval.
 */
class OtpPairingGate(
    private val settingsStore: SettingsStore,
    private val ttlMs: Long = 10 * 60 * 1000L,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        private const val KEY_OTP_HASH = "otp_hash"
        private const val KEY_OTP_EXPIRES = "otp_expires_at"
        private val SECURE_RANDOM = SecureRandom()
    }

    /**
     * Sinh OTP 6 chữ số, lưu hash + expiry vào DB.
     * Trả về plain-text OTP để hiển thị cho Owner (1 lần duy nhất).
     */
    fun generateOtp(): String {
        val otp = String.format("%06d", SECURE_RANDOM.nextInt(1_000_000))
        val hash = sha256Hex(otp)
        val expiresAt = clock() + ttlMs

        settingsStore.putSetting(KEY_OTP_HASH, hash)
        settingsStore.putSetting(KEY_OTP_EXPIRES, expiresAt.toString())

        return otp
    }

    /**
     * Xác minh OTP do người dùng nhập.
     * Trả true nếu hash khớp VÀ chưa hết TTL.
     * Dùng constant-time compare để tránh timing side-channel.
     */
    fun verifyOtp(input: String): Boolean {
        val storedHash = settingsStore.getSetting(KEY_OTP_HASH, "")
        val expiresAt = settingsStore.getSetting(KEY_OTP_EXPIRES, "0").toLongOrNull() ?: 0L

        if (storedHash.isEmpty()) return false
        if (clock() > expiresAt) return false

        val inputHash = sha256Hex(input)
        return MessageDigest.isEqual(
            storedHash.toByteArray(Charsets.UTF_8),
            inputHash.toByteArray(Charsets.UTF_8)
        )
    }

    /** Thu hồi/xóa OTP hiện tại (ví dụ sau khi pairing thành công). */
    fun clearOtp() {
        settingsStore.putSetting(KEY_OTP_HASH, "")
        settingsStore.putSetting(KEY_OTP_EXPIRES, "0")
    }

    private fun sha256Hex(raw: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = md.digest(raw.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
