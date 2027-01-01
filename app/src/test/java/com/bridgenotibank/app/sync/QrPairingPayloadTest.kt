package com.bridgenotibank.app.sync

import com.bridgenotibank.app.crypto.CryptoHelper
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Đợt 5: payload QR v4 + HKDF, không gọi mạng/camera. */
class QrPairingPayloadTest {

    private val now = 1_700_000_000_000L

    private fun payload(
        secret: ByteArray = ByteArray(32) { it.toByte() },
        expiresAtMs: Long = now + 10 * 60_000L
    ) = QrPairingPayload(
        serverUrl = "https://ntfy.example.vn",
        pairTopic = "bnb_q4_0123456789abcdef",
        secret = secret,
        expiresAtMs = expiresAtMs,
        senderName = "Galaxy Note9"
    )

    @Test
    fun `qr payload roundtrip keeps server topic secret expiry sender`() {
        val original = payload()
        val encoded = original.encode()
        assertTrue(encoded.startsWith("BNBP4:"))
        val result = QrPairingPayload.parse(encoded, now)
        assertTrue(result is QrPairingPayload.ParseResult.Ok)
        val parsed = (result as QrPairingPayload.ParseResult.Ok).payload
        assertEquals(original, parsed)
        assertEquals(32, parsed.secret.size)
    }

    @Test
    fun `expired qr is rejected with clear message`() {
        val encoded = payload(expiresAtMs = now - 1).encode()
        val result = QrPairingPayload.parse(encoded, now)
        assertTrue(result is QrPairingPayload.ParseResult.Error)
        assertTrue(
            (result as QrPairingPayload.ParseResult.Error)
                .message.contains("hết hạn")
        )
    }

    @Test
    fun `foreign or broken qr is rejected`() {
        assertTrue(
            QrPairingPayload.parse("https://example.com", now)
                is QrPairingPayload.ParseResult.Error
        )
        assertTrue(
            QrPairingPayload.parse("BNBP4:!!!khong-phai-base64!!!", now)
                is QrPairingPayload.ParseResult.Error
        )
        assertTrue(
            QrPairingPayload.parse("", now)
                is QrPairingPayload.ParseResult.Error
        )
    }

    @Test
    fun `old version qr asks to update both devices`() {
        val json = JSONObject().apply {
            put("v", 3)
            put("server", "https://ntfy.sh")
            put("topic", "bnb_q4_abc")
            put("secret", CryptoHelper.base64UrlEncode(ByteArray(32)))
            put("exp", now + 60_000L)
            put("sender", "May cu")
        }.toString()
        val encoded = "BNBP4:" +
            CryptoHelper.base64UrlEncode(json.toByteArray(Charsets.UTF_8))
        val result = QrPairingPayload.parse(encoded, now)
        assertTrue(result is QrPairingPayload.ParseResult.Error)
        assertTrue(
            (result as QrPairingPayload.ParseResult.Error)
                .message.contains("cập nhật")
        )
    }

    @Test
    fun `short secret and bad topic or server are rejected`() {
        val shortSecret = payload(secret = ByteArray(8)).encode()
        assertTrue(
            QrPairingPayload.parse(shortSecret, now)
                is QrPairingPayload.ParseResult.Error
        )
        val badTopic = payload().copy(pairTopic = "topic co dau cach!").encode()
        assertTrue(
            QrPairingPayload.parse(badTopic, now)
                is QrPairingPayload.ParseResult.Error
        )
        val badServer = payload().copy(serverUrl = "ntfy.sh").encode()
        assertTrue(
            QrPairingPayload.parse(badServer, now)
                is QrPairingPayload.ParseResult.Error
        )
    }

    @Test
    fun `hkdf matches rfc5869 test case 1`() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = ByteArray(13) { it.toByte() }
        val info = ByteArray(10) { (0xf0 + it).toByte() }
        val okm = CryptoHelper.hkdfSha256(ikm, salt, info, 42)
        val expected = "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5" +
            "bf34007208d5b887185865"
        assertEquals(expected, okm.joinToString("") { "%02x".format(it) })
    }

    @Test
    fun `qr hello and grant keys differ and roundtrip`() {
        val secret = CryptoHelper.generateQrSecret()
        assertEquals(32, secret.size)
        val nonce = "nonceqr123456789"
        val helloKey = CryptoHelper.deriveQrHelloKey(secret, nonce)
        val grantKey = CryptoHelper.deriveQrGrantKey(secret, nonce)
        assertFalse(helloKey.contentEquals(grantKey))
        // Nonce khác -> khóa khác.
        assertNotEquals(
            grantKey.toList(),
            CryptoHelper.deriveQrGrantKey(secret, "nonce-khac").toList()
        )

        val helloJson = JSONObject().apply {
            put("nonce", nonce)
            put("deviceId", "pos-1")
            put("deviceName", "POS 1")
        }.toString()
        val wire = PairingProtocol.qrHelloMessage(
            nonce, CryptoHelper.encrypt(helloJson, helloKey)
        )
        val parsedWire = PairingProtocol.parseQrHello(wire)
        assertEquals(nonce, parsedWire!!.first)
        val decrypted = CryptoHelper.decrypt(parsedWire.second, helloKey)
        assertEquals("pos-1", PairingProtocol.parseHelloJson(decrypted)!!.second)

        // Bí mật sai không giải mã được GRANT.
        val grantCipher = CryptoHelper.encrypt("{\"channelTopic\":\"bnb_x\"}", grantKey)
        val wrongKey = CryptoHelper.deriveQrGrantKey(ByteArray(32) { 9 }, nonce)
        var failed = false
        try {
            CryptoHelper.decrypt(grantCipher, wrongKey)
        } catch (_: Exception) {
            failed = true
        }
        assertTrue(failed)
        assertArrayEquals(
            secret,
            CryptoHelper.base64UrlDecode(CryptoHelper.base64UrlEncode(secret))
        )
    }
}
