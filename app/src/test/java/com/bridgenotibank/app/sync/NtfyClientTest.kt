package com.bridgenotibank.app.sync

import com.bridgenotibank.app.crypto.Base64Compat
import com.bridgenotibank.app.crypto.CryptoHelper
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NtfyClientTest {

    @Test
    fun testParseNtfyLineMessage() {
        val rawJson = """{"id":"1AbCdEf","time":1732860000,"event":"message","topic":"bnb_p_test","message":"HELLO:nonce1234567890","title":"Test Title","tags":["test","crypto"],"priority":4}"""
        val parsed = NtfyClient.parseNtfyLine(rawJson)

        assertNotNull(parsed)
        assertEquals("1AbCdEf", parsed!!.id)
        assertEquals(1732860000L, parsed.time)
        assertEquals("message", parsed.event)
        assertEquals("bnb_p_test", parsed.topic)
        assertEquals("HELLO:nonce1234567890", parsed.message)
        assertEquals("Test Title", parsed.title)
        assertEquals(listOf("test", "crypto"), parsed.tags)
        assertEquals(4, parsed.priority)
    }

    @Test
    fun testParseNtfyLineOpen() {
        val rawJson = """{"event":"open","topic":"bnb_p_test"}"""
        val parsed = NtfyClient.parseNtfyLine(rawJson)

        assertNotNull(parsed)
        assertEquals("open", parsed!!.event)
        assertEquals("bnb_p_test", parsed.topic)
        assertNull(parsed.message)
    }

    @Test
    fun testParseNtfyLineKeepalive() {
        val rawJson = """{"event":"keepalive","topic":"bnb_p_test"}"""
        val parsed = NtfyClient.parseNtfyLine(rawJson)

        assertNotNull(parsed)
        assertEquals("keepalive", parsed!!.event)
    }

    @Test
    fun testParseNtfyLineCorrupted() {
        val rawJson = """{not valid json"""
        val parsed = NtfyClient.parseNtfyLine(rawJson)
        assertNull(parsed)
    }

    @Test
    fun testPairingProtocolCryptoRoundtrip() {
        val pairingCode = "A7B9K2M4"
        val pairTopic = CryptoHelper.derivePairTopic(pairingCode)
        assertTrue(pairTopic.startsWith("bnb_p3_"))

        // Receiver generates nonce
        val nonce = "9a8b7c6d5e4f3a2b"
        val helloMsg = PairingProtocol.helloMessage(nonce, "pos-1", "POS 1")
        assertTrue(helloMsg.startsWith("HELLO:v4:"))

        // Host receives HELLO, derives pairKey
        val hostPairKey = CryptoHelper.derivePairKey(pairingCode, nonce)

        // Host prepares credential payload
        val persistentChannel = CryptoHelper.generateRandomChannelTopic()
        val persistentKey = Base64Compat.encodeToString(CryptoHelper.generateRandomKey32())
        val payloadJson = JSONObject().apply {
            put("channelTopic", persistentChannel)
            put("aesKey", persistentKey)
            put("serverUrl", "https://ntfy.sh")
        }.toString()

        // Host encrypts payload with pairKey
        val grantCipher = CryptoHelper.encrypt(payloadJson, hostPairKey)
        val grantMsg = PairingProtocol.grantMessage(grantCipher)

        // Receiver receives GRANT, derives pairKey and decrypts
        val receiverPairKey = CryptoHelper.derivePairKey(pairingCode, nonce)
        assertEquals(hostPairKey.toList(), receiverPairKey.toList())

        val extractedCipher = grantMsg.removePrefix(PairingProtocol.PREFIX_GRANT_V4).trim()
        val decryptedJson = CryptoHelper.decrypt(extractedCipher, receiverPairKey)
        val decryptedObj = JSONObject(decryptedJson)

        assertEquals(persistentChannel, decryptedObj.getString("channelTopic"))
        assertEquals(persistentKey, decryptedObj.getString("aesKey"))
        assertEquals("https://ntfy.sh", decryptedObj.getString("serverUrl"))

        // Receiver sends ACK ký HMAC bằng khóa riêng vừa nhận (đợt 21)
        val ackHmac = PairingAuth.ackHmacHex(
            Base64Compat.decode(persistentKey), nonce, "device-1"
        )
        val ackMsg = PairingProtocol.ackMessage(nonce, ackHmac)
        assertEquals("ACK:v4:9a8b7c6d5e4f3a2b:$ackHmac", ackMsg)

        // Now Sender sends an encrypted transaction over persistentChannel
        val txPayload = JSONObject().apply {
            put("bank", "Vietcombank")
            put("amountMinor", 500000L)
            put("memo", "Chuyen tien an trua")
            put("txId", "VCB123456")
        }.toString()

        val channelAesKeyBytes = Base64Compat.decode(persistentKey)
        val txCipher = CryptoHelper.encrypt(txPayload, channelAesKeyBytes)

        // Receiver decrypts transaction from channelTopic
        val receiverTxJson = CryptoHelper.decrypt(txCipher, channelAesKeyBytes)
        val receiverTxObj = JSONObject(receiverTxJson)

        assertEquals("Vietcombank", receiverTxObj.getString("bank"))
        assertEquals(500000L, receiverTxObj.getLong("amountMinor"))
        assertEquals("Chuyen tien an trua", receiverTxObj.getString("memo"))
        assertEquals("VCB123456", receiverTxObj.getString("txId"))
    }

    // Đợt 24: dòng stream quá dài bị bỏ qua, dòng sau vẫn đọc được.
    @Test
    fun `bounded line reader bo dong qua dai giu dong sau`() {
        val input = "short\n" + "x".repeat(100) + "\nafter\r\nlast-no-newline"
        val reader = BoundedLineReader(java.io.StringReader(input), maxChars = 16)
        assertEquals("short", reader.readLine())
        assertEquals("", reader.readLine())
        assertEquals(1, reader.oversizedLines)
        assertEquals("after", reader.readLine())
        assertEquals("last-no-newline", reader.readLine())
        assertNull(reader.readLine())
    }

    @Test
    fun `bounded line reader dong dung tran van doc duoc`() {
        val reader = BoundedLineReader(
            java.io.StringReader("a".repeat(16) + "\n"), maxChars = 16
        )
        assertEquals("a".repeat(16), reader.readLine())
        assertEquals(0, reader.oversizedLines)
    }
}
