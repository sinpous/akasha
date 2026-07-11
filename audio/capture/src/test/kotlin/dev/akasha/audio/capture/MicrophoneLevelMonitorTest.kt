package dev.akasha.audio.capture

import dev.akasha.core.model.AudioChunk
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MicrophoneLevelMonitorTest {
    @Test
    fun `silence triggers warning only after complete window`() {
        val monitor = MicrophoneLevelMonitor(windowMs = 40)
        monitor.add(chunk(sample = 0))
        assertFalse(monitor.lowVolume.value)
        monitor.add(chunk(sample = 0))
        assertTrue(monitor.lowVolume.value)
    }

    @Test
    fun `audible signal clears previous low volume warning`() {
        val monitor = MicrophoneLevelMonitor(windowMs = 20)
        monitor.add(chunk(sample = 0))
        assertTrue(monitor.lowVolume.value)
        monitor.add(chunk(sample = 4_000))
        assertFalse(monitor.lowVolume.value)
    }

    @Test
    fun `software fallback preserves MVP audio`() {
        val input = chunk(sample = 42)
        assertTrue(DeferredSoftwareApm.process(input) === input)
    }

    private fun chunk(sample: Int): AudioChunk {
        val bytes = ByteArray(320 * 2)
        repeat(320) { index ->
            bytes[index * 2] = sample.toByte()
            bytes[index * 2 + 1] = (sample shr 8).toByte()
        }
        return AudioChunk(bytes, timestampMs = 0)
    }
}
