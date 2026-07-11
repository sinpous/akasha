package dev.akasha.app

import dev.akasha.core.datastore.SettingsRepository
import dev.akasha.core.model.ProviderKind
import dev.akasha.core.model.ProviderProfile
import dev.akasha.core.model.RoutingPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AppProviderConfigTest {
    @Test
    fun `local cleartext provider works without an api key`() {
        val config = profile("http://127.0.0.1:11434/v1").toOpenAiConfig(StubSettingsRepository())

        assertNotNull(config)
        assertEquals("", config?.apiKey)
        assertEquals("qwen2.5:7b", config?.chatModel)
    }

    @Test
    fun `public provider still requires a stored api key`() {
        assertNull(profile("https://api.example.com/v1").toOpenAiConfig(StubSettingsRepository()))

        val config = profile("https://api.example.com/v1", "ref")
            .toOpenAiConfig(StubSettingsRepository(mapOf("ref" to "secret")))
        assertEquals("secret", config?.apiKey)
    }

    private fun profile(baseUrl: String, apiKeyRef: String = "") = ProviderProfile(
        uuid = "provider",
        displayName = "Provider",
        baseUrl = baseUrl,
        apiKeyRef = apiKeyRef,
        kind = ProviderKind.CHAT,
        chatModel = "qwen2.5:7b",
    )
}

private class StubSettingsRepository(
    private val keys: Map<String, String> = emptyMap(),
) : SettingsRepository {
    override fun observeProfiles(): Flow<List<ProviderProfile>> = flowOf(emptyList())
    override fun observeRoutingPolicy(): Flow<RoutingPolicy?> = flowOf(null)
    override suspend fun upsert(profile: ProviderProfile, apiKey: String?) = Result.success(profile)
    override suspend fun delete(uuid: String) = Result.success(Unit)
    override suspend fun setRoutingPolicy(policy: RoutingPolicy) = Result.success(Unit)
    override fun getApiKey(apiKeyRef: String): String? = keys[apiKeyRef]
}
