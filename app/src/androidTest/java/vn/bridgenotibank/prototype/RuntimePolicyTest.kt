package vn.bridgenotibank.prototype
import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.content.pm.PackageManager
import android.content.ComponentName
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.*
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RuntimePolicyTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as BridgeApp
    private fun at(day: String) = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone("Asia/Ho_Chi_Minh") }.parse(day)!!.time
    @Test fun receiptsSurviveRestartButExpireAtVnMidnightWithoutPayload() {
        val context = object : ContextWrapper(app) {
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase = app.openOrCreateDatabase("test-$name", mode, factory)
            override fun deleteDatabase(name: String) = app.deleteDatabase("test-$name")
        }
        context.deleteDatabase("daily-receipts.db")
        val before = at("2026-11-25 23:59:59"); val after = before + 1000
        val first = DailyReceipts(context)
        assertEquals(DailyReceipts.State.NEW, first.reserve("receipt-12345", before)); assertEquals(DailyReceipts.State.PENDING, first.reserve("receipt-12345", before))
        val restarted = DailyReceipts(context); assertEquals(1, restarted.count(before))
        assertEquals(DailyReceipts.State.PENDING, restarted.reserve("receipt-12345", before))
        restarted.markAcknowledged("receipt-12345", before)
        assertEquals(DailyReceipts.State.ACKNOWLEDGED, first.reserve("receipt-12345", before)); restarted.close()
        assertEquals(0, first.count(after)); assertEquals(DailyReceipts.State.NEW, first.reserve("receipt-12345", after))
        val db = context.openOrCreateDatabase("daily-receipts.db", Context.MODE_PRIVATE, null)
        val columns = db.rawQuery("PRAGMA table_info(receipts)", null).use { c -> val result = mutableListOf<String>(); while(c.moveToNext()) result.add(c.getString(1)); result }
        assertEquals(listOf("event_id", "acknowledged"), columns); db.close(); first.close()
    }
    @Test fun outboxIsIdempotentAndNewDayDeletesEvenUnsentPayloads() {
        var clock = at("2026-11-25 23:59:59"); val filename = "test-daily-outbox.db"; app.deleteDatabase(filename)
        val outbox = DailyOutbox(app, { clock }, filename)
        val event = BridgeEvent(UUID.randomUUID().toString(), "Demo bank", 150000, "VND", 0, "credit", clock)
        assertTrue(outbox.reserve(event, "source-one"))
        assertFalse(outbox.reserve(event.copy(eventId = UUID.randomUUID().toString()), "source-one"))
        assertTrue(outbox.reserve(event.copy(eventId = UUID.randomUUID().toString()), "source-two"))
        assertEquals(2, outbox.pending().size)
        clock += 1000; assertEquals(0, outbox.pending().size); assertEquals(0 to 0, outbox.counts())
        outbox.close(); app.deleteDatabase(filename)
    }
    @Test fun vaultDoesNotWritePlainCredentialsAndPersistsAcrossInstances() {
        val secret = UUID.randomUUID().toString(); val vault = SecretVault(app)
        vault.put("test-secret", secret); assertEquals(secret, SecretVault(app).get("test-secret"))
        assertFalse(app.getSharedPreferences("encrypted-configuration", Context.MODE_PRIVATE).getString("test-secret", "")!!.contains(secret))
    }
    @Test fun sixModeChangesDisableListenerAndInvalidateCallbacks() {
        val original = app.modes.mode()
        try {
            for (from in Mode.entries) for (to in Mode.entries) if (from != to) {
                instrumentation.runOnMainSync { app.modes.switch(from) }
                val epoch = app.modes.epoch()
                instrumentation.runOnMainSync { app.modes.switch(to) }
                assertFalse(app.modes.active(epoch)); assertTrue(app.modes.active(app.modes.epoch()))
                val state = app.packageManager.getComponentEnabledSetting(ComponentName(app, BankListener::class.java))
                assertEquals(if (to == Mode.SEND) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, state)
            }
        } finally { instrumentation.runOnMainSync { app.modes.switch(original) } }
    }
}
