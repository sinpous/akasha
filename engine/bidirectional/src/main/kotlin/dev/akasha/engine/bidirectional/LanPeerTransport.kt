package dev.akasha.engine.bidirectional

import java.io.IOException
import java.net.InetSocketAddress
import java.net.URI
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.java_websocket.WebSocket
import org.java_websocket.client.WebSocketClient
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.handshake.ServerHandshake
import org.java_websocket.server.WebSocketServer

/**
 * LAN/Tailscale [PeerTransport] over WebSocket (ADR-0006). One device hosts,
 * the other joins with the address + PSK from the pairing QR. Authentication
 * happens at the transport layer before any business frame: the client sends
 * `akasha-auth <psk>` and the server replies `akasha-ok` or closes with a
 * policy violation, so a wrong key never reaches the controller. Cleartext
 * `ws://` is intentional on a private network guarded by the 256-bit PSK.
 */
class LanPeerTransport private constructor(
    private val psk: String,
    listenPort: Int?,
    remoteUrl: String?,
) : PeerTransport {

    init {
        require(psk.isNotBlank()) { "psk must not be blank" }
        require((listenPort == null) != (remoteUrl == null)) { "exactly one role required" }
    }

    private val incomingChannel = Channel<ByteArray>(Channel.UNLIMITED)
    override val incoming = incomingChannel.receiveAsFlow()

    private val state = MutableStateFlow(PeerLinkState.Idle)
    override val linkState = state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val outbound = Channel<ByteArray>(Channel.UNLIMITED)
    private val ready = CompletableDeferred<Unit>()

    @Volatile
    private var peer: WebSocket? = null

    @Volatile
    private var authenticated = false

    /**
     * Actual bound port for the host role once the listener has bound an
     * ephemeral port (0 until then; -1 for joiners). Java-WebSocket writes the
     * real port back into its address after bind, so read it live.
     */
    val boundPort: Int
        get() = server?.port ?: -1

    private val server: WebSocketServer? = listenPort?.let(::createServer)
    private val client: WebSocketClient? = remoteUrl?.let(::createClient)

    companion object {
        const val AUTH_PREFIX = "akasha-auth"
        const val AUTH_OK = "akasha-ok"
        private const val OPEN_TIMEOUT_MS = 30_000L

        /** Host role: listens on [port] (0 = ephemeral, read back via [boundPort]). */
        fun host(psk: String, port: Int): LanPeerTransport = LanPeerTransport(psk, port, null)

        /** Join role: connects to `ws://host:port`. */
        fun join(psk: String, host: String, port: Int): LanPeerTransport =
            LanPeerTransport(psk, null, "ws://$host:$port/")
    }

    override suspend fun send(frame: ByteArray) {
        outbound.send(frame)
    }

    /**
     * Starts the listener or the connection and suspends until the peer has
     * completed the PSK handshake.
     */
    override suspend fun open() {
        // Idempotent: the runtime opens first to publish the QR, and
        // BidirectionalController.run() calls open() again on the same pipe.
        if (state.value == PeerLinkState.Connected) return
        state.value = PeerLinkState.Connecting
        scope.launch { pumpOutbound() }
        if (server != null) {
            server.start()
        } else {
            withContext(Dispatchers.IO) { client!!.connect() }
        }
        withTimeout(OPEN_TIMEOUT_MS) { ready.await() }
        state.value = PeerLinkState.Connected
    }

    override suspend fun close() {
        state.value = PeerLinkState.Lost
        scope.cancel()
        withContext(Dispatchers.IO) { server?.stop(100) }
        client?.close(1000, "done")
        incomingChannel.close()
    }

    private fun createServer(port: Int): WebSocketServer = object : WebSocketServer(InetSocketAddress(port)) {
        override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
            if (peer != null) {
                conn.close(4001, "busy")
                return
            }
            peer = conn
        }

        override fun onMessage(conn: WebSocket, message: String) {
            if (!authenticated) {
                val presented = message.removePrefix("$AUTH_PREFIX ").ifEmpty { message }
                if (message.startsWith("$AUTH_PREFIX ") &&
                    MessageDigest.isEqual(presented.encodeToByteArray(), psk.encodeToByteArray())
                ) {
                    authenticated = true
                    conn.send(AUTH_OK)
                    ready.complete(Unit)
                } else {
                    conn.close(4003, "auth")
                }
                return
            }
            if (conn === peer) incomingChannel.trySend(message.encodeToByteArray())
        }

        override fun onMessage(conn: WebSocket, buf: ByteBuffer) {
            if (conn === peer && authenticated) {
                val bytes = ByteArray(buf.remaining())
                buf.get(bytes)
                incomingChannel.trySend(bytes)
            }
        }

        override fun onClose(conn: WebSocket, code: Int, reason: String, remote: Boolean) {
            if (conn === peer) {
                peer = null
                authenticated = false
                if (!ready.isCompleted) ready.completeExceptionally(IOException("peer left before auth"))
                state.value = PeerLinkState.Lost
            }
        }

        override fun onError(conn: WebSocket?, ex: Exception) {
            if (!ready.isCompleted) ready.completeExceptionally(IOException(ex))
        }

        override fun onStart() {
            // Real port is available via [boundPort] once the selector writes it back.
        }
    }

    private fun createClient(url: String): WebSocketClient = object : WebSocketClient(URI(url)) {
        override fun onOpen(handshake: ServerHandshake) {
            send("$AUTH_PREFIX $psk")
        }

        override fun onMessage(message: String) {
            if (!authenticated && message == AUTH_OK) {
                authenticated = true
                ready.complete(Unit)
            } else if (authenticated) {
                incomingChannel.trySend(message.encodeToByteArray())
            }
        }

        override fun onMessage(buf: ByteBuffer) {
            if (!authenticated) return
            val bytes = ByteArray(buf.remaining())
            buf.get(bytes)
            incomingChannel.trySend(bytes)
        }

        override fun onClose(code: Int, reason: String, remote: Boolean) {
            if (!ready.isCompleted) ready.completeExceptionally(IOException("closed: $reason"))
            state.value = PeerLinkState.Lost
        }

        override fun onError(ex: Exception) {
            if (!ready.isCompleted) ready.completeExceptionally(IOException(ex))
        }
    }

    private suspend fun pumpOutbound() {
        for (bytes in outbound) {
            while (!sendReady()) {
                if (state.value == PeerLinkState.Lost) break
                delay(10)
            }
            if (server != null) peer?.send(bytes) else client?.send(bytes)
        }
    }

    private fun sendReady(): Boolean = authenticated &&
        (if (server != null) peer != null else client?.isOpen == true)
}
