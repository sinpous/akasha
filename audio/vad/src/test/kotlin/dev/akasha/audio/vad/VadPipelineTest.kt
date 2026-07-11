package dev.akasha.audio.vad

import app.cash.turbine.testIn
import app.cash.turbine.turbineScope
import dev.akasha.core.model.AudioChunk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class VadPipelineTest {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `pipeline emits speech frames and complete segment`() = runTest {
        val chunks = (0L until 1_000L step 20).map { timestamp -> chunk(timestamp) }
        val scorer = SequenceScorer(List(20) { 0f } + List(30) { 0.9f })
        val outputs = VadPipeline(
            scorer,
            SegmentConfig(minSpeechMs = 20, minSilenceMs = 40, preRollMs = 40),
        ).start(flowOf(*chunks.toTypedArray()), backgroundScope)

        turbineScope {
            val frames = outputs.speechFrames.testIn(backgroundScope)
            val segments = outputs.segments.testIn(backgroundScope)
            runCurrent()

            repeat(30) { frames.awaitItem() }
            assertEquals(1_000, segments.awaitItem().endMs)
            frames.cancelAndIgnoreRemainingEvents()
            segments.cancelAndIgnoreRemainingEvents()
        }
        assertEquals(true, scorer.closed)
    }

    private fun chunk(timestampMs: Long) = AudioChunk(ByteArray(640), timestampMs)

    private class SequenceScorer(private val values: List<Float>) : VadScorer {
        private var index = 0
        var closed = false
        override fun score(chunk: AudioChunk): Float = values[index++]
        override fun reset() { index = 0 }
        override fun close() { closed = true }
    }
}
