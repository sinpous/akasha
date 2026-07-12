package dev.akasha.provider.openai

import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class OpenAiHttpClientTest {
    private lateinit var server: MockWebServer

    @BeforeEach fun start() { server = MockWebServer().also { it.start() } }
    @AfterEach fun stop() { server.shutdown() }

    @Test
    fun `adds bearer and extra headers`() = runTest {
        server.enqueue(MockResponse().setBody("ok"))
        client(extraHeaders = mapOf(" X-Tenant " to " acme ")).execute(::request).close()
        val request = server.takeRequest()
        assertEquals("Bearer test-key", request.getHeader("Authorization"))
        assertEquals("acme", request.getHeader("X-Tenant"))
    }

    @Test
    fun `omits authorization for unauthenticated local provider`() = runTest {
        server.enqueue(MockResponse().setBody("ok"))
        OpenAiHttpClient(
            config = OpenAiConfig("local", server.url("/v1/").toString(), ""),
            baseClient = OkHttpClient(),
            retryPolicy = RetryPolicy(emptyList()),
        ).execute(::request).close()

        assertEquals(null, server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `retries 429 with exact backoff sequence`() = runTest {
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setBody("ok"))
        val pauses = mutableListOf<Long>()
        val response = client(pause = pauses::add).execute(::request)
        assertEquals(200, response.code)
        response.close()
        assertEquals(listOf(200L, 600L), pauses)
    }

    @Test
    fun `retries server errors but not ordinary 4xx`() = runTest {
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(400))
        server.enqueue(MockResponse().setBody("unused"))
        val response = client().execute(::request)
        assertEquals(400, response.code)
        response.close()
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `retries IO disconnect`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(MockResponse().setBody("ok"))
        val response = client().execute(::request)
        assertTrue(response.isSuccessful)
        response.close()
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `does not follow redirects outside configured endpoint`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", server.url("/redirected")),
        )

        val response = client().execute(::request)

        assertEquals(302, response.code)
        response.close()
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `late okhttp response after cancellation is closed without double resume`() = runBlocking {
        server.enqueue(MockResponse().setBody("late").setHeadersDelay(200, TimeUnit.MILLISECONDS))
        val call = OkHttpClient().newCall(request())
        val job = launch { call.await().close() }
        server.takeRequest(2, TimeUnit.SECONDS)

        job.cancelAndJoin()

        assertTrue(job.isCancelled)
    }

    private fun client(
        extraHeaders: Map<String, String> = emptyMap(),
        pause: suspend (Long) -> Unit = {},
    ) = OpenAiHttpClient(
        config = OpenAiConfig("test", server.url("/v1/").toString(), "test-key", extraHeaders = extraHeaders),
        baseClient = OkHttpClient(),
        pause = pause,
    )

    private fun request() = Request.Builder().url(server.url("/v1/models")).build()
}
