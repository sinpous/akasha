package dev.akasha.engine.pipeline

import dev.akasha.core.database.SessionSnapshot
import dev.akasha.core.database.SessionSnapshotStore
import dev.akasha.core.database.SnapshotUtterance
import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.AsrError
import dev.akasha.core.model.ProviderError
import dev.akasha.core.model.RoutingPolicy
import dev.akasha.engine.explanation.Explanation
import dev.akasha.engine.explanation.ExplanationEvent
import dev.akasha.engine.explanation.ExplanationRequest
import dev.akasha.engine.translation.TranslationEvent
import dev.akasha.engine.translation.GlossaryEntry
import dev.akasha.provider.api.AsrEvent
import dev.akasha.provider.api.AsrOptions
import dev.akasha.provider.api.AsrProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionOrchestratorTest {
    @Test
    fun `hard disconnect switches to local within three seconds without losing subtitles`() = runTest {
        val audio = MutableSharedFlow<AudioChunk>(extraBufferCapacity = 8)
        val network = MutableStateFlow(NetworkQuality.Good)
        val cloud = EchoAsrProvider("cloud", true, "cloud")
        val local = EchoAsrProvider("local", false, "local")
        val orchestrator = orchestrator(audio, network, InMemorySnapshots(), cloud, local)
        runCurrent()

        audio.emit(chunk(100))
        runCurrent()
        assertEquals(listOf("cloud-100"), orchestrator.state.value.utterances.map { it.utterance.sourceText })

        val disconnectedAt = testScheduler.currentTime
        network.value = NetworkQuality.Offline
        runCurrent()
        audio.emit(chunk(200))
        runCurrent()

        assertTrue(testScheduler.currentTime - disconnectedAt < 3_000)
        assertEquals(AsrRoute.Local, orchestrator.state.value.route?.asr)
        assertEquals(
            listOf("cloud-100", "local-200"),
            orchestrator.state.value.utterances.map { it.utterance.sourceText },
        )
        orchestrator.close()
    }

    @Test
    fun `cloud provider failure switches a ready session to local asr`() = runTest {
        val audio = MutableSharedFlow<AudioChunk>(extraBufferCapacity = 8)
        val cloud = FailingAsrProvider()
        val local = EchoAsrProvider("local", false, "local")
        val orchestrator = orchestrator(
            audio,
            MutableStateFlow(NetworkQuality.Good),
            InMemorySnapshots(),
            cloud,
            local,
            failureReporter = PipelineFailureReporter { error("diagnostic sink failed") },
        )
        runCurrent()

        audio.emit(chunk(100))
        runCurrent()
        audio.emit(chunk(200))
        runCurrent()

        assertEquals(AsrRoute.Local, orchestrator.state.value.route?.asr)
        assertEquals(RouteReason.ProviderFailure, orchestrator.state.value.route?.reason)
        assertEquals(listOf("local-200"), orchestrator.state.value.utterances.map { it.utterance.sourceText })
        orchestrator.close()
    }

    @Test
    fun `writes snapshot every five seconds`() = runTest {
        val snapshots = InMemorySnapshots()
        val orchestrator = orchestrator(
            MutableSharedFlow(extraBufferCapacity = 1),
            MutableStateFlow(NetworkQuality.Good),
            snapshots,
            EchoAsrProvider("cloud", true, "cloud"),
            EchoAsrProvider("local", false, "local"),
        )
        runCurrent()
        assertEquals(0, snapshots.saves)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(1, snapshots.saves)
        orchestrator.close()
    }

    @Test
    fun `restores only the latest thirty seconds of context`() = runTest {
        val snapshots = InMemorySnapshots(
            SessionSnapshot(
                100_000,
                listOf(snapshotRow("old", 10_000), snapshotRow("recent", 50_000)),
            ),
        )
        val orchestrator = orchestrator(
            emptyFlow(),
            MutableStateFlow(NetworkQuality.Good),
            snapshots,
            EchoAsrProvider("cloud", true, "cloud"),
            EchoAsrProvider("local", false, "local"),
        )
        runCurrent()
        assertEquals(listOf("recent"), orchestrator.state.value.utterances.map { it.utterance.id })
        orchestrator.close()
    }

    @Test
    fun `manual explanation submits once and updates the matching sentence`() = runTest {
        val audio = MutableSharedFlow<AudioChunk>(extraBufferCapacity = 8)
        val explanations = RecordingExplanationRouter()
        val orchestrator = orchestrator(
            audio,
            MutableStateFlow(NetworkQuality.Good),
            InMemorySnapshots(),
            EchoAsrProvider("cloud", true, "cloud"),
            EchoAsrProvider("local", false, "local"),
            explanations,
        )
        runCurrent()
        audio.emit(chunk(100))
        runCurrent()
        val utteranceId = "utterance-100"

        assertEquals(ExplainUiState.Disabled, orchestrator.state.value.utterances.single().explainState)
        assertTrue(orchestrator.requestExplanation(utteranceId))
        assertFalse(orchestrator.requestExplanation(utteranceId))
        assertEquals(listOf(false, true), explanations.requests.map(ExplanationRequest::manual))
        assertEquals(ExplainUiState.Pending, orchestrator.state.value.utterances.single().explainState)

        explanations.complete(utteranceId, "手动解释结果")
        runCurrent()

        val item = orchestrator.state.value.utterances.single()
        assertEquals(ExplainUiState.Final, item.explainState)
        assertEquals("手动解释结果", item.utterance.explanation)
        orchestrator.close()
    }

    @Test
    fun `latency reporter uses monotonic time and deduplicates terminal events`() = runTest {
        val asrEvents = MutableSharedFlow<AsrEvent>(extraBufferCapacity = 4)
        val translationEvents = MutableSharedFlow<TranslationEvent>(extraBufferCapacity = 4)
        val reporter = RecordingLatencyReporter()
        var nowNanos = 1_000_000_000L
        val provider = ControlledAsrProvider(asrEvents)
        val orchestrator = orchestrator(
            audio = emptyFlow(),
            network = MutableStateFlow(NetworkQuality.Good),
            snapshots = InMemorySnapshots(),
            cloud = provider,
            local = provider,
            translationRouter = TranslationRouter { _, _ -> translationEvents },
            latencyReporter = reporter,
            elapsedRealtimeNanos = { nowNanos },
        )
        runCurrent()

        nowNanos = 1_150_000_000L
        asrEvents.emit(AsrEvent.Partial("第一版", startMs = 1_000))
        runCurrent()
        nowNanos = 1_200_000_000L
        asrEvents.emit(AsrEvent.Partial("第二版", startMs = 1_000))
        runCurrent()
        nowNanos = 1_300_000_000L
        asrEvents.emit(AsrEvent.Final("定稿", 1_000, 1_250, null))
        runCurrent()
        nowNanos = 1_725_000_000L
        val completed = TranslationEvent.Completed("utterance-1000", "定稿", false, "final")
        translationEvents.emit(completed)
        translationEvents.emit(completed)
        runCurrent()

        assertEquals(
            listOf(
                PipelineLatencyMetric.AsrFirstResult to 150_000_000L,
                PipelineLatencyMetric.TranslationFinal to 425_000_000L,
            ),
            reporter.samples,
        )
        orchestrator.close()
    }

    @Test
    fun `failure reporter emits text-free terminal categories`() = runTest {
        val asrEvents = MutableSharedFlow<AsrEvent>(extraBufferCapacity = 2)
        val translationEvents = MutableSharedFlow<TranslationEvent>(extraBufferCapacity = 2)
        val explanations = RecordingExplanationRouter()
        val failures = RecordingFailureReporter()
        val provider = ControlledAsrProvider(asrEvents)
        val orchestrator = orchestrator(
            audio = emptyFlow(),
            network = MutableStateFlow(NetworkQuality.Good),
            snapshots = InMemorySnapshots(),
            cloud = provider,
            local = provider,
            explanationRouter = explanations,
            translationRouter = TranslationRouter { _, _ -> translationEvents },
            failureReporter = failures,
        )
        runCurrent()

        try {
            asrEvents.emit(
                AsrEvent.Error(AsrError(ProviderError.Code.NETWORK, "sensitive provider message"), true),
            )
            runCurrent()
            translationEvents.emit(TranslationEvent.Dropped("draft", "source text", true))
            translationEvents.emit(TranslationEvent.Unavailable("final", "source text", false))
            explanations.fail("missing")
            runCurrent()

            assertEquals(
                mapOf(
                    PipelineFailureMetric.AsrProvider to 1,
                    PipelineFailureMetric.TranslationUnavailable to 1,
                    PipelineFailureMetric.Explanation to 1,
                ),
                failures.samples.groupingBy { it }.eachCount(),
            )
        } finally {
            orchestrator.close()
        }
    }

    @Test
    fun `final context refreshes asr with no more than thirty relevant hot words`() = runTest {
        val audio = MutableSharedFlow<AudioChunk>(extraBufferCapacity = 4)
        val provider = RecordingOptionsAsrProvider()
        val entries = MutableStateFlow(
            (1..35).map { index -> GlossaryEntry("term$index", "translation$index", index.toLong()) },
        )
        val orchestrator = orchestrator(
            audio = audio,
            network = MutableStateFlow(NetworkQuality.Good),
            snapshots = InMemorySnapshots(),
            cloud = provider,
            local = provider,
            terminologyEntries = entries,
        )
        runCurrent()

        provider.nextText = (1..35).joinToString(" ") { "term$it" }
        audio.emit(chunk(100))
        runCurrent()

        val refreshed = provider.options.last().hotWords
        assertEquals(30, refreshed.size)
        assertTrue("term35" in refreshed)
        orchestrator.close()
    }

    private fun TestScope.orchestrator(
        audio: Flow<AudioChunk>,
        network: MutableStateFlow<NetworkQuality>,
        snapshots: SessionSnapshotStore,
        cloud: AsrProvider,
        local: AsrProvider,
        explanationRouter: ExplanationRouter = NoOpExplanationRouter,
        translationRouter: TranslationRouter? = null,
        latencyReporter: PipelineLatencyReporter = PipelineLatencyReporter { _, _ -> },
        failureReporter: PipelineFailureReporter = PipelineFailureReporter { },
        terminologyEntries: MutableStateFlow<List<GlossaryEntry>> = MutableStateFlow(emptyList()),
        elapsedRealtimeNanos: () -> Long = { testScheduler.currentTime * 1_000_000L },
    ) = SessionOrchestrator(
        audio = audio,
        policy = MutableStateFlow(POLICY),
        deviceStatus = MutableStateFlow(DeviceStatus.Ready),
        network = network,
        localModelReady = MutableStateFlow(true),
        batteryPercent = MutableStateFlow(80),
        thermalThrottling = MutableStateFlow(false),
        asrResolver = AsrRouteResolver { route ->
            when (route) {
                AsrRoute.Cloud, AsrRoute.CloudDegradedPartial -> cloud
                AsrRoute.Local -> local
                AsrRoute.Stop -> null
            }
        },
        translationRouter = translationRouter ?: TranslationRouter { events, route ->
            if (route == MachineRoute.Disabled) emptyFlow() else {
                events.filterIsInstance<AsrEvent.Final>().map { event ->
                    TranslationEvent.Completed(
                        "utterance-${event.startMs}",
                        event.text,
                        false,
                        "translated:${event.text}",
                    )
                }
            }
        },
        explanationRouter = explanationRouter,
        snapshots = snapshots,
        terminologyEntries = terminologyEntries,
        latencyReporter = latencyReporter,
        failureReporter = failureReporter,
        elapsedRealtimeNanos = elapsedRealtimeNanos,
        dispatcher = StandardTestDispatcher(testScheduler),
        snapshotIntervalMs = 5_000,
    )

    private class EchoAsrProvider(
        override val id: String,
        override val isOnline: Boolean,
        private val prefix: String,
    ) : AsrProvider {
        override fun transcribe(audio: Flow<AudioChunk>, options: AsrOptions): Flow<AsrEvent> = flow {
            audio.collect { chunk ->
                emit(AsrEvent.Partial("$prefix-${chunk.timestampMs}", chunk.timestampMs))
                emit(AsrEvent.Final("$prefix-${chunk.timestampMs}", chunk.timestampMs, chunk.timestampMs + 20, 1f))
            }
        }
        override suspend fun warmUp() = Result.success(Unit)
        override fun close() = Unit
    }

    private class FailingAsrProvider : AsrProvider {
        override val id = "cloud-failure"
        override val isOnline = true
        override fun transcribe(audio: Flow<AudioChunk>, options: AsrOptions): Flow<AsrEvent> = flow {
            audio.collect {
                emit(
                    AsrEvent.Error(
                        AsrError(ProviderError.Code.NOT_FOUND, "ASR endpoint unavailable"),
                        recoverable = false,
                    ),
                )
            }
        }
        override suspend fun warmUp() = Result.success(Unit)
        override fun close() = Unit
    }

    private class InMemorySnapshots(initial: SessionSnapshot? = null) : SessionSnapshotStore {
        var value = initial
        var saves = 0
        override suspend fun save(snapshot: SessionSnapshot) { value = snapshot; saves++ }
        override suspend fun latest() = value
    }

    private class RecordingExplanationRouter : ExplanationRouter {
        private val mutableEvents = MutableSharedFlow<ExplanationEvent>(extraBufferCapacity = 1)
        override val events: Flow<ExplanationEvent> = mutableEvents
        val requests = mutableListOf<ExplanationRequest>()

        override fun submit(route: MachineRoute, request: ExplanationRequest): Boolean {
            requests += request
            return request.manual
        }

        fun complete(utteranceId: String, summary: String) {
            check(mutableEvents.tryEmit(ExplanationEvent.Completed(utteranceId, Explanation(summary))))
        }

        fun fail(utteranceId: String) {
            check(mutableEvents.tryEmit(ExplanationEvent.Failed(utteranceId)))
        }
    }

    private class ControlledAsrProvider(
        private val events: Flow<AsrEvent>,
    ) : AsrProvider {
        override val id = "controlled"
        override val isOnline = true
        override fun transcribe(audio: Flow<AudioChunk>, options: AsrOptions) = events
        override suspend fun warmUp() = Result.success(Unit)
        override fun close() = Unit
    }

    private class RecordingOptionsAsrProvider : AsrProvider {
        override val id = "recording-options"
        override val isOnline = true
        val options = mutableListOf<AsrOptions>()
        var nextText = ""

        override fun transcribe(audio: Flow<AudioChunk>, options: AsrOptions): Flow<AsrEvent> = flow {
            this@RecordingOptionsAsrProvider.options += options
            audio.collect { chunk ->
                emit(AsrEvent.Final(nextText, chunk.timestampMs, chunk.timestampMs + 20, null))
            }
        }

        override suspend fun warmUp() = Result.success(Unit)
        override fun close() = Unit
    }

    private class RecordingLatencyReporter : PipelineLatencyReporter {
        val samples = mutableListOf<Pair<PipelineLatencyMetric, Long>>()
        override fun record(metric: PipelineLatencyMetric, durationNanos: Long) {
            samples += metric to durationNanos
        }
    }

    private class RecordingFailureReporter : PipelineFailureReporter {
        val samples = mutableListOf<PipelineFailureMetric>()
        override fun record(metric: PipelineFailureMetric) {
            samples += metric
        }
    }

    private object NoOpExplanationRouter : ExplanationRouter {
        override val events: Flow<ExplanationEvent> = emptyFlow()
        override fun submit(route: MachineRoute, request: ExplanationRequest) = false
    }

    private fun chunk(timestamp: Long) = AudioChunk(ByteArray(640), timestamp)
    private fun snapshotRow(id: String, end: Long) = SnapshotUtterance(
        id, id, null, null, end - 10, end, "Final", "Final", "Disabled",
    )

    private companion object {
        val POLICY = RoutingPolicy("chat", emptyList(), "asr", ttsPrimary = "tts")
    }
}
