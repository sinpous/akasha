package dev.akasha.core.common

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NetworkEndpointPolicyTest {
    @Test
    fun `realtime websocket requires encryption on public hosts`() {
        assertTrue(NetworkEndpointPolicy.isValidRealtimeWebSocketUrl("wss://api.example.com/v1/realtime"))
        assertFalse(NetworkEndpointPolicy.isValidRealtimeWebSocketUrl("ws://api.example.com/v1/realtime"))
        assertFalse(NetworkEndpointPolicy.isValidRealtimeWebSocketUrl("https://api.example.com/v1/realtime"))
    }

    @Test
    fun `local private and explicitly allowed hosts may use cleartext websocket`() {
        listOf(
            "ws://localhost:11434/realtime",
            "ws://127.0.0.1:11434/realtime",
            "ws://10.0.0.2/realtime",
            "ws://172.16.0.2/realtime",
            "ws://192.168.1.2/realtime",
            "ws://[fd00::1]/realtime",
        ).forEach { assertTrue(NetworkEndpointPolicy.isValidRealtimeWebSocketUrl(it), it) }
        assertTrue(
            NetworkEndpointPolicy.isValidRealtimeWebSocketUrl(
                "ws://test-gateway.example/realtime",
                setOf("test-gateway.example"),
            ),
        )
    }

    @Test
    fun `domain names that resemble private addresses remain public`() {
        listOf(
            "ws://10.0.0.1.example/realtime",
            "ws://fd.example/realtime",
            "ws://fe80.example/realtime",
        ).forEach { assertFalse(NetworkEndpointPolicy.isValidRealtimeWebSocketUrl(it), it) }
    }

    @Test
    fun `realtime websocket rejects embedded credentials fragments and malformed values`() {
        listOf(
            "wss://user:secret@example.com/realtime",
            "wss://example.com/realtime#token",
            "wss://",
            "not-a-url",
        ).forEach { assertFalse(NetworkEndpointPolicy.isValidRealtimeWebSocketUrl(it), it) }
    }
}
