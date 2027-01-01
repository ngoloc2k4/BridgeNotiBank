package com.bridgenotibank.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Đợt 3: Keystore fail-closed, không bao giờ lưu plaintext khi mã hóa lỗi. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AppConfigStoreTest {

    private class FakeCipher(var failEncrypt: Boolean = false) : SecretCipher {
        override fun encrypt(plainText: String): String? =
            if (failEncrypt) null else "fake:" + plainText.reversed()

        override fun decrypt(encoded: String): String? =
            if (encoded.startsWith("fake:")) encoded.removePrefix("fake:").reversed() else null
    }

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("bridgenotibank_app_config", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    private fun rawPref(key: String): String? =
        context.getSharedPreferences("bridgenotibank_app_config", Context.MODE_PRIVATE)
            .getString(key, null)

    @Test
    fun `encrypt failure stores nothing and keeps old value`() {
        val cipher = FakeCipher()
        val store = AppConfigStore(context, cipher)
        assertTrue(store.saveTelegramBotToken("token-cu"))
        assertEquals("token-cu", store.telegramBotToken)

        cipher.failEncrypt = true
        assertFalse(store.saveTelegramBotToken("token-moi-plaintext"))
        // Giá trị cũ còn nguyên, plaintext mới không nằm trong prefs.
        assertEquals("token-cu", store.telegramBotToken)
        assertFalse(rawPref("telegram_bot_token")!!.contains("token-moi"))
        assertNotNull(store.lastSecretError)
    }

    @Test
    fun `encrypt failure on first save leaves no plaintext`() {
        val store = AppConfigStore(context, FakeCipher(failEncrypt = true))
        assertFalse(store.saveNtfyAesKey("khoa-bi-mat"))
        assertNull(rawPref("ntfy_aes_key"))
        assertEquals("", store.ntfyAesKey)
        assertNotNull(store.lastSecretError)
        // Mã hóa secret cho sổ thiết bị (đợt 5) cũng fail-closed.
        assertNull(store.encryptSecretForStorage("khoa-rieng-tung-may"))
    }

    @Test
    fun `legacy plaintext migrates when keystore works`() {
        context.getSharedPreferences("bridgenotibank_app_config", Context.MODE_PRIVATE)
            .edit().putString("telegram_bot_token", "legacy-token").commit()
        val store = AppConfigStore(context, FakeCipher())
        assertEquals("legacy-token", store.telegramBotToken)
        assertTrue(rawPref("telegram_bot_token")!!.startsWith("enc:v1:"))
    }

    @Test
    fun `legacy plaintext is deleted when migration impossible`() {
        context.getSharedPreferences("bridgenotibank_app_config", Context.MODE_PRIVATE)
            .edit().putString("telegram_bot_token", "legacy-token").commit()
        val store = AppConfigStore(context, FakeCipher(failEncrypt = true))
        assertEquals("", store.telegramBotToken)
        assertNull(rawPref("telegram_bot_token"))
        assertNotNull(store.lastSecretError)
    }

    @Test
    fun `decrypt failure returns empty with visible error flag`() {
        context.getSharedPreferences("bridgenotibank_app_config", Context.MODE_PRIVATE)
            .edit().putString("ntfy_aes_key", "enc:v1:hong").commit()
        val store = AppConfigStore(context, FakeCipher())
        assertEquals("", store.ntfyAesKey)
        assertNotNull(store.lastSecretError)
    }

    // Đợt 15 mục 10: suffix deviceId máy mới 12 ký tự hex.
    @Test
    fun `deviceId moi suffix 12 ky tu hex ma cu giu nguyen`() {
        val id = AppConfigStore.newDeviceId(
            "SM N960F", "12345678-9abc-def0-1234-56789abcdef0"
        )
        assertEquals("pos-sm-n960f-123456789abc", id)
        assertEquals(12, id.substringAfterLast("-").length)
        // Mã đã lưu (máy đã ghép, suffix 6 cũ) không bị đổi khi đọc lại.
        context.getSharedPreferences("bridgenotibank_app_config", Context.MODE_PRIVATE)
            .edit().putString("device_id", "pos-cu-abc123").commit()
        assertEquals("pos-cu-abc123", AppConfigStore(context, FakeCipher()).deviceId)
    }

}
