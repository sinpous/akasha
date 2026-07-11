package dev.akasha.core.common

import dev.akasha.core.model.AudioChunk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Test

class PcmRingBufferTest {
    @Test
    fun `retains at most thirty seconds and owns byte copies`() {
        val buffer = PcmRingBuffer()
        val bytes = ByteArray(16_000 * 2)
        repeat(35) { second -> buffer.append(AudioChunk(bytes, second * 1_000L)) }
        val snapshot = buffer.snapshot()
        assertEquals(30, snapshot.size)
        assertEquals(30_000, buffer.bufferedDurationMs)
        assertNotSame(bytes, snapshot.first().pcm)
    }
}
