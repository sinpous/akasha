package dev.akasha.app

import dev.akasha.core.datastore.SettingsRepository
import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.PcmChunk
import dev.akasha.core.model.ProviderKind
import dev.akasha.core.model.ProviderProfile
import dev.akasha.core.model.RoutingPolicy
import dev.akasha.engine.bidirectional.RemoteAudioSink
import dev.akasha.engine.bidirectional.TurnOwner
import dev.akasha.feature.pairing.PairingToken
import dev.akasha.provider.fake.FakeS2sProvider
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

class AppBidirectionalRuntimeTest {
    private class FakeSettings : SettingsRepository {
        override fun observeProfiles(): Flow<List<ProviderProfile>> = flowOf(
            listOf(
                ProviderProfile(
                    uuid = "s2s-1",
                    displayName = "test s2s",
                    baseUrl = "wss://example.com/api-ws/v1/realtime",
                    apiKeyRef = "k",
                    kind = ProviderKind.S2S,
                    kinds = setOf(ProviderKind.S2S),
                    s2sModel = "test-model",
                ),
            ),
        )

        override fun observeRoutingPolicy(): Flow<RoutingPolicy?> = flowOf(null)
        override suspend fun upsert(profile: ProviderProfile, apiKey: String?) = Result.success(profile)
        override suspend fun delete(uuid: String) = Result.success(Unit)
        override suspend fun setRoutingPolicy(policy: RoutingPolicy) = Result.success(Unit)
        override fun getApiKey(apiKeyRef: String): String? = "test-key"
    }

    private val recordings = mutableListOf<PcmChunk>()
    private val host = AppBidirectionalRuntime(
        settings = FakeSettings(),
        deviceId = "A",
        s2sFactory = { FakeS2sProvider() },
        sinkFactory = { RemoteAudioSink { chunk -> recordings.add(chunk) } },
        localAddress = { "127.0.0.1" },
    )
    private val joiner = AppBidirectionalRuntime(
        settings = FakeSettings(),
        deviceId = "B",
        s2sFactory = { FakeS2sProvider() },
        sinkFactory = { RemoteAudioSink { } },
        localAddress = { "127.0.0.1" },
    )

    @AfterEach
    fun tearDown() {
        host.close()
        joiner.close()
    }

    @Test
    fun `host publishes a pairing token and join reaches an active session`() = runBlocking {
        val hostAudio = Channel<AudioChunk>(Channel.UNLIMITED).consumeAsFlow()
        val joinAudio = Channel<AudioChunk>(Channel.UNLIMITED)
        host.startHost(hostAudio)
        val uri = withTimeout(5_000) {
            while (host.state.value.qrUri == null) delay(20)
            checkNotNull(host.state.value.qrUri)
        }
        assertNotNull(PairingToken.decode(uri))

        joiner.startJoin(joinAudio.consumeAsFlow(), uri)
        withTimeout(5_000) {
            while (host.state.value.phase != BidirectionalRuntimePhase.InSession ||
                joiner.state.value.phase != BidirectionalRuntimePhase.InSession
            ) {
                delay(20)
            }
        }

        // B takes the turn and one utterance relays to A.
        withTimeout(5_000) {
            while (joiner.state.value.session?.turnOwner != TurnOwner.None) delay(20)
        }
        joiner.requestTurn()
        withTimeout(5_000) {
            while (joiner.state.value.session?.turnOwner != TurnOwner.Local) delay(20)
        }
        joinAudio.send(AudioChunk(ByteArray(3200), timestampMs = 0))
        withTimeout(5_000) {
            while (host.state.value.session?.subtitles?.any { it.fromPeer } != true) delay(20)
        }
        val mirrored = host.state.value.session!!.subtitles.first { it.fromPeer }
        assertEquals("translation 1 to zh", mirrored.translation)

        joiner.releaseTurn()
        withTimeout(5_000) {
            while (joiner.state.value.session?.turnOwner != TurnOwner.None) delay(20)
        }
    }

    @Test
    fun `s2s warm up probe maps success and provider failure`() = runBlocking {
        val ok = host.warmUpS2s("wss://example.com/api-ws/v1/realtime", "key", "model")
        assert(ok is dev.akasha.core.datastore.ProbeResult.Ok)

        val closedProvider = FakeS2sProvider().also { it.close() }
        val failing = AppBidirectionalRuntime(
            settings = FakeSettings(),
            deviceId = "C",
            s2sFactory = { closedProvider },
            sinkFactory = { RemoteAudioSink { } },
            localAddress = { "127.0.0.1" },
        )
        try {
            val failure = failing.warmUpS2s("wss://example.com/api-ws/v1/realtime", "key", "model")
            assert(failure !is dev.akasha.core.datastore.ProbeResult.Ok)
        } finally {
            failing.close()
        }
    }
}
