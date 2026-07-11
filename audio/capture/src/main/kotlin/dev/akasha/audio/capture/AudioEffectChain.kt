package dev.akasha.audio.capture

import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import java.io.Closeable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Platform preprocessing effects that can be independently enabled. */
data class AudioEffectSettings(
    val aecEnabled: Boolean = true,
    val noiseSuppressorEnabled: Boolean = true,
    val automaticGainEnabled: Boolean = true,
)

/** The observable state of an OEM audio effect. */
enum class AudioEffectStatus {
    UNSUPPORTED,
    DISABLED,
    ENABLED_UNVERIFIED,
    FAILED,
}

/** Current state of all microphone preprocessing effects. */
data class AudioEffectState(
    val aec: AudioEffectStatus = AudioEffectStatus.DISABLED,
    val noiseSuppressor: AudioEffectStatus = AudioEffectStatus.DISABLED,
    val automaticGain: AudioEffectStatus = AudioEffectStatus.DISABLED,
)

/** Owns system AEC, noise suppression and automatic gain effects for one audio session. */
class AudioEffectChain(
    audioSessionId: Int,
    settings: AudioEffectSettings = AudioEffectSettings(),
    factory: PlatformEffectFactory = AndroidPlatformEffectFactory,
) : Closeable {
    private val effects = mutableListOf<EffectHandle>()
    private val mutableState = MutableStateFlow(AudioEffectState())

    /** Effect status suitable for settings and diagnostics surfaces. */
    val state: StateFlow<AudioEffectState> = mutableState.asStateFlow()

    init {
        mutableState.value = AudioEffectState(
            aec = attach(EffectKind.AEC, settings.aecEnabled, audioSessionId, factory),
            noiseSuppressor = attach(EffectKind.NOISE_SUPPRESSOR, settings.noiseSuppressorEnabled, audioSessionId, factory),
            automaticGain = attach(EffectKind.AUTOMATIC_GAIN, settings.automaticGainEnabled, audioSessionId, factory),
        )
    }

    override fun close() {
        effects.forEach { runCatching { it.release() } }
        effects.clear()
    }

    private fun attach(
        kind: EffectKind,
        enabled: Boolean,
        sessionId: Int,
        factory: PlatformEffectFactory,
    ): AudioEffectStatus {
        if (!enabled) return AudioEffectStatus.DISABLED
        return try {
            if (!factory.isAvailable(kind)) return AudioEffectStatus.UNSUPPORTED
            val effect = factory.create(kind, sessionId) ?: return AudioEffectStatus.FAILED
            effects += effect
            if (effect.enable() == AudioEffect.SUCCESS) {
                // Android exposes the requested flag, but cannot verify the OEM DSP path.
                AudioEffectStatus.ENABLED_UNVERIFIED
            } else {
                AudioEffectStatus.FAILED
            }
        } catch (_: RuntimeException) {
            AudioEffectStatus.FAILED
        }
    }
}

/** Supported Android microphone effect types. */
enum class EffectKind { AEC, NOISE_SUPPRESSOR, AUTOMATIC_GAIN }

/** Minimal effect handle used to isolate OEM APIs in tests. */
interface EffectHandle {
    /** Requests that the platform effect be enabled. */
    fun enable(): Int

    /** Releases native effect resources. */
    fun release()
}

/** Creates platform effects after capability probing. */
interface PlatformEffectFactory {
    /** Whether Android reports [kind] as available. */
    fun isAvailable(kind: EffectKind): Boolean

    /** Creates [kind] for [audioSessionId], or null when the OEM rejects it. */
    fun create(kind: EffectKind, audioSessionId: Int): EffectHandle?
}

private object AndroidPlatformEffectFactory : PlatformEffectFactory {
    override fun isAvailable(kind: EffectKind): Boolean = when (kind) {
        EffectKind.AEC -> AcousticEchoCanceler.isAvailable()
        EffectKind.NOISE_SUPPRESSOR -> NoiseSuppressor.isAvailable()
        EffectKind.AUTOMATIC_GAIN -> AutomaticGainControl.isAvailable()
    }

    override fun create(kind: EffectKind, audioSessionId: Int): EffectHandle? {
        val effect = when (kind) {
            EffectKind.AEC -> AcousticEchoCanceler.create(audioSessionId)
            EffectKind.NOISE_SUPPRESSOR -> NoiseSuppressor.create(audioSessionId)
            EffectKind.AUTOMATIC_GAIN -> AutomaticGainControl.create(audioSessionId)
        } ?: return null
        return AndroidEffectHandle(effect)
    }
}

private class AndroidEffectHandle(private val effect: AudioEffect) : EffectHandle {
    override fun enable(): Int = effect.setEnabled(true)
    override fun release() = effect.release()
}
