package dev.akasha.app

import dev.akasha.audio.vad.VadScorer
import dev.akasha.core.model.AudioChunk
import dev.akasha.provider.api.AsrEvent
import dev.akasha.provider.api.AsrOptions
import dev.akasha.provider.api.AsrProvider
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SegmentingAsrProviderTest {
    @Test
    fun `only completed speech segments reach cloud asr`() = runTest {
        val scorer = MarkerScorer()
        val delegate = RecordingAsrProvider()
        val provider = SegmentingAsrProvider({ scorer }, delegate)
        val frames = buildList {
            repeat(13) { index -> add(chunk(index * 20L, speech = true)) }
            repeat(30) { index -> add(chunk((index + 13) * 20L, speech = false)) }
        }

        val events = provider.transcribe(flow { frames.forEach { emit(it) } }, AsrOptions()).take(1).toList()

        assertEquals(1, delegate.calls)
        assertEquals(260, delegate.received.single().durationMs)
        assertEquals(AsrEvent.Final("segment", 0, 260, null), events.single())
        assertTrue(scorer.closed)
    }

    @Test
    fun `realtime mode forwards frames before the vad segment closes`() = runTest {
        val scorer = MarkerScorer()
        val delegate = RecordingAsrProvider()
        val provider = SegmentingAsrProvider({ scorer }, delegate, streamFrames = true)

        val events = provider.transcribe(
            flow {
                repeat(13) { index -> emit(chunk(index * 20L, speech = true)) }
                awaitCancellation()
            },
            AsrOptions(),
        ).take(1).toList()

        assertEquals(1, delegate.calls)
        assertEquals(20, delegate.received.single().durationMs)
        assertEquals(AsrEvent.Final("segment", 0, 20, null), events.single())
        assertTrue(scorer.closed)
    }

    @Test
    fun `realtime mode discards speech shorter than the vad minimum`() = runTest {
        val scorer = MarkerScorer()
        val delegate = RecordingAsrProvider()
        val provider = SegmentingAsrProvider({ scorer }, delegate, streamFrames = true)
        val frames = buildList {
            repeat(10) { index -> add(chunk(index * 20L, speech = true)) }
            repeat(30) { index -> add(chunk((index + 10) * 20L, speech = false)) }
        }

        val events = provider.transcribe(flow { frames.forEach { emit(it) } }, AsrOptions()).toList()

        assertTrue(events.isEmpty())
        assertEquals(0, delegate.calls)
        assertTrue(scorer.closed)
    }

    private fun chunk(timestampMs: Long, speech: Boolean): AudioChunk =
        AudioChunk(ByteArray(640).also { if (speech) it[0] = 1 }, timestampMs)

    private class MarkerScorer : VadScorer {
        var closed = false
        override fun score(chunk: AudioChunk): Float = if (chunk.pcm[0].toInt() == 1) 1f else 0f
        override fun reset() = Unit
        override fun close() { closed = true }
    }

    private class RecordingAsrProvider : AsrProvider {
        override val id = "recording"
        override val isOnline = true
        var calls = 0
        val received = mutableListOf<AudioChunk>()

        override fun transcribe(audio: Flow<AudioChunk>, options: AsrOptions): Flow<AsrEvent> = flow {
            val chunk = audio.first()
            calls++
            received += chunk
            emit(AsrEvent.Final("segment", chunk.timestampMs, chunk.timestampMs + chunk.durationMs, null))
        }

        override suspend fun warmUp() = Result.success(Unit)
        override fun close() = Unit
    }
}
