package dev.akasha.engine.bidirectional

import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.PcmChunk
import dev.akasha.provider.api.S2sOptions
import dev.akasha.provider.fake.FakeS2sProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BidirectionalControllerTest {
    @Test
    fun `turn grant gates the microphone and relays subtitles and voice to the peer`() = runTest {
        val crashes = mutableListOf<Throwable>()
        val handler = CoroutineExceptionHandler { _, e -> crashes.add(e) }
        val (transportA, transportB) = InMemoryPeerTransport.pair()
        val micA = Channel<AudioChunk>(Channel.UNLIMITED)
        val sinkB = mutableListOf<PcmChunk>()

        val controllerA = newController("A", transportA, micA.consumeAsFlow(), S2sOptions("en")) { }
        val controllerB = newController("B", transportB, Channel<AudioChunk>(1).consumeAsFlow(), S2sOptions("zh")) {
            sinkB.add(it)
        }
        val runnerA = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler) + handler)
        val runnerB = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler) + handler)
        controllerA.start(runnerA)
        controllerB.start(runnerB)
        drain()

        // Handshake: both sides reach Ready through Hello/Welcome.
        assertEquals(BidirectionalPhase.Ready, controllerA.uiState.value.phase, "A phase: ${stateOf(controllerA, crashes)}")
        assertEquals(BidirectionalPhase.Ready, controllerB.uiState.value.phase, "B phase: ${stateOf(controllerB, crashes)}")

        // A asks for the turn; B grants it (B is idle).
        val granted = CompletableDeferred<Boolean>()
        runnerA.launch { granted.complete(controllerA.requestTurn()) }
        drain()
        assertTrue(granted.isCompleted, "turn request unanswered: ${stateOf(controllerA, crashes)}")
        assertTrue(granted.getCompleted())
        assertEquals(TurnOwner.Local, controllerA.uiState.value.turnOwner, stateOf(controllerA, crashes))
        assertEquals(TurnOwner.Peer, controllerB.uiState.value.turnOwner, stateOf(controllerB, crashes))

        // One utterance flows: A's script -> A subtitles + relayed frames -> B.
        micA.send(AudioChunk(ByteArray(3200), timestampMs = 0))
        drain()

        val finalA = controllerA.uiState.value.subtitles.lastOrNull()
        assertEquals("translation 1 to en", finalA?.translation, "A subtitles: ${controllerA.uiState.value.subtitles}")
        assertTrue(finalA != null && finalA.isFinal && !finalA.fromPeer)

        val mirroredB = controllerB.uiState.value.subtitles.firstOrNull { it.fromPeer && it.isFinal }
        assertEquals("translation 1 to en", mirroredB?.translation, "B subtitles: ${controllerB.uiState.value.subtitles}")
        assertTrue(sinkB.isNotEmpty(), "B received no relayed voice; sink=$sinkB")
        assertEquals(24_000, sinkB.first().sampleRate)

        // Release: both sides return to no owner.
        runnerA.launch { controllerA.releaseTurn("done") }
        drain()
        assertEquals(TurnOwner.None, controllerA.uiState.value.turnOwner, stateOf(controllerA, crashes))
        assertEquals(TurnOwner.None, controllerB.uiState.value.turnOwner, stateOf(controllerB, crashes))

        // Outside a turn, microphone chunks never reach the provider.
        val subtitleCount = controllerA.uiState.value.subtitles.size
        micA.send(AudioChunk(ByteArray(3200), timestampMs = 5_000))
        drain()
        assertEquals(subtitleCount, controllerA.uiState.value.subtitles.size, stateOf(controllerA, crashes))

        assertTrue(crashes.isEmpty(), "controller coroutines crashed: $crashes")
        runnerA.cancel()
        runnerB.cancel()
    }

    private fun stateOf(controller: BidirectionalController, crashes: List<Throwable>): String =
        "phase=${controller.uiState.value.phase} turn=${controller.uiState.value.turnOwner} " +
            "subs=${controller.uiState.value.subtitles.size} crashes=$crashes"

    /** Runs every immediately-dispatched task until the virtual moment is quiet. */
    private fun kotlinx.coroutines.test.TestScope.drain() {
        repeat(50) { testScheduler.runCurrent() }
    }

    private fun newController(
        id: String,
        transport: PeerTransport,
        microphone: Flow<AudioChunk>,
        options: S2sOptions,
        play: (PcmChunk) -> Unit,
    ) = BidirectionalController(
        deviceId = id,
        s2s = FakeS2sProvider(),
        transport = transport,
        microphone = microphone,
        options = options,
        remoteAudio = RemoteAudioSink(play),
        heartbeatEveryMs = 3_600_000,
        heartbeatTimeoutMs = 7_200_000,
    )
}
