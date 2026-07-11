package dev.akasha.audio.route

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BluetoothRouteManagerTest {
    @Test
    fun `phone microphone is the default and does not touch platform`() = runTest {
        val platform = FakePlatform()
        val manager = manager(platform)
        assertEquals(AudioRouteState.PhoneMic, manager.state.value)
        assertEquals(0, platform.phoneSelections)
        manager.close()
    }

    @Test
    fun `headset activates immediately when platform succeeds`() = runTest {
        val platform = FakePlatform(results = ArrayDeque(listOf(RouteActivation(true, "TWS"))))
        val manager = manager(platform)
        manager.select(RouteMode.HeadsetMic)
        runCurrent()
        assertEquals(AudioRouteState.HeadsetMicActive("TWS"), manager.state.value)
        assertEquals(1, platform.activations)
        manager.close()
    }

    @Test
    fun `activation retries once after three seconds`() = runTest {
        val platform = FakePlatform(results = ArrayDeque(listOf(RouteActivation(false), RouteActivation(true, "TWS"))))
        val manager = manager(platform)
        manager.select(RouteMode.HeadsetMic)
        runCurrent()
        assertEquals(AudioRouteState.HeadsetMicRequested(1), manager.state.value)
        advanceTimeBy(2_999)
        runCurrent()
        assertEquals(1, platform.activations)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(AudioRouteState.HeadsetMicActive("TWS"), manager.state.value)
        assertEquals(2, platform.activations)
        manager.close()
    }

    @Test
    fun `second failure falls back and reports without crashing`() = runTest {
        val platform = FakePlatform(results = ArrayDeque(listOf(RouteActivation(false), RouteActivation(false))))
        val reports = mutableListOf<RouteDiagnosticEvent>()
        var notices = 0
        val manager = manager(platform, RouteDiagnostics(reports::add), RouteNotifier { notices++ })
        manager.select(RouteMode.HeadsetMic)
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(AudioRouteState.Fallback(FallbackReason.ActivationFailed), manager.state.value)
        assertEquals(1, platform.phoneSelections)
        assertTrue(reports.any { it.reason == FallbackReason.ActivationFailed })
        assertEquals(1, notices)
        manager.close()
    }

    @Test
    fun `missing permission never calls bluetooth API`() = runTest {
        val platform = FakePlatform(hasBluetoothPermission = false)
        val manager = manager(platform)
        manager.select(RouteMode.HeadsetMic)
        runCurrent()
        assertEquals(AudioRouteState.Fallback(FallbackReason.PermissionDenied), manager.state.value)
        assertEquals(0, platform.activations)
        manager.close()
    }

    @Test
    fun `disconnect converges to fallback within two seconds`() = runTest {
        var nanos = 1_000_000_000L
        val platform = FakePlatform(results = ArrayDeque(listOf(RouteActivation(true, "TWS"))))
        val manager = BluetoothRouteManager(
            platform,
            clockNanos = { nanos },
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        val event = async { manager.events.first { it.state is AudioRouteState.Fallback } }
        runCurrent()
        val disconnectedAt = nanos
        platform.disconnect()
        nanos += 1_500_000_000L
        runCurrent()
        assertEquals(AudioRouteState.Fallback(FallbackReason.Disconnected), manager.state.value)
        assertTrue(event.await().timestampNanos - disconnectedAt < 2_000_000_000L)
        manager.close()
    }

    @Test
    fun `permanent focus loss pauses and clears communication route`() = runTest {
        val platform = FakePlatform()
        val manager = manager(platform)
        manager.onAudioFocusLoss()
        runCurrent()
        assertEquals(AudioRouteState.Paused(PauseReason.AudioFocusLoss), manager.state.value)
        assertEquals(1, platform.phoneSelections)
        manager.close()
    }

    @Test
    fun `selecting phone cancels a pending retry`() = runTest {
        val platform = FakePlatform(results = ArrayDeque(listOf(RouteActivation(false), RouteActivation(true))))
        val manager = manager(platform)
        manager.select(RouteMode.HeadsetMic)
        runCurrent()
        manager.select(RouteMode.PhoneMic)
        runCurrent()
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals(AudioRouteState.PhoneMic, manager.state.value)
        assertEquals(1, platform.activations)
        manager.close()
    }

    private fun kotlinx.coroutines.test.TestScope.manager(
        platform: FakePlatform,
        diagnostics: RouteDiagnostics = RouteDiagnostics.None,
        notifier: RouteNotifier = RouteNotifier.None,
    ) = BluetoothRouteManager(
        platform = platform,
        diagnostics = diagnostics,
        notifier = notifier,
        dispatcher = StandardTestDispatcher(testScheduler),
    )

    private class FakePlatform(
        override val hasBluetoothPermission: Boolean = true,
        private val results: ArrayDeque<RouteActivation> = ArrayDeque(),
    ) : CommunicationRoutePlatform {
        var activations = 0
        var phoneSelections = 0
        private var listener: CommunicationRoutePlatform.Listener? = null

        override suspend fun activateHeadset(): RouteActivation {
            activations++
            return results.removeFirstOrNull() ?: RouteActivation(false)
        }
        override fun usePhoneMic() { phoneSelections++ }
        override fun setListener(listener: CommunicationRoutePlatform.Listener?) { this.listener = listener }
        fun disconnect() = listener?.onHeadsetDisconnected()
        override fun close() = Unit
    }
}
