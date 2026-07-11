package dev.akasha.app

import dev.akasha.engine.pipeline.PipelineLatencyMetric
import dev.akasha.feature.diagnostics.LatencyRecorder

internal data class AppLatencySnapshot(
    val asrFirstResultP50Ms: Long?,
    val asrFirstResultP95Ms: Long?,
    val translationP50Ms: Long?,
    val translationP95Ms: Long?,
)

/** Keeps bounded ASR and translation latency distributions separate. */
internal class AppLatencyMetrics(capacity: Int = 512) {
    private val asrFirstResult = LatencyRecorder(capacity = capacity)
    private val translation = LatencyRecorder(capacity = capacity)

    @Synchronized
    fun record(metric: PipelineLatencyMetric, durationNanos: Long): AppLatencySnapshot {
        when (metric) {
            PipelineLatencyMetric.AsrFirstResult -> asrFirstResult.recordNanos(durationNanos)
            PipelineLatencyMetric.TranslationFinal -> translation.recordNanos(durationNanos)
        }
        return AppLatencySnapshot(
            asrFirstResult.percentile(50),
            asrFirstResult.percentile(95),
            translation.percentile(50),
            translation.percentile(95),
        )
    }
}
