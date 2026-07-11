package dev.akasha.app

import android.content.Context
import dev.akasha.audio.vad.SherpaSileroVadScorer
import dev.akasha.audio.vad.SegmentBuilder
import dev.akasha.audio.vad.SegmentConfig
import dev.akasha.audio.vad.VadPipeline
import dev.akasha.audio.vad.VadScorer
import dev.akasha.core.database.RoomExplanationSummaryStore
import dev.akasha.core.database.SessionSnapshotStore
import dev.akasha.core.datastore.SettingsRepository
import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.ProviderKind
import dev.akasha.core.model.ProviderProfile
import dev.akasha.core.model.RoutingPolicy
import dev.akasha.engine.explanation.ExplanationAgent
import dev.akasha.engine.explanation.ExplanationEvent
import dev.akasha.engine.explanation.ExplanationRequest
import dev.akasha.engine.pipeline.AgentTranslationRouter
import dev.akasha.engine.pipeline.AsrRoute
import dev.akasha.engine.pipeline.AsrRouteResolver
import dev.akasha.engine.pipeline.DeviceStatus
import dev.akasha.engine.pipeline.ExplanationRouter
import dev.akasha.engine.pipeline.MachineRoute
import dev.akasha.engine.pipeline.NetworkQuality
import dev.akasha.engine.pipeline.PipelineFailureReporter
import dev.akasha.engine.pipeline.PipelineLatencyMetric
import dev.akasha.engine.pipeline.PipelineLatencyReporter
import dev.akasha.engine.pipeline.SessionOrchestrator
import dev.akasha.engine.pipeline.SessionUiState
import dev.akasha.engine.translation.TranslationAgent
import dev.akasha.engine.translation.TranslationBackend
import dev.akasha.engine.translation.ContextGlossarySelector
import dev.akasha.engine.translation.GlossaryEntry
import dev.akasha.engine.translation.GlossarySelector
import dev.akasha.engine.translation.LocalMachineTranslator
import dev.akasha.engine.translation.TranslationPrompt
import dev.akasha.provider.api.AsrEvent
import dev.akasha.provider.api.AsrOptions
import dev.akasha.provider.api.AsrProvider
import dev.akasha.provider.openai.OpenAiAsrProvider
import dev.akasha.provider.openai.OpenAiLlmProvider
import dev.akasha.provider.localasr.LocalAsrProvider
import dev.akasha.provider.localasr.LocalAsrModels
import dev.akasha.provider.localasr.ModelInstaller
import java.io.Closeable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Builds the live provider graph from persisted settings and feeds captured audio into it. */
class AppSessionRuntime(
    context: Context,
    private val settings: SettingsRepository,
    private val snapshots: SessionSnapshotStore,
    private val localTranslator: LocalMachineTranslator? = null,
    private val failureReporter: PipelineFailureReporter = PipelineFailureReporter { },
    private val terminologyEntries: StateFlow<List<GlossaryEntry>> = MutableStateFlow(emptyList()),
    private val localAsrInstaller: ModelInstaller? = null,
    private val allowedCleartextHosts: Set<String> = emptySet(),
) : Closeable {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val explanationMemory = RoomExplanationSummaryStore.create(appContext)
    private val mutableState = MutableStateFlow(SessionUiState())
    val state: StateFlow<SessionUiState> = mutableState.asStateFlow()
    private val mutableDiagnostics = MutableStateFlow(AppRuntimeDiagnostics())
    internal val diagnostics: StateFlow<AppRuntimeDiagnostics> = mutableDiagnostics.asStateFlow()
    private val latencyMetrics = AppLatencyMetrics()
    private val latencyReporter = PipelineLatencyReporter(::recordLatency)
    private var graphJob: Job? = null
    private var orchestrator: SessionOrchestrator? = null
    private var stateJob: Job? = null
    private var resources: RuntimeResources? = null

    fun attach(audio: Flow<AudioChunk>) {
        graphJob?.cancel()
        graphJob = scope.launch {
            combine(settings.observeProfiles(), settings.observeRoutingPolicy()) { profiles, policy -> profiles to policy }
                .collect { (profiles, policy) -> rebuild(audio, profiles, policy) }
        }
    }

    /** Queues a manual explanation for an existing final utterance. */
    fun requestExplanation(utteranceId: String): Boolean =
        orchestrator?.requestExplanation(utteranceId) == true

    override fun close() {
        graphJob?.cancel()
        closeGraph()
        scope.cancel()
    }

    private fun rebuild(audio: Flow<AudioChunk>, profiles: List<ProviderProfile>, policy: RoutingPolicy?) {
        closeGraph()
        if (policy == null) {
            mutableState.value = SessionUiState()
            mutableDiagnostics.update { current ->
                current.copy(
                    networkQuality = NetworkQuality.Offline,
                    networkRttMs = null,
                    batteryPercent = 100,
                    thermalThrottling = false,
                    asrModelVersion = null,
                )
            }
            return
        }
        val enabled = profiles.filter(ProviderProfile::enabled).associateBy(ProviderProfile::uuid)
        val asrProfile = enabled[policy.asrPrimary]?.takeIf { ProviderKind.ASR in it.kinds }
        val chatProfiles = (listOf(policy.chatPrimary) + policy.chatFallback)
            .distinct().mapNotNull(enabled::get).filter { ProviderKind.CHAT in it.kinds }
        val validAsrProfile = asrProfile?.takeIf { it.toOpenAiConfig(settings, allowedCleartextHosts) != null }
        val validChatProfiles = chatProfiles.filter {
            it.chatModel?.isNotBlank() == true && it.toOpenAiConfig(settings, allowedCleartextHosts) != null
        }
        val built = RuntimeResources(
            asr = validAsrProfile?.toAsrProvider(),
            llms = validChatProfiles.mapNotNull(::toLlmProvider),
            localAsr = if (policy.asrFallbackToLocal) {
                LocalAsrProvider.create(appContext, modelInstaller = localAsrInstaller)
            } else {
                null
            },
            signals = AndroidRuntimeSignals(
                appContext,
                validChatProfiles.firstOrNull()?.baseUrl ?: validAsrProfile?.baseUrl,
            ),
        )
        resources = built
        built.signalJob = scope.launch {
            combine(
                built.signals.network,
                built.signals.networkRttMs,
                built.signals.batteryPercent,
                built.signals.thermalThrottling,
            ) { network, rttMs, battery, thermal ->
                AppRuntimeDiagnostics(network, rttMs, battery, thermal)
            }.collect { signals ->
                mutableDiagnostics.update { current ->
                    current.copy(
                        networkQuality = signals.networkQuality,
                        networkRttMs = signals.networkRttMs,
                        batteryPercent = signals.batteryPercent,
                        thermalThrottling = signals.thermalThrottling,
                    )
                }
            }
        }

        val cloudTranslation = TranslationAgent(
            built.llms.map { TranslationBackend(it.provider, it.model) },
            TranslationPrompt.fromAssets(appContext),
            localFallback = localTranslator,
            glossarySelector = liveGlossarySelector(),
        )
        val offlineTranslation = TranslationAgent(
            emptyList(),
            TranslationPrompt.fromAssets(appContext),
            localFallback = localTranslator,
            glossarySelector = liveGlossarySelector(),
        )
        val explanationAgent = built.llms.firstOrNull()?.let { backend ->
            ExplanationAgent(
                backend.provider,
                backend.model,
                explanationMemory,
                ExplanationAgent.promptFromAssets(appContext),
            )
        }
        built.explanation = explanationAgent
        val explanationRouter = CloudExplanationRouter(explanationAgent)
        val policyFlow = MutableStateFlow(policy)
        val localReady = MutableStateFlow(false)
        built.localAsr?.let { provider ->
            built.localWarmUp = scope.launch {
                if (provider.warmUp().isSuccess) localReady.value = true
            }
        }
        val segmentedAsr = built.asr?.let { provider ->
            SegmentingAsrProvider(
                { SherpaSileroVadScorer(appContext) },
                provider,
                streamFrames = validAsrProfile?.realtimeWsUrl?.isNotBlank() == true,
            )
        }
        built.segmentedAsr = segmentedAsr
        val runtime = SessionOrchestrator(
            audio = audio,
            policy = policyFlow,
            deviceStatus = MutableStateFlow(DeviceStatus.Ready),
            network = built.signals.network,
            localModelReady = localReady,
            batteryPercent = built.signals.batteryPercent,
            thermalThrottling = built.signals.thermalThrottling,
            asrResolver = AsrRouteResolver { route ->
                when (route) {
                    AsrRoute.Cloud, AsrRoute.CloudDegradedPartial -> segmentedAsr
                    AsrRoute.Local -> built.localAsr
                    AsrRoute.Stop -> null
                }
            },
            translationRouter = AgentTranslationRouter(cloudTranslation, offlineTranslation),
            explanationRouter = explanationRouter,
            snapshots = snapshots,
            terminologyEntries = terminologyEntries,
            latencyReporter = latencyReporter,
            failureReporter = failureReporter,
        )
        orchestrator = runtime
        val cloudAsrModel = built.asr?.let {
            validAsrProfile?.asrModel?.takeIf(String::isNotBlank) ?: OpenAiAsrProvider.DEFAULT_ASR_MODEL
        }
        val localAsrModel = built.localAsr?.let { LocalAsrModels.ZIPFORMER_ZH_14M_MOBILE.id }
        stateJob = scope.launch {
            runtime.state.collect { session ->
                mutableState.value = session
                mutableDiagnostics.update { current ->
                    current.copy(
                        asrModelVersion = resolveAsrModelVersion(
                            session.route?.asr,
                            cloudAsrModel,
                            localAsrModel,
                        ),
                    )
                }
            }
        }
    }

    private fun closeGraph() {
        stateJob?.cancel()
        stateJob = null
        orchestrator?.close()
        orchestrator = null
        resources?.close()
        resources = null
    }

    private fun ProviderProfile.toAsrProvider(): OpenAiAsrProvider? =
        toOpenAiConfig(settings, allowedCleartextHosts)?.let { OpenAiAsrProvider(uuid, it) }

    private fun toLlmProvider(profile: ProviderProfile): LlmBackend? {
        val config = profile.toOpenAiConfig(settings, allowedCleartextHosts) ?: return null
        val model = profile.chatModel?.takeIf(String::isNotBlank) ?: return null
        return LlmBackend(OpenAiLlmProvider(profile.uuid, config), model)
    }

    private fun liveGlossarySelector() = GlossarySelector { context ->
        ContextGlossarySelector.select(context, terminologyEntries.value)
    }

    private fun recordLatency(metric: PipelineLatencyMetric, durationNanos: Long) {
        val metrics = latencyMetrics.record(metric, durationNanos)
        mutableDiagnostics.update { current ->
            current.copy(
                asrFirstResultP50Ms = metrics.asrFirstResultP50Ms,
                asrFirstResultP95Ms = metrics.asrFirstResultP95Ms,
                translationP50Ms = metrics.translationP50Ms,
                translationP95Ms = metrics.translationP95Ms,
            )
        }
    }

    private data class LlmBackend(val provider: OpenAiLlmProvider, val model: String)

    private class RuntimeResources(
        val asr: OpenAiAsrProvider?,
        val llms: List<LlmBackend>,
        val localAsr: LocalAsrProvider?,
        val signals: AndroidRuntimeSignals,
    ) : Closeable {
        var segmentedAsr: SegmentingAsrProvider? = null
        var explanation: ExplanationAgent? = null
        var localWarmUp: Job? = null
        var signalJob: Job? = null

        override fun close() {
            signalJob?.cancel()
            localWarmUp?.cancel()
            explanation?.close()
            segmentedAsr?.close()
            if (segmentedAsr == null) asr?.close()
            llms.forEach { it.provider.close() }
            localAsr?.close()
            signals.close()
        }
    }
}

