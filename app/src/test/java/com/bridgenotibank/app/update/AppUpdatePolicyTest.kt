package com.bridgenotibank.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Đợt 19: policy kiểm tra cập nhật thuần, không mạng. */
class AppUpdatePolicyTest {

    private fun remote(code: Int, apk: String = "bridgenotibank-phase0-release.apk") =
        AppUpdatePolicy.RemoteUpdate(code, "1.0.$code-abcdef0", apk)

    @Test
    fun compare_newerEqualOlder() {
        assertEquals(
            AppUpdatePolicy.Comparison.NEWER,
            AppUpdatePolicy.compare(remote(210), installedVersionCode = 209)
        )
        assertEquals(
            AppUpdatePolicy.Comparison.UP_TO_DATE,
            AppUpdatePolicy.compare(remote(209), installedVersionCode = 209)
        )
        assertEquals(
            AppUpdatePolicy.Comparison.REMOTE_OLDER,
            AppUpdatePolicy.compare(remote(208), installedVersionCode = 209)
        )
    }

    @Test
    fun compare_brokenDataIsInvalidNotUpToDate() {
        assertEquals(
            AppUpdatePolicy.Comparison.INVALID,
            AppUpdatePolicy.compare(null, installedVersionCode = 209)
        )
        assertEquals(
            AppUpdatePolicy.Comparison.INVALID,
            AppUpdatePolicy.compare(remote(0), installedVersionCode = 209)
        )
        assertEquals(
            AppUpdatePolicy.Comparison.INVALID,
            AppUpdatePolicy.compare(remote(-1), installedVersionCode = 209)
        )
        assertEquals(
            AppUpdatePolicy.Comparison.INVALID,
            AppUpdatePolicy.compare(
                remote(210, apk = "../evil.apk"), installedVersionCode = 209
            )
        )
        assertEquals(
            AppUpdatePolicy.Comparison.INVALID,
            AppUpdatePolicy.compare(
                remote(210, apk = "app.zip"), installedVersionCode = 209
            )
        )
    }

    @Test
    fun shouldAutoCheck_switchBusyAndInterval() {
        val now = 100_000_000_000L
        val interval = AppUpdatePolicy.AUTO_CHECK_MIN_INTERVAL_MS
        // Chưa từng kiểm tra + bật + không bận: kiểm tra.
        assertTrue(
            AppUpdatePolicy.shouldAutoCheck(
                enabled = true, lastCheckMs = 0L, nowMs = now, updateBusy = false
            )
        )
        // Tắt công tắc: không bao giờ tự kiểm tra.
        assertFalse(
            AppUpdatePolicy.shouldAutoCheck(
                enabled = false, lastCheckMs = 0L, nowMs = now, updateBusy = false
            )
        )
        // Đang tải/cài: không chạy chồng.
        assertFalse(
            AppUpdatePolicy.shouldAutoCheck(
                enabled = true, lastCheckMs = 0L, nowMs = now, updateBusy = true
            )
        )
        // Chưa qua giãn cách tối thiểu (mở/đóng app liên tục): không dồn dập.
        assertFalse(
            AppUpdatePolicy.shouldAutoCheck(
                enabled = true,
                lastCheckMs = now - interval + 1,
                nowMs = now,
                updateBusy = false
            )
        )
        // Đúng mốc giãn cách: kiểm tra.
        assertTrue(
            AppUpdatePolicy.shouldAutoCheck(
                enabled = true,
                lastCheckMs = now - interval,
                nowMs = now,
                updateBusy = false
            )
        )
        // Đồng hồ lùi về trước lần kiểm tra cuối: không kiểm tra dồn.
        assertFalse(
            AppUpdatePolicy.shouldAutoCheck(
                enabled = true,
                lastCheckMs = now + interval,
                nowMs = now,
                updateBusy = false
            )
        )
    }

    @Test
    fun shouldNotify_oncePerVersion() {
        // Bản mới, chưa nhắc: nhắc.
        assertTrue(AppUpdatePolicy.shouldNotify(210, 209, lastNotifiedVersionCode = 0))
        // Đã nhắc đúng bản này: không nhắc lại.
        assertFalse(AppUpdatePolicy.shouldNotify(210, 209, lastNotifiedVersionCode = 210))
        // Bản mới hơn nữa: nhắc lại.
        assertTrue(AppUpdatePolicy.shouldNotify(211, 209, lastNotifiedVersionCode = 210))
        // Không mới hơn bản đang cài: không nhắc.
        assertFalse(AppUpdatePolicy.shouldNotify(209, 209, lastNotifiedVersionCode = 0))
        assertFalse(AppUpdatePolicy.shouldNotify(208, 209, lastNotifiedVersionCode = 0))
        // Đã cài bản mới rồi (installed bắt kịp): không nhắc nữa.
        assertFalse(AppUpdatePolicy.shouldNotify(210, 210, lastNotifiedVersionCode = 0))
    }

    @Test
    fun commitFromVersionName() {
        assertEquals("98d3b10", AppUpdatePolicy.commitFromVersionName("1.0.108-98d3b10"))
        assertNull(AppUpdatePolicy.commitFromVersionName("1.0.108"))
        assertNull(AppUpdatePolicy.commitFromVersionName("1.0.108-dev"))
        assertNull(AppUpdatePolicy.commitFromVersionName(null))
        assertNull(AppUpdatePolicy.commitFromVersionName(""))
    }

    @Test
    fun formatBytes() {
        assertNull(AppUpdatePolicy.formatBytes(null))
        assertNull(AppUpdatePolicy.formatBytes(0L))
        assertEquals("512 B", AppUpdatePolicy.formatBytes(512L))
        assertEquals("691 KB", AppUpdatePolicy.formatBytes(691_107L))
        assertEquals("3,4 MB", AppUpdatePolicy.formatBytes(3_419_924L))
        assertEquals("50 MB", AppUpdatePolicy.formatBytes(50L * 1024 * 1024))
    }
}
