package dev.akasha.core.datastore

import dev.akasha.core.model.ProviderKind
import dev.akasha.core.model.ProviderProfile
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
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
        probe = ProviderProbe(OkHttpClient(), keys)
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `chat probe lists models and sends authentication`() = runTest {
        server.enqueue(MockResponse().setBody("""{"data":[{"id":"model-a"},{"id":"model-b","extra":1}]}"""))

        val result = probe.probe(profile(ProviderKind.CHAT)) as ProbeResult.Ok
        val request = server.takeRequest()

        assertEquals(listOf("model-a", "model-b"), result.models)
        assertEquals("/v1/models", request.path)
        assertEquals("GET", request.method)
        assertEquals("Bearer test-key", request.getHeader("Authorization"))
        assertEquals("header-value", request.getHeader("X-Probe"))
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
        assertTrue(request.body.readUtf8().contains("\"input\":\"测\""))
    }

    @Test
    fun `HTTP status and malformed schemas are classified`() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))
        assertInstanceOf(ProbeResult.Unauthorized::class.java, probe.probe(profile(ProviderKind.CHAT)))
        server.enqueue(MockResponse().setResponseCode(404))
        assertInstanceOf(ProbeResult.NotFound::class.java, probe.probe(profile(ProviderKind.CHAT)))
        server.enqueue(MockResponse().setResponseCode(500))
        assertInstanceOf(ProbeResult.SchemaMismatch::class.java, probe.probe(profile(ProviderKind.CHAT)))
        server.enqueue(MockResponse().setBody("{}"))
        assertInstanceOf(ProbeResult.SchemaMismatch::class.java, probe.probe(profile(ProviderKind.CHAT)))
        server.enqueue(MockResponse().setBody(""))
        assertInstanceOf(ProbeResult.SchemaMismatch::class.java, probe.probe(profile(ProviderKind.TTS)))
    }

    @Test
    fun `network timeout is structured result`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))

        val result = probe.probe(profile(ProviderKind.CHAT, timeoutMs = 100))

        assertInstanceOf(ProbeResult.Timeout::class.java, result)
    }

    @Test
    fun `invalid base URL is rejected before network`() = runTest {
        val invalid = profile(ProviderKind.CHAT).copy(baseUrl = "http://public.example/v1")
        assertInstanceOf(ProbeResult.SchemaMismatch::class.java, probe.probe(invalid))
        assertEquals(0, server.requestCount)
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
