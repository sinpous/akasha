package dev.akasha.provider.fake

import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.PcmChunk
import dev.akasha.core.model.ProviderError
import dev.akasha.provider.api.S2sCapability
import dev.akasha.provider.api.S2sEvent
import dev.akasha.provider.api.S2sOptions
import dev.akasha.provider.api.S2sProvider
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Deterministic scripted S2S session for tests and offline development.
 * Each collected audio chunk "starts an utterance"; [script] controls the
 * emitted event sequence per utterance.
 */
class FakeS2sProvider(
    override val id: String = "fake-s2s",
    private val latencyMs: Long = 0,
    private val script: (utteranceIndex: Int, options: S2sOptions) -> List<S2sEvent> = ::defaultScript,
    failAfter: Int? = null,
    errorRate: Double = 0.0,
    random: Random = Random.Default,
) : S2sProvider {

    override val isOnline: Boolean = false

    override val capability: S2sCapability = S2sCapability(
        targetLanguages = setOf("en", "zh", "ja"),
        audioOutputLanguages = setOf("en", "zh", "ja"),
        supportsSpeakerDetection = true,
        supportsMidSessionReconfigure = true,
    )

    private val closed = AtomicBoolean(false)
    private val failure = FakeFailure(failAfter, errorRate, random)
    private var lastHotWords: Map<String, String> = emptyMap()

    init {
        require(latencyMs >= 0) { "latencyMs must be non-negative" }
    }

    fun lastSubmittedHotWords(): Map<String, String> = lastHotWords

    override fun translate(audio: Flow<AudioChunk>, options: S2sOptions): Flow<S2sEvent> = flow {
        if (closed.get()) {
            emit(closedEvent())
            return@flow
        }
        var started = 0
        audio.collect {
            started++
            if (failure.shouldFail(started - 1)) {
                emit(S2sEvent.Error(failure.error(), recoverable = true))
                return@collect
            }
            if (latencyMs > 0) delay(latencyMs)
            script(started, options).forEach { event -> emit(event) }
        }
    }

    override suspend fun warmUp(): Result<Unit> =
        if (closed.get()) Result.failure(closedError()) else Result.success(Unit)

    override suspend fun updateHotWords(hotWords: Map<String, String>): Result<Unit> {
        if (closed.get()) return Result.failure(closedError())
        lastHotWords = hotWords
        return Result.success(Unit)
    }

    override fun close() {
        closed.set(true)
    }

    private fun closedError() = ProviderError(ProviderError.Code.CLOSED, "provider closed", retryable = false)

    private fun closedEvent() = S2sEvent.Error(closedError(), recoverable = false)

    companion object {
        /** One synthetic utterance: source partial/final, translation partial/final, one audio chunk. */
        fun defaultScript(index: Int, options: S2sOptions): List<S2sEvent> {
            val id = "utt-$index"
            return listOf(
                S2sEvent.SpeechStarted(id, (index - 1) * 2_000L, null),
                S2sEvent.SourcePartial(id, "原文片段 $index"),
                S2sEvent.SourceFinal(id, "原文片段 $index"),
                S2sEvent.TranslationPartial(id, "translation $index"),
                S2sEvent.TranslationFinal(id, "translation $index to ${options.targetLanguage}"),
                S2sEvent.Audio(id, PcmChunk(SILENCE, 24_000, (index - 1) * 2_000L)),
                S2sEvent.Audio(id, PcmChunk(SILENCE, 24_000, (index - 1) * 2_000L, isLast = true)),
                S2sEvent.SpeechStopped(id, index * 2_000L - 500),
            )
        }

        private val SILENCE = ByteArray(240)
    }
}
