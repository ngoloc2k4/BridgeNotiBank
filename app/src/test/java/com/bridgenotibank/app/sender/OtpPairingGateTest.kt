package com.bridgenotibank.app.sender

import com.bridgenotibank.app.storage.SettingsStore
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Unit tests cho OtpPairingGate (Ticket 12 – Pairing Code & Verification).
 * Chạy thuần JVM với FakeSettingsStore mà không phụ thuộc Android SQLite framework.
 */
class OtpPairingGateTest {

    private class FakeSettingsStore : SettingsStore {
        private val settings = HashMap<String, String>()
        override fun getSetting(key: String, defaultValue: String): String =
            settings[key] ?: defaultValue
        override fun putSetting(key: String, value: String) {
            settings[key] = value
        }
    }

    private lateinit var store: FakeSettingsStore
    private var fakeNowMs = 0L
    private lateinit var gate: OtpPairingGate

    @Before
    fun setUp() {
        store = FakeSettingsStore()
        fakeNowMs = 1_000_000L
        gate = OtpPairingGate(store, ttlMs = 10 * 60 * 1000L, clock = { fakeNowMs })
    }

    @Test
    fun `generateOtp trả chuỗi 6 chữ số`() {
        val otp = gate.generateOtp()
        assertEquals("OTP phải đúng 6 ký tự", 6, otp.length)
        assertTrue("OTP chỉ được gồm chữ số", otp.all { it.isDigit() })
    }

    @Test
    fun `verifyOtp với OTP đúng trả true`() {
        val otp = gate.generateOtp()
        assertTrue("OTP đúng phải được xác thực thành công", gate.verifyOtp(otp))
    }

    @Test
    fun `verifyOtp với OTP sai trả false`() {
        gate.generateOtp()
        assertFalse("OTP sai phải trả false", gate.verifyOtp("000000"))
    }

    @Test
    fun `verifyOtp sau khi hết TTL trả false`() {
        val otp = gate.generateOtp()
        // Tua nhanh qua thời gian hết hạn (10 phút + 1ms)
        fakeNowMs += 10 * 60 * 1000L + 1L
        assertFalse("OTP hết hạn không được xác thực", gate.verifyOtp(otp))
    }

    @Test
    fun `clearOtp làm mất hiệu lực OTP hiện tại`() {
        val otp = gate.generateOtp()
        gate.clearOtp()
        assertFalse("Sau clearOtp, OTP cũ không còn hiệu lực", gate.verifyOtp(otp))
    }

    @Test
    fun `verifyOtp trả false khi chưa generateOtp bao giờ`() {
        assertFalse(gate.verifyOtp("123456"))
    }
}
