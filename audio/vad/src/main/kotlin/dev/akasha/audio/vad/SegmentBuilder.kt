package dev.akasha.audio.vad

import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.Segment
import java.io.ByteArrayOutputStream
import java.util.ArrayDeque

/** Tunable VAD segmentation thresholds. */
data class SegmentConfig(
    val speechThreshold: Float = 0.5f,
    val minSpeechMs: Long = 250,
    val minSilenceMs: Long = 600,
    val maxSegmentMs: Long = 12_000,
    val preRollMs: Long = 300,
) {
    init {
        require(speechThreshold in 0f..1f)
        require(minSpeechMs > 0 && minSilenceMs > 0 && maxSegmentMs > 0 && preRollMs >= 0)
    }
}

/** Result of consuming one VAD frame. */
data class SegmentStep(
    val speechFrame: AudioChunk? = null,
    val segment: Segment? = null,
    val segmentEnded: Boolean = false,
)

/** Stateful speech segmenter with pre-roll, silence termination and forced cuts. */
class SegmentBuilder(private val config: SegmentConfig = SegmentConfig()) {
    private val preRoll = ArrayDeque<AudioChunk>()
    private val segmentFrames = mutableListOf<AudioChunk>()
    private var speechStartMs: Long? = null
    private var lastSpeechEndMs: Long = 0
    private var silenceMs: Long = 0

    /** Consumes [chunk] and its [speechProbability]. */
    fun accept(chunk: AudioChunk, speechProbability: Float): SegmentStep {
        require(speechProbability in 0f..1f)
        val speaking = speechStartMs != null
        val isSpeech = speechProbability >= config.speechThreshold
        if (!speaking && !isSpeech) {
            addPreRoll(chunk)
            return SegmentStep()
        }
        if (!speaking) {
            segmentFrames += preRoll
            preRoll.clear()
            segmentFrames += chunk
            speechStartMs = chunk.timestampMs
            lastSpeechEndMs = chunk.timestampMs + chunk.durationMs
            silenceMs = 0
            return maybeForcedCut(chunk)
        }
        if (isSpeech) {
            segmentFrames += chunk
            lastSpeechEndMs = chunk.timestampMs + chunk.durationMs
            silenceMs = 0
            return maybeForcedCut(chunk)
        }
        silenceMs += chunk.durationMs
        if (silenceMs < config.minSilenceMs) return SegmentStep(speechFrame = chunk)
        val segment = finish(forced = false)
        addPreRoll(chunk)
        return SegmentStep(segment = segment, segmentEnded = true)
    }

    /** Flushes a final active segment at end of input. */
    fun finishInput(): Segment? = if (speechStartMs == null) null else finish(forced = false)

    /** Clears all buffered state. */
    fun reset() {
        preRoll.clear()
        segmentFrames.clear()
        speechStartMs = null
        silenceMs = 0
    }

    private fun maybeForcedCut(chunk: AudioChunk): SegmentStep {
        val start = speechStartMs ?: return SegmentStep(speechFrame = chunk)
        if (chunk.timestampMs + chunk.durationMs - start < config.maxSegmentMs) {
            return SegmentStep(speechFrame = chunk)
        }
        return SegmentStep(speechFrame = chunk, segment = finish(forced = true), segmentEnded = true)
    }

    private fun finish(forced: Boolean): Segment? {
        val actualSpeechStart = speechStartMs ?: return null
        val speechDuration = lastSpeechEndMs - actualSpeechStart
        val pcm = ByteArrayOutputStream().also { output -> segmentFrames.forEach { output.write(it.pcm) } }.toByteArray()
        val start = segmentFrames.firstOrNull()?.timestampMs ?: actualSpeechStart
        val end = lastSpeechEndMs
        reset()
        return if (speechDuration >= config.minSpeechMs) Segment(pcm, start, end, forced) else null
    }

    private fun addPreRoll(chunk: AudioChunk) {
        preRoll.addLast(chunk)
        var duration = preRoll.sumOf { it.durationMs }
        while (duration > config.preRollMs && preRoll.isNotEmpty()) {
            duration -= preRoll.removeFirst().durationMs
        }
    }
}
