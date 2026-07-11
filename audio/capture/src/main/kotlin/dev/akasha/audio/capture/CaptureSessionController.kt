package dev.akasha.audio.capture

import android.media.AudioManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Pure session state machine shared by the foreground service and tests. */
class CaptureSessionController {
    private val mutableState = MutableStateFlow<CaptureSessionState>(CaptureSessionState.Idle)
    val state: StateFlow<CaptureSessionState> = mutableState.asStateFlow()

    fun start(fromForeground: Boolean, permissionGranted: Boolean) {
        require(fromForeground) { "Capture must be started from a foreground activity" }
        mutableState.value = if (permissionGranted) {
            CaptureSessionState.Preparing
        } else {
            CaptureSessionState.Paused(PauseReason.PermissionDenied, resumeOnFocusGain = false)
        }
    }

    fun onCaptureStarted() {
        if (mutableState.value == CaptureSessionState.Preparing) {
            mutableState.value = CaptureSessionState.Listening
        }
    }

    fun pause(reason: PauseReason = PauseReason.User, resumeOnFocusGain: Boolean = false) {
        if (mutableState.value != CaptureSessionState.Idle) {
            mutableState.value = CaptureSessionState.Paused(reason, resumeOnFocusGain)
        }
    }

    fun onAudioFocusChanged(change: Int): FocusAction = when (change) {
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
        -> {
            pause(PauseReason.AudioFocus, resumeOnFocusGain = true)
            FocusAction.Pause
        }
        AudioManager.AUDIOFOCUS_LOSS -> {
            pause(PauseReason.AudioFocus, resumeOnFocusGain = false)
            FocusAction.Pause
        }
        AudioManager.AUDIOFOCUS_GAIN -> {
            val current = mutableState.value
            if (current is CaptureSessionState.Paused && current.resumeOnFocusGain) {
                mutableState.value = CaptureSessionState.Preparing
                FocusAction.Resume
            } else {
                FocusAction.None
            }
        }
        else -> FocusAction.None
    }

    fun permissionRevoked() {
        mutableState.value = CaptureSessionState.Paused(PauseReason.PermissionDenied, resumeOnFocusGain = false)
    }

    fun stop() {
        mutableState.value = CaptureSessionState.Idle
    }
}

sealed interface CaptureSessionState {
    data object Idle : CaptureSessionState
    data object Preparing : CaptureSessionState
    data object Listening : CaptureSessionState
    data class Paused(val reason: PauseReason, val resumeOnFocusGain: Boolean) : CaptureSessionState
}

enum class PauseReason { User, AudioFocus, PermissionDenied, CaptureFailure }
enum class FocusAction { None, Pause, Resume }
