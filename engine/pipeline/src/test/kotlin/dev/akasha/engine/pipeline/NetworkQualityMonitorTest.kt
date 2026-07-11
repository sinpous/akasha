package dev.akasha.engine.pipeline

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NetworkQualityMonitorTest {
    @Test
    fun `requires two consecutive weak classifications`() {
        val tracker = NetworkQualityTracker(NetworkQuality.Good, alpha = 1.0)
        assertEquals(NetworkQuality.Good, tracker.sample(801))
        assertEquals(NetworkQuality.Weak, tracker.sample(900))
    }

    @Test
    fun `alternating classifications do not switch`() {
        val tracker = NetworkQualityTracker(NetworkQuality.Good, alpha = 1.0)
        repeat(10) { index -> tracker.sample(if (index % 2 == 0) 801 else 799) }
        assertEquals(NetworkQuality.Good, tracker.sample(801))
    }

    @Test
    fun `ema smooths RTT`() {
        val tracker = NetworkQualityTracker(NetworkQuality.Good, alpha = 0.5)
        tracker.sample(100)
        tracker.sample(300)
        assertEquals(200, tracker.smoothedRttMs)
    }

    @Test
    fun `reconnect classification does not reuse stale rtt`() {
        val tracker = NetworkQualityTracker(NetworkQuality.Good, alpha = 0.3)
        tracker.sample(100)
        tracker.disconnected()

        assertEquals(NetworkQuality.Weak, tracker.sample(1_200))
        assertEquals(1_200, tracker.smoothedRttMs)
    }

    @Test
    fun `hard disconnect is immediate`() = runTest {
        val monitor = NetworkQualityMonitor(
            probe = RttProbe { 100 },
            intervalMs = 15_000,
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        monitor.setConnected(false)
        assertEquals(NetworkQuality.Offline, monitor.quality.value)
        assertEquals(null, monitor.rttMs.value)
        monitor.close()
    }

    @Test
    fun `probe runs every fifteen seconds`() = runTest {
        var calls = 0
        val monitor = NetworkQualityMonitor(
            probe = RttProbe { calls++; 100 },
            intervalMs = 15_000,
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        runCurrent()
        assertEquals(1, calls)
        advanceTimeBy(14_999)
        runCurrent()
        assertEquals(1, calls)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, calls)
        monitor.close()
    }

    @Test
    fun `successful reconnect probes immediately and leaves offline state`() = runTest {
        var calls = 0
        val monitor = NetworkQualityMonitor(
            probe = RttProbe { calls++; 120 },
            initial = NetworkQuality.Offline,
            intervalMs = 15_000,
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        runCurrent()
        assertEquals(0, calls)

        monitor.setConnected(true)
        runCurrent()

        assertEquals(1, calls)
        assertEquals(NetworkQuality.Good, monitor.quality.value)
        assertEquals(120, monitor.rttMs.value)
        monitor.close()
    }
}
