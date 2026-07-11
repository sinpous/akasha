package dev.akasha.engine.pipeline

enum class NetworkQuality { Good, Weak, Offline }
enum class AsrRoute { Cloud, CloudDegradedPartial, Local, Stop }
enum class MachineRoute { Cloud, Local, Disabled }

data class RouteInputs(
    val network: NetworkQuality,
    val offlineOnly: Boolean,
    val localModelReady: Boolean,
    val batteryPercent: Int,
    val thermalThrottling: Boolean,
) {
    init { require(batteryPercent in 0..100) }
}

data class RouteDecision(
    val asr: AsrRoute,
    val translation: MachineRoute,
    val explanation: MachineRoute,
    val reason: RouteReason,
)

enum class RouteReason { Normal, Privacy, WeakNetwork, Offline, LocalUnavailable, PowerOrThermal, ProviderFailure }

/** Pure routing table for ASR, translation, and explanation timelines. */
object RouteDecider {
    fun decide(input: RouteInputs): RouteDecision {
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
