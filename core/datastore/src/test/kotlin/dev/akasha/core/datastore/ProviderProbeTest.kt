package dev.akasha.core.datastore

import dev.akasha.core.model.ProviderKind
import dev.akasha.core.model.ProviderProfile
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.BufferedSource
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ProviderProbeTest {
    private lateinit var server: MockWebServer
    private lateinit var keys: FakeApiKeyStore
    private lateinit var probe: ProviderProbe

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        keys = FakeApiKeyStore().apply { store("test-key", "ref") }
        probe = ProviderProbe(OkHttpClient(), keys, retryDelaysMs = emptyList())
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `chat probe lists models and sends authentication`() = runTest {
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"model-a"},{"id":"model-b","extra":1}]}"""))

        val configured = profile(ProviderKind.CHAT).copy(extraHeaders = mapOf(" X-Probe " to " header-value "))
        val result = probe.probe(configured) as ProbeResult.Ok
        val request = server.takeRequest()

        assertEquals(listOf("model-a", "model-b"), result.models)
        assertEquals("/v1/models", request.path)
        assertEquals("GET", request.method)
        assertEquals("Bearer test-key", request.getHeader("Authorization"))
        assertEquals("header-value", request.getHeader("X-Probe"))
    }

    @Test
    fun `chat probe preserves a version four api root`() = runTest {
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"glm-test"}]}"""))
        val profile = profile(ProviderKind.CHAT).copy(baseUrl = server.url("/api/paas/v4/").toString())

        val result = probe.probe(profile) as ProbeResult.Ok

        assertEquals(listOf("glm-test"), result.models)
        assertEquals("/api/paas/v4/models", server.takeRequest().path)
    }

    @Test
    fun `chat probe falls back when models endpoint is unavailable`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"OK"}}]}"""))

        val result = probe.probe(profile(ProviderKind.CHAT), "one-time-key") as ProbeResult.Ok
        val modelsRequest = server.takeRequest()
        val chatRequest = server.takeRequest()

        assertEquals(emptyList<String>(), result.models)
        assertEquals("/v1/models", modelsRequest.path)
        assertEquals("GET", modelsRequest.method)
        assertEquals("/v1/chat/completions", chatRequest.path)
        assertEquals("POST", chatRequest.method)
        assertEquals("Bearer one-time-key", modelsRequest.getHeader("Authorization"))
        assertEquals("Bearer one-time-key", chatRequest.getHeader("Authorization"))
        assertEquals("header-value", modelsRequest.getHeader("X-Probe"))
        assertEquals("header-value", chatRequest.getHeader("X-Probe"))
        assertTrue(chatRequest.body.readUtf8().contains("\"model\":\"chat-test\""))
    }

    @Test
    fun `chat probe falls back when models response has a nonstandard schema`() = runTest {
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"OK"}}]}"""))

        assertInstanceOf(ProbeResult.Ok::class.java, probe.probe(profile(ProviderKind.CHAT)))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `chat probe does not mask authentication failures with fallback`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))

        assertInstanceOf(ProbeResult.Unauthorized::class.java, probe.probe(profile(ProviderKind.CHAT)))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `chat probe without a model preserves models endpoint failure`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        val withoutModel = profile(ProviderKind.CHAT).copy(chatModel = null)

        assertInstanceOf(ProbeResult.NotFound::class.java, probe.probe(withoutModel))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `asr probe uploads one second silent wav`() = runTest {
        server.enqueue(MockResponse().setBody("""{"text":""}"""))

        assertInstanceOf(ProbeResult.Ok::class.java, probe.probe(profile(ProviderKind.ASR)))
        val request = server.takeRequest()
        val body = request.body.readUtf8()

        assertEquals("/v1/audio/transcriptions", request.path)
        assertTrue(request.getHeader("Content-Type")!!.startsWith("multipart/form-data"))
        assertTrue(body.contains("name=\"model\""))
        assertTrue(body.contains("whisper-test"))
        assertTrue(body.contains("RIFF"))
    }

    @Test
    fun `tts probe sends JSON and requires nonempty audio`() = runTest {
        server.enqueue(MockResponse().setBody(Buffer().write(byteArrayOf(1, 2, 3))))

        assertInstanceOf(ProbeResult.Ok::class.java, probe.probe(profile(ProviderKind.TTS)))
        val request = server.takeRequest()

        assertEquals("/v1/audio/speech", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("\"input\":\"测试连接\""))
        assertTrue(body.contains("\"speed\":1.0"))
        assertTrue(body.contains("\"response_format\":\"mp3\""))
    }

    @Test
    fun `HTTP status and malformed schemas are classified`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        assertInstanceOf(ProbeResult.Unauthorized::class.java, probe.probe(profile(ProviderKind.CHAT)))
        server.enqueue(MockResponse().setResponseCode(404))
        assertInstanceOf(ProbeResult.NotFound::class.java, probe.probe(profile(ProviderKind.ASR)))
        server.enqueue(MockResponse().setResponseCode(429))
        assertInstanceOf(ProbeResult.RateLimited::class.java, probe.probe(profile(ProviderKind.CHAT)))
        server.enqueue(MockResponse().setResponseCode(503))
        val unavailable = probe.probe(profile(ProviderKind.CHAT)) as ProbeResult.ServerError
        assertEquals(503, unavailable.statusCode)
        server.enqueue(MockResponse().setResponseCode(400))
        val rejected = probe.probe(profile(ProviderKind.CHAT)) as ProbeResult.RequestRejected
        assertEquals(400, rejected.statusCode)
        server.enqueue(MockResponse().setBody("{}"))
        assertInstanceOf(
            ProbeResult.SchemaMismatch::class.java,
            probe.probe(profile(ProviderKind.CHAT).copy(chatModel = null)),
        )
        server.enqueue(MockResponse().setResponseCode(204))
        val empty = probe.probe(profile(ProviderKind.TTS)) as ProbeResult.EmptyResponse
        assertEquals(204, empty.statusCode)
    }

    @Test
    fun `transient HTTP failures are retried before reporting success`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"recovered"}]}"""))
        val retryingProbe = ProviderProbe(OkHttpClient(), keys, retryDelaysMs = listOf(0, 0))

        val result = retryingProbe.probe(profile(ProviderKind.CHAT)) as ProbeResult.Ok

        assertEquals(listOf("recovered"), result.models)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `last transient response remains a structured failure`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(503))
        val retryingProbe = ProviderProbe(OkHttpClient(), keys, retryDelaysMs = listOf(0))

        val result = retryingProbe.probe(profile(ProviderKind.CHAT)) as ProbeResult.ServerError

        assertEquals(503, result.statusCode)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `redirect is rejected without following its location`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", server.url("/redirected")),
        )

        val result = probe.probe(profile(ProviderKind.CHAT)) as ProbeResult.RequestRejected

        assertEquals(302, result.statusCode)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `network timeout is structured result`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))

        val result = probe.probe(profile(ProviderKind.CHAT, timeoutMs = 100))

        assertInstanceOf(ProbeResult.Timeout::class.java, result)
    }

    @Test
    fun `unavailable network returns timeout before public transport`() = runTest {
        val transportAttempts = AtomicInteger()
        val offlineProbe = ProviderProbe(
            OkHttpClient.Builder().addInterceptor { chain ->
                transportAttempts.incrementAndGet()
                chain.proceed(chain.request())
            }.build(),
            keys,
            networkAvailable = { false },
        )
        val publicProfile = profile(ProviderKind.CHAT).copy(baseUrl = "https://api.openai.com/v1")

        val result = offlineProbe.probe(publicProfile) as ProbeResult.Timeout

        assertTrue(result.latencyMs < 1_500, "offline probe took ${result.latencyMs} ms")
        assertEquals(0, transportAttempts.get())
    }

    @Test
    fun `loopback probe remains available without a default network`() = runTest {
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"local"}]}"""))
        val offlineProbe = ProviderProbe(
            OkHttpClient(),
            keys,
            retryDelaysMs = emptyList(),
            networkAvailable = { false },
        )

        val result = offlineProbe.probe(profile(ProviderKind.CHAT)) as ProbeResult.Ok

        assertEquals(listOf("local"), result.models)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `invalid base URL is rejected before network`() = runTest {
        val invalid = profile(ProviderKind.CHAT).copy(baseUrl = "http://public.example/v1")
        assertInstanceOf(ProbeResult.SchemaMismatch::class.java, probe.probe(invalid))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `invalid and reserved request headers are rejected before transport`() = runTest {
        val profiles = listOf(
            profile(ProviderKind.TTS).copy(extraHeaders = mapOf("Bad Header" to "value")),
            profile(ProviderKind.TTS).copy(extraHeaders = mapOf("Authorization" to "Bearer shadow")),
        )

        profiles.forEach { invalid ->
            assertInstanceOf(ProbeResult.SchemaMismatch::class.java, probe.probe(invalid))
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `response bodies are consumed away from the calling thread`() = runTest {
        val caller = Thread.currentThread()
        var reader: Thread? = null
        val body = object : ResponseBody() {
            override fun contentType() = "audio/mpeg".toMediaType()
            override fun contentLength() = 1L
            override fun source(): BufferedSource {
                reader = Thread.currentThread()
                return Buffer().writeByte(1)
            }
        }
        val threadedProbe = ProviderProbe(
            OkHttpClient.Builder().addInterceptor { chain ->
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body)
                    .build()
            }.build(),
            keys,
        )

        assertInstanceOf(ProbeResult.Ok::class.java, threadedProbe.probe(profile(ProviderKind.TTS)))
        assertTrue(reader != caller)
    }

    @Test
    fun `oversized model response becomes a bounded schema failure`() = runTest {
        server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(2 * 1024 * 1024 + 1))))

        val result = probe.probe(profile(ProviderKind.CHAT).copy(chatModel = null))

        assertInstanceOf(ProbeResult.SchemaMismatch::class.java, result)
    }

    @Test
    fun `cancelling an in flight probe cannot double resume its continuation`() = runBlocking {
        server.enqueue(MockResponse().setBody("{\"data\":[]}").setHeadersDelay(200, TimeUnit.MILLISECONDS))
        val job = launch { probe.probe(profile(ProviderKind.CHAT)) }
        server.takeRequest(2, TimeUnit.SECONDS)

        job.cancelAndJoin()

        assertTrue(job.isCancelled)
    }

    @Test
    fun `s2s probe delegates to the injected warm up with realtime url key and model`() = runTest {
        var captured: Triple<String, String, String>? = null
        val hookProbe = ProviderProbe(
            OkHttpClient(),
            keys,
            retryDelaysMs = emptyList(),
            s2sWarmUp = { url, key, model ->
                captured = Triple(url, key, model)
                ProbeResult.Ok(emptyList(), 42)
            },
        )
        val s2sProfile = ProviderProfile(
            uuid = "s2s",
            displayName = "s2s",
            baseUrl = "https://example.com/v1",
            apiKeyRef = "ref",
            kind = ProviderKind.S2S,
            s2sModel = "lt-model",
            realtimeWsUrl = "wss://example.com/v1/realtime",
        )

        assertEquals(ProbeResult.Ok(emptyList(), 42), hookProbe.probe(s2sProfile))
        assertEquals(Triple("wss://example.com/v1/realtime", "test-key", "lt-model"), captured)
    }

    @Test
    fun `s2s probe without realtime url or model reports schema mismatch`() = runTest {
        val hookProbe = ProviderProbe(
            OkHttpClient(),
            keys,
            retryDelaysMs = emptyList(),
            s2sWarmUp = { _, _, _ -> error("warm up must not run for invalid profiles") },
        )
        val s2sProfile = ProviderProfile(
            uuid = "s2s",
            displayName = "s2s",
            baseUrl = "https://example.com/v1",
            apiKeyRef = "ref",
            kind = ProviderKind.S2S,
            s2sModel = "lt-model",
            realtimeWsUrl = "wss://example.com/v1/realtime",
        )

        assertTrue(hookProbe.probe(s2sProfile.copy(realtimeWsUrl = null)) is ProbeResult.SchemaMismatch)
        assertTrue(hookProbe.probe(s2sProfile.copy(s2sModel = null)) is ProbeResult.SchemaMismatch)
    }

    private fun profile(kind: ProviderKind, timeoutMs: Long = TimeUnit.SECONDS.toMillis(2)) = ProviderProfile(
        uuid = "id",
        displayName = "Probe",
        baseUrl = server.url("/v1").toString(),
        apiKeyRef = "ref",
        kind = kind,
        chatModel = "chat-test",
        asrModel = "whisper-test",
        ttsModel = "tts-test",
        ttsVoice = "voice-test",
        extraHeaders = mapOf("X-Probe" to "header-value"),
        timeoutMs = timeoutMs,
    )
}
