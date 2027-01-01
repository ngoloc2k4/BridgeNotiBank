package com.bridgenotibank.app.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Đợt 17: http:// ntfy cảnh báo rõ, https/mặc định không cảnh báo. */
class NtfyServerUrlPolicyTest {

    @Test
    fun `http tran bi canh bao https thi khong`() {
        assertTrue(NtfyServerUrlPolicy.isInsecureHttp("http://192.168.1.10:8080"))
        assertTrue(NtfyServerUrlPolicy.isInsecureHttp("  HTTP://ntfy.local  "))
        assertFalse(NtfyServerUrlPolicy.isInsecureHttp("https://ntfy.sh"))
        assertFalse(NtfyServerUrlPolicy.isInsecureHttp(""))
        assertTrue(NtfyServerUrlPolicy.warningLine("http://ntfy.local").contains("http://"))
        assertEquals("", NtfyServerUrlPolicy.warningLine("https://ntfy.sh"))
    }
}
