package dev.akasha.app

import dev.akasha.engine.pipeline.PipelineLatencyMetric
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AppLatencyMetricsTest {
    @Test
    fun `keeps asr and translation percentile windows independent`() {
        val metrics = AppLatencyMetrics(capacity = 4)

        metrics.record(PipelineLatencyMetric.AsrFirstResult, 10_000_000)
        metrics.record(PipelineLatencyMetric.AsrFirstResult, 30_000_000)
        val snapshot = metrics.record(PipelineLatencyMetric.TranslationFinal, 80_000_000)

        assertEquals(10, snapshot.asrFirstResultP50Ms)
        assertEquals(30, snapshot.asrFirstResultP95Ms)
        assertEquals(80, snapshot.translationP50Ms)
        assertEquals(80, snapshot.translationP95Ms)
    }
}