internal data class AppRuntimeDiagnostics(
    val networkQuality: NetworkQuality = NetworkQuality.Offline,
    val networkRttMs: Long? = null,
    val batteryPercent: Int = 100,
    val thermalThrottling: Boolean = false,
    val asrFirstResultP50Ms: Long? = null,
    val asrFirstResultP95Ms: Long? = null,
    val translationP50Ms: Long? = null,
    val translationP95Ms: Long? = null,
    val asrModelVersion: String? = null,
)

internal fun resolveAsrModelVersion(
    route: AsrRoute?,
    cloudModel: String?,
    localModel: String?,
): String? = when (route) {
    AsrRoute.Cloud,
    AsrRoute.CloudDegradedPartial,
    -> cloudModel
    AsrRoute.Local -> localModel
    AsrRoute.Stop,
    null,
    -> null
}

private class CloudExplanationRouter(
    private val agent: ExplanationAgent?,
) : ExplanationRouter {
    override val events: Flow<ExplanationEvent> = agent?.events ?: emptyFlow()

    override fun submit(route: MachineRoute, request: ExplanationRequest): Boolean =
        route == MachineRoute.Cloud && agent?.submit(request) == true
}

/** Applies VAD before streaming realtime frames or uploading completed cloud ASR segments. */
internal class SegmentingAsrProvider(
    private val scorerFactory: () -> VadScorer,
    private val delegate: AsrProvider,
    private val streamFrames: Boolean = false,
    private val segmentConfig: SegmentConfig = SegmentConfig(),
) : AsrProvider {
    override val id: String = delegate.id
    override val isOnline: Boolean = delegate.isOnline

    override fun transcribe(audio: Flow<AudioChunk>, options: AsrOptions): Flow<AsrEvent> =
        if (streamFrames) transcribeStreaming(audio, options) else transcribeSegments(audio, options)

    private fun transcribeSegments(audio: Flow<AudioChunk>, options: AsrOptions): Flow<AsrEvent> = channelFlow {
        val outputs = VadPipeline(scorerFactory(), segmentConfig).start(audio, this)
        outputs.segments.collect { segment ->
            val chunk = AudioChunk(segment.pcm, segment.startMs, sampleRate = 16_000, channels = 1)
            delegate.transcribe(flowOf(chunk), options).collect { send(it) }
        }
    }

    private fun transcribeStreaming(audio: Flow<AudioChunk>, options: AsrOptions): Flow<AsrEvent> = channelFlow {
        val scorer = scorerFactory()
        val sessions = Channel<Channel<AudioChunk>>(Channel.UNLIMITED)
        val worker = launch {
            for (session in sessions) {
                delegate.transcribe(session.receiveAsFlow(), options).collect { send(it) }
            }
        }
        val builder = SegmentBuilder(segmentConfig)
        val pendingFrames = mutableListOf<AudioChunk>()
        var currentSession: Channel<AudioChunk>? = null
        var confirmedSpeechMs = 0L
        scorer.reset()
        try {
            audio.collect { chunk ->
                val score = scorer.score(chunk)
                val step = builder.accept(chunk, score)
                step.speechFrame?.let { frame ->
                    if (score >= segmentConfig.speechThreshold) confirmedSpeechMs += frame.durationMs
                    val session = currentSession
                    if (session != null) {
                        session.send(frame)
                    } else {
                        pendingFrames += frame
                        if (confirmedSpeechMs >= segmentConfig.minSpeechMs) {
                            val opened = Channel<AudioChunk>(Channel.UNLIMITED)
                            currentSession = opened
                            sessions.send(opened)
                            pendingFrames.forEach { opened.send(it) }
                            pendingFrames.clear()
                        }
                    }
                }
                if (step.segmentEnded) {
                    currentSession?.close()
                    currentSession = null
                    pendingFrames.clear()
                    confirmedSpeechMs = 0L
                }
            }
        } finally {
            currentSession?.close()
            sessions.close()
            scorer.close()
        }
        worker.join()
    }

    override suspend fun warmUp(): Result<Unit> = delegate.warmUp()
    override fun close() = delegate.close()
}
