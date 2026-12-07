package dev.akasha.engine.bidirectional

import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.PcmChunk
import dev.akasha.provider.api.S2sEvent
import dev.akasha.provider.api.S2sOptions
import dev.akasha.provider.api.S2sProvider
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class BidirectionalPhase { Unpaired, Ready, Closed }
enum class TurnOwner { None, Local, Peer }

data class BidirectionalSubtitle(
    val utteranceId: String,
    val source: String,
    val translation: String,
    val isFinal: Boolean,
    val fromPeer: Boolean,
    val startMs: Long,
    val endMs: Long,
)

data class BidirectionalUiState(
    val phase: BidirectionalPhase = BidirectionalPhase.Unpaired,
    val turnOwner: TurnOwner = TurnOwner.None,
    val degraded: Boolean = false,
    val subtitles: List<BidirectionalSubtitle> = emptyList(),
)

/** Where relayed peer-side translated voice is rendered (wired to audio:player in :app). */
fun interface RemoteAudioSink {
    fun play(chunk: PcmChunk)
}

/**
 * Half-duplex orchestration of one bidirectional interpreting session
 * (development plan 11.2): the turn holder's microphone feeds the local
 * [S2sProvider]; its translated voice and subtitles are relayed to the peer
 * over [PeerTransport]. Only one leg captures audio at a time so Bluetooth
 * HFP never runs full-duplex.
 */
