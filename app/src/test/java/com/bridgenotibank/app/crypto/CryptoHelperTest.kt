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
        val otp1 = "482917"
        val topic1 = CryptoHelper.derivePairTopic(otp1)
        val topic2 = CryptoHelper.derivePairTopic(otp1)
        assertEquals(topic1, topic2)
        assertTrue(topic1.startsWith("bnb_p_"))
        assertEquals(26, topic1.length) // "bnb_p_" (6) + 20 hex chars = 26

        val otpDifferent = "482918"
        val topicDifferent = CryptoHelper.derivePairTopic(otpDifferent)
        assertNotEquals(topic1, topicDifferent)
    }

    @Test
    fun testPairKeyDerivation() {
        val otp = "123456"
        val nonce = "abcdef1234567890"
        val key1 = CryptoHelper.derivePairKey(otp, nonce)
        val key2 = CryptoHelper.derivePairKey(otp, nonce)
        assertEquals(32, key1.size)
        assertEquals(key1.toList(), key2.toList())

        val keyDiffNonce = CryptoHelper.derivePairKey(otp, "differentNonce12")
        assertNotEquals(key1.toList(), keyDiffNonce.toList())
    }

    @Test
    fun testRandomGenerators() {
        val nonce = CryptoHelper.generateRandomNonce(16)
        assertEquals(16, nonce.length)

        val key32 = CryptoHelper.generateRandomKey32()
        assertEquals(32, key32.size)

        val channelTopic = CryptoHelper.generateRandomChannelTopic()
        assertTrue(channelTopic.startsWith("bnb_"))

        val otp = CryptoHelper.generateOtp6()
        assertEquals(6, otp.length)
        assertTrue(otp.all { it.isDigit() })
    }
}
