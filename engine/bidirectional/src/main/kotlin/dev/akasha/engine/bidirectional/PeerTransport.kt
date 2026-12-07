package dev.akasha.engine.bidirectional

import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow

/** Link lifecycle of the peer channel (LAN/Tailscale socket in M1, in-memory in tests). */
enum class PeerLinkState { Idle, Connecting, Connected, Lost }

/**
 * Point-to-point byte frame pipe between paired devices. Implementations must
 * be safe to [send] from the controller coroutine and deliver [incoming] in
 * arrival order on a single collector.
 */
interface PeerTransport {
    val incoming: Flow<ByteArray>
    val linkState: StateFlow<PeerLinkState>
    suspend fun send(frame: ByteArray)
    suspend fun open()
    suspend fun close()
}

/** Test/offline transport: two endpoints wired by [pair]. */
class InMemoryPeerTransport private constructor(
    private val inbound: Channel<ByteArray>,
    private val peerRef: AtomicReference<InMemoryPeerTransport?>,
) : PeerTransport {

    private val state = MutableStateFlow(PeerLinkState.Idle)
    override val incoming: Flow<ByteArray> = inbound.receiveAsFlow()
    override val linkState: StateFlow<PeerLinkState> = state.asStateFlow()

    override suspend fun send(frame: ByteArray) {
        val peer = peerRef.get() ?: error("peer not attached")
        peer.inbound.send(frame)
    }

    override suspend fun open() {
        state.value = PeerLinkState.Connected
    }

    override suspend fun close() {
        state.value = PeerLinkState.Lost
        val peer = peerRef.getAndSet(null)
        if (peer != null) {
            peer.peerRef.getAndSet(null)
            peer.state.value = PeerLinkState.Lost
        }
    }

    fun attachPeer(peer: InMemoryPeerTransport) {
        peerRef.set(peer)
    }

    companion object {
        fun pair(): Pair<InMemoryPeerTransport, InMemoryPeerTransport> {
            val leftRef = AtomicReference<InMemoryPeerTransport?>()
            val rightRef = AtomicReference<InMemoryPeerTransport?>()
            val left = InMemoryPeerTransport(Channel(Channel.UNLIMITED), leftRef)
            val right = InMemoryPeerTransport(Channel(Channel.UNLIMITED), rightRef)
            leftRef.set(right)
            rightRef.set(left)
            return left to right
        }
    }
}
