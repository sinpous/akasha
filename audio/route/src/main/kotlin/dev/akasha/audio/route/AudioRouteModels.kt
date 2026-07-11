package dev.akasha.audio.route

sealed interface AudioRouteState {
    data object PhoneMic : AudioRouteState
    data class HeadsetMicRequested(val attempt: Int) : AudioRouteState
    data class HeadsetMicActive(val deviceName: String?) : AudioRouteState
    data class Fallback(val reason: FallbackReason) : AudioRouteState
    data class Paused(val reason: PauseReason) : AudioRouteState
}

enum class FallbackReason { ActivationFailed, Disconnected, PermissionDenied, PlatformError }
enum class PauseReason { AudioFocusLoss }
enum class RouteMode { PhoneMic, HeadsetMic }

data class RouteEvent(
    val state: AudioRouteState,
    val timestampNanos: Long,
)

fun interface RouteDiagnostics {
    fun report(event: RouteDiagnosticEvent)

    companion object { val None = RouteDiagnostics { } }
}

fun interface RouteNotifier {
    fun headsetFallback()

    companion object { val None = RouteNotifier { } }
}

data class RouteDiagnosticEvent(
    val operation: String,
    val reason: FallbackReason,
    val throwable: Throwable? = null,
)

interface CommunicationRoutePlatform : AutoCloseable {
    val hasBluetoothPermission: Boolean
    suspend fun activateHeadset(): RouteActivation
    fun usePhoneMic()
    fun setListener(listener: Listener?)

    interface Listener {
        fun onHeadsetDisconnected()
    }
}

data class RouteActivation(val success: Boolean, val deviceName: String? = null)
