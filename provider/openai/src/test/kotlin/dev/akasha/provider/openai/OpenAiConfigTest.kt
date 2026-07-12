package dev.akasha.provider.openai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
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

    @Test
    fun `preserves a version four provider root without duplicating its version`() {
        val config = OpenAiConfig("v4", "https://example.com/api/paas/v4/", "key")

        assertEquals("/api/paas/v4/chat/completions", config.endpoint("chat/completions").encodedPath)
        assertEquals("/api/paas/v4/chat/completions", config.endpoint("/v4/chat/completions").encodedPath)
    }

    @Test
    fun `realtime url accepts secure public and matching local cleartext websocket`() {
        OpenAiConfig(
            "secure",
            "https://example.com/v1",
            "key",
            realtimeWsUrl = "wss://example.com/v1/realtime",
        )
        OpenAiConfig(
            "local",
            "http://127.0.0.1:11434/v1",
            "",
            realtimeWsUrl = "ws://127.0.0.1:11434/realtime",
        )
        OpenAiConfig(
            "debug-allowlist",
            "https://api.example.com/v1",
            "key",
            realtimeWsUrl = "ws://realtime-gateway.example/realtime",
            allowedCleartextHosts = setOf("realtime-gateway.example"),
        )
    }

    @Test
    fun `realtime url rejects public cleartext websocket`() {
        assertThrows(IllegalArgumentException::class.java) {
            OpenAiConfig(
                "insecure",
                "https://example.com/v1",
                "key",
                realtimeWsUrl = "ws://example.com/realtime",
            )
        }
    }

    @Test
    fun `public cleartext base does not implicitly allow its websocket host`() {
        assertThrows(IllegalArgumentException::class.java) {
            OpenAiConfig(
                "insecure-base",
                "http://example.com/v1",
                "key",
                realtimeWsUrl = "ws://example.com/realtime",
            )
        }
    }

    @Test
    fun `extra headers reject authorization duplicates and malformed values`() {
        listOf(
            mapOf("Authorization" to "Bearer shadow"),
            mapOf("X-Tenant" to "a", "x-tenant" to "b"),
            mapOf("Bad Header" to "value"),
            mapOf("X-Test" to "first\nsecond"),
        ).forEach { headers ->
            assertThrows(IllegalArgumentException::class.java) {
                OpenAiConfig("headers", "https://example.com/v1", "key", extraHeaders = headers)
            }
        }
    }
}
