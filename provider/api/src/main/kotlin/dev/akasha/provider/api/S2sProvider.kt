package dev.akasha.provider.api

import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.PcmChunk
import dev.akasha.core.model.ProviderError
import kotlinx.coroutines.flow.Flow

/**
 * Speech-to-speech translation provider: the low-latency bypass of the pipeline
 * (development plan 11.4). Input is 16 kHz mono PCM16 in 100-200 ms blocks;
 * implementations release session resources when the returned flow is cancelled.
 */
interface S2sProvider {
    val id: String
    val isOnline: Boolean

    val capability: S2sCapability

    /**
     * Opens one translation session for [audio] and streams every event of the
     * session until the audio flow ends, the provider fails, or the collector
     * cancels.
     */
    fun translate(audio: Flow<AudioChunk>, options: S2sOptions): Flow<S2sEvent>

    /** Opens and immediately finishes a session to validate endpoint and key. */
    suspend fun warmUp(): Result<Unit>

    /** Mid-session hot-word/glossary update; unsupported providers return failure. */
    suspend fun updateHotWords(hotWords: Map<String, String>): Result<Unit>

    fun close()
}

data class S2sOptions(
    val targetLanguage: String,
    val sourceLanguage: String? = null,
    val output: S2sOutput = S2sOutput.TextAndAudio,
    val voice: String? = null,
    val voiceClone: S2sVoiceClone = S2sVoiceClone.Off,
    val hotWords: Map<String, String> = emptyMap(),
)

enum class S2sOutput { TextOnly, TextAndAudio }

/** Speaker-voice preservation for the translated speech (plan 11.4). */
enum class S2sVoiceClone { Off, Once, Always }

data class S2sCapability(
    val targetLanguages: Set<String>,
    val audioOutputLanguages: Set<String>,
    val supportsSpeakerDetection: Boolean,
    val supportsMidSessionReconfigure: Boolean,
)

/**
 * One utterance lifecycle: SpeechStarted, then Source and Translation partials,
 * then finals, then Audio chunks (isLast on the final chunk), then
 * SpeechStopped. Events of different utterances may interleave; correlate by
 * [utteranceId].
 */
sealed interface S2sEvent {
    data class SpeechStarted(val utteranceId: String, val startMs: Long, val speakerId: String?) : S2sEvent
    data class SpeechStopped(val utteranceId: String, val endMs: Long) : S2sEvent
    data class SourcePartial(val utteranceId: String, val text: String) : S2sEvent
    data class SourceFinal(val utteranceId: String, val text: String) : S2sEvent
    data class TranslationPartial(val utteranceId: String, val text: String) : S2sEvent
    data class TranslationFinal(val utteranceId: String, val text: String) : S2sEvent

    /** Translated voice, 24 kHz mono PCM16. */
    data class Audio(val utteranceId: String, val chunk: PcmChunk) : S2sEvent

    data class Error(val cause: ProviderError, val recoverable: Boolean) : S2sEvent
}
