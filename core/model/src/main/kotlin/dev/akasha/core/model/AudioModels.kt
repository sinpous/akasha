package dev.akasha.core.model

/** A mono PCM16 audio block captured at [sampleRate] Hz. */
data class AudioChunk(
    val pcm: ByteArray,
    val timestampMs: Long,
    val sampleRate: Int = 16_000,
    val channels: Int = 1,
) {
    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(channels > 0) { "channels must be positive" }
        require(pcm.size % 2 == 0) { "PCM16 data must contain complete samples" }
    }

    val durationMs: Long
        get() = pcm.size.toLong() * 1_000 / (sampleRate * channels * PCM16_BYTES)

    override fun equals(other: Any?): Boolean =
        other is AudioChunk &&
            pcm.contentEquals(other.pcm) &&
            timestampMs == other.timestampMs &&
            sampleRate == other.sampleRate &&
            channels == other.channels

    override fun hashCode(): Int =
        31 * (31 * (31 * pcm.contentHashCode() + timestampMs.hashCode()) + sampleRate) + channels

    private companion object {
        const val PCM16_BYTES = 2
    }
}

/** A synthesized mono PCM16 block ready for playback. */
data class PcmChunk(
    val pcm: ByteArray,
    val sampleRate: Int,
    val timestampMs: Long,
    val isLast: Boolean = false,
) {
    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(pcm.size % 2 == 0) { "PCM16 data must contain complete samples" }
    }

    override fun equals(other: Any?): Boolean =
        other is PcmChunk &&
            pcm.contentEquals(other.pcm) &&
            sampleRate == other.sampleRate &&
            timestampMs == other.timestampMs &&
            isLast == other.isLast

    override fun hashCode(): Int =
        31 * (31 * (31 * pcm.contentHashCode() + sampleRate) + timestampMs.hashCode()) + isLast.hashCode()
}

/** A VAD-delimited block of speech. */
data class Segment(
    val pcm: ByteArray,
    val startMs: Long,
    val endMs: Long,
    val isForcedCut: Boolean,
) {
    init {
        require(endMs >= startMs) { "endMs must not precede startMs" }
    }

    override fun equals(other: Any?): Boolean =
        other is Segment &&
            pcm.contentEquals(other.pcm) &&
            startMs == other.startMs &&
            endMs == other.endMs &&
            isForcedCut == other.isForcedCut

    override fun hashCode(): Int =
        31 * (31 * (31 * pcm.contentHashCode() + startMs.hashCode()) + endMs.hashCode()) +
            isForcedCut.hashCode()
}
