package com.bridgenotibank.app.storage

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.bridgenotibank.app.mode.AppMode
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests cho BridgeDatabaseHelper dùng Robolectric để chạy SQLite trên JVM.
 * Ticket 07 – Local SQLite Schema v1.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BridgeDatabaseHelperTest {

    private lateinit var db: BridgeDatabaseHelper

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = BridgeDatabaseHelper(context)
        db.writableDatabase // trigger onCreate
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `schema version phải là 1`() {
        assertEquals(1, BridgeSchemaMigrations.CURRENT_VERSION)
        assertEquals(1, db.readableDatabase.version)
    }

    @Test
    fun `tất cả tables phải tồn tại`() {
        val diagnostics = db.getSchemaDiagnostics()
        listOf("settings", "rules", "outbox", "inbox", "cursor", "device_auth", "allowed_packages", "quiet_hours_schedule", "raw_notifications", "custom_app_regex")
            .forEach { table ->
                assertTrue("Table '$table' phải tồn tại trong: $diagnostics", diagnostics.contains(table))
            }
    }

    @Test
    fun `getAllowedPackages trả empty set khi mới`() {
        val packages = db.getAllowedPackages()
        assertTrue("Danh sách package phải rỗng khi mới tạo DB", packages.isEmpty())
    }

    @Test
    fun `setPackageAllowed true rồi getAllowedPackages trả package đó`() {
        db.setPackageAllowed("com.example.bank", "Example Bank", true, nowMs = 1000L)
        val packages = db.getAllowedPackages()
        assertTrue("'com.example.bank' phải có trong allowed_packages", packages.contains("com.example.bank"))
    }

    @Test
    fun `setPackageAllowed false xóa package khỏi danh sách`() {
        db.setPackageAllowed("com.example.bank", "Example Bank", true, nowMs = 1000L)
        db.setPackageAllowed("com.example.bank", "Example Bank", false, nowMs = 2000L)
        val packages = db.getAllowedPackages()
        assertFalse("'com.example.bank' phải bị xóa khỏi allowed_packages", packages.contains("com.example.bank"))
    }

    @Test
    fun `setPackageAllowed nhiều packages không bị ghi đè lẫn nhau`() {
        db.setPackageAllowed("com.tpbank", "TPBank", true, 1000L)
        db.setPackageAllowed("com.vcb", "VCB", true, 1001L)
        db.setPackageAllowed("com.bidv", "BIDV", true, 1002L)
        val packages = db.getAllowedPackages()
        assertEquals(3, packages.size)
        assertTrue(packages.containsAll(listOf("com.tpbank", "com.vcb", "com.bidv")))
    }

    @Test
    fun `loadMode trả STOPPED khi DB rỗng`() {
        assertEquals(AppMode.STOPPED, db.loadMode())
    }

    @Test
    fun `saveMode và loadMode đọc lại đúng giá trị`() {
        AppMode.entries.forEach { mode ->
            db.saveMode(mode)
            assertEquals("loadMode phải trả '$mode'", mode, db.loadMode())
        }
    }

    @Test
    fun `getSetting trả defaultValue khi key chưa tồn tại`() {
        val result = db.getSetting("non_existent_key", "DEFAULT")
        assertEquals("DEFAULT", result)
    }

    @Test
    fun `putSetting và getSetting hoạt động đúng`() {
        db.putSetting("test_key", "hello_world")
        assertEquals("hello_world", db.getSetting("test_key"))
    }

    @Test
    fun `putSetting cùng key thực hiện REPLACE`() {
        db.putSetting("key1", "value1")
        db.putSetting("key1", "value2")
        assertEquals("value2", db.getSetting("key1"))
    }

    @Test
    fun `isTingTingEnabled trả false cho STOPPED bất kể setting`() {
        db.setTingTingEnabled(AppMode.STOPPED, true) // ignored nếu STOPPED
        assertFalse(db.isTingTingEnabled(AppMode.STOPPED))
    }

    @Test
    fun `setTingTingEnabled và isTingTingEnabled hoạt động cho RECEIVER`() {
        db.setTingTingEnabled(AppMode.RECEIVER, false)
        assertFalse(db.isTingTingEnabled(AppMode.RECEIVER))
        db.setTingTingEnabled(AppMode.RECEIVER, true)
        assertTrue(db.isTingTingEnabled(AppMode.RECEIVER))
    }

    @Test
    fun `isUseAlarmAudio mặc định false`() {
        assertFalse(db.isUseAlarmAudio())
    }

    @Test
    fun `setUseAlarmAudio và isUseAlarmAudio hoạt động`() {
        db.setUseAlarmAudio(true)
        assertTrue(db.isUseAlarmAudio())
        db.setUseAlarmAudio(false)
        assertFalse(db.isUseAlarmAudio())
    }

    @Test
    fun `getSchemaDiagnostics chứa version và tên tables`() {
        val diag = db.getSchemaDiagnostics()
        assertTrue("Diagnostics phải chứa 'DB v1'", diag.contains("DB v1"))
        assertTrue("Diagnostics phải chứa 'settings'", diag.contains("settings"))
        assertTrue("Diagnostics phải chứa 'outbox'", diag.contains("outbox"))
    }

    @Test
    fun `insertRawNotification và getRawNotifications hoạt động đúng`() {
        db.insertRawNotification(
            packageName = "com.example.bank",
            bankLabel = "Example Bank",
            title = "Title 1",
            text = "Content 1 - SD 50,000VND",
            bigText = "",
            postTime = 1000L
        )
        db.insertRawNotification(
            packageName = "com.example.bank",
            bankLabel = "Example Bank",
            title = "Title 2",
            text = "Content 2 - SD 100,000VND",
            bigText = "",
            postTime = 2000L
        )
        db.insertRawNotification(
            packageName = "com.other.bank",
            bankLabel = "Other Bank",
            title = "Title 3",
            text = "Content 3",
            bigText = "",
            postTime = 3000L
        )

        val bankNotifs = db.getRawNotifications("com.example.bank", limit = 10)
        assertEquals(2, bankNotifs.size)
        assertEquals("Content 2 - SD 100,000VND", bankNotifs[0].text)
        assertEquals("Content 1 - SD 50,000VND", bankNotifs[1].text)

        val allNotifs = db.getRawNotifications(packageName = null, limit = 10)
        assertEquals(3, allNotifs.size)
    }

    @Test
    fun `custom regex CRUD hoạt động đúng`() {
        assertNull(db.getCustomRegex("com.example.bank"))

        val config = CustomAppRegexConfig(
            packageName = "com.example.bank",
            amountRegex = "\\+([0-9,]+)d",
            memoRegex = "ND: (.*)",
            txIdRegex = "GD: ([A-Z0-9]+)",
            updatedAt = 5000L
        )
        db.saveCustomRegex(config)

        val loaded = db.getCustomRegex("com.example.bank")
        assertNotNull(loaded)
        assertEquals("\\+([0-9,]+)d", loaded?.amountRegex)
        assertEquals("ND: (.*)", loaded?.memoRegex)
        assertEquals("GD: ([A-Z0-9]+)", loaded?.txIdRegex)

        db.deleteCustomRegex("com.example.bank")
        assertNull(db.getCustomRegex("com.example.bank"))
    }

    @Test
    fun `prune raw notifications older than 7 days only`() {
        db.pruneRawNotificationsOlderThan(Long.MAX_VALUE)
        val now = 10L * 24 * 60 * 60 * 1000
        val cutoff = now - 7L * 24 * 60 * 60 * 1000
        db.insertRawNotification("com.bank", "Bank", "cu", "text cu", "", postTime = cutoff - 1)
        db.insertRawNotification("com.bank", "Bank", "moi", "text moi", "", postTime = cutoff + 1)
        assertEquals(1, db.pruneRawNotificationsOlderThan(cutoff))
        val remaining = db.getRawNotifications("com.bank", 10)
        assertEquals(1, remaining.size)
        assertEquals("moi", remaining[0].title)
    }

    @Test
    fun `paired devices registry upsert revoke and needs repair`() {
        db.clearPairedDevices()
        db.upsertPairedDevice("pos-1", "POS 1", "nonce1", 1000L)
        db.upsertPairedDevice("pos-2", "POS 2", "nonce2", 2000L)
        assertEquals(2, db.getPairedDevices().size)
        assertTrue(db.getPairedDevices().none { it.needsRepair })

        // Xoay khóa: tất cả phải ghép lại.
        db.markAllPairedDevicesNeedRepair()
        assertTrue(db.getPairedDevices().all { it.needsRepair })

        // Thu hồi pos-1, pos-2 ghép lại xong thì hết cờ needs_repair.
        db.deletePairedDevice("pos-1")
        db.upsertPairedDevice("pos-2", "POS 2", "nonce3", 3000L)
        val remaining = db.getPairedDevices()
        assertEquals(1, remaining.size)
        assertEquals("pos-2", remaining[0].deviceId)
        assertFalse(remaining[0].needsRepair)
    }
}
