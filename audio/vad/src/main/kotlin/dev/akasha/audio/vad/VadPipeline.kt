package dev.akasha.audio.vad

import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.Segment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/** Concurrent streaming-frame and complete-segment outputs. */
data class VadOutputs(
    val speechFrames: SharedFlow<AudioChunk>,
    val segments: SharedFlow<Segment>,
)

/** Runs VAD once and fans its results out to online and segment-based ASR consumers. */
class VadPipeline(
    private val scorer: VadScorer,
    private val config: SegmentConfig = SegmentConfig(),
) {
    /** Starts consuming [audio] in [scope]. */
    fun start(audio: Flow<AudioChunk>, scope: CoroutineScope): VadOutputs {
        val speechFrames = MutableSharedFlow<AudioChunk>(
            extraBufferCapacity = STREAM_BUFFER_FRAMES,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val segments = MutableSharedFlow<Segment>(extraBufferCapacity = SEGMENT_BUFFER)
        scope.launch {
            val builder = SegmentBuilder(config)
            scorer.reset()
            try {
                audio.collect { chunk ->
                    val step = builder.accept(chunk, scorer.score(chunk))
                    step.speechFrame?.let { speechFrames.emit(it) }
                    step.segment?.let { segments.emit(it) }
                }
                builder.finishInput()?.let { segments.emit(it) }
            } finally {
                scorer.close()
            }
        }
        return VadOutputs(speechFrames.asSharedFlow(), segments.asSharedFlow())
    }

    private companion object {
        const val STREAM_BUFFER_FRAMES = 100
        const val SEGMENT_BUFFER = 8
    }
}
