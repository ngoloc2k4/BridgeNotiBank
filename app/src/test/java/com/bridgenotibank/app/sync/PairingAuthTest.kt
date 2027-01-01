package com.bridgenotibank.app.sync

import com.bridgenotibank.app.crypto.CryptoHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Đợt 21 (mục 12): ACK/REJECT ghép đôi phải có HMAC đúng mới được tin.
 * ACK khóa bằng khóa riêng thiết bị, REJECT khóa bằng khóa phiên ghép.
 */
class PairingAuthTest {

    private val deviceKey = ByteArray(32) { (it + 1).toByte() }
    private val otherKey = ByteArray(32) { (it + 101).toByte() }
    private val nonce = "abc123nonce"
    private val deviceId = "device-1"

    @Test
    fun `ack hmac dung duoc nhan, sai khoa bi tu choi`() {
        val hmac = PairingAuth.ackHmacHex(deviceKey, nonce, deviceId)
        assertEquals(64, hmac.length)
        assertTrue(PairingAuth.verifyAck(deviceKey, nonce, deviceId, hmac))
        // Kẻ giả ACK không có khóa riêng của thiết bị.
        assertFalse(PairingAuth.verifyAck(otherKey, nonce, deviceId, hmac))
        val forged = PairingAuth.ackHmacHex(otherKey, nonce, deviceId)
        assertFalse(PairingAuth.verifyAck(deviceKey, nonce, deviceId, forged))
    }

    @Test
    fun `ack thieu hoac hong hmac bi tu choi`() {
        assertFalse(PairingAuth.verifyAck(deviceKey, nonce, deviceId, null))
        assertFalse(PairingAuth.verifyAck(deviceKey, nonce, deviceId, ""))
        assertFalse(PairingAuth.verifyAck(deviceKey, nonce, deviceId, "xyz"))
        assertFalse(PairingAuth.verifyAck(deviceKey, nonce, deviceId, "0".repeat(64)))
        assertFalse(PairingAuth.verifyAck(deviceKey, nonce, deviceId, "g".repeat(64)))
        assertFalse(PairingAuth.verifyAck(ByteArray(0), nonce, deviceId, "0".repeat(64)))
    }

    @Test
    fun `ack rang buoc nonce va deviceId`() {
        val hmac = PairingAuth.ackHmacHex(deviceKey, nonce, deviceId)
        assertFalse(PairingAuth.verifyAck(deviceKey, "nonce-khac", deviceId, hmac))
        assertFalse(PairingAuth.verifyAck(deviceKey, nonce, "device-2", hmac))
    }

    @Test
    fun `reject hmac dung duoc nhan, sai khoa bi tu choi`() {
        // Khóa phiên đường mã 8 ký tự và đường QR đều dẫn được hai phía.
        val codeKey = CryptoHelper.derivePairKey("ABCD2345", nonce)
        val qrKey = CryptoHelper.deriveQrGrantKey(ByteArray(32) { 7 }, nonce)
        for (sessionKey in listOf(codeKey, qrKey)) {
            val hmac = PairingAuth.rejectHmacHex(
                sessionKey, nonce, deviceId, "REJECTED_BY_SENDER"
            )
            assertTrue(
                PairingAuth.verifyReject(
                    sessionKey, nonce, deviceId, "REJECTED_BY_SENDER", hmac
                )
            )
            assertFalse(
                PairingAuth.verifyReject(
                    otherKey, nonce, deviceId, "REJECTED_BY_SENDER", hmac
                )
            )
        }
    }

    @Test
    fun `reject thieu hmac va rang buoc nonce deviceId reason`() {
        val sessionKey = CryptoHelper.derivePairKey("ABCD2345", nonce)
        val hmac = PairingAuth.rejectHmacHex(
            sessionKey, nonce, deviceId, "REJECTED_BY_SENDER"
        )
        assertFalse(
            PairingAuth.verifyReject(sessionKey, nonce, deviceId, "REJECTED_BY_SENDER", null)
        )
        assertFalse(
            PairingAuth.verifyReject(sessionKey, "nonce-khac", deviceId, "REJECTED_BY_SENDER", hmac)
        )
        assertFalse(
            PairingAuth.verifyReject(sessionKey, nonce, "device-2", "REJECTED_BY_SENDER", hmac)
        )
        assertFalse(
            PairingAuth.verifyReject(sessionKey, nonce, deviceId, "QR_ALREADY_USED", hmac)
        )
    }

    @Test
    fun `hmac ack khong dung lai duoc cho reject va nguoc lai`() {
        // Cùng một khóa, khác nhãn miền + loại tin -> HMAC khác hẳn.
        val ackHmac = PairingAuth.ackHmacHex(deviceKey, nonce, deviceId)
        assertFalse(
            PairingAuth.verifyReject(
                deviceKey, nonce, deviceId, "REJECTED_BY_SENDER", ackHmac
            )
        )
        val rejectHmac = PairingAuth.rejectHmacHex(
            deviceKey, nonce, deviceId, "REJECTED_BY_SENDER"
        )
        assertFalse(PairingAuth.verifyAck(deviceKey, nonce, deviceId, rejectHmac))
    }

    @Test
    fun `parse ack reject format moi, format cu thieu hmac bi tu choi`() {
        val hmac = PairingAuth.ackHmacHex(deviceKey, nonce, deviceId)
        assertEquals(nonce to hmac, PairingProtocol.parseAck("ACK:v4:$nonce:$hmac"))
        // ACK bản cũ (chỉ nonce) không còn được chấp nhận.
        assertNull(PairingProtocol.parseAck("ACK:v4:$nonce"))
        assertNull(PairingProtocol.parseAck("ACK:v4:"))
        assertNull(PairingProtocol.parseAck("HELLO:v4:$nonce"))

        assertEquals(
            Triple(nonce, "REJECTED_BY_SENDER", hmac),
            PairingProtocol.parseReject("REJECT:v4:$nonce:REJECTED_BY_SENDER:$hmac")
        )
        // REJECT bản cũ (nonce:reason) bị bỏ qua phía máy phụ.
        assertNull(PairingProtocol.parseReject("REJECT:v4:$nonce:REJECTED_BY_SENDER"))
        assertNull(PairingProtocol.parseReject("REJECT:v4:$nonce"))
    }

    @Test
    fun `gate grantedRequest khong tieu hao luot ack`() {
        val gate = PairingGate(sessionExpiresAtMs = 10_000L)
        gate.onHello(nonce, deviceId, "POS", 1_000L, PairingMethod.CODE, "topic")
        gate.approve(nonce, 1_100L)
        // Kiểm HMAC dùng grantedRequest: xem nhiều lần vẫn còn lượt ACK.
        assertEquals(deviceId, gate.grantedRequest(nonce)?.deviceId)
        assertEquals(deviceId, gate.grantedRequest(nonce)?.deviceId)
        assertNull(gate.grantedRequest("nonce-la"))
        assertEquals(deviceId, gate.onAck(nonce)?.deviceId)
        assertNull(gate.onAck(nonce))
    }
}
