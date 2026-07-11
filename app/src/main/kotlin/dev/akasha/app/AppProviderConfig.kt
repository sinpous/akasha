package dev.akasha.app

import dev.akasha.core.datastore.BaseUrlValidation
import dev.akasha.core.datastore.BaseUrlValidator
import dev.akasha.core.datastore.SettingsRepository
import dev.akasha.core.model.ProviderProfile
import dev.akasha.provider.openai.OpenAiConfig

/** Resolves a persisted profile into a transport config only at the point of use. */
internal fun ProviderProfile.toOpenAiConfig(settings: SettingsRepository): OpenAiConfig? {
    val key = apiKeyRef.takeIf(String::isNotBlank)?.let(settings::getApiKey).orEmpty()
    if (key.isBlank() && !baseUrl.isLocalCleartextEndpoint()) return null
    return runCatching {
        OpenAiConfig(
            id = uuid,
            baseUrl = baseUrl,
            apiKey = key,
            chatModel = chatModel,
            asrModel = asrModel,
            ttsModel = ttsModel,
            ttsVoice = ttsVoice,
            extraHeaders = extraHeaders,
            timeoutMs = timeoutMs,
        )
    }.getOrNull()
}

private fun String.isLocalCleartextEndpoint(): Boolean =
    (BaseUrlValidator.validate(this) as? BaseUrlValidation.Valid)?.url?.scheme == "http"
