package dev.akasha.core.common

import dev.akasha.core.model.AudioChunk
import java.util.ArrayDeque

/** In-memory-only PCM diagnostic buffer capped by audio duration. */
class PcmRingBuffer(private val maxDurationMs: Long = 30_000) {
    private val chunks = ArrayDeque<AudioChunk>()
    private var durationMs = 0L

    init { require(maxDurationMs in 1..30_000) }

    @Synchronized
    fun append(chunk: AudioChunk) {
        chunks.addLast(chunk.copy(pcm = chunk.pcm.copyOf()))
        durationMs += chunk.durationMs
        while (durationMs > maxDurationMs && chunks.isNotEmpty()) {
            durationMs -= chunks.removeFirst().durationMs
        }
    }

    @Synchronized
    fun snapshot(): List<AudioChunk> = chunks.map { it.copy(pcm = it.pcm.copyOf()) }

    @Synchronized
    fun clear() {
        chunks.forEach { it.pcm.fill(0) }
        chunks.clear()
        durationMs = 0
    }

    val bufferedDurationMs: Long @Synchronized get() = durationMs
}
