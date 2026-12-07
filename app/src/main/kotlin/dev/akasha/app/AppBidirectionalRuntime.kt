package dev.akasha.app

import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFormat as AndroidAudioFormat
import android.media.AudioTrack
import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.PcmChunk
import dev.akasha.core.model.ProviderError
import dev.akasha.core.model.ProviderKind
import dev.akasha.core.datastore.SettingsRepository
import dev.akasha.core.datastore.ProbeResult
import dev.akasha.engine.bidirectional.BidirectionalController
import dev.akasha.engine.bidirectional.BidirectionalUiState
import dev.akasha.engine.bidirectional.LanPeerTransport
import dev.akasha.engine.bidirectional.PeerTransport
import dev.akasha.engine.bidirectional.RemoteAudioSink
import dev.akasha.feature.pairing.PairingToken
import dev.akasha.feature.pairing.QrRenderer
import dev.akasha.provider.api.S2sOptions
import dev.akasha.provider.api.S2sProvider
import dev.akasha.provider.s2s.QwenS2sConfig
import dev.akasha.provider.s2s.QwenS2sProvider
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

enum class BidirectionalRuntimePhase { Idle, Hosting, Joining, InSession, Failed }

enum class BidirectionalError { NoConfig, InvalidToken, NoAddress, Link }

data class BidirectionalRuntimeState(
    val phase: BidirectionalRuntimePhase = BidirectionalRuntimePhase.Idle,
    val qrUri: String? = null,
    val qrBitmap: Bitmap? = null,
    val session: BidirectionalUiState? = null,
    val error: BidirectionalError? = null,
)

/** Streams the peer's translated voice into the local earphones. */
internal class VoiceRelayPlayer : RemoteAudioSink {
    @Volatile private var track: AudioTrack? = null

    override fun play(chunk: PcmChunk) {
        if (chunk.pcm.isEmpty()) return
        val local = ensureTrack(chunk.sampleRate)
        var offset = 0
        while (offset < chunk.pcm.size) {
            val written = local.write(chunk.pcm, offset, chunk.pcm.size - offset)
            if (written <= 0) break
            offset += written
        }
    }

    fun release() {
        track?.run { stop(); release() }
        track = null
    }

    private fun ensureTrack(sampleRate: Int): AudioTrack =
        track?.takeIf { it.sampleRate == sampleRate } ?: AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AndroidAudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AndroidAudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AndroidAudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(sampleRate * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            .also {
                track?.run { stop(); release() }
                track = it
                it.play()
            }
}

/**
 * Composition root for M1 bidirectional interpreting (development plan 11.2):
 * pairing token/QR on the host, LAN transport + Qwen S2S session on both
 * devices, half-duplex turn control. Only constructed lazily when the user
 * opens the pairing screen.
 */
internal class AppBidirectionalRuntime(
    private val settings: SettingsRepository,
    private val deviceId: String,
    private val allowedCleartextHosts: Set<String> = emptySet(),
    private val s2sFactory: (QwenS2sConfig) -> S2sProvider = { QwenS2sProvider(it) },
    private val sinkFactory: () -> RemoteAudioSink = { VoiceRelayPlayer() },
    private val localAddress: () -> String? = { defaultLocalAddress() },
) : AutoCloseable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutableState = MutableStateFlow(BidirectionalRuntimeState())
    val state: StateFlow<BidirectionalRuntimeState> = mutableState.asStateFlow()

    private var sessionJob: Job? = null
    private var forwardJob: Job? = null
    private var controller: BidirectionalController? = null
    private var transport: PeerTransport? = null
    private var s2s: S2sProvider? = null
    private var sink: RemoteAudioSink? = null

    /** Host role: binds an ephemeral listener and publishes the pairing QR. */
    fun startHost(audio: Flow<AudioChunk>) {
        stop()
        sessionJob = scope.launch { runSession(audio, host = true, token = null) }
    }

    /** Join role: connects with the token scanned/pasted from the host. */
    fun startJoin(audio: Flow<AudioChunk>, tokenUri: String) {
        val token = PairingToken.decode(tokenUri)
        if (token == null) {
            mutableState.value = BidirectionalRuntimeState(
                phase = BidirectionalRuntimePhase.Failed, error = BidirectionalError.InvalidToken,
            )
            return
        }
        stop()
        sessionJob = scope.launch { runSession(audio, host = false, token = token) }
    }

    fun requestTurn() {
        scope.launch { controller?.requestTurn() }
    }

    fun releaseTurn() {
        scope.launch { controller?.releaseTurn() }
    }

    fun stop() {
        forwardJob?.cancel()
        forwardJob = null
        sessionJob?.cancel()
        sessionJob = null
        controller?.close()
        controller = null
        val oldTransport = transport
        transport = null
        if (oldTransport != null) runBlocking { oldTransport.close() }
        s2s?.close()
        s2s = null
        (sink as? VoiceRelayPlayer)?.release()
        sink = null
        mutableState.value = BidirectionalRuntimeState()
    }

