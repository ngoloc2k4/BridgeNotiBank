package com.bridgenotibank.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Đợt 25: khôi phục/dọn lượt cài cập nhật đã tải (logic thuần). */
class PendingInstallPolicyTest {

    private val now = 1_700_000_000_000L
    private val pending = PendingInstall(
        apkPath = "/cache/updates/update-227-1.apk",
        versionCode = 227,
        versionName = "1.0.127-abc",
        sha256 = "a".repeat(64),
        savedAtMs = now - 60_000L
    )

    @Test
    fun `valid pending restores after recreate`() {
        assertEquals(
            PendingInstallPolicy.Decision.RESTORE,
            PendingInstallPolicy.decide(pending, 226, true, now)
        )
    }

    @Test
    fun `no pending is none`() {
        assertEquals(
            PendingInstallPolicy.Decision.NONE,
            PendingInstallPolicy.decide(null, 226, false, now)
        )
    }

    @Test
    fun `already installed clears`() {
        assertEquals(
            PendingInstallPolicy.Decision.CLEAR_INSTALLED,
            PendingInstallPolicy.decide(pending, 227, true, now)
        )
        assertEquals(
            PendingInstallPolicy.Decision.CLEAR_INSTALLED,
            PendingInstallPolicy.decide(pending, 228, true, now)
        )
    }

    @Test
    fun `missing file clears`() {
        assertEquals(
            PendingInstallPolicy.Decision.CLEAR_FILE_MISSING,
            PendingInstallPolicy.decide(pending, 226, false, now)
        )
    }

    @Test
    fun `expired pending clears but clock going backwards does not`() {
        val old = pending.copy(savedAtMs = now - PendingInstallPolicy.MAX_AGE_MS - 1L)
        assertEquals(
            PendingInstallPolicy.Decision.CLEAR_EXPIRED,
            PendingInstallPolicy.decide(old, 226, true, now)
        )
        val future = pending.copy(savedAtMs = now + 3_600_000L)
        assertEquals(
            PendingInstallPolicy.Decision.RESTORE,
            PendingInstallPolicy.decide(future, 226, true, now)
        )
    }

    @Test
    fun `invalid pending clears`() {
        assertEquals(
            PendingInstallPolicy.Decision.CLEAR_INVALID,
            PendingInstallPolicy.decide(pending.copy(sha256 = ""), 226, true, now)
        )
        assertEquals(
            PendingInstallPolicy.Decision.CLEAR_INVALID,
            PendingInstallPolicy.decide(pending.copy(versionCode = 0), 226, true, now)
        )
    }

    @Test
    fun `pending file is exempt from stale cleanup`() {
        assertTrue(PendingInstallPolicy.isPendingFile(pending.apkPath, pending))
        assertFalse(PendingInstallPolicy.isPendingFile("/cache/updates/other.apk", pending))
        assertFalse(PendingInstallPolicy.isPendingFile(pending.apkPath, null))
    }
}
