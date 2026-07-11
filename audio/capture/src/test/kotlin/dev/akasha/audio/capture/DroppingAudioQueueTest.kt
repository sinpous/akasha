package dev.akasha.audio.capture

import dev.akasha.core.model.AudioChunk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DroppingAudioQueueTest {
    @Test
    fun `full queue drops oldest frame and increments counter`() {
        val queue = DroppingAudioQueue(2)
        queue.offer(chunk(1))
        queue.offer(chunk(2))
        queue.offer(chunk(3))

        assertEquals(1, queue.dropped.value)
        assertEquals(2, queue.poll()!!.timestampMs)
        assertEquals(3, queue.poll()!!.timestampMs)
    }

    @Test
    fun `clear removes buffered frames without changing drop count`() {
        val queue = DroppingAudioQueue(1)
        queue.offer(chunk(1))
        queue.clear()
        assertTrue(queue.poll() == null)
        assertEquals(0, queue.dropped.value)
    }

    @Test
    fun `capacity must be positive`() {
        assertThrows(IllegalArgumentException::class.java) { DroppingAudioQueue(0) }
    }

    private fun chunk(timestamp: Long) = AudioChunk(ByteArray(640), timestamp)
}
