package dev.akasha.provider.openai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class OpenAiConfigTest {
    @Test
    fun `preserves v1 path with and without trailing slash`() {
        val withSlash = OpenAiConfig("a", "https://example.com/v1/", "key")
        val withoutSlash = OpenAiConfig("b", "https://example.com/v1", "key")
        assertEquals("/v1/chat/completions", withSlash.endpoint("chat/completions").encodedPath)
        assertEquals("/v1/chat/completions", withoutSlash.endpoint("chat/completions").encodedPath)
        assertEquals("/v1/chat/completions", withoutSlash.endpoint("/v1/chat/completions").encodedPath)
    }
}
