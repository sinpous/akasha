package dev.akasha.feature.settings

import dev.akasha.core.model.ProviderKind
import dev.akasha.core.model.ProviderProfile
import java.util.UUID

internal data class HeaderField(
    val id: String = UUID.randomUUID().toString(),
    val key: String = "",
    val value: String = "",
)

internal data class ProviderEditor(
    val uuid: String = UUID.randomUUID().toString(),
    val displayName: String = "",
    val baseUrl: String = "",
    val apiKeyRef: String = "",
    val apiKey: String = "",
    val kinds: Set<ProviderKind> = setOf(ProviderKind.CHAT),
    val chatModel: String = "",
    val asrModel: String = "",
    val realtimeWsUrl: String = "",
    val ttsModel: String = "",
    val ttsVoice: String = "",
    val s2sModel: String = "",
    val headers: List<HeaderField> = emptyList(),
    val enabled: Boolean = true,
) {
    fun toProfile(timeoutMs: Long = 30_000): ProviderProfile {
        val primaryKind = kinds.firstOrNull() ?: ProviderKind.CHAT
        return ProviderProfile(
            uuid = uuid,
            displayName = displayName.trim(),
            baseUrl = baseUrl.trim(),
            apiKeyRef = apiKeyRef,
            kind = primaryKind,
            chatModel = chatModel.trim().ifEmpty { null },
            asrModel = asrModel.trim().ifEmpty { null },
            realtimeWsUrl = realtimeWsUrl.trim().takeIf {
                (ProviderKind.ASR in kinds || ProviderKind.S2S in kinds) && it.isNotEmpty()
            },
            ttsModel = ttsModel.trim().ifEmpty { null },
            ttsVoice = ttsVoice.trim().ifEmpty { null },
            s2sModel = s2sModel.trim().ifEmpty { null },
            extraHeaders = headers
                .map { it.key.trim() to it.value.trim() }
                .filter { (key, _) -> key.isNotEmpty() }
                .toMap(),
            timeoutMs = timeoutMs,
            enabled = enabled,
            kinds = kinds,
        )
    }

    companion object {
        fun from(profile: ProviderProfile): ProviderEditor = ProviderEditor(
            uuid = profile.uuid,
            displayName = profile.displayName,
            baseUrl = profile.baseUrl,
            apiKeyRef = profile.apiKeyRef,
            kinds = profile.kinds,
            chatModel = profile.chatModel.orEmpty(),
            asrModel = profile.asrModel.orEmpty(),
            realtimeWsUrl = profile.realtimeWsUrl.orEmpty(),
            ttsModel = profile.ttsModel.orEmpty(),
            ttsVoice = profile.ttsVoice.orEmpty(),
            s2sModel = profile.s2sModel.orEmpty(),
            headers = profile.extraHeaders.map { (key, value) -> HeaderField(key = key, value = value) },
            enabled = profile.enabled,
        )
    }
}
