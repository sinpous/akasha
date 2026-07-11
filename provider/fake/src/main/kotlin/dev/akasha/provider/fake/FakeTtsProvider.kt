package dev.akasha.provider.fake

import dev.akasha.core.model.PcmChunk
import dev.akasha.core.model.VoiceSpec
import dev.akasha.provider.api.TtsCapability
import dev.akasha.provider.api.TtsProvider
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

class FakeTtsProvider(
    override val id: String = "fake-tts",
    private val latencyMs: Long = 0,
    failAfter: Int? = null,
    errorRate: Double = 0.0,
    random: Random = Random.Default,
    private val sampleRate: Int = 16_000,
) : TtsProvider {
    override val capability = TtsCapability(streaming = true, offline = true, sampleRate = sampleRate)

    private val failure = FakeFailure(failAfter, errorRate, random)
    private val voice = VoiceSpec("fake-sine", "Fake 440 Hz", "zh-CN")

    init {
        require(latencyMs >= 0) { "latencyMs must be non-negative" }
        require(sampleRate > 0) { "sampleRate must be positive" }
    }

    override fun synthesize(text: String, voice: VoiceSpec): Flow<PcmChunk> = flow {
        delay(latencyMs)
        val totalSamples = sampleRate * text.length * MILLIS_PER_CHARACTER / 1_000
        val samplesPerChunk = sampleRate * CHUNK_MILLIS / 1_000
        var offset = 0
        var emitted = 0
        while (offset < totalSamples) {
            if (failure.shouldFail(emitted)) throw failure.error()
            val sampleCount = minOf(samplesPerChunk, totalSamples - offset)
            val pcm = sinePcm(offset, sampleCount)
            offset += sampleCount
            emit(
                PcmChunk(
                    pcm = pcm,
                    sampleRate = sampleRate,
                    timestampMs = (offset - sampleCount).toLong() * 1_000 / sampleRate,
                    isLast = offset == totalSamples,
                ),
            )
            emitted++
        }
    }

    override suspend fun availableVoices(): List<VoiceSpec> {
        delay(latencyMs)
        return listOf(voice)
    }

    private fun sinePcm(startSample: Int, sampleCount: Int): ByteArray = ByteArray(sampleCount * 2).also { bytes ->
        repeat(sampleCount) { index ->
            val value = (sin(2.0 * PI * FREQUENCY_HZ * (startSample + index) / sampleRate) * AMPLITUDE)
                .toInt()
                .toShort()
            bytes[index * 2] = value.toInt().toByte()
            bytes[index * 2 + 1] = (value.toInt() shr 8).toByte()
        }
    }

    private companion object {
        const val FREQUENCY_HZ = 440.0
        const val AMPLITUDE = 8_000
        const val MILLIS_PER_CHARACTER = 120
        const val CHUNK_MILLIS = 20
    }
}
