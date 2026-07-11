package dev.akasha.audio.capture

import android.media.audiofx.AudioEffect
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AudioEffectChainTest {
    @Test
    fun `unsupported AEC does not prevent other effects`() {
        val factory = FakeEffectFactory(unsupported = setOf(EffectKind.AEC))
        val chain = AudioEffectChain(audioSessionId = 7, factory = factory)

        assertEquals(AudioEffectStatus.UNSUPPORTED, chain.state.value.aec)
        assertEquals(AudioEffectStatus.ENABLED_UNVERIFIED, chain.state.value.noiseSuppressor)
        assertEquals(AudioEffectStatus.ENABLED_UNVERIFIED, chain.state.value.automaticGain)
        chain.close()
        assertEquals(2, factory.released)
    }

    @Test
    fun `disabled and failed effects are reported independently`() {
        val factory = FakeEffectFactory(failing = setOf(EffectKind.AUTOMATIC_GAIN))
        val chain = AudioEffectChain(
            audioSessionId = 9,
            settings = AudioEffectSettings(noiseSuppressorEnabled = false),
            factory = factory,
        )

        assertEquals(AudioEffectStatus.ENABLED_UNVERIFIED, chain.state.value.aec)
        assertEquals(AudioEffectStatus.DISABLED, chain.state.value.noiseSuppressor)
        assertEquals(AudioEffectStatus.FAILED, chain.state.value.automaticGain)
    }

    @Test
    fun `OEM probe exception degrades only that effect`() {
        val factory = FakeEffectFactory(throwing = setOf(EffectKind.AEC))
        val chain = AudioEffectChain(audioSessionId = 1, factory = factory)

        assertEquals(AudioEffectStatus.FAILED, chain.state.value.aec)
        assertEquals(AudioEffectStatus.ENABLED_UNVERIFIED, chain.state.value.noiseSuppressor)
    }

    private class FakeEffectFactory(
        private val unsupported: Set<EffectKind> = emptySet(),
        private val failing: Set<EffectKind> = emptySet(),
        private val throwing: Set<EffectKind> = emptySet(),
    ) : PlatformEffectFactory {
        var released = 0

        override fun isAvailable(kind: EffectKind): Boolean {
            if (kind in throwing) error("OEM failure")
            return kind !in unsupported
        }

        override fun create(kind: EffectKind, audioSessionId: Int): EffectHandle = object : EffectHandle {
            override fun enable(): Int = if (kind in failing) AudioEffect.ERROR else AudioEffect.SUCCESS
            override fun release() { released++ }
        }
    }
}
