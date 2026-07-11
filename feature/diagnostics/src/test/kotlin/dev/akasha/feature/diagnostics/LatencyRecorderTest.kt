package dev.akasha.feature.diagnostics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LatencyRecorderTest {
    @Test fun `uses monotonic nanos and calculates percentiles`() {
        var now = 1_000_000_000L
        val recorder = LatencyRecorder({ now }, capacity = 20)
        repeat(20) { index ->
            val started = recorder.start()
            now += (index + 1) * 1_000_000L
            recorder.finish(started)
        }
        assertEquals(10, recorder.percentile(50))
        assertEquals(19, recorder.percentile(95))
    }
}
