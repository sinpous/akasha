package dev.akasha.app

import android.Manifest
import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.akasha.core.datastore.ApiKeyStore
import dev.akasha.core.datastore.DataStoreSettingsRepository
import dev.akasha.core.datastore.EncryptedApiKeyStore
import dev.akasha.core.datastore.ProbeResult
import dev.akasha.core.datastore.ProviderProbe
import dev.akasha.core.model.ChatMessage
import dev.akasha.core.model.ChatRole
import dev.akasha.core.model.ProviderKind
import dev.akasha.core.model.ProviderProfile
import dev.akasha.core.model.RoutingPolicy
import dev.akasha.provider.api.LlmRequest
import dev.akasha.provider.openai.OpenAiConfig
import dev.akasha.provider.openai.OpenAiLlmProvider
import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opt-in live-provider regression with one-time credential input and encrypted-entry cleanup. */
@RunWith(AndroidJUnit4::class)
class SiliconFlowStabilityDeviceTest {
    @Test
    fun combinedProbesAndChatRetriesRemainStable() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val credentialFile = File(context.filesDir, CREDENTIAL_FILE)
        assumeTrue("Inject a one-time provider credential into the target app files directory", credentialFile.isFile)
        val apiKey = credentialFile.readText().trim()
        assertTrue(credentialFile.delete())
        assumeTrue("The injected provider credential must not be blank", apiKey.isNotBlank())

        val profile = ProviderProfile(
            uuid = "siliconflow-live-test",
            displayName = "SiliconFlow live test",
            baseUrl = BASE_URL,
            apiKeyRef = "unused",
            kind = ProviderKind.CHAT,
            kinds = ProviderKind.entries.toSet(),
            chatModel = CHAT_MODEL,
            asrModel = ASR_MODEL,
            ttsModel = TTS_MODEL,
            ttsVoice = TTS_VOICE,
            timeoutMs = REQUEST_TIMEOUT_MS,
        )
        val probe = ProviderProbe(OkHttpClient(), EmptyApiKeyStore())

        repeat(PROBE_ROUNDS) {
            val results = withTimeout(REQUEST_TIMEOUT_MS + 5_000) {
                coroutineScope {
                    ProviderKind.entries.map { kind ->
                        async { probe.probe(profile.copy(kind = kind), apiKey) }
                    }.map { it.await() }
                }
            }
            assertTrue("All live provider probes must succeed: $results", results.all { it is ProbeResult.Ok })
        }

        repeat(CANCELLATION_ROUNDS) {
            val request = launch { probe.probe(profile.copy(kind = ProviderKind.CHAT), apiKey) }
            yield()
            request.cancelAndJoin()
            assertTrue(request.isCancelled)
        }

        val llm = OpenAiLlmProvider(
            id = "siliconflow-live-test",
            config = OpenAiConfig(
                id = "siliconflow-live-test",
                baseUrl = BASE_URL,
                apiKey = apiKey,
                chatModel = CHAT_MODEL,
                timeoutMs = REQUEST_TIMEOUT_MS,
            ),
        )
        try {
            repeat(CHAT_ROUNDS) {
                val response = withTimeout(REQUEST_TIMEOUT_MS + 5_000) {
                    llm.complete(
                        LlmRequest(
                            model = CHAT_MODEL,
                            messages = listOf(ChatMessage(ChatRole.USER, "Only reply OK")),
                            temperature = 0f,
                            maxTokens = 8,
                            stream = false,
                        ),
                    )
                }.getOrThrow()
                assertTrue(response.isNotBlank())
            }
        } finally {
            llm.close()
        }

        val keys = EncryptedApiKeyStore.create(context)
        val settings = DataStoreSettingsRepository.create(context, keys)
        val stored = settings.upsert(profile.copy(apiKeyRef = ""), apiKey).getOrThrow()
        try {
            InstrumentationRegistry.getInstrumentation().uiAutomation.apply {
                grantRuntimePermission(context.packageName, Manifest.permission.RECORD_AUDIO)
                grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
            }
            settings.setRoutingPolicy(
                RoutingPolicy(
                    chatPrimary = stored.uuid,
                    chatFallback = emptyList(),
                    asrPrimary = stored.uuid,
                    ttsPrimary = stored.uuid,
                ),
            ).getOrThrow()
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                repeat(LIFECYCLE_ROUNDS) {
                    scenario.moveToState(Lifecycle.State.CREATED)
                    delay(50)
                    scenario.moveToState(Lifecycle.State.RESUMED)
                    scenario.recreate()
                }
                scenario.onActivity { activity -> assertTrue(!activity.isFinishing && !activity.isDestroyed) }
            }
        } finally {
            settings.delete(stored.uuid).getOrThrow()
        }
        Unit
    }

    private class EmptyApiKeyStore : ApiKeyStore {
        override fun store(apiKey: String, reference: String?): String = error("Not used")
        override fun get(reference: String): String? = null
        override fun delete(reference: String) = Unit
        override fun clear() = Unit
    }

    private companion object {
        const val CREDENTIAL_FILE = "siliconflow-live-test.key"
        const val BASE_URL = "https://api.siliconflow.cn/v1"
        const val CHAT_MODEL = "Qwen/Qwen2.5-7B-Instruct"
        const val ASR_MODEL = "FunAudioLLM/SenseVoiceSmall"
        const val TTS_MODEL = "FunAudioLLM/CosyVoice2-0.5B"
        const val TTS_VOICE = "FunAudioLLM/CosyVoice2-0.5B:anna"
        const val REQUEST_TIMEOUT_MS = 15_000L
        const val PROBE_ROUNDS = 6
        const val CANCELLATION_ROUNDS = 20
        const val CHAT_ROUNDS = 12
        const val LIFECYCLE_ROUNDS = 12
    }
}
