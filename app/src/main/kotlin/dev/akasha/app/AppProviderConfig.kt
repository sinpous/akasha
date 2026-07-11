package dev.akasha.app

import dev.akasha.core.common.NetworkEndpointPolicy
import dev.akasha.core.datastore.BaseUrlValidation
import dev.akasha.core.datastore.BaseUrlValidator
import dev.akasha.core.datastore.SettingsRepository
import dev.akasha.core.model.ProviderProfile
import dev.akasha.provider.openai.OpenAiConfig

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
