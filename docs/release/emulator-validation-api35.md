# Android 15 emulator validation

Date: 2026-07-11

Environment:

- Android 15 / API 35 Google APIs x86_64
- AVD: `akasha_api35` (`sdk_gphone64_x86_64`, 1080x2400)
- APK: `app-debug.apk`

Verified:

- Fresh install displays the mandatory third-party data-processing notice.
- Denying `RECORD_AUDIO` leaves the activity resumed, creates no capture service, and produces no crash or ANR.
- Granting `RECORD_AUDIO` starts `AudioCaptureService` as a microphone foreground service.
- `dumpsys media.audio_flinger` reports an active 16 kHz record thread.
- Pause moves the record thread to standby; resume creates an active 16 kHz record thread again.
- Android 13+ notification permission is requested after microphone permission. After granting it, the foreground notification is reposted and `numPostedByApp` increments.
- Headset mode shows the call-quality warning before requesting `BLUETOOTH_CONNECT`.
- Denying Bluetooth permission retains phone-microphone mode without a crash.
- With permission granted and no headset attached, headset activation retries, records `ActivationFailed`, and retains the phone communication device.
- Diagnostics renders live dropped-frame, AEC/NS, route, Bluetooth-device, and thermal values from the capture binder and route manager.
- Main controls fit the 1080x2400 viewport without overlapping the pause action; long microphone choices remain horizontally scrollable.
- Granting entire-screen MediaProjection switches the capture foreground-service type from microphone (`0x80`) to media projection (`0x20`).
- During projection, AudioFlinger reports an active 16 kHz `AUDIO_SOURCE_REMOTE_SUBMIX` record thread owned by Akasha.
- Fifteen seconds of uncapturable playback silence stops MediaProjection, switches the service and UI back to the phone microphone, and leaves the process alive with an empty crash buffer.
- The final minified, test-signed Release APK cold-starts with the activity resumed and microphone foreground service active; it is not debuggable and produces no startup crash.
- With an HTTPS probe profile active, diagnostics reported `Weak / 1097 ms`; airplane mode changed it to `Offline / No samples` within two seconds, and restoring connectivity triggered an immediate probe reporting `Good / 338 ms` within four seconds. The PID remained stable and the crash buffer stayed empty.
- The TTS routing page exposes local bilingual VITS and system TTS without requiring a cloud TTS profile. Two API 35 settings instrumentation tests passed, including the built-in-route assertion.
- A real API 35 `SystemTtsProvider` instrumentation test synthesized an English clarification into non-empty PCM16 blocks and a terminal block through Google TTS.
- Clarification actions now force a one-shot ducked read even in subtitle-only mode. Unit tests cover forced playback, provider fallback, recovery after an all-provider failure, and the Compose clarification callback.
- Fresh installs of the final S29 Debug and minified test-signed Release APKs both cold-started with their activities resumed; five seconds later their PIDs remained alive and both crash buffers were empty.

Build evidence:

- `./gradlew build checkModuleBoundaries --max-workers=2`: 2104 tasks, successful.
- `./gradlew :feature:settings:connectedDebugAndroidTest --max-workers=2`: 2 tests, successful.
- `./gradlew :provider:system-tts:connectedDebugAndroidTest --max-workers=2`: 1 test, successful.
- `scripts/scan_release_secrets.sh app/build/outputs/apk/release/app-release-test-signed.apk`: passed.

This evidence does not replace the physical-device requirements in `akasha_development_plan.md`: microphone quality and latency, 30-minute lock-screen survival and power, Bluetooth headset matrix, LE Audio, call interruption, and AudioPlaybackCapture still require real hardware.
