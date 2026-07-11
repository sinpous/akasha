package dev.akasha.provider.openai

import dev.akasha.core.model.ChatMessage
import dev.akasha.core.model.ChatRole
import dev.akasha.core.model.ProviderError
import dev.akasha.provider.api.LlmDelta
import dev.akasha.provider.api.LlmRequest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class OpenAiLlmProviderTest {
    private lateinit var server: MockWebServer

    @BeforeEach fun start() { server = MockWebServer().also { it.start() } }
    @AfterEach fun stop() { server.shutdown() }

    @Test
    fun `parses SSE even when data prefix crosses network chunks`() = runTest {
        server.enqueue(MockResponse().setChunkedBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"Hi\"}}]}\n\ndata: [DONE]\n\n",
            2,
        ))
        assertEquals(listOf(LlmDelta.Token("Hi"), LlmDelta.Done), provider().stream(request()).toList())
    }

    @Test
    fun `missing done marker completes cleanly`() = runTest {
        server.enqueue(MockResponse().setBody("data: {\"choices\":[{\"delta\":{\"content\":\"tail\"}}]}\n\n"))
        assertEquals(listOf(LlmDelta.Token("tail"), LlmDelta.Done), provider().stream(request()).toList())
    }

    @Test
    fun `interrupted malformed stream reports failure`() = runTest {
        server.enqueue(MockResponse().setBody("data: not-json\n\n"))
        val events = provider().stream(request()).toList()
        assertEquals(true, events.first() is LlmDelta.Failed)
        assertEquals(LlmDelta.Done, events.last())
    }

    @Test
    fun `mid response disconnect reports a recoverable stream result`() = runTest {
        val payload = "data: {\"choices\":[{\"delta\":{\"content\":\"before\"}}]}\n\n" + "x".repeat(4_096)
        server.enqueue(
            MockResponse()
                .setBody(payload)
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
        )
        val events = provider().stream(request()).toList()
        assertEquals(true, events.any { it is LlmDelta.Failed } || events.lastOrNull() == LlmDelta.Done)
    }

    @TestFactory
    fun `accepts three compatible vendor response shapes`() = listOf(
        "ordered" to "{\"choices\":[{\"delta\":{\"content\":\"A\"},\"finish_reason\":null}],\"id\":\"1\"}",
        "extra fields" to "{\"usage\":{},\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"A\"}}]}",
        "legacy text" to "{\"choices\":[{\"finish_reason\":\"stop\",\"text\":\"A\"}],\"object\":\"completion\"}",
    ).map { (name, payload) ->
        DynamicTest.dynamicTest(name) {
            MockWebServer().use { vendor ->
                vendor.start()
                vendor.enqueue(MockResponse().setBody("data: $payload\n\ndata: [DONE]\n\n"))
                val result = kotlinx.coroutines.runBlocking { provider(vendor).stream(request()).toList() }
                assertEquals(listOf(LlmDelta.Token("A"), LlmDelta.Done), result)
            }
        }
    }

    @Test
    fun `lists models while ignoring extra fields`() = runTest {
        server.enqueue(MockResponse().setBody("{\"object\":\"list\",\"data\":[{\"owned_by\":\"x\",\"id\":\"m2\"},{\"id\":\"m1\"}]}"))
        assertEquals(listOf("m2", "m1"), provider().listModels().getOrThrow())
    }

    @Test
    fun `redacts sensitive text before upload`() = runTest {
        server.enqueue(MockResponse().setBody("{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}"))
        val sensitive = request().copy(messages = listOf(ChatMessage(ChatRole.USER, "mail me at person@example.com")))

        provider().complete(sensitive).getOrThrow()

        val body = server.takeRequest().body.readUtf8()
        assertEquals(false, body.contains("person@example.com"))
        assertEquals(true, body.contains("[EMAIL]"))
    }

    @Test
    fun `reasoning without final content is a structured failure`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"choices":[{"message":{"content":"","reasoning_content":"internal"},"finish_reason":"length"}]}""",
            ),
        )

        val error = provider().complete(request()).exceptionOrNull() as ProviderError

        assertEquals(ProviderError.Code.INVALID_RESPONSE, error.code)
    }

    private fun provider(target: MockWebServer = server): OpenAiLlmProvider {
        val config = OpenAiConfig("llm", target.url("/v1/").toString(), "key", chatModel = "model")
        return OpenAiLlmProvider("llm", config)
    }

    private fun request() = LlmRequest("model", listOf(ChatMessage(ChatRole.USER, "hello")))
}