    /**
     * Settings "test connection" for S2S profiles: a real WS session warm-up
     * (handshake + session.update + finish) mapped onto [ProbeResult].
     */
    suspend fun warmUpS2s(realtimeUrl: String, apiKey: String, model: String): ProbeResult {
        val startNanos = System.nanoTime()
        fun elapsed() = (System.nanoTime() - startNanos) / 1_000_000
        val provider = runCatching {
            s2sFactory(
                QwenS2sConfig(
                    id = "s2s-probe",
                    wsUrl = realtimeUrl,
                    apiKey = apiKey,
                    model = model,
                    allowedCleartextHosts = allowedCleartextHosts,
                ),
            )
        }.getOrElse { return ProbeResult.SchemaMismatch(elapsed()) }
        return try {
            provider.warmUp().fold(
                onSuccess = { ProbeResult.Ok(emptyList(), elapsed()) },
                onFailure = { failure ->
                    when ((failure as? ProviderError)?.code) {
                        ProviderError.Code.UNAUTHORIZED -> ProbeResult.Unauthorized(elapsed())
                        ProviderError.Code.TIMEOUT -> ProbeResult.Timeout(elapsed())
                        ProviderError.Code.RATE_LIMITED -> ProbeResult.RateLimited(elapsed())
                        else -> ProbeResult.Unexpected(failure.javaClass.simpleName, elapsed())
                    }
                },
            )
        } finally {
            provider.close()
        }
    }

    override fun close() = stop()

    private suspend fun runSession(audio: Flow<AudioChunk>, host: Boolean, token: PairingToken?) {
        val provider = resolveS2s()
        if (provider == null) {
            fail(BidirectionalError.NoConfig)
            return
        }
        s2s = provider
        val remoteSink = sinkFactory().also { sink = it }
        // Host speaks the source language and outputs [target]; the joiner
        // mirrors: outputs the host's source language.
        val sourceLanguage = token?.sourceLanguage ?: "zh"
        val targetLanguage = if (host) (token?.targetLanguage ?: "en") else sourceLanguage
        val lan: LanPeerTransport
        if (host) {
            val psk = PairingToken.newPsk()
            lan = LanPeerTransport.host(psk, 0)
            transport = lan
            val opened = scope.async { runCatching { lan.open() } }
            val bound = withTimeoutOrNull(5_000) {
                while (lan.boundPort <= 0) delay(20)
                lan.boundPort
            }
            val address = localAddress()
            if (bound == null || address == null) {
                opened.cancel()
                fail(BidirectionalError.NoAddress)
                return
            }
            val pairing = PairingToken(
                host = address,
                port = bound,
                psk = psk,
                targetLanguage = targetLanguage,
                deviceId = deviceId,
                sourceLanguage = sourceLanguage,
            )
            val uri = PairingToken.encode(pairing)
            mutableState.value = BidirectionalRuntimeState(
                phase = BidirectionalRuntimePhase.Hosting,
                qrUri = uri,
                qrBitmap = runCatching { QrRenderer.render(uri, QR_SIZE_PX) }.getOrNull(),
            )
            if (opened.await().isFailure) {
                fail(BidirectionalError.Link)
                return
            }
        } else {
            val joinToken = token ?: run {
                fail(BidirectionalError.InvalidToken)
                return
            }
            mutableState.value = BidirectionalRuntimeState(phase = BidirectionalRuntimePhase.Joining)
            lan = LanPeerTransport.join(joinToken.psk, joinToken.host, joinToken.port)
            transport = lan
            runCatching { lan.open() }.onFailure {
                fail(BidirectionalError.Link)
                return
            }
        }
        val session = BidirectionalController(
            deviceId = deviceId,
            s2s = provider,
            transport = lan,
            microphone = audio,
            options = S2sOptions(targetLanguage = targetLanguage),
            remoteAudio = remoteSink,
        )
        controller = session
        forwardJob = scope.launch {
            session.uiState.collect { ui ->
                mutableState.update {
                    it.copy(
                        phase = BidirectionalRuntimePhase.InSession,
                        session = ui,
                        qrBitmap = if (host) it.qrBitmap else null,
                    )
                }
            }
        }
        session.start(scope)
    }

    private suspend fun resolveS2s(): S2sProvider? {
        val profile = settings.observeProfiles().first()
            .firstOrNull { it.enabled && ProviderKind.S2S in it.kinds }
            ?: return null
        val config = profile.toS2sConfig(settings, allowedCleartextHosts) ?: return null
        return runCatching { s2sFactory(config) }.getOrNull()
    }

    private fun fail(error: BidirectionalError) {
        mutableState.value = BidirectionalRuntimeState(
            phase = BidirectionalRuntimePhase.Failed, error = error,
        )
    }

    companion object {
        const val QR_SIZE_PX = 512

        /** Prefer a Tailscale/CGNAT address (works anywhere), then site-local Wi-Fi. */
        fun defaultLocalAddress(): String? {
            val interfaces = runCatching { Collections.list(NetworkInterface.getNetworkInterfaces()) }
                .getOrDefault(emptyList())
            val addresses = interfaces
                .filterNot { it.isLoopback || !it.isUp }
                .flatMap { runCatching { Collections.list(it.inetAddresses) }.getOrDefault(emptyList()) }
                .filterIsInstance<Inet4Address>()
                .filter { it.address[0].toInt() and 0xFF == 100 && it.address[1].toInt() and 0xC0 == 64 ||
                    it.isSiteLocalAddress }
            return addresses.firstOrNull { !it.isSiteLocalAddress }?.hostAddress
                ?: addresses.firstOrNull { it.isSiteLocalAddress }?.hostAddress
        }
    }
}
