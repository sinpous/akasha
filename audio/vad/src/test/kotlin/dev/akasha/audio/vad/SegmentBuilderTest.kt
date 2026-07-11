package dev.akasha.audio.vad

import dev.akasha.core.model.AudioChunk
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SegmentBuilderTest {
    @Test
    fun `fixed wav yields exactly three segments within boundary tolerance`() {
        val pcm = readWavPcm("/three_utterances.wav")
        val builder = SegmentBuilder()
        val segments = pcm.toChunks().mapNotNull { chunk -> builder.accept(chunk, energyScore(chunk)).segment }.toMutableList()
        builder.finishInput()?.let(segments::add)

        assertEquals(3, segments.size)
        val expected = listOf(0L to 1_100L, 1_600L to 2_800L, 3_300L to 4_400L)
        segments.zip(expected).forEach { (segment, boundary) ->
            assertTrue(abs(segment.startMs - boundary.first) < 150, "start=${segment.startMs}")
            assertTrue(abs(segment.endMs - boundary.second) < 150, "end=${segment.endMs}")
            assertFalse(segment.isForcedCut)
        }
    }

    @Test
    fun `continuous speech is force cut at maximum duration`() {
        val builder = SegmentBuilder(SegmentConfig(minSpeechMs = 20, maxSegmentMs = 100))
        val segment = (0L until 120L step 20).firstNotNullOfOrNull { timestamp ->
            builder.accept(chunk(timestamp, sample = 5_000), 0.9f).segment
        }

        assertTrue(segment?.isForcedCut == true)
        assertEquals(100, segment?.endMs)
    }

    @Test
    fun `short noise burst is discarded`() {
        val builder = SegmentBuilder()
        repeat(10) { builder.accept(chunk(it * 20L, sample = 5_000), 0.9f) }
        var result: dev.akasha.core.model.Segment? = null
        repeat(30) { result = builder.accept(chunk(200 + it * 20L, sample = 0), 0.0f).segment ?: result }
        assertEquals(null, result)
    }

    private fun ByteArray.toChunks(): List<AudioChunk> = asList().chunked(FRAME_BYTES).mapIndexed { index, values ->
        AudioChunk(values.map(Byte::toByte).toByteArray(), timestampMs = index * 20L)
    }

    private fun energyScore(chunk: AudioChunk): Float {
        val samples = ByteBuffer.wrap(chunk.pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        var sum = 0.0
        while (samples.hasRemaining()) {
            val normalized = samples.get() / Short.MAX_VALUE.toDouble()
            sum += normalized * normalized
        }
        return if (sum / (chunk.pcm.size / 2) > 0.001) 0.9f else 0.0f
    }

    private fun readWavPcm(resource: String): ByteArray {
        val wav = requireNotNull(javaClass.getResourceAsStream(resource)).readBytes()
        var offset = 12
        while (offset + 8 <= wav.size) {
            val name = wav.copyOfRange(offset, offset + 4).decodeToString()
            val size = ByteBuffer.wrap(wav, offset + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (name == "data") return wav.copyOfRange(offset + 8, offset + 8 + size)
            offset += 8 + size + (size and 1)
        }
        error("WAV has no data chunk")
    }

    private fun chunk(timestampMs: Long, sample: Int): AudioChunk {
        val pcm = ByteArray(FRAME_BYTES)
        repeat(FRAME_SAMPLES) { index ->
            pcm[index * 2] = sample.toByte()
            pcm[index * 2 + 1] = (sample shr 8).toByte()
        }
        return AudioChunk(pcm, timestampMs)
    }

    private companion object {
        const val FRAME_SAMPLES = 320
        const val FRAME_BYTES = FRAME_SAMPLES * 2
    }
}
