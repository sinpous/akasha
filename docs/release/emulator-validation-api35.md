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

Build evidence:

- `./gradlew build --max-workers=2`: 2089 tasks, successful.
- `scripts/scan_release_secrets.sh app/build/outputs/apk/release/app-release-unsigned.apk`: passed.

This evidence does not replace the physical-device requirements in `akasha_development_plan.md`: microphone quality and latency, 30-minute lock-screen survival and power, Bluetooth headset matrix, LE Audio, call interruption, and AudioPlaybackCapture still require real hardware.
