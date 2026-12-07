package dev.akasha.engine.bidirectional

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LanPeerTransportTest {
    private val psk = "test-psk-0123456789abcdef0123456789abcdef"

    @Test
    fun `host and join exchange frames after the psk handshake`() = runBlocking {
        val host = LanPeerTransport.host(psk, 0)
        val hostOpen = launch { host.open() }
        withTimeout(5_000) { while (host.boundPort <= 0) delay(10) }
        val joiner = LanPeerTransport.join(psk, "127.0.0.1", host.boundPort)
        val joinerOpen = launch { joiner.open() }
        withTimeout(5_000) { joinerOpen.join(); hostOpen.join() }

        assertEquals(PeerLinkState.Connected, host.linkState.value)
        assertEquals(PeerLinkState.Connected, joiner.linkState.value)

        val hostRx = async { host.incoming.first() }
        joiner.send("hello-peer".encodeToByteArray())
        assertArrayEquals("hello-peer".toByteArray(), withTimeout(3_000) { hostRx.await() })

        val joinerRx = async { joiner.incoming.first() }
        host.send("from-host".encodeToByteArray())
        assertArrayEquals("from-host".toByteArray(), withTimeout(3_000) { joinerRx.await() })

        host.close()
        joiner.close()
    }

    @Test
    fun `wrong psk never reaches connected`() = runBlocking {
        val host = LanPeerTransport.host(psk, 0)
        val hostOpen = launch { runCatching { host.open() } }
        withTimeout(5_000) { while (host.boundPort <= 0) delay(10) }

        val joiner = LanPeerTransport.join("wrong-psk-value", "127.0.0.1", host.boundPort)
        val result = runCatching { withTimeout(6_000) { joiner.open() } }
        assertTrue(result.isFailure, "unauthenticated join must not succeed")
        assertTrue(host.linkState.value != PeerLinkState.Connected)

        host.close()
        joiner.close()
        hostOpen.cancel()
    }

    @Test
    fun `second peer is rejected while one is connected`() = runBlocking {
        val host = LanPeerTransport.host(psk, 0)
        val hostOpen = launch { host.open() }
        withTimeout(5_000) { while (host.boundPort <= 0) delay(10) }
        val joiner = LanPeerTransport.join(psk, "127.0.0.1", host.boundPort)
        withTimeout(5_000) { joiner.open(); hostOpen.join() }

        val third = LanPeerTransport.join(psk, "127.0.0.1", host.boundPort)
        val result = runCatching { withTimeout(6_000) { third.open() } }
        assertTrue(result.isFailure, "single-peer session must reject the third device")

        host.close()
        joiner.close()
        third.close()
    }
}
