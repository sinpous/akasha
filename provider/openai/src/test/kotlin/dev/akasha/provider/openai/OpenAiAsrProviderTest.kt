package dev.akasha.provider.openai

import dev.akasha.core.model.AudioChunk
import dev.akasha.provider.api.AsrEvent
import dev.akasha.provider.api.AsrOptions
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class OpenAiAsrProviderTest {
    private lateinit var server: MockWebServer
    @BeforeEach fun start() { server = MockWebServer().also { it.start() } }
    @AfterEach fun stop() { server.shutdown() }

    @Test
    fun `uploads wav multipart and emits final`() = runTest {
        server.enqueue(MockResponse().setBody("{\"text\":\"你好\"}"))
        val events = provider().transcribe(flowOf(chunk(100)), AsrOptions()).toList()
        assertEquals(AsrEvent.Final("你好", 100, 300, null), events.single())
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("RIFF"))
        assertTrue(body.contains("whisper-test"))
    }

    @Test
    fun `multipart forwards context hot words as a provider neutral prompt`() = runTest {
        server.enqueue(MockResponse().setBody("{\"text\":\"GPU\"}"))

        provider().transcribe(
            flowOf(chunk(100)),
            AsrOptions(hotWords = listOf("GPU", "Akasha")),
        ).toList()

        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("name=\"prompt\""))
        assertTrue(body.contains("GPU,Akasha"))
    }

    @Test
    fun `multipart preserves optional cloud speaker id`() = runTest {
        server.enqueue(MockResponse().setBody("{\"text\":\"你好\",\"speaker_id\":\"cloud-7\"}"))

        val event = provider().transcribe(flowOf(chunk(100)), AsrOptions()).toList().single() as AsrEvent.Final

        assertEquals("cloud-7", event.speakerId)
    }

    @Test
    fun `multipart reads speaker id from segmented response`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                "{\"text\":\"你好\",\"segments\":[{\"speaker\":\"cloud-8\",\"text\":\"你好\"}]}",
            ),
        )

        val event = provider().transcribe(flowOf(chunk(100)), AsrOptions()).toList().single() as AsrEvent.Final

        assertEquals("cloud-8", event.speakerId)
    }

    @Test
    fun `long segment emits one eager partial then final`() = runTest {
        server.enqueue(MockResponse().setBody("{\"text\":\"部分\"}"))
        server.enqueue(MockResponse().setBody("{\"data\":{\"text\":\"完整\"}}"))
        val chunks = (0 until 21).map { chunk(it * 200L) }
        val events = provider().transcribe(flowOf(*chunks.toTypedArray()), AsrOptions()).toList()
        assertEquals(2, events.size)
        assertTrue(events[0] is AsrEvent.Partial)
        assertEquals("完整", (events[1] as AsrEvent.Final).text)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `realtime websocket returns partial and final with capture timestamp`() = kotlinx.coroutines.runBlocking {
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    webSocket.send("{\"type\":\"transcription.delta\",\"text\":\"实时部分\"}")
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text.contains("commit")) {
                        webSocket.send("{\"type\":\"transcription.completed\",\"text\":\"实时\",\"final\":true}")
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }
            }),
        )
        val wsUrl = server.webSocketUrl("/realtime")
        val config = OpenAiConfig(
            "asr-ws",
            server.url("/v1/").toString(),
            "key",
            asrModel = "whisper-test",
            realtimeWsUrl = wsUrl,
        )

        val events = OpenAiAsrProvider("asr-ws", config)
            .transcribe(flowOf(chunk(500)), AsrOptions())
            .toList()

        assertEquals(AsrEvent.Partial("实时部分", 500), events.first())
        assertEquals(AsrEvent.Final("实时", 500, 700, null), events.last())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `failed realtime handshake automatically falls back to multipart`() = kotlinx.coroutines.runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setBody("{\"text\":\"降级成功\"}"))
        val config = OpenAiConfig(
            "asr-fallback",
            server.url("/v1/").toString(),
            "key",
            asrModel = "whisper-test",
            realtimeWsUrl = server.webSocketUrl("/realtime"),
        )

        val events = OpenAiAsrProvider("asr-fallback", config)
            .transcribe(flowOf(chunk(0)), AsrOptions())
            .toList()

        assertEquals(AsrEvent.Final("降级成功", 0, 200, null), events.single())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `realtime websocket splits oversized input into exact 200ms packets`() = kotlinx.coroutines.runBlocking {
        val packetSizes = CopyOnWriteArrayList<Int>()
        server.enqueue(
            MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    packetSizes += bytes.size
                    if (packetSizes.size == 2) {
                        webSocket.send("{\"type\":\"transcription.completed\",\"text\":\"完成\",\"final\":true}")
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }
            }),
        )
        val config = OpenAiConfig(
            "asr-ws-packets",
            server.url("/v1/").toString(),
            "key",
            asrModel = "whisper-test",
            realtimeWsUrl = server.webSocketUrl("/realtime"),
        )
        val input = AudioChunk(ByteArray(12_800), timestampMs = 100)

        val events = OpenAiAsrProvider("asr-ws-packets", config)
            .transcribe(flowOf(input), AsrOptions())
            .toList()

        assertEquals(listOf(6_400, 6_400), packetSizes.toList())
        assertEquals(AsrEvent.Final("完成", 100, 500, null), events.last())
    }

    private fun provider(): OpenAiAsrProvider {
        val config = OpenAiConfig("asr", server.url("/v1/").toString(), "key", asrModel = "whisper-test")
        return OpenAiAsrProvider("asr", config)
    }

    private fun chunk(timestamp: Long) = AudioChunk(ByteArray(6_400), timestamp)

    private fun MockWebServer.webSocketUrl(path: String): String =
        url(path).toString().replaceFirst("http://", "ws://")
}
