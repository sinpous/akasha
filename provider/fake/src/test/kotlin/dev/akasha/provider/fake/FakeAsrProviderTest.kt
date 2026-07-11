package dev.akasha.provider.fake

import app.cash.turbine.test
import dev.akasha.core.model.AudioChunk
import dev.akasha.core.model.ProviderError
import dev.akasha.provider.api.AsrEvent
import dev.akasha.provider.api.AsrOptions
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FakeAsrProviderTest {
    @Test
    fun `fixture emits partials before final and cancels audio collection`() = runTest {
        val audioReleased = AtomicBoolean(false)
        val audio = flow {
            try {
                emit(AudioChunk(ByteArray(640), timestampMs = 0))
                awaitCancellation()
            } finally {
                audioReleased.set(true)
            }
        }

        val events = FakeAsrProvider().transcribe(audio, AsrOptions()).toList()

        assertEquals(3, events.size)
        assertTrue(events[0] is AsrEvent.Partial)
        assertTrue(events[1] is AsrEvent.Partial)
        assertEquals("你好，世界。", (events[2] as AsrEvent.Final).text)
        assertTrue(audioReleased.get())
    }

    @Test
    fun `one hundred percent error rate emits recoverable error`() = runTest {
        FakeAsrProvider(errorRate = 1.0, random = Random(1))
            .transcribe(flowOf(), AsrOptions())
            .test {
                val event = awaitItem() as AsrEvent.Error
                assertTrue(event.recoverable)
                assertEquals(ProviderError.Code.INJECTED, event.cause.code)
                awaitComplete()
            }
    }

    @Test
    fun `failAfter emits configured number then error`() = runTest {
        val events = FakeAsrProvider(failAfter = 1)
            .transcribe(flowOf(), AsrOptions())
            .toList()

        assertEquals(2, events.size)
        assertTrue(events.first() is AsrEvent.Partial)
        assertTrue(events.last() is AsrEvent.Error)
    }

    @Test
    fun `warmup validates fixture and closed provider reports non recoverable error`() = runTest {
        val provider = FakeAsrProvider()
        assertTrue(provider.warmUp().isSuccess)
        assertFalse(provider.isOnline)
        provider.close()
        assertTrue(provider.warmUp().isFailure)

        provider.transcribe(flowOf(), AsrOptions()).test {
            val event = awaitItem() as AsrEvent.Error
            assertFalse(event.recoverable)
            assertEquals(ProviderError.Code.CLOSED, event.cause.code)
            awaitComplete()
        }
    }

    @Test
    fun `missing fixture fails warmup`() = runTest {
        assertTrue(FakeAsrProvider(fixturePath = "missing.jsonl").warmUp().isFailure)
    }
}
