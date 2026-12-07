package dev.akasha.core.datastore

import dev.akasha.core.datastore.proto.ProviderKindProto
import dev.akasha.core.datastore.proto.ProviderProfileProto
import dev.akasha.core.datastore.proto.RoutingPolicyProto
import dev.akasha.core.model.ProviderKind
import dev.akasha.core.model.ProviderProfile
import dev.akasha.core.model.RoutingPolicy

internal fun ProviderProfile.toProto(): ProviderProfileProto = ProviderProfileProto.newBuilder()
    .setUuid(uuid)
    .setDisplayName(displayName)
    .setBaseUrl(baseUrl)
    .setApiKeyRef(apiKeyRef)
    .setKind(kind.toProto())
    .putAllExtraHeaders(extraHeaders)
    .setTimeoutMs(timeoutMs)
    .setEnabled(enabled)
    .addAllKinds(kinds.map { it.toProto() })
    .apply {
        this@toProto.chatModel?.let(::setChatModel)
        this@toProto.asrModel?.let(::setAsrModel)
        this@toProto.ttsModel?.let(::setTtsModel)
        this@toProto.ttsVoice?.let(::setTtsVoice)
        this@toProto.realtimeWsUrl?.let(::setRealtimeWsUrl)
        this@toProto.s2sModel?.let(::setS2SModel)
    }
    .build()

internal fun ProviderProfileProto.toDomain(): ProviderProfile = ProviderProfile(
    uuid = uuid,
    displayName = displayName,
    baseUrl = baseUrl,
    apiKeyRef = apiKeyRef,
    kind = kind.toDomain(),
    chatModel = if (hasChatModel()) chatModel else null,
    asrModel = if (hasAsrModel()) asrModel else null,
    ttsModel = if (hasTtsModel()) ttsModel else null,
    ttsVoice = if (hasTtsVoice()) ttsVoice else null,
    extraHeaders = extraHeadersMap,
    timeoutMs = timeoutMs,
    enabled = enabled,
    kinds = kindsList.takeIf { it.isNotEmpty() }?.mapTo(linkedSetOf()) { it.toDomain() } ?: setOf(kind.toDomain()),
    realtimeWsUrl = if (hasRealtimeWsUrl()) realtimeWsUrl else null,
    s2sModel = if (hasS2SModel()) s2SModel else null,
)

internal fun RoutingPolicy.toProto(): RoutingPolicyProto = RoutingPolicyProto.newBuilder()
    .setChatPrimary(chatPrimary)
    .addAllChatFallback(chatFallback)
    .setAsrPrimary(asrPrimary)
    .setAsrFallbackToLocal(asrFallbackToLocal)
    .setTtsPrimary(ttsPrimary)
    .setTtsFallbackToSystem(ttsFallbackToSystem)
    .setOfflineOnly(offlineOnly)
    .build()

internal fun RoutingPolicyProto.toDomain(): RoutingPolicy = RoutingPolicy(
    chatPrimary = chatPrimary,
    chatFallback = chatFallbackList,
    asrPrimary = asrPrimary,
    asrFallbackToLocal = asrFallbackToLocal,
    ttsPrimary = ttsPrimary,
    ttsFallbackToSystem = ttsFallbackToSystem,
    offlineOnly = offlineOnly,
)

private fun ProviderKind.toProto(): ProviderKindProto = when (this) {
    ProviderKind.CHAT -> ProviderKindProto.PROVIDER_KIND_CHAT
    ProviderKind.ASR -> ProviderKindProto.PROVIDER_KIND_ASR
    ProviderKind.TTS -> ProviderKindProto.PROVIDER_KIND_TTS
    ProviderKind.S2S -> ProviderKindProto.PROVIDER_KIND_S2S
}

private fun ProviderKindProto.toDomain(): ProviderKind = when (this) {
    ProviderKindProto.PROVIDER_KIND_CHAT -> ProviderKind.CHAT
    ProviderKindProto.PROVIDER_KIND_ASR -> ProviderKind.ASR
    ProviderKindProto.PROVIDER_KIND_TTS -> ProviderKind.TTS
    ProviderKindProto.PROVIDER_KIND_S2S -> ProviderKind.S2S
    ProviderKindProto.PROVIDER_KIND_UNSPECIFIED,
    ProviderKindProto.UNRECOGNIZED,
    -> error("Unsupported provider kind: $this")
}
