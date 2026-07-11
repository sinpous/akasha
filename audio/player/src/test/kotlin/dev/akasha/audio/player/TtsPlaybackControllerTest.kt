package dev.akasha.audio.player

import dev.akasha.core.model.PcmChunk
import dev.akasha.core.model.VoiceSpec
import dev.akasha.provider.api.TtsCapability
import dev.akasha.provider.api.TtsProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TtsPlaybackControllerTest {
    @Test
    fun `subtitle only is default and never requests focus`() = runTest {
        val focus = FakeFocus()
        val backend = FakeBackend()
        val controller = TtsPlaybackController(FakeProvider(), backend, focus, StandardTestDispatcher(testScheduler))
        controller.speak("one", VOICE)
        advanceUntilIdle()
        assertEquals(0, focus.requests.size)
        assertEquals(0, backend.started.size)
        controller.close()
    }

    @Test
    fun `duck mode requests transient duck focus and abandons immediately`() = runTest {
        val focus = FakeFocus()
        val backend = FakeBackend(autoComplete = true)
        val controller = TtsPlaybackController(FakeProvider(), backend, focus, StandardTestDispatcher(testScheduler))
        controller.setMode(OutputMode.TtsWithDuck)
        controller.speak("one", VOICE)
        advanceUntilIdle()
        assertEquals(listOf(FocusMode.Duck), focus.requests)
        assertEquals(1, focus.abandons)
        controller.close()
    }

    @Test
    fun `forced request speaks with duck focus while subtitle only`() = runTest {
        val focus = FakeFocus()
        val backend = FakeBackend(autoComplete = true)
        val controller = TtsPlaybackController(FakeProvider(), backend, focus, StandardTestDispatcher(testScheduler))

        controller.speak("clarify", VOICE, force = true)
        advanceUntilIdle()

        assertEquals(listOf(FocusMode.Duck), focus.requests)
        assertEquals(listOf("clarify"), backend.started.map(::decode))
        controller.close()
    }

    @Test
    fun `new sentence interrupts below seventy percent`() = runTest {
        val backend = FakeBackend()
        val controller = TtsPlaybackController(FakeProvider(), backend, FakeFocus(), StandardTestDispatcher(testScheduler))
        controller.setMode(OutputMode.TtsWithDuck)
        controller.speak("one", VOICE)
        runCurrent()
        backend.report(0.4f)
        controller.speak("two", VOICE)
        runCurrent()
        assertEquals(1, backend.flushes)
        assertEquals(listOf("one", "two"), backend.started.map(::decode))
        controller.close()
    }

    @Test
    fun `new sentence waits above seventy percent`() = runTest {
        val backend = FakeBackend()
        val controller = TtsPlaybackController(FakeProvider(), backend, FakeFocus(), StandardTestDispatcher(testScheduler))
        controller.setMode(OutputMode.TtsWithPause)
        controller.speak("one", VOICE)
        runCurrent()
        backend.report(0.8f)
        controller.speak("two", VOICE)
        runCurrent()
        assertEquals(0, backend.flushes)
        assertEquals(1, backend.started.size)
        backend.complete()
        runCurrent()
        assertEquals(listOf("one", "two"), backend.started.map(::decode))
        controller.close()
    }

    @Test
    fun `offline selector hides and rejects cloud provider`() {
        val local = FakeProvider("local", offline = true)
        val cloud = FakeProvider("cloud", offline = false)
        val selector = TtsProviderSelector(listOf(local, cloud))
        assertEquals(listOf(local), selector.selectable(offlineOnly = true))
        assertTrue(runCatching { selector.select("cloud", offlineOnly = true) }.isFailure)
        assertFalse(selector.selectable(false).isEmpty())
    }

    @Test
    fun `provider failure falls through without terminating request worker`() = runTest {
        val backend = FakeBackend(autoComplete = true)
        val reporter = FakeReporter()
        val controller = TtsPlaybackController(
            FailingProvider("primary"),
            backend,
            FakeFocus(),
            StandardTestDispatcher(testScheduler),
            reporter = reporter,
        )
        controller.setMode(OutputMode.TtsWithDuck)
        controller.setRoutes(listOf(TtsPlaybackRoute(FailingProvider("primary")), TtsPlaybackRoute(FakeProvider("fallback"))))

        controller.speak("one", VOICE)
        advanceUntilIdle()
        controller.setRoutes(listOf(TtsPlaybackRoute(FakeProvider("recovered"))))
        controller.speak("two", VOICE)
        advanceUntilIdle()

        assertEquals(listOf("one", "two"), backend.started.map(::decode))
        assertEquals(listOf("primary"), reporter.providerFailures)
        assertEquals(0, reporter.requestFailures)
        controller.close()
    }

    @Test
    fun `terminal block without pcm falls through to next provider`() = runTest {
        val backend = FakeBackend(autoComplete = true)
        val controller = TtsPlaybackController(
            EmptyProvider(),
            backend,
            FakeFocus(),
            StandardTestDispatcher(testScheduler),
        )
        controller.setMode(OutputMode.TtsWithDuck)
        controller.setRoutes(listOf(TtsPlaybackRoute(EmptyProvider()), TtsPlaybackRoute(FakeProvider())))

        controller.speak("fallback", VOICE)
        advanceUntilIdle()

        assertEquals(listOf("fallback"), backend.started.map(::decode))
        controller.close()
    }

    @Test
    fun `failed request does not prevent later playback`() = runTest {
        val backend = FakeBackend(autoComplete = true)
        val reporter = FakeReporter()
        val controller = TtsPlaybackController(
            FailingProvider(),
            backend,
            FakeFocus(),
            StandardTestDispatcher(testScheduler),
            reporter = reporter,
        )
        controller.setMode(OutputMode.TtsWithDuck)

        controller.speak("lost", VOICE)
        advanceUntilIdle()
        controller.setRoutes(listOf(TtsPlaybackRoute(FakeProvider())))
        controller.speak("recovered", VOICE)
        advanceUntilIdle()

        assertEquals(listOf("recovered"), backend.started.map(::decode))
        assertEquals(1, reporter.requestFailures)
        controller.close()
    }

    private class FakeProvider(
        override val id: String = "fake",
        offline: Boolean = true,
    ) : TtsProvider {
        override val capability = TtsCapability(true, offline, 16_000)
        override fun synthesize(text: String, voice: VoiceSpec): Flow<PcmChunk> =
            flowOf(PcmChunk(text.encodeToByteArray().even(), 16_000, 0, true))
        override suspend fun availableVoices() = listOf(VOICE)
        private fun ByteArray.even() = if (size % 2 == 0) this else this + 0
    }

    private class FailingProvider(override val id: String = "failing") : TtsProvider {
        override val capability = TtsCapability(true, true, 16_000)
        override fun synthesize(text: String, voice: VoiceSpec): Flow<PcmChunk> = flow {
            throw IllegalStateException("injected")
        }
        override suspend fun availableVoices() = listOf(VOICE)
    }

    private class EmptyProvider : TtsProvider {
        override val id = "empty"
        override val capability = TtsCapability(true, true, 16_000)
        override fun synthesize(text: String, voice: VoiceSpec): Flow<PcmChunk> =
            flowOf(PcmChunk(ByteArray(0), 16_000, 0, true))
        override suspend fun availableVoices() = listOf(VOICE)
    }

    private class FakeReporter : TtsPlaybackReporter {
        val providerFailures = mutableListOf<String>()
        var requestFailures = 0
        override fun onProviderFailure(providerId: String, error: Throwable) {
            providerFailures += providerId
        }
        override fun onRequestFailure(forced: Boolean) {
            requestFailures++
        }
    }

    private class FakeFocus : PlaybackFocus {
        val requests = mutableListOf<FocusMode>()
        var abandons = 0
        override fun request(mode: FocusMode): Boolean { requests += mode; return true }
        override fun abandon() { abandons++ }
    }

    private class FakeBackend(private val autoComplete: Boolean = false) : AudioPlaybackBackend {
        val started = mutableListOf<PreparedSentence>()
        var flushes = 0
        private var gate = CompletableDeferred<Unit>()
        private var progress: ((Float) -> Unit)? = null
        override suspend fun play(sentence: PreparedSentence, onProgress: (Float) -> Unit) {
            started += sentence
            progress = onProgress
            if (!autoComplete) gate.await()
            onProgress(1f)
            gate = CompletableDeferred()
        }
        fun report(value: Float) = progress?.invoke(value)
        fun complete() = gate.complete(Unit)
        override fun flush() { flushes++ }
        override fun close() = Unit
    }

    private fun decode(sentence: PreparedSentence) = sentence.pcm.decodeToString().trimEnd('\u0000')
    private companion object { val VOICE = VoiceSpec("voice", "Voice", "en") }
}
