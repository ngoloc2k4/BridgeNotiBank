package com.bridgenotibank.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class AppUpdateVerifierTest {

    // ------------------------------------------------------------------
    // apkName: chỉ basename .apk an toàn.
    // ------------------------------------------------------------------

    @Test
    fun `valid apk names accepted`() {
        assertEquals(
            "bridgenotibank-phase0-release.apk",
            AppUpdateVerifier.validApkName("bridgenotibank-phase0-release.apk")
        )
        assertEquals("App_1.2.apk", AppUpdateVerifier.validApkName("App_1.2.apk"))
    }

    @Test
    fun `traversal and unsafe apk names rejected`() {
        val bad = listOf(
            "../evil.apk",
            "..\\evil.apk",
            "a/b.apk",
            "/abs/path.apk",
            "a..apk",
            "app.apk?x=1",
            "app.apk#frag",
            "app name.apk",
            " app.apk ",
            ".hidden.apk",
            "app.APK",
            "app.apk.exe",
            "app",
            "",
            "   "
        )
        for (name in bad) {
            assertNull("phải chặn: $name", AppUpdateVerifier.validApkName(name))
        }
        assertNull(AppUpdateVerifier.validApkName(null))
    }

    // ------------------------------------------------------------------
    // Parse .sha256.
    // ------------------------------------------------------------------

    @Test
    fun `sha256 file parsed in sha256sum format and bare hash`() {
        val hash = "a".repeat(64)
        assertEquals(
            hash,
            AppUpdateVerifier.parseSha256File("$hash  bridgenotibank-phase0-release.apk\n")
        )
        assertEquals(hash, AppUpdateVerifier.parseSha256File(hash))
        // Hex chữ hoa được chuẩn hóa về chữ thường.
        assertEquals(hash, AppUpdateVerifier.parseSha256File("A".repeat(64)))
        // Dòng trống đầu bị bỏ qua.
        assertEquals(hash, AppUpdateVerifier.parseSha256File("\n  $hash  app.apk\n"))
    }

    @Test
    fun `malformed sha256 file rejected`() {
        assertNull(AppUpdateVerifier.parseSha256File(null))
        assertNull(AppUpdateVerifier.parseSha256File(""))
        assertNull(AppUpdateVerifier.parseSha256File("   \n"))
        assertNull(AppUpdateVerifier.parseSha256File("abc123  app.apk"))
        assertNull(AppUpdateVerifier.parseSha256File("g".repeat(64) + "  app.apk"))
        assertNull(AppUpdateVerifier.parseSha256File("a".repeat(63) + "  app.apk"))
        assertNull(AppUpdateVerifier.parseSha256File("a".repeat(65) + "  app.apk"))
        assertNull(AppUpdateVerifier.parseSha256File("not-a-hash"))
    }

    // ------------------------------------------------------------------
    // Tính + so hash.
    // ------------------------------------------------------------------

    @Test
    fun `sha256 of known content`() {
        // SHA-256("abc") đã biết.
        val expected =
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertEquals(expected, AppUpdateVerifier.sha256Hex("abc".toByteArray()))
        assertEquals(
            expected,
            AppUpdateVerifier.sha256Hex(ByteArrayInputStream("abc".toByteArray()))
        )
    }

    @Test
    fun `hash match and mismatch`() {
        val hash = AppUpdateVerifier.sha256Hex("abc".toByteArray())
        assertTrue(AppUpdateVerifier.hashesMatch(hash, hash))
        assertTrue(AppUpdateVerifier.hashesMatch(hash.uppercase(), hash))
        val other = AppUpdateVerifier.sha256Hex("abd".toByteArray())
        assertFalse(AppUpdateVerifier.hashesMatch(hash, other))
        assertFalse(AppUpdateVerifier.hashesMatch(null, hash))
        assertFalse(AppUpdateVerifier.hashesMatch(hash, null))
        assertFalse(AppUpdateVerifier.hashesMatch("xyz", "xyz"))
    }

    // ------------------------------------------------------------------
    // Quyết định archive.
    // ------------------------------------------------------------------

    private fun decide(
        pkg: String? = "com.bridgenotibank.app",
        archiveCode: Long? = 182L,
        installed: Long = 181L,
        remote: Long? = 182L
    ) = AppUpdateVerifier.decideArchive(
        archivePackageName = pkg,
        archiveVersionCode = archiveCode,
        expectedPackageName = "com.bridgenotibank.app",
        installedVersionCode = installed,
        remoteVersionCode = remote
    )

    @Test
    fun `archive accepted when package and newer version match`() {
        assertTrue(decide() is AppUpdateVerifier.ArchiveDecision.Accept)
        // Không biết remoteCode thì chỉ cần mới hơn bản đang cài.
        assertTrue(decide(remote = null) is AppUpdateVerifier.ArchiveDecision.Accept)
        assertTrue(decide(remote = 0L) is AppUpdateVerifier.ArchiveDecision.Accept)
    }

    @Test
    fun `archive rejected on wrong package unparseable or not newer`() {
        assertTrue(
            decide(pkg = "com.evil.app") is AppUpdateVerifier.ArchiveDecision.Reject
        )
        assertTrue(decide(pkg = null) is AppUpdateVerifier.ArchiveDecision.Reject)
        assertTrue(decide(pkg = " ") is AppUpdateVerifier.ArchiveDecision.Reject)
        assertTrue(
            decide(archiveCode = null) is AppUpdateVerifier.ArchiveDecision.Reject
        )
        // Bằng hoặc cũ hơn bản đang cài: không cài đè lùi.
        assertTrue(
            decide(archiveCode = 181L, remote = 181L)
                is AppUpdateVerifier.ArchiveDecision.Reject
        )
        assertTrue(
            decide(archiveCode = 180L, remote = 180L)
                is AppUpdateVerifier.ArchiveDecision.Reject
        )
        // Mới hơn bản đang cài nhưng không khớp version.json: chặn.
        assertTrue(
            decide(archiveCode = 183L, remote = 182L)
                is AppUpdateVerifier.ArchiveDecision.Reject
        )
    }

    // Đợt 16: trần kích thước tải cập nhật.
    @Test
    fun testCopyCapped() {
        val out = java.io.ByteArrayOutputStream()
        val copied = AppUpdateVerifier.copyCapped(
            java.io.ByteArrayInputStream(ByteArray(1000) { 1 }), out, 1000L
        )
        assertEquals(1000L, copied)
        assertEquals(1000, out.size())

        var threw = false
        try {
            AppUpdateVerifier.copyCapped(
                java.io.ByteArrayInputStream(ByteArray(1001) { 1 }),
                java.io.ByteArrayOutputStream(), 1000L
            )
        } catch (e: IllegalStateException) {
            threw = true
        }
        assertTrue("vượt trần phải ném lỗi", threw)

        assertEquals(
            "abc",
            AppUpdateVerifier.readTextCapped(
                java.io.ByteArrayInputStream("abc".toByteArray()), 8
            )
        )
    }

    // ------------------------------------------------------------------
    // Đợt 20: file đích duy nhất + dọn file tải cũ.
    // ------------------------------------------------------------------

    @Test
    fun `update apk file name unique per version and time`() {
        assertEquals(
            "bridgenotibank-update-114-1700000000000.apk",
            AppUpdateVerifier.updateApkFileName(114, 1700000000000L)
        )
        assertTrue(
            AppUpdateVerifier.updateApkFileName(114, 1L) !=
                AppUpdateVerifier.updateApkFileName(114, 2L)
        )
        // Tên sinh ra phải qua được chính validate tên APK.
        assertEquals(
            AppUpdateVerifier.updateApkFileName(114, 1L),
            AppUpdateVerifier.validApkName(AppUpdateVerifier.updateApkFileName(114, 1L))
        )
    }

    @Test
    fun `stale update file only after one hour and only own files`() {
        val now = 1700000000000L
        assertTrue(
            AppUpdateVerifier.isStaleUpdateFile(
                "bridgenotibank-update.apk", now - AppUpdateVerifier.STALE_UPDATE_FILE_MS, now
            )
        )
        assertFalse(
            AppUpdateVerifier.isStaleUpdateFile(
                "bridgenotibank-update-114-1.apk", now - 60_000L, now
            )
        )
        assertFalse(
            AppUpdateVerifier.isStaleUpdateFile("other.apk", now - 10L * 60 * 60 * 1000, now)
        )
        assertFalse(
            AppUpdateVerifier.isStaleUpdateFile("bridgenotibank-update.apk", 0L, now)
        )
    }
}
