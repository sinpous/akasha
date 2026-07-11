package dev.akasha.audio.route

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Owns explicit headset-microphone routing and deterministic fallback behavior. */
class BluetoothRouteManager(
    private val platform: CommunicationRoutePlatform,
    private val diagnostics: RouteDiagnostics = RouteDiagnostics.None,
    private val notifier: RouteNotifier = RouteNotifier.None,
    private val retryDelayMs: Long = 3_000,
    private val clockNanos: () -> Long = System::nanoTime,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : AutoCloseable, CommunicationRoutePlatform.Listener {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val mutableState = MutableStateFlow<AudioRouteState>(AudioRouteState.PhoneMic)
    private val mutableEvents = MutableSharedFlow<RouteEvent>(extraBufferCapacity = 8)
    private var transitionJob: Job? = null

    val state: StateFlow<AudioRouteState> = mutableState.asStateFlow()
    val events: SharedFlow<RouteEvent> = mutableEvents.asSharedFlow()

    init { platform.setListener(this) }

    /** Switches mode; HeadsetMic must only be called after the UI consequence confirmation. */
    fun select(mode: RouteMode) {
        transitionJob?.cancel()
        transitionJob = when (mode) {
            RouteMode.PhoneMic -> scope.launch { switchToPhone(AudioRouteState.PhoneMic) }
            RouteMode.HeadsetMic -> scope.launch { requestHeadset() }
        }
    }

    /** Handles permanent focus loss caused by a call without competing for the route. */
    fun onAudioFocusLoss() {
        transitionJob?.cancel()
        transitionJob = scope.launch {
            runCatching(platform::usePhoneMic).onFailure {
                diagnostics.report(RouteDiagnosticEvent("focus-loss", FallbackReason.PlatformError, it))
            }
            emit(AudioRouteState.Paused(PauseReason.AudioFocusLoss))
        }
    }

    override fun onHeadsetDisconnected() {
        transitionJob?.cancel()
        transitionJob = scope.launch { fallback(FallbackReason.Disconnected, "headset-disconnected") }
    }

    override fun close() {
        transitionJob?.cancel()
        platform.setListener(null)
        runCatching(platform::usePhoneMic)
        platform.close()
        scope.cancel()
    }

    private suspend fun requestHeadset() {
        if (!platform.hasBluetoothPermission) {
            fallback(FallbackReason.PermissionDenied, "permission")
            return
        }
        repeat(MAX_ATTEMPTS) { index ->
            emit(AudioRouteState.HeadsetMicRequested(index + 1))
            val result = runCatching { platform.activateHeadset() }
            val activation = result.getOrElse { error ->
                diagnostics.report(RouteDiagnosticEvent("activate-headset", FallbackReason.PlatformError, error))
                if (index == MAX_ATTEMPTS - 1) fallback(FallbackReason.PlatformError, "activate-headset")
                return@getOrElse RouteActivation(false)
            }
            if (activation.success) {
                emit(AudioRouteState.HeadsetMicActive(activation.deviceName))
                return
            }
            if (index < MAX_ATTEMPTS - 1) delay(retryDelayMs)
        }
        if (state.value !is AudioRouteState.Fallback) {
            fallback(FallbackReason.ActivationFailed, "activate-headset")
        }
    }

    private suspend fun fallback(reason: FallbackReason, operation: String) {
        runCatching(platform::usePhoneMic).onFailure { error ->
            diagnostics.report(RouteDiagnosticEvent("$operation-phone-fallback", FallbackReason.PlatformError, error))
        }
        diagnostics.report(RouteDiagnosticEvent(operation, reason))
        notifier.headsetFallback()
        emit(AudioRouteState.Fallback(reason))
    }

    private suspend fun switchToPhone(state: AudioRouteState) {
        runCatching(platform::usePhoneMic).onFailure { error ->
            diagnostics.report(RouteDiagnosticEvent("phone-mic", FallbackReason.PlatformError, error))
            emit(AudioRouteState.Fallback(FallbackReason.PlatformError))
            return
        }
        emit(state)
    }

    private suspend fun emit(value: AudioRouteState) {
        mutableState.value = value
        mutableEvents.emit(RouteEvent(value, clockNanos()))
    }

    private companion object { const val MAX_ATTEMPTS = 2 }
}
