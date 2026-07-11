package dev.akasha.provider.api

import dev.akasha.core.model.PcmChunk
import dev.akasha.core.model.VoiceSpec
import kotlinx.coroutines.flow.Flow

interface TtsProvider {
    val id: String
    val capability: TtsCapability

    /** Synthesizes a short sentence as a stream of PCM16 blocks. */
    fun synthesize(text: String, voice: VoiceSpec): Flow<PcmChunk>

    suspend fun availableVoices(): List<VoiceSpec>
}

data class TtsCapability(
    val streaming: Boolean,
    val offline: Boolean,
    val sampleRate: Int,
)
