package dev.akasha.audio.vad

import dev.akasha.core.model.AudioChunk
import java.io.Closeable

/** Produces a speech probability for each 16 kHz mono PCM16 frame. */
interface VadScorer : Closeable {
    /** Returns a probability in the inclusive 0..1 range. */
    fun score(chunk: AudioChunk): Float

    /** Resets recurrent model state at a stream boundary. */
    fun reset()

    override fun close()
}
