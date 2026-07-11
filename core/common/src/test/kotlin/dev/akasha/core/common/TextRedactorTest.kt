package dev.akasha.core.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TextRedactorTest {
    private val redactor = TextRedactor()

    @Test
    fun `redacts supported personal identifiers`() {
        val input = "手机 13812345678 邮箱 alice@example.com 身份证 11010519900101123X " +
            "银行卡 6222 0202 0123 4567 890 订单号 ABCD-123456"
        val output = redactor.redact(input)
        assertTrue(output.contains("[PHONE]"))
        assertTrue(output.contains("[EMAIL]"))
        assertTrue(output.contains("[ID]"))
        assertTrue(output.contains("[BANK_CARD]"))
        assertTrue(output.contains("[ORDER_ID]"))
        assertFalse(output.contains("13812345678"))
    }

    @Test
    fun `likely name redaction is opt in`() {
        assertEquals("联系人张三", redactor.redact("联系人张三"))
        assertEquals("联系人[NAME]", TextRedactor(RedactionOptions(true)).redact("联系人张三"))
    }

    @Test
    fun `redaction is idempotent`() {
        val once = redactor.redact("alice@example.com 13812345678")
        assertEquals(once, redactor.redact(once))
    }
}
