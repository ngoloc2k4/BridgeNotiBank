package com.bridgenotibank.app.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bridgenotibank.app.AppConfigStore
import com.bridgenotibank.app.SecretCipher
import com.bridgenotibank.app.storage.BridgeDatabaseHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Đợt 5: khóa riêng từng thiết bị — cấp/thu hồi/xoay khóa một máy không
 * ảnh hưởng máy khác, khóa lưu mã hóa, Keystore lỗi thì fail-closed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PairedDeviceStoreTest {

    private class FakeCipher(var failEncrypt: Boolean = false) : SecretCipher {
        override fun encrypt(plainText: String): String? =
            if (failEncrypt) null else "fake:" + plainText.reversed()

        override fun decrypt(encoded: String): String? =
            if (encoded.startsWith("fake:")) encoded.removePrefix("fake:").reversed() else null
    }

    private lateinit var context: Context
    private lateinit var dbHelper: BridgeDatabaseHelper
    private lateinit var cipher: FakeCipher
    private lateinit var store: PairedDeviceStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase("bridgenotibank.db")
        context.getSharedPreferences("bridgenotibank_app_config", Context.MODE_PRIVATE)
            .edit().clear().commit()
        dbHelper = BridgeDatabaseHelper(context)
        cipher = FakeCipher()
        store = PairedDeviceStore(dbHelper, AppConfigStore(context, cipher))
    }

    @After
    fun tearDown() {
        dbHelper.close()
    }

    @Test
    fun `each device gets its own topic and key stored encrypted`() {
        val g1 = store.provisionDevice("pos-1", "POS 1", "nonce1", 1000L)
        val g2 = store.provisionDevice("pos-2", "POS 2", "nonce2", 2000L)
        assertNotNull(g1)
        assertNotNull(g2)
        assertNotEquals(g1!!.channelTopic, g2!!.channelTopic)
        assertNotEquals(g1.aesKeyBase64, g2.aesKeyBase64)

        val devices = store.allDevices()
        assertEquals(2, devices.size)
        assertTrue(devices.all { it.isActive })
        assertTrue(devices.all { it.protocolVersion == 4 })
        // Khóa trong DB là dạng mã hóa, không phải plaintext đã cấp.
        for (device in devices) {
            assertTrue(device.aesKeyEnc.startsWith("enc:v1:"))
            assertFalse(device.aesKeyEnc.contains(g1.aesKeyBase64))
            assertFalse(device.aesKeyEnc.contains(g2.aesKeyBase64))
        }
        // Giải mã lại đúng khóa của từng máy.
        assertEquals(g1.aesKeyBase64, store.aesKeyBase64For(store.device("pos-1")!!))
        assertEquals(g2.aesKeyBase64, store.aesKeyBase64For(store.device("pos-2")!!))
        assertEquals(2, store.activeDevices().size)
    }

    @Test
    fun `revoking one device leaves the other receiving`() {
        val g1 = store.provisionDevice("pos-1", "POS 1", "nonce1", 1000L)!!
        val g2 = store.provisionDevice("pos-2", "POS 2", "nonce2", 2000L)!!

        store.revokeDevice("pos-1")

        assertNull(store.device("pos-1"))
        val remaining = store.device("pos-2")
        assertNotNull(remaining)
        assertTrue(remaining!!.isActive)
        assertEquals(g2.channelTopic, remaining.channelTopic)
        assertEquals(g2.aesKeyBase64, store.aesKeyBase64For(remaining))
        assertEquals(listOf("pos-2"), store.activeDevices().map { it.deviceId })
        assertNotEquals(g1.channelTopic, remaining.channelTopic)
    }

    @Test
    fun `rotating one device key only forces that device to pair again`() {
        store.provisionDevice("pos-1", "POS 1", "nonce1", 1000L)
        val g2 = store.provisionDevice("pos-2", "POS 2", "nonce2", 2000L)!!
        val oldTopic1 = store.device("pos-1")!!.channelTopic

        assertTrue(store.rotateDeviceKey("pos-1"))

        val rotated = store.device("pos-1")!!
        assertTrue(rotated.needsRepair)
        assertFalse(rotated.isActive)
        assertNotEquals(oldTopic1, rotated.channelTopic)
        val other = store.device("pos-2")!!
        assertTrue(other.isActive)
        assertEquals(g2.channelTopic, other.channelTopic)
        assertEquals(listOf("pos-2"), store.activeDevices().map { it.deviceId })
    }

    @Test
    fun `rotating all keys forces every device to pair again`() {
        store.provisionDevice("pos-1", "POS 1", "nonce1", 1000L)
        store.provisionDevice("pos-2", "POS 2", "nonce2", 2000L)

        assertEquals(2, store.rotateAllDeviceKeys())

        assertTrue(store.allDevices().all { it.needsRepair })
        assertTrue(store.activeDevices().isEmpty())
    }

    @Test
    fun `keystore failure provisions nothing and stores no plaintext`() {
        cipher.failEncrypt = true
        assertNull(store.provisionDevice("pos-1", "POS 1", "nonce1", 1000L))
        assertTrue(store.allDevices().isEmpty())

        // Xoay khóa khi Keystore lỗi: khóa cũ giữ nguyên.
        cipher.failEncrypt = false
        val granted = store.provisionDevice("pos-1", "POS 1", "nonce1", 1000L)!!
        cipher.failEncrypt = true
        assertFalse(store.rotateDeviceKey("pos-1"))
        val device = store.device("pos-1")!!
        assertTrue(device.isActive)
        assertEquals(granted.channelTopic, device.channelTopic)
    }

    @Test
    fun `repairing same device replaces only its own credentials`() {
        val g1 = store.provisionDevice("pos-1", "POS 1", "nonce1", 1000L)!!
        val g2 = store.provisionDevice("pos-2", "POS 2", "nonce2", 2000L)!!
        store.rotateDeviceKey("pos-1")

        val g1New = store.provisionDevice("pos-1", "POS 1", "nonce3", 3000L)!!

        assertNotEquals(g1.channelTopic, g1New.channelTopic)
        assertTrue(store.device("pos-1")!!.isActive)
        assertEquals(g2.channelTopic, store.device("pos-2")!!.channelTopic)
        assertEquals(2, store.activeDevices().size)
    }
}
