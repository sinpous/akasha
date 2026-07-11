package dev.akasha.engine.pipeline

import dev.akasha.core.model.RoutingPolicy
import dev.akasha.core.model.Utterance
import dev.akasha.engine.explanation.ExplanationEvent
import dev.akasha.engine.explanation.ExplanationRequest
import dev.akasha.engine.translation.TranslationAgent
import dev.akasha.engine.translation.TranslationEvent
import dev.akasha.provider.api.AsrEvent
import dev.akasha.provider.api.AsrProvider
import kotlinx.coroutines.flow.Flow

enum class AsrUiState { Partial, Final, Error }
enum class MtUiState { Pending, Draft, Final, Unavailable, Disabled }
enum class ExplainUiState { Pending, Final, Unavailable, Disabled }
enum class DeviceStatus { Ready, RouteChanging, Unavailable }

/** Text-free latency measurements emitted by the live pipeline. */
enum class PipelineLatencyMetric { AsrFirstResult, TranslationFinal }

/** Receives monotonic-clock durations without exposing recognized or translated text. */
fun interface PipelineLatencyReporter {
    fun record(metric: PipelineLatencyMetric, durationNanos: Long)
}

/** Text-free pipeline failure categories used by diagnostics and anonymous aggregates. */
enum class PipelineFailureMetric { AsrProvider, TranslationDropped, TranslationUnavailable, Explanation }

fun interface PipelineFailureReporter {
    fun record(metric: PipelineFailureMetric)
}

data class SessionUtterance(
    val utterance: Utterance,
    val asrState: AsrUiState,
    val mtState: MtUiState,
    val explainState: ExplainUiState,
    val explainedTerms: List<SessionExplainedTerm> = emptyList(),
    val clarifyQuestions: List<String> = emptyList(),
)

data class SessionExplainedTerm(val term: String, val explanationZh: String)

data class SessionUiState(
    val utterances: List<SessionUtterance> = emptyList(),
    val route: RouteDecision? = null,
    val deviceStatus: DeviceStatus = DeviceStatus.Ready,
    val stoppedReason: RouteReason? = null,
)

data class RuntimeInputs(
    val policy: RoutingPolicy,
    val deviceStatus: DeviceStatus,
    val network: NetworkQuality,
    val localModelReady: Boolean,
    val batteryPercent: Int,
    val thermalThrottling: Boolean,
)

fun interface AsrRouteResolver {
    fun resolve(route: AsrRoute): AsrProvider?
}

fun interface TranslationRouter {
    fun translate(events: Flow<AsrEvent>, route: MachineRoute): Flow<TranslationEvent>
}

class AgentTranslationRouter(
    private val cloud: TranslationAgent,
    private val local: TranslationAgent,
) : TranslationRouter {
    override fun translate(events: Flow<AsrEvent>, route: MachineRoute): Flow<TranslationEvent> = when (route) {
        MachineRoute.Cloud -> cloud.translate(events)
        MachineRoute.Local -> local.translate(events)
        MachineRoute.Disabled -> kotlinx.coroutines.flow.emptyFlow()
    }
}

interface ExplanationRouter {
    val events: Flow<ExplanationEvent>
    fun submit(route: MachineRoute, request: ExplanationRequest): Boolean
}
