package dev.akasha.provider.localasr

import android.os.PowerManager
import dev.akasha.core.model.AudioChunk
import dev.akasha.provider.api.AsrEvent
import dev.akasha.provider.api.AsrOptions
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LocalAsrProviderTest {
    @Test
    fun `three endpoint utterances emit three finals on dedicated thread`() = runTest {
        val engine = FakeEngine(endpointEvery = 2)
        val provider = provider(engine)
        val chunks = (0 until 6).map { chunk(it * 200L) }

        val events = provider.transcribe(flowOf(*chunks.toTypedArray()), AsrOptions()).toList()

        assertEquals(listOf("句1", "句2", "句3"), events.filterIsInstance<AsrEvent.Final>().map { it.text })
        assertTrue(engine.threads.all { it.startsWith("asr-local") }, engine.threads.toString())
        assertTrue(provider.diagnostics.value.realTimeFactor < 0.5)
        provider.close()
        assertTrue(engine.closed)
    }

    @Test
    fun `moderate thermal status after twenty minutes skips every other frame`() = runTest {
        val clockCalls = AtomicInteger()
        val engine = FakeEngine(endpointEvery = Int.MAX_VALUE)
        val provider = provider(
            engine = engine,
            thermal = ThermalMonitor { PowerManager.THERMAL_STATUS_MODERATE },
            clock = { if (clockCalls.getAndIncrement() == 0) 0L else 20 * 60 * 1_000L + 1 },
        )

        provider.transcribe(flowOf(chunk(0), chunk(200), chunk(400), chunk(600)), AsrOptions()).toList()

        assertEquals(2, engine.accepted)
        assertEquals(2, provider.diagnostics.value.skippedFrames)
        assertTrue(provider.diagnostics.value.thermalFrameSkipping)
        provider.close()
    }

    @Test
    fun `upstream failure closes session and emits error`() = runTest {
        val engine = FakeEngine(endpointEvery = Int.MAX_VALUE)
        val provider = provider(engine)
        val events = provider.transcribe(
            flow {
                emit(chunk(0))
                error("capture stopped")
            },
            AsrOptions(),
        ).toList()
        assertTrue(events.last() is AsrEvent.Error)
        assertTrue(engine.sessionClosed)
        provider.close()
    }

    private fun provider(
        engine: FakeEngine,
        thermal: ThermalMonitor = ThermalMonitor { PowerManager.THERMAL_STATUS_NONE },
        clock: () -> Long = { 0L },
    ): LocalAsrProvider {
        val installer = ModelInstaller { File("/tmp/fake-model") }
        return LocalAsrProvider(
            modelManager = installer,
            model = descriptor(),
            engineFactory = { engine },
            thermalMonitor = thermal,
            elapsedRealtimeMs = clock,
        )
    }

    private fun descriptor() = ModelDescriptor(
        id = "test",
        url = "https://example.invalid/model",
        sha256 = "0".repeat(64),
        requiredFiles = setOf("encoder.onnx"),
    )

    private fun chunk(timestamp: Long) = AudioChunk(ByteArray(6_400), timestamp)

    private class FakeEngine(private val endpointEvery: Int) : StreamingRecognizerEngine {
        var accepted = 0
        var closed = false
        var sessionClosed = false
        val threads = mutableListOf<String>()

        override fun createSession(hotWords: List<String>): StreamingRecognitionSession = object : StreamingRecognitionSession {
            private var utterance = 1
            private var sinceReset = 0
            override fun accept(samples: FloatArray) {
                threads += Thread.currentThread().name
                accepted++
                sinceReset++
            }
            override fun decodeReady() = Unit
            override fun text(): String = "句$utterance"
            override fun isEndpoint(): Boolean = sinceReset >= endpointEvery
            override fun reset() { utterance++; sinceReset = 0 }
            override fun finishInput() = Unit
            override fun close() { sessionClosed = true }
        }

        override fun close() { closed = true }
    }
}
