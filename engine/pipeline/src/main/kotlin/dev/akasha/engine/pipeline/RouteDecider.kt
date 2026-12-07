package dev.akasha.engine.pipeline

enum class NetworkQuality { Good, Weak, Offline }
enum class AsrRoute { Cloud, CloudDegradedPartial, Local, Stop }

/** Low-latency speech-to-speech bypass (development plan 11.3 M1). */
enum class S2sRoute { Off, Bypass }
enum class MachineRoute { Cloud, Local, Disabled }

data class RouteInputs(
    val network: NetworkQuality,
    val offlineOnly: Boolean,
    val localModelReady: Boolean,
    val batteryPercent: Int,
    val thermalThrottling: Boolean,
    val s2sReady: Boolean = false,
    val s2sLanguagePairSupported: Boolean = false,
) {
    init { require(batteryPercent in 0..100) }
}

data class RouteDecision(
    val asr: AsrRoute,
    val translation: MachineRoute,
    val explanation: MachineRoute,
    val reason: RouteReason,
    val s2s: S2sRoute = S2sRoute.Off,
)

enum class RouteReason { Normal, Privacy, WeakNetwork, Offline, LocalUnavailable, PowerOrThermal, ProviderFailure }

/** Pure routing table for ASR, translation, and explanation timelines. */
object RouteDecider {
    fun decide(input: RouteInputs): RouteDecision {
        val base = rawDecide(input)
        val bypass = input.s2sReady && input.s2sLanguagePairSupported &&
            base.asr == AsrRoute.Cloud && base.reason == RouteReason.Normal
        return if (bypass) base.copy(s2s = S2sRoute.Bypass) else base
    }

    private fun rawDecide(input: RouteInputs): RouteDecision {
        if (input.network == NetworkQuality.Offline) {
            return if (input.localModelReady) {
                RouteDecision(AsrRoute.Local, MachineRoute.Local, MachineRoute.Disabled, RouteReason.Offline)
            } else {
                RouteDecision(AsrRoute.Stop, MachineRoute.Disabled, MachineRoute.Disabled, RouteReason.LocalUnavailable)
            }
        }

        if (input.batteryPercent < LOW_BATTERY_PERCENT || input.thermalThrottling) {
            return if (input.offlineOnly) {
                if (input.localModelReady) {
                    RouteDecision(AsrRoute.Local, MachineRoute.Local, MachineRoute.Disabled, RouteReason.Privacy)
                } else {
                    RouteDecision(AsrRoute.Stop, MachineRoute.Disabled, MachineRoute.Disabled, RouteReason.LocalUnavailable)
                }
            } else {
                RouteDecision(AsrRoute.Cloud, MachineRoute.Cloud, MachineRoute.Disabled, RouteReason.PowerOrThermal)
            }
        }

        if (input.offlineOnly) {
            return if (input.localModelReady) {
                RouteDecision(AsrRoute.Local, MachineRoute.Local, MachineRoute.Disabled, RouteReason.Privacy)
            } else {
                RouteDecision(AsrRoute.Stop, MachineRoute.Disabled, MachineRoute.Disabled, RouteReason.LocalUnavailable)
            }
        }

        return when (input.network) {
            NetworkQuality.Good -> RouteDecision(
                AsrRoute.Cloud,
                MachineRoute.Cloud,
                MachineRoute.Cloud,
                RouteReason.Normal,
            )
            NetworkQuality.Weak -> if (input.localModelReady) {
                RouteDecision(AsrRoute.Local, MachineRoute.Cloud, MachineRoute.Disabled, RouteReason.WeakNetwork)
            } else {
                RouteDecision(
                    AsrRoute.CloudDegradedPartial,
                    MachineRoute.Cloud,
                    MachineRoute.Disabled,
                    RouteReason.WeakNetwork,
                )
            }
            NetworkQuality.Offline -> error("Handled above")
        }
    }

    private const val LOW_BATTERY_PERCENT = 15
}
