package dev.akasha.feature.diagnostics

import android.os.SystemClock

/** Bounded monotonic-clock latency sampler for local P50/P95 diagnostics. */
class LatencyRecorder(
    private val elapsedRealtimeNanos: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val capacity: Int = 512,
) {
    private val samples = ArrayDeque<Long>()

    init { require(capacity > 0) }

    fun start(): Long = elapsedRealtimeNanos()

    fun finish(startedNanos: Long): Long =
        recordNanos((elapsedRealtimeNanos() - startedNanos).coerceAtLeast(0))

    /** Adds an already measured monotonic-clock duration to the bounded sample set. */
    @Synchronized
    fun recordNanos(durationNanos: Long): Long {
        val durationMs = durationNanos.coerceAtLeast(0) / 1_000_000
        if (samples.size == capacity) samples.removeFirst()
        samples.addLast(durationMs)
        return durationMs
    }

    @Synchronized
    fun percentile(percent: Int): Long? {
        require(percent in 0..100)
        if (samples.isEmpty()) return null
        val sorted = samples.sorted()
        val index = kotlin.math.ceil(percent / 100.0 * sorted.size).toInt().coerceAtLeast(1) - 1
        return sorted[index]
    }
}
