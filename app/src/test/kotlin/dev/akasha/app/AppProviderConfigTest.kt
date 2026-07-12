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

    @Test
    fun `runtime rejects persisted public cleartext outside an explicit debug allowlist`() {
        val keyedSettings = StubSettingsRepository(mapOf("ref" to "secret"))
        val profile = profile("http://gateway.example:3001/v1", "ref")

        assertNull(profile.toOpenAiConfig(keyedSettings))
        assertNotNull(profile.toOpenAiConfig(keyedSettings, setOf("gateway.example")))
        assertNull(
            profile("http://gateway.example:3001/v1")
                .toOpenAiConfig(StubSettingsRepository(), setOf("gateway.example")),
        )
    }

    @Test
    fun `runtime forwards the debug allowlist to a separate realtime host`() {
        val profile = profile("https://api.example.com/v1", "ref").copy(
            realtimeWsUrl = "ws://realtime-gateway.example/v1/realtime",
        )

        val config = profile.toOpenAiConfig(
            StubSettingsRepository(mapOf("ref" to "secret")),
            setOf("realtime-gateway.example"),
        )

        assertEquals("ws://realtime-gateway.example/v1/realtime", config?.realtimeWsUrl)
    }

    @Test
    fun `realtime asr url reaches the transport config`() {
        val profile = profile("https://api.example.com/v1", "ref").copy(
            kind = ProviderKind.ASR,
            kinds = setOf(ProviderKind.ASR),
            realtimeWsUrl = "wss://api.example.com/v1/realtime",
        )

        val config = profile.toOpenAiConfig(StubSettingsRepository(mapOf("ref" to "secret")))

        assertEquals("wss://api.example.com/v1/realtime", config?.realtimeWsUrl)
    }

    @Test
    fun `runtime rejects persisted reserved or malformed extra headers`() {
        val settings = StubSettingsRepository(mapOf("ref" to "secret"))
        listOf(
            mapOf("Authorization" to "Bearer shadow"),
            mapOf("Bad Header" to "value"),
        ).forEach { headers ->
            val configured = profile("https://api.example.com/v1", "ref").copy(extraHeaders = headers)
            assertNull(configured.toOpenAiConfig(settings))
        }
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
