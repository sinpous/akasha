package dev.akasha.app

import dev.akasha.core.common.NetworkEndpointPolicy
import dev.akasha.core.datastore.BaseUrlValidation
import dev.akasha.core.datastore.BaseUrlValidator
import dev.akasha.core.datastore.SettingsRepository
import dev.akasha.core.model.ProviderProfile
import dev.akasha.provider.openai.OpenAiConfig
import dev.akasha.provider.s2s.QwenS2sConfig
import java.net.URI

/** Resolves a persisted profile into a transport config only at the point of use. */
internal fun ProviderProfile.toOpenAiConfig(
    settings: SettingsRepository,
    allowedCleartextHosts: Set<String> = emptySet(),
): OpenAiConfig? {
    val validatedUrl = (BaseUrlValidator.validate(baseUrl, allowedCleartextHosts) as? BaseUrlValidation.Valid)?.url
        ?: return null
    val key = apiKeyRef.takeIf(String::isNotBlank)?.let(settings::getApiKey).orEmpty()
    val keylessLocalEndpoint = validatedUrl.scheme == "http" &&
        NetworkEndpointPolicy.isCleartextHostAllowed(validatedUrl.host)
    if (key.isBlank() && !keylessLocalEndpoint) return null
    return runCatching {
        OpenAiConfig(
            id = uuid,
            baseUrl = validatedUrl.toString(),
            apiKey = key,
            chatModel = chatModel,
            asrModel = asrModel,
            realtimeWsUrl = realtimeWsUrl?.trim(),
            ttsModel = ttsModel,
            ttsVoice = ttsVoice,
            extraHeaders = extraHeaders,
            timeoutMs = timeoutMs,
            allowedCleartextHosts = allowedCleartextHosts,
        )
    }.getOrNull()
}

/**
 * S2S bypass config (development plan 11.4): the endpoint is a wss:// URL,
 * taken from [ProviderProfile.realtimeWsUrl] or [ProviderProfile.baseUrl].
 * Vendor specifics live entirely inside provider:s2s.
 */
internal fun ProviderProfile.toS2sConfig(
    settings: SettingsRepository,
    allowedCleartextHosts: Set<String> = emptySet(),
): QwenS2sConfig? {
    if (!enabled) return null
    val url = realtimeWsUrl?.takeIf { it.isNotBlank() } ?: baseUrl
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    val cleartextAllowed = uri.host in allowedCleartextHosts
    if (uri.scheme != "wss" && !(uri.scheme == "ws" && cleartextAllowed)) return null
    val key = apiKeyRef.takeIf(String::isNotBlank)?.let(settings::getApiKey).orEmpty()
    if (key.isBlank()) return null
    return runCatching {
        QwenS2sConfig(
            id = uuid,
            wsUrl = url,
            apiKey = key,
            model = s2sModel?.takeIf { it.isNotBlank() } ?: QwenS2sConfig.MODEL_38,
            timeoutMs = timeoutMs,
            allowedCleartextHosts = allowedCleartextHosts,
        )
    }.getOrNull()
}
