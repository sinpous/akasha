package dev.akasha.provider.openai

import dev.akasha.core.model.VoiceSpec
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class OpenAiTtsProviderTest {
    private lateinit var server: MockWebServer
    @BeforeEach fun start() { server = MockWebServer().also { it.start() } }
    @AfterEach fun stop() { server.shutdown() }

    @Test
    fun `splits every sentence to at most sixty characters`() {
        val sentences = provider().splitSentences("甲".repeat(61) + "。第二句！")
        assertTrue(sentences.all { it.length <= 60 })
        assertEquals(3, sentences.size)
    }

    @Test
    fun `first PCM chunk arrives under twelve hundred milliseconds at simulated RTT`() = runTest {
        server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(960))).setBodyDelay(300, TimeUnit.MILLISECONDS))
        val started = System.nanoTime()
        provider().synthesize("六十字以内的文本", voice()).first()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(elapsedMs < 1_200, "first chunk took $elapsedMs ms")
    }

    @Test
    fun `unsupported PCM is cached and falls back to decoded MP3`() = runTest {
        server.enqueue(MockResponse().setResponseCode(415))
        server.enqueue(MockResponse().setBody(Buffer().write(byteArrayOf(1, 2, 3))))
        server.enqueue(MockResponse().setBody(Buffer().write(byteArrayOf(4, 5, 6))))
        val decoder = Mp3Decoder { DecodedAudio(ByteArray(640), 16_000) }
        val provider = provider(decoder)

        assertEquals(1, provider.synthesize("first", voice()).toList().size)
        assertEquals(1, provider.synthesize("second", voice()).toList().size)
        assertEquals(3, server.requestCount)
        assertTrue(server.takeRequest().body.readUtf8().contains("\"response_format\":\"pcm\""))
        assertTrue(server.takeRequest().body.readUtf8().contains("\"response_format\":\"mp3\""))
        assertTrue(server.takeRequest().body.readUtf8().contains("\"response_format\":\"mp3\""))
    }

    private fun provider(decoder: Mp3Decoder = Mp3Decoder { error("not expected") }): OpenAiTtsProvider {
        val config = OpenAiConfig("tts", server.url("/v1/").toString(), "key", ttsModel = "tts", ttsVoice = "voice")
        return OpenAiTtsProvider("tts", config, mp3Decoder = decoder, sampleRate = 24_000)
    }

    private fun voice() = VoiceSpec("voice", "Voice", "zh-CN")
}