class BidirectionalController(
    private val deviceId: String,
    private val s2s: S2sProvider,
    private val transport: PeerTransport,
    private val microphone: Flow<AudioChunk>,
    private val options: S2sOptions,
    private val remoteAudio: RemoteAudioSink,
    private val heartbeatEveryMs: Long = 2_000,
    private val heartbeatTimeoutMs: Long = 6_000,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val ui = MutableStateFlow(BidirectionalUiState())
    val uiState: StateFlow<BidirectionalUiState> = ui.asStateFlow()

    private var job: Job? = null

    @Volatile
    private var turnOwner = TurnOwner.None

    @Volatile
    private var lastSeenMs = 0L

    private var pendingTurnGrant: CompletableDeferred<Unit>? = null
    private var pendingTurnRequest: String? = null

    /** Starts the session loop; safe to call once per instance lifecycle. */
    fun start(scope: CoroutineScope) {
        check(job == null) { "already started" }
        lastSeenMs = clockMs()
        job = scope.launch { run() }
    }

    fun close() {
        job?.cancel()
        job = null
        updateUi(phase = BidirectionalPhase.Closed)
    }

    /** Asks the peer for permission to speak; true once the peer grants the turn. */
    suspend fun requestTurn(): Boolean {
        if (turnOwner == TurnOwner.Local) return true
        val requestId = "turn-$deviceId-${clockMs()}"
        val grant = CompletableDeferred<Unit>()
        pendingTurnGrant = grant
        pendingTurnRequest = requestId
        transport.send(ControlFrames.encode(ControlFrame.TurnRequest(requestId, clockMs())))
        val ok = withTimeoutOrNull(TURN_TIMEOUT_MS) { grant.await() } != null
        if (!ok) {
            pendingTurnGrant = null
            pendingTurnRequest = null
        }
        return ok
    }

    suspend fun releaseTurn(reason: String = "done") {
        if (turnOwner != TurnOwner.Local) return
        turnOwner = TurnOwner.None
        updateUi(turnOwner = TurnOwner.None)
        transport.send(ControlFrames.encode(ControlFrame.TurnReleased(reason)))
    }

    private suspend fun run() {
        transport.open()
        transport.send(ControlFrames.encode(ControlFrame.Hello(PROTOCOL, deviceId, options.targetLanguage)))
        val collector = launch { collectIncoming() }
        val heartbeat = launch { pumpHeartbeat() }
        val localLeg = launch { runLocalLeg() }
        listOf(collector, heartbeat, localLeg).joinAll()
    }

    private suspend fun collectIncoming() {
        transport.incoming.collect { raw ->
            lastSeenMs = clockMs()
            markHealthy()
            when (val frame = ControlFrames.decode(raw)) {
                is ControlFrame.Hello -> transport.send(
                    ControlFrames.encode(ControlFrame.Welcome(PROTOCOL, deviceId, options.targetLanguage)),
                ).also { updateUi(phase = BidirectionalPhase.Ready) }
                is ControlFrame.Welcome -> updateUi(phase = BidirectionalPhase.Ready)
                is ControlFrame.TurnRequest -> handlePeerTurnRequest(frame)
                is ControlFrame.TurnGranted -> if (frame.requestId == pendingTurnRequest) {
                    pendingTurnRequest = null
                    turnOwner = TurnOwner.Local
                    updateUi(turnOwner = TurnOwner.Local)
                    pendingTurnGrant?.complete(Unit)
                    pendingTurnGrant = null
                }
                is ControlFrame.TurnReleased -> {
                    turnOwner = TurnOwner.None
                    updateUi(turnOwner = TurnOwner.None)
                }
                is ControlFrame.Subtitle -> upsert(
                    BidirectionalSubtitle(
                        frame.utteranceId, frame.source, frame.translation,
                        frame.isFinal, fromPeer = true, frame.startMs, frame.endMs,
                    ),
                )
                is ControlFrame.RemoteAudio -> {
                    val pcm = runCatching { Base64.getDecoder().decode(frame.pcmBase64) }.getOrNull()
                    if (pcm != null) {
                        remoteAudio.play(PcmChunk(pcm, OUT_RATE, 0L, isLast = frame.isLast))
                    }
                }
                is ControlFrame.Heartbeat -> Unit
                null -> Unit
            }
        }
    }

    private suspend fun handlePeerTurnRequest(frame: ControlFrame.TurnRequest) {
        if (turnOwner == TurnOwner.None) {
            turnOwner = TurnOwner.Peer
            updateUi(turnOwner = TurnOwner.Peer)
        }
        transport.send(ControlFrames.encode(ControlFrame.TurnGranted(frame.requestId)))
    }

    private suspend fun pumpHeartbeat() {
        while (true) {
            delay(heartbeatEveryMs)
            transport.send(ControlFrames.encode(ControlFrame.Heartbeat(clockMs())))
            if (clockMs() - lastSeenMs > heartbeatTimeoutMs) {
                updateUi(degraded = true)
            }
        }
    }

    private suspend fun runLocalLeg() {
        val gated = flow {
            microphone.collect { chunk ->
                // Half-duplex gate: only the turn holder streams audio upstream.
                if (turnOwner == TurnOwner.Local) emit(chunk)
            }
        }
        s2s.translate(gated, options).collect { event -> handleLocalEvent(event) }
    }

    private suspend fun handleLocalEvent(event: S2sEvent) {
        val mirroredId: String? = when (event) {
            is S2sEvent.SpeechStarted -> {
                upsert(
                    BidirectionalSubtitle(
                        event.utteranceId, "", "", false, fromPeer = false, event.startMs, 0L,
                    ),
                )
                null
            }
            is S2sEvent.SourcePartial -> updateLocal(event.utteranceId) { copy(source = event.text) }
            is S2sEvent.SourceFinal -> updateLocal(event.utteranceId) { copy(source = event.text) }
            is S2sEvent.TranslationPartial -> updateLocal(event.utteranceId) { copy(translation = event.text) }
            is S2sEvent.TranslationFinal -> updateLocal(event.utteranceId) {
                copy(translation = event.text, isFinal = true)
            }
            is S2sEvent.SpeechStopped -> updateLocal(event.utteranceId) { copy(endMs = event.endMs) }
            is S2sEvent.Audio -> {
                if (event.chunk.pcm.isNotEmpty()) {
                    transport.send(
                        ControlFrames.encode(
                            ControlFrame.RemoteAudio(
                                event.utteranceId,
                                Base64.getEncoder().encodeToString(event.chunk.pcm),
                                event.chunk.isLast,
                            ),
                        ),
                    )
                }
                null
            }
            is S2sEvent.Error -> {
                updateUi(degraded = true)
                null
            }
        }
        // Mirror subtitle progress to the peer UI (throttling: TODO step M1-ui).
        if (mirroredId != null && event is S2sEvent.TranslationFinal) {
            val sub = ui.value.subtitles.firstOrNull { !it.fromPeer && it.utteranceId == mirroredId } ?: return
            transport.send(
                ControlFrames.encode(
                    ControlFrame.Subtitle(
                        sub.utteranceId, sub.source, sub.translation, sub.isFinal, sub.startMs, sub.endMs,
                    ),
                ),
            )
        }
    }

    private fun updateLocal(utteranceId: String, transform: BidirectionalSubtitle.() -> BidirectionalSubtitle): String {
        val current = ui.value.subtitles.toMutableList()
        val index = current.indexOfFirst { !it.fromPeer && it.utteranceId == utteranceId }
        if (index >= 0) {
            current[index] = current[index].transform()
        } else {
            current.add(
                BidirectionalSubtitle(utteranceId, "", "", false, fromPeer = false, 0L, 0L).transform(),
            )
        }
        ui.value = ui.value.copy(subtitles = current.takeLast(MAX_SUBTITLES))
        return utteranceId
    }

    private fun upsert(subtitle: BidirectionalSubtitle) {
        val current = ui.value.subtitles.toMutableList()
        val index = current.indexOfFirst { it.fromPeer == subtitle.fromPeer && it.utteranceId == subtitle.utteranceId }
        if (index >= 0) current[index] = subtitle else current.add(subtitle)
        ui.value = ui.value.copy(subtitles = current.takeLast(MAX_SUBTITLES))
    }

    private fun markHealthy() {
        if (ui.value.degraded && transport.linkState.value == PeerLinkState.Connected) {
            updateUi(degraded = false)
        }
    }

    private fun updateUi(
        phase: BidirectionalPhase? = null,
        turnOwner: TurnOwner? = null,
        degraded: Boolean? = null,
    ) {
        ui.value = ui.value.copy(
            phase = phase ?: ui.value.phase,
            turnOwner = turnOwner ?: ui.value.turnOwner,
            degraded = degraded ?: ui.value.degraded,
        )
    }

    private companion object {
        const val PROTOCOL = ControlFrames.PROTOCOL_VERSION
        const val OUT_RATE = 24_000
        const val MAX_SUBTITLES = 200
        const val TURN_TIMEOUT_MS = 5_000L
    }
}
