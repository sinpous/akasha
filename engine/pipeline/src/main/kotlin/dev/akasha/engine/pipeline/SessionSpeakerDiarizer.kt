package dev.akasha.engine.pipeline

/** Ephemeral cloud-speaker mapping. No acoustic feature or voiceprint is stored. */
class SessionSpeakerDiarizer : AutoCloseable {
    private val speakers = linkedMapOf<String, String>()

    @Synchronized
    fun label(cloudSpeakerId: String?): String? {
        val id = cloudSpeakerId?.trim()?.takeIf(String::isNotEmpty) ?: return null
        return speakers.getOrPut(id) {
            "Speaker ${('A'.code + speakers.size.coerceAtMost(MAX_SPEAKERS - 1)).toChar()}"
        }
    }

    @Synchronized override fun close() = speakers.clear()

    private companion object { const val MAX_SPEAKERS = 3 }
}
