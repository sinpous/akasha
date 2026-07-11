package dev.akasha.audio.capture

import dev.akasha.core.model.AudioChunk
import java.io.Closeable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** The source currently owned by the foreground capture service. */
enum class CaptureSourceMode { Microphone, Playback }

/** Captures 16 kHz mono PCM16 blocks in 20 ms frames. */
interface AudioCaptureSource : Closeable {
    /** Hardware session id used by platform audio effects. */
    val audioSessionId: Int

    /** Number of oldest frames discarded because the two-second queue was full. */
    val droppedChunks: StateFlow<Long>

    /** Live state of platform microphone effects. */
    val effectState: StateFlow<AudioEffectState>

    /** Whether the latest complete 30-second window was below -45 dBFS. */
    val lowVolume: StateFlow<Boolean>

    /** Aggregate software preprocessing state, when this source uses one. */
    val softwareApmDiagnostics: SoftwareApmDiagnostics?
        get() = null

    /** Starts capture when collected and releases all resources when collection ends. */
    fun audioChunks(): Flow<AudioChunk>
}

/** Signals that the device cannot initialize or continue microphone capture. */
open class AudioCaptureException(message: String) : IllegalStateException(message)
