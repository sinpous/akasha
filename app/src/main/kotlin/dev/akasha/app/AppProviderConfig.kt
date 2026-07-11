package dev.akasha.app

import dev.akasha.core.datastore.SettingsRepository
import dev.akasha.core.model.ProviderProfile
import dev.akasha.provider.openai.OpenAiConfig

/** Resolves a persisted profile into a transport config only at the point of use. */
internal fun ProviderProfile.toOpenAiConfig(settings: SettingsRepository): OpenAiConfig? {
    val key = settings.getApiKey(apiKeyRef)?.takeIf(String::isNotBlank) ?: return null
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
