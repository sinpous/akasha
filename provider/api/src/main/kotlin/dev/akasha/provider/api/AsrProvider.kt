package dev.akasha.provider.api

import dev.akasha.core.model.AsrError
import dev.akasha.core.model.AudioChunk
import kotlinx.coroutines.flow.Flow

interface AsrProvider {
    val id: String
    val isOnline: Boolean

    /**
     * Input is 16 kHz mono PCM16 in 100-200 ms blocks. Implementations release
     * session resources when the upstream flow is cancelled.
     */
    fun transcribe(audio: Flow<AudioChunk>, options: AsrOptions): Flow<AsrEvent>

    suspend fun warmUp(): Result<Unit>
    fun close()
}

sealed interface AsrEvent {
    data class Partial(val text: String, val startMs: Long) : AsrEvent
    data class Final(
        val text: String,
        val startMs: Long,
        val endMs: Long,
        val confidence: Float?,
        val speakerId: String? = null,
    ) : AsrEvent
    data class Error(val cause: AsrError, val recoverable: Boolean) : AsrEvent
}

data class AsrOptions(
    val language: String = "zh",
    val hotWords: List<String> = emptyList(),
    val enablePunctuation: Boolean = true,
    val eagerPartial: Boolean = true,
)
