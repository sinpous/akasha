package dev.akasha.audio.capture

import dev.akasha.core.model.AudioChunk

/** Software fallback contract for devices whose platform effects are unavailable. */
interface SoftwareApm {
    /** Processes one 16 kHz mono PCM16 chunk. */
    fun process(chunk: AudioChunk): AudioChunk
}

/** MVP pass-through; real WebRTC APM or RNNoise processing is scheduled for S19. */
object DeferredSoftwareApm : SoftwareApm {
    override fun process(chunk: AudioChunk): AudioChunk {
        // TODO(step="S19"): replace pass-through with WebRTC APM or RNNoise.
        return chunk
    }
}
