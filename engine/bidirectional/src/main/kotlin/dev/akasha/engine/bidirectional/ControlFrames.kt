package dev.akasha.engine.bidirectional

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Half-duplex control frames for the bidirectional session (plan 11.2:
 * "说-听轮换" to keep Bluetooth HFP from full-duplex degradation).
 * Relayed subtitles/audio exist so the peer UI can mirror what its own
 * device produced; the S2S session itself runs locally on each device.
 */
@Serializable
sealed interface ControlFrame {
    @Serializable
    @SerialName("hello")
    data class Hello(val protocol: Int, val deviceId: String, val targetLanguage: String) : ControlFrame

    @Serializable
    @SerialName("welcome")
    data class Welcome(val protocol: Int, val deviceId: String, val targetLanguage: String) : ControlFrame

    @Serializable
    @SerialName("turn_request")
    data class TurnRequest(val requestId: String, val requestedAtMs: Long) : ControlFrame

    @Serializable
    @SerialName("turn_granted")
    data class TurnGranted(val requestId: String) : ControlFrame

    @Serializable
    @SerialName("turn_released")
    data class TurnReleased(val reason: String) : ControlFrame

    @Serializable
    @SerialName("subtitle")
    data class Subtitle(
        val utteranceId: String,
        val source: String,
        val translation: String,
        val isFinal: Boolean,
        val startMs: Long,
        val endMs: Long,
    ) : ControlFrame

    /** Translated voice for the peer's earphones; base64 24 kHz mono PCM16. */
    @Serializable
    @SerialName("remote_audio")
    data class RemoteAudio(val utteranceId: String, val pcmBase64: String, val isLast: Boolean) : ControlFrame

    @Serializable
    @SerialName("heartbeat")
    data class Heartbeat(val sentAtMs: Long) : ControlFrame
}

object ControlFrames {
    const val PROTOCOL_VERSION: Int = 1

    private val json = Json { classDiscriminator = "kind"; ignoreUnknownKeys = true }

    fun encode(frame: ControlFrame): ByteArray =
        json.encodeToString(ControlFrame.serializer(), frame).encodeToByteArray()

    /** Returns null for malformed frames; callers drop them and keep the link. */
    fun decode(frame: ByteArray): ControlFrame? = runCatching {
        json.decodeFromString(ControlFrame.serializer(), frame.decodeToString())
    }.getOrNull()
}
