package dev.akasha.engine.pipeline

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

class RouteDeciderTest {
    @Test
    fun `good online network routes all timelines to cloud`() {
        assertEquals(
            RouteDecision(AsrRoute.Cloud, MachineRoute.Cloud, MachineRoute.Cloud, RouteReason.Normal),
            decide(NetworkQuality.Good, offline = false, local = false),
        )
    }

    @Test
    fun `privacy mode routes locally and disables explanation`() {
        assertEquals(
            RouteDecision(AsrRoute.Local, MachineRoute.Local, MachineRoute.Disabled, RouteReason.Privacy),
            decide(NetworkQuality.Good, offline = true, local = true),
        )
    }

    @Test
    fun `weak network uses local ASR and cloud translation when available`() {
        assertEquals(
            RouteDecision(AsrRoute.Local, MachineRoute.Cloud, MachineRoute.Disabled, RouteReason.WeakNetwork),
            decide(NetworkQuality.Weak, offline = false, local = true),
        )
    }

    @Test
    fun `weak network degrades cloud partial when local unavailable`() {
        assertEquals(AsrRoute.CloudDegradedPartial, decide(NetworkQuality.Weak, false, false).asr)
    }

    @Test
    fun `offline routes locally regardless of privacy and battery`() {
        for (privacy in listOf(false, true)) for (battery in listOf(0, 14, 15, 100)) {
            val result = RouteDecider.decide(RouteInputs(NetworkQuality.Offline, privacy, true, battery, false))
            assertEquals(AsrRoute.Local, result.asr)
            assertEquals(MachineRoute.Local, result.translation)
        }
    }

    @Test
    fun `offline without model stops`() {
        assertEquals(AsrRoute.Stop, decide(NetworkQuality.Offline, false, false).asr)
    }

    @Test
    fun `low battery or thermal throttling prefers cloud when network is available`() {
        for (network in listOf(NetworkQuality.Good, NetworkQuality.Weak)) {
            for ((battery, thermal) in listOf(14 to false, 80 to true)) {
                val result = RouteDecider.decide(RouteInputs(network, false, true, battery, thermal))
                assertEquals(AsrRoute.Cloud, result.asr)
                assertEquals(RouteReason.PowerOrThermal, result.reason)
            }
        }
    }

    @Test
    fun `privacy never selects cloud even under power pressure`() {
        val result = RouteDecider.decide(RouteInputs(NetworkQuality.Weak, true, true, 5, true))
        assertEquals(AsrRoute.Local, result.asr)
        assertEquals(MachineRoute.Local, result.translation)
    }

    @Test
    fun `all input combinations produce a decision`() {
        for (network in NetworkQuality.entries) {
            for (privacy in listOf(false, true)) {
                for (local in listOf(false, true)) {
                    for (battery in listOf(0, 14, 15, 20, 21, 100)) {
                        for (thermal in listOf(false, true)) {
                            assertNotNull(RouteDecider.decide(RouteInputs(network, privacy, local, battery, thermal)))
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `s2s bypass is selected only when ready and pair supported on a normal cloud route`() {
        assertEquals(
            S2sRoute.Bypass,
            decide(NetworkQuality.Good, offline = false, local = false, s2sReady = true, s2sPair = true).s2s,
        )
        assertEquals(
            S2sRoute.Off,
            decide(NetworkQuality.Good, offline = false, local = false, s2sReady = true, s2sPair = false).s2s,
        )
        assertEquals(
            S2sRoute.Off,
            decide(NetworkQuality.Weak, offline = false, local = false, s2sReady = true, s2sPair = true).s2s,
        )
        assertEquals(
            S2sRoute.Off,
            decide(NetworkQuality.Good, offline = true, local = true, s2sReady = true, s2sPair = true).s2s,
        )
    }

    private fun decide(network: NetworkQuality, offline: Boolean, local: Boolean) =
        RouteDecider.decide(RouteInputs(network, offline, local, 80, false))

    private fun decide(
        network: NetworkQuality,
        offline: Boolean,
        local: Boolean,
        s2sReady: Boolean,
        s2sPair: Boolean,
    ) = RouteDecider.decide(RouteInputs(network, offline, local, 80, false, s2sReady, s2sPair))
}
