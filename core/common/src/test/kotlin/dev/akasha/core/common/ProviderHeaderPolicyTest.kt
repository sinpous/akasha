package dev.akasha.core.common

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ProviderHeaderPolicyTest {
    @Test
    fun `accepts trimmed vendor headers and ignores blank names`() {
        assertNull(
            ProviderHeaderPolicy.validate(
                listOf(
                    " X-Tenant " to " tenant-a ",
                    "HTTP-Referer" to "https://example.com",
                    " " to "ignored",
                ),
            ),
        )
    }

    @Test
    fun `authorization is reserved case insensitively`() {
        assertEquals(
            ProviderHeaderError.RESERVED_AUTHORIZATION,
            ProviderHeaderPolicy.validate(mapOf(" authorization " to "Bearer shadow")),
        )
    }

    @Test
    fun `duplicate names are rejected case insensitively`() {
        assertEquals(
            ProviderHeaderError.DUPLICATE_NAME,
            ProviderHeaderPolicy.validate(listOf("X-Tenant" to "a", "x-tenant" to "b")),
        )
    }

    @Test
    fun `invalid characters and excessive values are rejected`() {
        assertEquals(
            ProviderHeaderError.MALFORMED,
            ProviderHeaderPolicy.validate(mapOf("Bad Header" to "value")),
        )
        assertEquals(
            ProviderHeaderError.MALFORMED,
            ProviderHeaderPolicy.validate(mapOf("X-Test" to "first\nsecond")),
        )
        assertEquals(
            ProviderHeaderError.MALFORMED,
            ProviderHeaderPolicy.validate(mapOf("X-Test" to "value\n")),
        )
        assertEquals(
            ProviderHeaderError.MALFORMED,
            ProviderHeaderPolicy.validate(mapOf("X-Test" to "x".repeat(8 * 1024 + 1))),
        )
    }
}
