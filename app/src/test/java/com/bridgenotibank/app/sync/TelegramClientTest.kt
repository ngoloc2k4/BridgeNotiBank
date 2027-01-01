package com.bridgenotibank.app.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class TelegramClientTest {

    // Đợt 16: message_thread_id phải là số nguyên dương (Bot API
    // Integer), không gửi dạng String nữa.
    @Test
    fun testParseThreadId() {
        assertEquals(123L, TelegramClient.parseThreadId("123"))
        assertEquals(123L, TelegramClient.parseThreadId(" 123 "))
        assertNull(TelegramClient.parseThreadId(null))
        assertNull(TelegramClient.parseThreadId(""))
        assertNull(TelegramClient.parseThreadId("abc"))
        assertNull(TelegramClient.parseThreadId("12a"))
        assertNull(TelegramClient.parseThreadId("0"))
        assertNull(TelegramClient.parseThreadId("-5"))
    }

    @Test
    fun testInvalidTopicFailsBeforeNetwork() {
        val result = TelegramClient.sendMessage(
            botToken = "token",
            targetChatId = "-100123",
            topicId = "khong-phai-so",
            text = "test"
        )
        assertFalse(result.isSuccess)
        assertEquals(400, result.httpCode)
    }
}
