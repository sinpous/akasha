package dev.akasha.provider.fake

import app.cash.turbine.test
import dev.akasha.core.model.ChatMessage
import dev.akasha.core.model.ChatRole
import dev.akasha.core.model.ProviderError
import dev.akasha.provider.api.LlmDelta
import dev.akasha.provider.api.LlmRequest
import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FakeLlmProviderTest {
    private val request = LlmRequest(
        model = "fake-chat",
        messages = listOf(ChatMessage(ChatRole.USER, "translate")),
    )

    @Test
    fun `stream emits response one character at a time and done`() = runTest {
        FakeLlmProvider(responseText = "abc", tokenIntervalMs = 0).stream(request).test {
            assertEquals(LlmDelta.Token("a"), awaitItem())
            assertEquals(LlmDelta.Token("b"), awaitItem())
            assertEquals(LlmDelta.Token("c"), awaitItem())
            assertEquals(LlmDelta.Done, awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun `complete and listModels return configured values`() = runTest {
        val provider = FakeLlmProvider(responseText = "answer", models = listOf("a", "b"))
        assertEquals("answer", provider.complete(request).getOrThrow())
        assertEquals(listOf("a", "b"), provider.listModels().getOrThrow())
    }

    @Test
    fun `failAfter turns stream into failed delta`() = runTest {
        FakeLlmProvider(responseText = "abc", tokenIntervalMs = 0, failAfter = 1).stream(request).test {
            assertEquals(LlmDelta.Token("a"), awaitItem())
            val failure = awaitItem() as LlmDelta.Failed
            assertEquals(ProviderError.Code.INJECTED, failure.error.code)
            awaitComplete()
        }
    }

    @Test
    fun `error rate returns failures instead of throwing`() = runTest {
        val provider = FakeLlmProvider(errorRate = 1.0, random = Random(1))
        provider.stream(request).test {
            assertTrue(awaitItem() is LlmDelta.Failed)
            awaitComplete()
        }
        assertTrue(provider.complete(request).isFailure)
        assertTrue(provider.listModels().isFailure)
    }

    @Test
    fun `invalid delays are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { FakeLlmProvider(latencyMs = -1) }
        assertThrows(IllegalArgumentException::class.java) { FakeLlmProvider(tokenIntervalMs = -1) }
    }
}
