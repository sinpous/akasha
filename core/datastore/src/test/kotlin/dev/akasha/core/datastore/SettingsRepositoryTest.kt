package dev.akasha.core.datastore

import androidx.datastore.core.DataStoreFactory
import dev.akasha.core.model.ProviderKind
import dev.akasha.core.model.ProviderProfile
import dev.akasha.core.model.RoutingPolicy
import java.nio.file.Path
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.TestScope
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir

class SettingsRepositoryTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `upsert stores key outside proto and observes profile`() = runTest {
        val file = directory.resolve("settings.pb").toFile()
        val keys = FakeApiKeyStore()
        val repository = repository(file, keys)
        val secret = "plain-secret-that-must-not-enter-proto"

        val stored = repository.upsert(profile(apiKeyRef = ""), secret).getOrThrow()
        val observed = repository.observeProfiles().first().single()

        assertEquals(stored, observed)
        assertEquals(secret, repository.getApiKey(stored.apiKeyRef))
        assertFalse(file.readBytes().decodeToString().contains(secret))
    }

    @Test
    @DisabledOnOs(
        OS.WINDOWS,
        disabledReason = "androidx DataStore atomic write uses renameTo over an existing file, which Windows " +
            "rejects; the Android runtime (POSIX semantics) and CI (Linux) are unaffected.",
    )
    fun `upsert replaces matching uuid and preserves optional fields`() = runTest {
        val repository = repository(directory.resolve("replace.pb").toFile(), FakeApiKeyStore())
        repository.upsert(profile(displayName = "old"), "key").getOrThrow()
        val replacement = profile(
            displayName = "new",
            kind = ProviderKind.TTS,
            chatModel = null,
            ttsModel = "speech",
            ttsVoice = "voice",
            realtimeWsUrl = "wss://example.com/v1/realtime",
            extraHeaders = mapOf("X-Test" to "yes"),
            timeoutMs = 1_234,
            enabled = false,
        )

        repository.upsert(replacement).getOrThrow()

        assertEquals(replacement, repository.observeProfiles().first().single())
    }

    @Test
    @DisabledOnOs(
        OS.WINDOWS,
        disabledReason = "Second atomic write renames over the existing store file; Windows rejects the rename.",
    )
    fun `delete removes profile and referenced key`() = runTest {
        val keys = FakeApiKeyStore()
        val repository = repository(directory.resolve("delete.pb").toFile(), keys)
        val stored = repository.upsert(profile(), "secret").getOrThrow()

        repository.delete(stored.uuid).getOrThrow()

        assertTrue(repository.observeProfiles().first().isEmpty())
        assertNull(keys.get(stored.apiKeyRef))
        repository.delete("missing").getOrThrow()
    }

    @Test
    fun `routing policy round trips through proto`() = runTest {
        val repository = repository(directory.resolve("routing.pb").toFile(), FakeApiKeyStore())
        assertNull(repository.observeRoutingPolicy().first())
        val policy = RoutingPolicy(
            chatPrimary = "chat",
            chatFallback = listOf("fallback-a", "fallback-b"),
            asrPrimary = "asr",
            asrFallbackToLocal = false,
            ttsPrimary = "tts",
            ttsFallbackToSystem = false,
            offlineOnly = true,
        )

        repository.setRoutingPolicy(policy).getOrThrow()

        assertEquals(policy, repository.observeRoutingPolicy().first())
    }

    @Test
    fun `local profile without key is supported`() = runTest {
        val repository = repository(directory.resolve("invalid.pb").toFile(), FakeApiKeyStore())
        val stored = repository.upsert(profile(apiKeyRef = "")).getOrThrow()
        assertTrue(stored.apiKeyRef.isEmpty())
        assertEquals(stored, repository.observeProfiles().first().single())
    }

    @Test
    fun `invalid headers are rejected before storing profile or key`() = runTest {
        val keys = FakeApiKeyStore()
        val repository = repository(directory.resolve("headers.pb").toFile(), keys)
        val invalid = profile(extraHeaders = mapOf("Authorization" to "Bearer shadow"))

        assertTrue(repository.upsert(invalid, "secret").isFailure)
        assertTrue(repository.observeProfiles().first().isEmpty())
        assertNull(keys.get(invalid.apiKeyRef))
    }

    private fun TestScope.repository(file: java.io.File, keys: ApiKeyStore): DataStoreSettingsRepository {
        val dataStore = DataStoreFactory.create(
            serializer = SettingsStateSerializer,
            scope = backgroundScope,
            produceFile = { file },
        )
        return DataStoreSettingsRepository(dataStore, keys)
    }

    private fun profile(
        displayName: String = "Provider",
        apiKeyRef: String = "key-ref",
        kind: ProviderKind = ProviderKind.CHAT,
        chatModel: String? = "chat-model",
        ttsModel: String? = null,
        ttsVoice: String? = null,
        realtimeWsUrl: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        timeoutMs: Long = 30_000,
        enabled: Boolean = true,
    ) = ProviderProfile(
        uuid = "profile-id",
        displayName = displayName,
        baseUrl = "https://example.com/v1",
        apiKeyRef = apiKeyRef,
        kind = kind,
        chatModel = chatModel,
        asrModel = null,
        ttsModel = ttsModel,
        ttsVoice = ttsVoice,
        realtimeWsUrl = realtimeWsUrl,
        extraHeaders = extraHeaders,
        timeoutMs = timeoutMs,
        enabled = enabled,
    )
}
