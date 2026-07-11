package dev.akasha.core.common

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SafeLogTest {
    @Test
    fun `sanitizes all protected structured fields`() {
        val output = SafeLogTree(false).sanitize(
            "apiKey=secret Authorization: Bearer token text=private unrelated=visible",
        )
        assertFalse(output.contains("secret"))
        assertFalse(output.contains("token"))
        assertFalse(output.contains("private"))
        assertTrue(output.contains("unrelated=visible"))
    }
}
