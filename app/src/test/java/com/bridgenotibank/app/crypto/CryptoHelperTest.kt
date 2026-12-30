package com.bridgenotibank.app.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import javax.crypto.AEADBadTagException

class CryptoHelperTest {

    @Test
    fun testBase64CompatRoundtrip() {
        val testStrings = listOf(
            "",
            "f",
            "fo",
            "foo",
            "foob",
            "fooba",
            "foobar",
            "Tiếng Việt có dấu: Chuyển khoản thành công 500,000 VND!",
            "{\"topic\":\"bnb_test\",\"key\":\"secret_key_1234567890\"}"
        )
        for (str in testStrings) {
            val encoded = Base64Compat.encodeToString(str.toByteArray(Charsets.UTF_8))
            val decoded = String(Base64Compat.decode(encoded), Charsets.UTF_8)
            assertEquals("Roundtrip failed for: $str", str, decoded)
        }
    }

    @Test
    fun testAesGcmEncryptionDecryption() {
        val key = CryptoHelper.generateRandomKey32()
        val plainText = "{\"amount\":150000,\"bank\":\"VCB\",\"content\":\"NAP TIEN\"}"

        val encrypted = CryptoHelper.encrypt(plainText, key)
        assertNotEquals(plainText, encrypted)

        val decrypted = CryptoHelper.decrypt(encrypted, key)
        assertEquals(plainText, decrypted)
    }

    @Test
    fun testAesGcmTamperResistance() {
        val key = CryptoHelper.generateRandomKey32()
        val plainText = "Secret transaction: 50,000,000 VND"
        val encrypted = CryptoHelper.encrypt(plainText, key)

        // Modify one character in ciphertext
        val raw = Base64Compat.decode(encrypted)
        raw[raw.size - 1] = (raw[raw.size - 1].toInt() xor 0xFF).toByte()
        val tampered = Base64Compat.encodeToString(raw)

        try {
            CryptoHelper.decrypt(tampered, key)
            fail("Decryption of tampered ciphertext should throw AEADBadTagException or Exception")
        } catch (e: Exception) {
            assertTrue(e is AEADBadTagException || e.cause is AEADBadTagException || e is IllegalArgumentException)
        }
    }

    @Test
    fun testPairTopicDerivation() {
        val code1 = "A7B9K2M4"
        val topic1 = CryptoHelper.derivePairTopic(code1)
        val topic2 = CryptoHelper.derivePairTopic("a7b9-k2m4")
        assertEquals(topic1, topic2)
        assertTrue(topic1.startsWith("bnb_p3_"))
        assertEquals(27, topic1.length) // "bnb_p3_" (7) + 20 hex chars = 27

        val codeDifferent = "A7B9K2M5"
        val topicDifferent = CryptoHelper.derivePairTopic(codeDifferent)
        assertNotEquals(topic1, topicDifferent)
    }

    @Test
    fun testPairKeyDerivation() {
        val code = "A7B9K2M4"
        val nonce = "abcdef1234567890"
        val key1 = CryptoHelper.derivePairKey(code, nonce)
        val key2 = CryptoHelper.derivePairKey("a7b9 k2m4", nonce)
        assertEquals(32, key1.size)
        assertEquals(key1.toList(), key2.toList())

        val keyDiffNonce = CryptoHelper.derivePairKey(code, "differentNonce12")
        assertNotEquals(key1.toList(), keyDiffNonce.toList())
    }

    @Test
    fun testPbkdf2V3Vectors() {
        // Vector đối chiếu độc lập bằng hashlib.pbkdf2_hmac('sha256', ..., 150000).
        val topicDerived = CryptoHelper.pbkdf2HmacSha256(
            "A7B9K2M4".toByteArray(Charsets.UTF_8),
            "BridgeNotiBank:PAIRING_V3:TOPIC".toByteArray(Charsets.UTF_8)
        )
        assertEquals(
            "20ff8c6bf3d85a575b0dd0ad602fabd9b9d1fb3dbb70d61a4756673ca5847fc3",
            topicDerived.joinToString("") { "%02x".format(it) }
        )
        val key = CryptoHelper.derivePairKey("A7B9K2M4", "abcdef1234567890")
        assertEquals(
            "64d98502b1763a5d2854049308cb32a5d760e635e5edfe767fd2d02b5fd55839",
            key.joinToString("") { "%02x".format(it) }
        )
        // Topic v3 khác topic legacy: máy bản cũ không vào được kênh v3.
        assertNotEquals(
            CryptoHelper.derivePairTopic("A7B9K2M4"),
            CryptoHelper.deriveLegacyPairTopic("A7B9K2M4")
        )
        assertEquals(3, CryptoHelper.PAIRING_PROTOCOL_VERSION)
    }

    @Test
    fun testPairingCodeGeneration() {
        val code = CryptoHelper.generatePairingCode()
        assertEquals(8, code.length)
        assertTrue(code.all { it in "23456789ABCDEFGHJKLMNPQRSTUVWXYZ" })
    }

    @Test
    fun testRandomGenerators() {
        val nonce = CryptoHelper.generateRandomNonce(16)
        assertEquals(16, nonce.length)

        val key32 = CryptoHelper.generateRandomKey32()
        assertEquals(32, key32.size)

        val channelTopic = CryptoHelper.generateRandomChannelTopic()
        assertTrue(channelTopic.startsWith("bnb_"))

        val otp = CryptoHelper.generatePairingCode()
        assertEquals(8, otp.length)
        assertTrue(otp.all { it in "23456789ABCDEFGHJKLMNPQRSTUVWXYZ" })
    }
}
