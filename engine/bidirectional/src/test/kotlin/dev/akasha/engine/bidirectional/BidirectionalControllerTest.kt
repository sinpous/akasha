package dev.akasha.engine.bidirectional

import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.PcmChunk
import dev.akasha.provider.api.S2sOptions
import dev.akasha.provider.fake.FakeS2sProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BidirectionalControllerTest {
    @Test
    fun `turn grant gates the microphone and relays subtitles and voice to the peer`() = runTest {
        val (transportA, transportB) = InMemoryPeerTransport.pair()
        val micA = Channel<AudioChunk>(Channel.UNLIMITED)
        val sinkB = mutableListOf<PcmChunk>()

        val controllerA = newController("A", transportA, micA.consumeAsFlow(), S2sOptions("en")) { }
        val controllerB = newController("B", transportB, Channel<AudioChunk>(1).consumeAsFlow(), S2sOptions("zh")) {
            sinkB.add(it)
        }
        val runnerA = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val runnerB = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        controllerA.start(runnerA)
        controllerB.start(runnerB)
        testScheduler.advanceUntilIdle()

        // Handshake: both sides reach Ready through Hello/Welcome.
        assertEquals(BidirectionalPhase.Ready, controllerA.uiState.value.phase)
        assertEquals(BidirectionalPhase.Ready, controllerB.uiState.value.phase)

        // A asks for the turn; B grants it (B is idle).
        val granted = CompletableDeferred<Boolean>()
        runnerA.launch { granted.complete(controllerA.requestTurn()) }
        testScheduler.advanceUntilIdle()
        assertTrue(granted.isCompleted, "turn request must be answered")
        assertTrue(granted.getCompleted())
        assertEquals(TurnOwner.Local, controllerA.uiState.value.turnOwner)
        assertEquals(TurnOwner.Peer, controllerB.uiState.value.turnOwner)

        // One utterance flows: A's script -> A subtitles + relayed frames -> B.
        micA.send(AudioChunk(ByteArray(3200), timestampMs = 0))
        testScheduler.advanceUntilIdle()

        val finalA = controllerA.uiState.value.subtitles.last()
        assertEquals("translation 1 to en", finalA.translation)
        assertTrue(finalA.isFinal && !finalA.fromPeer)

        val mirroredB = controllerB.uiState.value.subtitles.firstOrNull { it.fromPeer && it.isFinal }
        assertEquals("translation 1 to en", mirroredB?.translation)
        assertTrue(sinkB.isNotEmpty(), "B should receive relayed translated voice")
        assertEquals(24_000, sinkB.first().sampleRate)

        // Release: both sides return to no owner.
        runnerA.launch { controllerA.releaseTurn("done") }
        testScheduler.advanceUntilIdle()
        assertEquals(TurnOwner.None, controllerA.uiState.value.turnOwner)
        assertEquals(TurnOwner.None, controllerB.uiState.value.turnOwner)

        // Outside a turn, microphone chunks never reach the provider.
        val subtitleCount = controllerA.uiState.value.subtitles.size
        micA.send(AudioChunk(ByteArray(3200), timestampMs = 5_000))
        testScheduler.advanceUntilIdle()
        assertEquals(subtitleCount, controllerA.uiState.value.subtitles.size)

        runnerA.cancel()
        runnerB.cancel()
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
