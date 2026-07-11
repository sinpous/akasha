package dev.akasha.engine.pipeline

import dev.akasha.core.database.SessionSnapshot
import dev.akasha.core.database.SessionSnapshotStore
import dev.akasha.core.database.SnapshotUtterance
import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.Utterance
import dev.akasha.engine.explanation.ExplanationEvent
import dev.akasha.engine.explanation.ExplanationRequest
import dev.akasha.engine.translation.ContextGlossarySelector
import dev.akasha.engine.translation.GlossaryEntry
import dev.akasha.engine.translation.TranslationEvent
import dev.akasha.provider.api.AsrEvent
import dev.akasha.provider.api.AsrOptions
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Coordinates capture output across independently observable ASR, translation, and explanation timelines. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionOrchestrator(
    audio: Flow<AudioChunk>,
    policy: StateFlow<dev.akasha.core.model.RoutingPolicy>,
    deviceStatus: StateFlow<DeviceStatus>,
    network: StateFlow<NetworkQuality>,
    private val localModelReady: StateFlow<Boolean>,
    batteryPercent: StateFlow<Int>,
    thermalThrottling: StateFlow<Boolean>,
    asrResolver: AsrRouteResolver,
    translationRouter: TranslationRouter,
    private val explanationRouter: ExplanationRouter,
    private val snapshots: SessionSnapshotStore,
    private val terminologyEntries: StateFlow<List<GlossaryEntry>> = MutableStateFlow(emptyList()),
    private val latencyReporter: PipelineLatencyReporter = PipelineLatencyReporter { _, _ -> },
    private val failureReporter: PipelineFailureReporter = PipelineFailureReporter { },
    private val elapsedRealtimeNanos: () -> Long = android.os.SystemClock::elapsedRealtimeNanos,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val snapshotIntervalMs: Long = 5_000,
) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val speakerDiarizer = SessionSpeakerDiarizer()
    private val forceLocalAsr = MutableStateFlow(false)
    private val mutableState = MutableStateFlow(SessionUiState())
    private val asrContext = MutableStateFlow("")
    val state: StateFlow<SessionUiState> = mutableState.asStateFlow()
    private val timedAsrKeys = linkedSetOf<String>()
    private val translationStartedNanos = ConcurrentHashMap<String, Long>()

    private val inputs = combine(policy, deviceStatus, network, localModelReady, batteryPercent) {
            routing, device, quality, local, battery ->
        RuntimeInputs(routing, device, quality, local, battery, thermalThrottling.value)
    }.combine(thermalThrottling) { value, thermal -> value.copy(thermalThrottling = thermal) }

    private val decisions = inputs.map { input ->
        RouteDecider.decide(
            RouteInputs(
                input.network,
                input.policy.offlineOnly,
                input.localModelReady,
                input.batteryPercent,
                input.thermalThrottling,
            ),
        ) to input.deviceStatus
    }.combine(forceLocalAsr) { (decision, device), forceLocal ->
        val effective = if (
            forceLocal && localModelReady.value && decision.asr != AsrRoute.Stop
        ) {
            decision.copy(asr = AsrRoute.Local, reason = RouteReason.ProviderFailure)
        } else decision
        effective to device
    }.distinctUntilChanged()

    private val asrEvents = combine(decisions, terminologyEntries, asrContext) { decisionAndDevice, entries, context ->
        decisionAndDevice to ContextGlossarySelector.select(context, entries).hotWords
    }.distinctUntilChanged().flatMapLatest { (decisionAndDevice, hotWords) ->
        val (decision, device) = decisionAndDevice
        updateRoute(decision, device)
        val provider = asrResolver.resolve(decision.asr) ?: return@flatMapLatest emptyFlow()
        provider.transcribe(
            audio,
            AsrOptions(
                hotWords = hotWords,
                eagerPartial = decision.asr != AsrRoute.CloudDegradedPartial,
            ),
        )
    }.onEach(::recordAsrTiming).shareIn(scope, SharingStarted.Eagerly, replay = 0)

    init {
        require(snapshotIntervalMs > 0)
        scope.launch { restoreSnapshot() }
        scope.launch { collectAsr() }
        scope.launch {
            decisions.flatMapLatest { (decision, _) -> translationRouter.translate(asrEvents, decision.translation) }
                .collect(::onTranslation)
        }
        scope.launch { explanationRouter.events.collect(::onExplanation) }
        scope.launch {
            while (true) {
                delay(snapshotIntervalMs)
                snapshots.save(mutableState.value.toSnapshot(nowMs()))
            }
        }
    }

    override fun close() {
        speakerDiarizer.close()
        scope.cancel()
    }

    /** Submits a user-requested explanation without blocking the ASR or translation timelines. */
    fun requestExplanation(utteranceId: String): Boolean {
        val current = mutableState.value
        val item = current.utterances.firstOrNull { it.utterance.id == utteranceId } ?: return false
        val route = current.route?.explanation ?: return false
        if (route == MachineRoute.Disabled ||
            item.asrState != AsrUiState.Final ||
            item.explainState == ExplainUiState.Pending
        ) {
            return false
        }
        updateItem(utteranceId) { it.copy(explainState = ExplainUiState.Pending) }
        val accepted = explanationRouter.submit(
            route,
            ExplanationRequest(
                utteranceId,
                item.utterance.sourceText,
                glossary = glossaryFor(item.utterance.sourceText),
                manual = true,
            ),
        )
        if (!accepted) {
            updateItem(utteranceId) { it.copy(explainState = ExplainUiState.Unavailable) }
        }
        return accepted
    }

    private suspend fun collectAsr() {
        asrEvents.collect { event ->
            when (event) {
                is AsrEvent.Partial -> upsertAsr(event.text, event.startMs, event.startMs, AsrUiState.Partial)
                is AsrEvent.Final -> {
                    upsertAsr(
                        event.text,
                        event.startMs,
                        event.endMs,
                        AsrUiState.Final,
                        speakerDiarizer.label(event.speakerId),
                    )
                    refreshAsrContext()
                    val decision = mutableState.value.route
                    if (decision != null && decision.explanation != MachineRoute.Disabled) {
                        updateItem(key(event.startMs)) { it.copy(explainState = ExplainUiState.Pending) }
                        val submitted = explanationRouter.submit(
                            decision.explanation,
                            ExplanationRequest(
                                key(event.startMs),
                                event.text,
                                glossary = glossaryFor(event.text),
                            ),
                        )
                        if (!submitted) {
                            updateItem(key(event.startMs)) { it.copy(explainState = ExplainUiState.Disabled) }
                        }
                    }
                }
                is AsrEvent.Error -> {
                    reportFailure(PipelineFailureMetric.AsrProvider)
                    val route = mutableState.value.route?.asr
                    if ((route == AsrRoute.Cloud || route == AsrRoute.CloudDegradedPartial) && localModelReady.value) {
                        forceLocalAsr.value = true
                    }
                }
            }
        }
    }

    private fun upsertAsr(
        text: String,
        startMs: Long,
        endMs: Long,
        asrState: AsrUiState,
        speakerLabel: String? = null,
    ) {
        val id = key(startMs)
        mutableState.update { current ->
            val existing = current.utterances.indexOfFirst { it.utterance.id == id }
            val previous = current.utterances.getOrNull(existing)
            val item = SessionUtterance(
                utterance = previous?.utterance?.copy(sourceText = text, endMs = endMs, speakerLabel = speakerLabel)
                    ?: Utterance(id, text, startMs = startMs, endMs = endMs, speakerLabel = speakerLabel),
                asrState = asrState,
                mtState = if (asrState == AsrUiState.Final) MtUiState.Pending else previous?.mtState ?: MtUiState.Disabled,
                explainState = previous?.explainState ?: ExplainUiState.Disabled,
            )
            val updated = current.utterances.toMutableList()
            if (existing >= 0) updated[existing] = item else updated += item
            current.copy(utterances = updated.takeLast(MAX_VISIBLE_UTTERANCES))
        }
    }

    private fun onTranslation(event: TranslationEvent) {
        recordTranslationTiming(event)
        if (!event.isDraft) {
            when (event) {
                is TranslationEvent.Dropped -> reportFailure(PipelineFailureMetric.TranslationDropped)
                is TranslationEvent.Unavailable -> reportFailure(PipelineFailureMetric.TranslationUnavailable)
                is TranslationEvent.Started,
                is TranslationEvent.Delta,
                is TranslationEvent.Completed,
                -> Unit
            }
        }
        updateItem(event.key) { item ->
            when (event) {
                is TranslationEvent.Started -> item.copy(mtState = if (event.isDraft) MtUiState.Draft else MtUiState.Pending)
                is TranslationEvent.Delta -> item.copy(
                    utterance = item.utterance.copy(translatedText = event.translatedText),
                    mtState = if (event.isDraft) MtUiState.Draft else MtUiState.Pending,
                )
                is TranslationEvent.Completed -> item.copy(
                    utterance = item.utterance.copy(translatedText = event.translatedText),
                    mtState = if (event.isDraft) MtUiState.Draft else MtUiState.Final,
                )
                is TranslationEvent.Unavailable,
                is TranslationEvent.Dropped,
                -> item.copy(mtState = MtUiState.Unavailable)
            }
        }
    }

    private fun recordAsrTiming(event: AsrEvent) {
        val startMs = when (event) {
            is AsrEvent.Partial -> event.startMs
            is AsrEvent.Final -> event.startMs
            is AsrEvent.Error -> return
        }
        val id = key(startMs)
        val now = elapsedRealtimeNanos()
        if (timedAsrKeys.add(id)) {
            val latestValidStartMs = now.coerceAtLeast(0) / NANOS_PER_MILLISECOND
            val capturedNanos = startMs.coerceIn(0, latestValidStartMs) * NANOS_PER_MILLISECOND
            latencyReporter.record(PipelineLatencyMetric.AsrFirstResult, (now - capturedNanos).coerceAtLeast(0))
            while (timedAsrKeys.size > MAX_TIMED_UTTERANCES) {
                timedAsrKeys.remove(timedAsrKeys.first())
            }
        }
        if (event is AsrEvent.Final) {
            translationStartedNanos[id] = now
            if (translationStartedNanos.size > MAX_TIMED_UTTERANCES) {
                translationStartedNanos.keys.firstOrNull()?.let(translationStartedNanos::remove)
            }
        }
    }

    private fun recordTranslationTiming(event: TranslationEvent) {
        if (event.isDraft) return
        when (event) {
            is TranslationEvent.Completed -> translationStartedNanos.remove(event.key)?.let { started ->
                latencyReporter.record(
                    PipelineLatencyMetric.TranslationFinal,
                    (elapsedRealtimeNanos() - started).coerceAtLeast(0),
                )
            }
            is TranslationEvent.Dropped,
            is TranslationEvent.Unavailable,
            -> translationStartedNanos.remove(event.key)
            is TranslationEvent.Started,
            is TranslationEvent.Delta,
            -> Unit
        }
    }

    private fun onExplanation(event: ExplanationEvent) {
        if (event is ExplanationEvent.Failed) reportFailure(PipelineFailureMetric.Explanation)
        updateItem(event.utteranceId) { item ->
            when (event) {
                is ExplanationEvent.Completed -> item.copy(
                    utterance = item.utterance.copy(explanation = event.explanation.summary),
                    explainState = ExplainUiState.Final,
                    explainedTerms = event.explanation.terms.map { SessionExplainedTerm(it.term, it.zh) },
                    clarifyQuestions = event.explanation.clarify,
                )
                is ExplanationEvent.Failed -> item.copy(explainState = ExplainUiState.Unavailable)
            }
        }
    }

    private fun updateItem(id: String, transform: (SessionUtterance) -> SessionUtterance) {
        mutableState.update { current ->
            val index = current.utterances.indexOfFirst { it.utterance.id == id }
            if (index < 0) return@update current
            val updated = current.utterances.toMutableList()
            updated[index] = transform(updated[index])
            current.copy(utterances = updated)
        }
    }

    private fun reportFailure(metric: PipelineFailureMetric) {
        try {
            failureReporter.record(metric)
        } catch (_: Exception) {
            // Diagnostics must never cancel recognition, translation, or explanation work.
        }
    }

    private fun glossaryFor(context: String): Map<String, String> =
        ContextGlossarySelector.select(context, terminologyEntries.value).translations

    private fun refreshAsrContext() {
        asrContext.value = mutableState.value.utterances.asSequence()
            .filter { it.asrState == AsrUiState.Final }
            .map { it.utterance.sourceText }
            .toList()
            .takeLast(ASR_CONTEXT_SIZE)
            .joinToString("\n")
    }

    private fun updateRoute(decision: RouteDecision, device: DeviceStatus) {
        mutableState.update { current ->
            current.copy(
                route = decision,
                deviceStatus = device,
                stoppedReason = decision.reason.takeIf { decision.asr == AsrRoute.Stop },
            )
        }
    }

    private suspend fun restoreSnapshot() {
        val snapshot = snapshots.latest() ?: return
        val cutoff = (snapshot.utterances.maxOfOrNull(SnapshotUtterance::endMs) ?: return) - RECOVERY_CONTEXT_MS
        val restored = snapshot.utterances.filter { it.endMs >= cutoff }.map(SnapshotUtterance::toUi)
        if (restored.isNotEmpty()) mutableState.update { current ->
            if (current.utterances.isEmpty()) current.copy(utterances = restored) else current
        }
        refreshAsrContext()
    }

    private fun key(startMs: Long) = "utterance-$startMs"

    private companion object {
        const val MAX_VISIBLE_UTTERANCES = 500
        const val MAX_TIMED_UTTERANCES = 1_024
        const val NANOS_PER_MILLISECOND = 1_000_000L
        const val RECOVERY_CONTEXT_MS = 30_000L
        const val ASR_CONTEXT_SIZE = 3
    }
}

private fun SessionUiState.toSnapshot(timestamp: Long) = SessionSnapshot(
    timestamp,
    utterances.map { item ->
        SnapshotUtterance(
            item.utterance.id,
            item.utterance.sourceText,
            item.utterance.translatedText,
            item.utterance.explanation,
            item.utterance.startMs,
            item.utterance.endMs,
            item.asrState.name,
            item.mtState.name,
            item.explainState.name,
        )
    },
)

private fun SnapshotUtterance.toUi() = SessionUtterance(
    Utterance(utteranceId, sourceText, translatedText, explanation, startMs, endMs),
    enumValueOf(asrState),
    enumValueOf(mtState),
    enumValueOf(explainState),
)
