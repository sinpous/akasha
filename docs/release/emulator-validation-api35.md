# Android 15 emulator validation

Date: 2026-07-11 through 2026-07-12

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
- Android System Intelligence was present as the API 35 system translation service. Akasha reports the Chinese-to-English model state, never starts a model download, and invokes translation only when the system reports an on-device model.
- The cloud translation failure chain now isolates provider exceptions and timeouts before trying the system on-device fallback; a failed sentence cannot cancel subsequent translation work.
- The app translation instrumentation test and all three settings instrumentation tests passed after switching the app module to `AndroidJUnitRunner`.
- Fresh installs of the final S30 Debug and minified test-signed Release APKs both completed cold starts with `MainActivity` resumed. Five seconds later both PIDs were alive and both crash buffers were empty; the Release package was not debuggable.
- Final Chinese utterances now expose a manual explanation action when the T3 cloud route is available. Requests use the existing non-blocking explanation queue, suppress duplicate taps while pending, and no longer leave non-triggering automatic requests stuck in `Pending`.
- The manual explanation Compose action passed on the API 35 emulator, and final S31 Debug and minified test-signed Release APKs both completed fresh cold starts with live PIDs, resumed activities, and empty crash buffers after five seconds.
- Diagnostics now reports real ASR first-result and final-translation P50/P95 latency from bounded in-memory windows using the monotonic elapsed-realtime clock; no transcript or translation text enters the metrics path.
- Realtime cloud ASR partial and final events now retain the first audio-chunk timestamp, preventing uptime-sized samples and ensuring both event types share one utterance key.
- The diagnostics latency rows passed an API 35 Compose instrumentation test. Final S32 Debug and minified test-signed Release APKs both completed fresh cold starts with live PIDs, resumed activities, and empty crash buffers after five seconds; the Release package was not debuggable.
- Gradle now produces an installable, signed `app-release.apk` directly. Protected release credentials take precedence when fully configured; a partial credential set fails configuration, while credential-free local builds explicitly use the Android development certificate.
- The Gradle-signed S33 Release APK completed a fresh cold start in 1.06 seconds. Five seconds later its PID was alive, `MainActivity` remained resumed, the crash buffer was empty, and the package was not debuggable.
- Anonymous telemetry now has a complete optional transport: default builds have no sender, enabled builds require a paired HTTPS endpoint and SHA-256 certificate pin, redirects are disabled, and `offlineOnly` blocks the request before socket I/O. The JSON schema can represent only latency percentiles, dropped-frame totals, and fixed-enum error counts.
- Telemetry consent is excluded from cloud backup and device transfer. Pipeline diagnostic callbacks are isolated from subtitle work, and diagnostics now renders the configured cloud ASR model or installed local sherpa model ID instead of a route enum.
- Final S34 Debug and minified Release APKs both completed user-level uninstall, fresh install, and cold start. Five seconds later both PIDs were alive, both activities were resumed, both crash buffers were empty, and the Release package was not debuggable.
- The S18 terminology page supports search and local add/edit/delete for up to 5,000 normalized entries. The file lives under `noBackupFilesDir`; context selection injects at most 30 relevant terms into cloud ASR hot words, translation prompts, and explanation requests.
- Optional organization glossary sync is manual-only and absent from default builds. Configured builds require paired HTTPS endpoint/certificate-pin values plus a separately entered encrypted Bearer credential; API 35 backup tests confirmed that neither the credential preferences nor the local glossary enter backup/device transfer.
- A one-time SiliconFlow credential was exercised without persistence. `/models` returned 91 models, the configured SenseVoice ASR returned a valid transcript, and CosyVoice returned non-empty audio. The API 35 provider editor then passed four consecutive combined Chat/ASR/TTS connection tests (`1073 ms`, `1123 ms`, `729 ms`, and `226 ms`).
- The original TTS probe reproduced `NetworkOnMainThreadException`: the OkHttp callback resumed on the Compose dispatcher before the streaming body read. Probe request construction and response consumption now run on `Dispatchers.IO`; callback cancellation uses cancellation-safe continuation resumption, JSON bodies are bounded to 2 MiB, TTS reads only the first byte, and HTTP 429/5xx/rejection/empty-body failures have separate UI states.
- Returning from the provider editor immediately after starting a combined probe cancelled the request without terminating the process or adding a crash record. The temporary credential and app test data were then cleared.
- Final S35 Debug and minified Release APKs both completed user-level uninstall, fresh install, and cold start. Five seconds later their PIDs were alive, their activities remained resumed, both crash buffers were empty, and the Release package was not debuggable.
- Offline ASR now exposes a shared installation lifecycle in Routing policy: not installed, waiting for validated Wi-Fi, downloading, ready, and failed. A retry and the session warm-up share one serialized controller, while model caches are excluded from backup and device transfer.
- Starting a model download and immediately leaving Routing policy returned to a stable state, left the process alive, and produced no Akasha exception. Slow-download unit coverage confirms cancellation interrupts blocking OkHttp I/O instead of surfacing an `InterruptedIOException` as an app failure.
- The official 54,344,380-byte Zipformer archive was fetched through an ephemeral test proxy, matched the pinned SHA-256 digest, and was removed after validation. With the verified model installed only in emulator test data, the real x86_64 sherpa JNI engine loaded and recognized the bundled 16 kHz Chinese WAV in 0.566 seconds.
- The final S36 minified Release APK installed directly, completed a 959 ms cold start, and remained resumed with a live PID and empty crash buffer after five seconds. The package was not debuggable.
- A fresh SiliconFlow audit reproduced transient upstream behavior without an Android crash: 2 of 10 un-retried chat requests returned HTTP 500, while SenseVoice ASR and CosyVoice TTS returned HTTP 200. Provider probes now retry HTTP 429, HTTP 5xx, and I/O failures inside one cancellation-safe 10-second total timeout.
- The previous SiliconFlow chat template returned HTTP 403 (`Model disabled`). The replacement `Qwen/Qwen2.5-7B-Instruct` was present in the account model list and returned standard final `content`; reasoning-only responses with blank final content are now rejected as structured provider failures so routing can fall back.
- An opt-in API 35 live-provider test passed six concurrent Chat/ASR/TTS probe rounds, 20 in-flight cancellation rounds, 12 real chat completions, and 12 configured-provider `MainActivity` background/foreground and recreation rounds with the microphone foreground service active. The one-time credential file and encrypted profile credential were removed, and the crash buffer remained empty.
- The final S37 minified Release APK completed a 1.17-second cold start with a 41.6 MiB PSS. It then survived 2,000 package-scoped random input events with an unchanged PID, no crash, ANR, or abnormal exit, and a stable 41.3 MiB PSS.
- S19 now uses the official RNNoise `v0.2` full model and SpeexDSP `1.2.1`. The 16 kHz capture path is resampled to two native 48 kHz RNNoise frames and back; native load, initialization, and processing failures are fused to an original-PCM bypass instead of escaping the capture loop.
- The API 35 native test passed three cases: 500 measured frames after warm-up averaged 0.404 ms, stationary-noise aggregate magnitude fell from 65,377,699 to 23, and 20 state create/destroy cycles completed without a native failure. All four release ABIs compiled and the RNNoise/SpeexDSP BSD licenses were present in the APK assets.
- The diagnostics A/B control switched between Auto, System, and RNNoise. Twenty rapid System/RNNoise source rebuilds retained the same app PID with an empty crash buffer; System reported bypassed frames while RNNoise disabled platform AEC/NS and reported processed frames.
- RNNoise state is now prepared before `AudioRecord.startRecording()`, so model initialization is excluded from realtime frame timing and cannot consume the first recorded frame. The final minified Release APK cold-started in 1.047 seconds and then ran 14,859 RNNoise frames through the concurrent full build with zero dropped or failed frames, a 0.663 ms mean, stable 36.6 MiB PSS, unchanged PID, and no crash or ANR.
- The S03 Ollama flow now permits connection testing before a model has been selected. A loopback `/v1/models` response populated `qwen2.5:7b`, the profile saved successfully, and the complete cold-start-to-save path stayed within the six-click acceptance limit.
- Local and private cleartext Ollama endpoints now pass Android network security and can create an OpenAI-compatible client without an API key. Public HTTPS profiles still require an encrypted stored key, blank local credentials omit the `Authorization` header, and both provider probes and provider traffic reject redirects without following their targets.
- The final S41 minified Release APK installed directly over existing app data and completed an 856 ms cold start. Five seconds later PID `29965` was alive, `MainActivity` remained resumed, the microphone foreground service was active, the crash buffer contained no record, and the package was not debuggable.

Build evidence:

- `./gradlew build checkModuleBoundaries --max-workers=2`: 2104 tasks, successful.
- `./gradlew :feature:settings:connectedDebugAndroidTest --max-workers=2`: 2 tests, successful.
- `./gradlew :provider:system-tts:connectedDebugAndroidTest --max-workers=2`: 1 test, successful.
- `./gradlew :app:connectedDebugAndroidTest --max-workers=2`: 1 test, successful.
- `./gradlew :feature:settings:connectedDebugAndroidTest --max-workers=2`: 3 S30 tests, successful.
- Final `./gradlew build checkModuleBoundaries --max-workers=2`: 2104 tasks, successful in 2m43s after the S30 review fixes.
- S30 Debug APK: v2 signed, SHA-256 `09d401fec4e0588a0c4702ee2f3f1819edfd6c086696031036d0c90233f49473`.
- S30 test-signed Release APK: v3 signed, SHA-256 `2052d3372d7d04c539341ab1c68e1938026d3b090c4d813d25daa169fc7a58c2`.
- `./gradlew :feature:session:connectedDebugAndroidTest --max-workers=2`: 1 S31 test, successful.
- Final S31 `./gradlew build checkModuleBoundaries --max-workers=2`: 2104 tasks, successful in 2m32s.
- S31 Debug APK: v2 signed, SHA-256 `750a7c03bc06e202b2ad829effc36c14ac0beb4f41effb4bd360b89f84669c4d`.
- S31 test-signed Release APK: v3 signed, SHA-256 `e58d5dc695b71aec3accb189d5c4027e1390004e500ee7820b2244d0085c3414`.
- `./gradlew :feature:diagnostics:connectedDebugAndroidTest --max-workers=2`: 1 S32 test, successful.
- Final S32 `./gradlew build checkModuleBoundaries --max-workers=2`: 2104 tasks, successful in 2m52s.
- S32 Debug APK: v2 signed, SHA-256 `92b03f31168af82c9dc3eaac1660e495f1e608a732d3e0fff755eb4cdd05af02`.
- S32 test-signed Release APK: v3 signed, SHA-256 `5f5db6acca0e0b323d96750d38f07e349e34767a1d59268747ab6c3c3da855ec`.
- S33 `./gradlew :app:assembleRelease :app:assembleDebug --max-workers=2`: 1124 tasks, successful in 54s.
- Final S33 `./gradlew build checkModuleBoundaries --max-workers=2`: 2105 tasks, successful in 1m36s.
- S33 Gradle-signed Release APK: v2 signed, SHA-256 `b1f774ee4b35467b11fb255a894e70915e4f2d88bcef1b02620e7b0c2f4b3bc3`.
- S34 targeted App, pipeline, and diagnostics unit tests: 317 tasks, successful in 29s, including a pinned local TLS server, redirect refusal, wrong-pin failure, and offline request-count assertion.
- `./gradlew :feature:diagnostics:connectedDebugAndroidTest --max-workers=2`: 2 S34 tests, successful in 11s.
- `./gradlew :app:connectedDebugAndroidTest --max-workers=2`: 2 S34 tests, successful in 1m9s.
- Final S34 `./gradlew build checkModuleBoundaries --max-workers=2`: 2105 tasks, successful in 4m16s.
- S34 Debug APK: v2 signed, SHA-256 `7d3c71ce1ab5227c8306bb78d6abe6e60aa868ed554d0da7337d54537af66fe0`.
- S34 Gradle-signed Release APK: v2 signed, SHA-256 `7d076b668b45fc8154f11a78f004a4b9e0ab94408769183cf7ff9478542c2c01`.
- `scripts/scan_release_secrets.sh app/build/outputs/apk/release/app-release.apk`: passed.
- S35 terminology, pipeline, provider-probe, OpenAI provider, settings, and app unit tests: successful, including concurrent glossary mutation, cancellation-after-late-headers, bounded-response, and off-main-thread response-read regressions.
- `./gradlew :feature:settings:connectedDebugAndroidTest :app:connectedDebugAndroidTest --max-workers=2`: 5 settings tests and 3 app tests, successful in 23s on API 35.
- Final S35 `./gradlew build checkModuleBoundaries --max-workers=2`: 2105 tasks, successful in 2m54s.
- S35 Debug APK: v2 signed, SHA-256 `62e2dcc1da7c5edeefcb0fb3cabfda9f2913464f11faf64bfaa504cf45409870`.
- S35 Gradle-signed Release APK: v2 signed, SHA-256 `9de10bb1e5996ac2f2519e91b4c53c154f90304e4bc59d05797e7e25c9edd78c`.
- `scripts/scan_release_secrets.sh app/build/outputs/apk/release/app-release.apk`: passed; additional source and Debug/Release APK key-pattern scans found no embedded test credential.
- S36 local-ASR unit coverage: 14 tests passed in both Debug and Release variants, including state transitions, Wi-Fi-policy retry, corrupt-marker recovery, checksum/path validation, resumable range handling, and cancellation of a throttled download.
- `./gradlew :feature:settings:connectedDebugAndroidTest --max-workers=2`: 6 S36 settings tests passed on API 35.
- `./gradlew :app:connectedDebugAndroidTest --max-workers=2`: 4 S36 app tests passed with zero skips, including real local-ASR JNI inference against the verified official model.
- Final post-review S36 `./gradlew build :app:bundleRelease checkModuleBoundaries --max-workers=2`: 2116 tasks succeeded in 1m41s, including Debug/Release tests, Lint, R8, signed APKs, and the signed Release AAB. The earlier non-incremental run succeeded in 3m21s.
- S36 Debug APK: v2 signed, SHA-256 `3e380930244bf556eae35326dc069249c531b631049ca45c95837f18178f5fec`.
- S36 Gradle-signed Release APK: v2 signed, SHA-256 `46718c96c3545e4780e8da6e45bc60d6bc8761701d531663a5bc4e0d79947016`.
- S36 Gradle-signed Release AAB: SHA-256 `c93a334c8fcdeee121976d1a788d472f979dd1f7bd31cdbeb3780fee10a42b75`.
- Release APK and AAB credential scans passed; the source-tree scan found no VLESS URI, supplied gateway token, or `sk-...` credential pattern.
- S37 provider-probe, OpenAI provider, and settings tests passed in Debug and Release variants, including transient retry recovery/exhaustion and reasoning-only blank-content rejection.
- The opt-in `SiliconFlowStabilityDeviceTest` passed on API 35 in 29.766 seconds after its live endpoint, cancellation, chat, foreground-service, and activity-lifecycle phases.
- Final S37 `./gradlew build :app:bundleRelease checkModuleBoundaries --max-workers=2`: 2116 tasks succeeded in 2m38s, including Debug/Release tests, Lint, R8, signed APKs, and the signed Release AAB.
- S37 Debug APK: v2 signed, SHA-256 `9dde697f0f9c547031a5d0ccaffc65ad36c17aad7d4d6c763029d874d17256cb`.
- S37 Gradle-signed Release APK: v2 signed, SHA-256 `f197ee7402302ed99c34e417e4f9d846ec2e02e77fd2a4a31d930d9a3c395e4f`.
- S37 Gradle-signed Release AAB: SHA-256 `3926945a3b4d0fb56ddbe10f791257443660c27573b3bb0e4402e367102afa40`.
- Debug APK, Release APK, Release AAB, and source-tree credential scans passed; no one-time SiliconFlow credential or other supplied test secret remained.
- `./gradlew :audio:capture:connectedDebugAndroidTest --max-workers=2`: 3 S19 native tests passed, covering processing latency, noise attenuation, invalid input, and repeated native lifecycle.
- `./gradlew :feature:diagnostics:connectedDebugAndroidTest --max-workers=2`: 3 diagnostics tests passed, including the A/B segmented control.
- Final S19 `./gradlew build :app:bundleRelease checkModuleBoundaries --max-workers=2`: 2137 tasks succeeded in 1m43s, including Debug/Release tests, Lint, R8, four-ABI native builds, signed APKs, and the signed Release AAB. The earlier non-incremental run succeeded in 2m45s.
- S19 Debug APK: v2 signed, SHA-256 `af462b8cf8b4106b674a355aa5a689af0d46988c65f3b2e73fbe41b8896f1c13`.
- S19 Gradle-signed Release APK: v2 signed, SHA-256 `c27430fc2b518e1efe3050244aad839f9b69385dbe91ef00a6115e24b18f145d`.
- S19 Gradle-signed Release AAB: SHA-256 `4424caf90349ecb9dc5e9a1180a365098de332e5e087e6380a26786d0a4d3fea`.
- Final APK, AAB, and source-tree credential scans passed; the supplied live-test credentials and VLESS URI are absent from source and release artifacts.
- S40 provider probes now preflight Android's default-network state before public requests while preserving loopback access for local Ollama/LM Studio endpoints. Unit coverage confirms that an unavailable public endpoint returns `Timeout` without invoking OkHttp transport.
- With airplane mode enabled and `Active default network: none`, the final API 35 Release displayed `Connection timed out` for a SiliconFlow connection test, retained PID `27535`, and left the crash buffer empty. Airplane mode was disabled and default network `102` was restored afterward.
- `:feature:settings:connectedDebugAndroidTest` passed 7/7 tests. The full offline provider-editor flow took 1.276 seconds and asserts the click-to-timeout interval is below 1.5 seconds.
- Final S40 `./gradlew build :app:bundleRelease checkModuleBoundaries --max-workers=2`: 2,138 tasks succeeded in 2m55s, including Debug/Release tests, Lint, R8, the Fake Provider coverage gate, four-ABI native builds, signed APKs, and the signed Release AAB.
- S40 Debug APK: v2 signed, SHA-256 `8423e8e53eea2c5a9ff18b4aa1bbc80f5db2348111ae7fc39aa451fd6668314f`.
- S40 Gradle-signed Release APK: v2 signed, SHA-256 `baf614b81002422c852dc1905cf8f880b23fecf68c8876f63d9dc25f1c36f971`.
- S40 Gradle-signed Release AAB: SHA-256 `95460be957994f77de3f339321be2a91a05b6477030146b9050dec0bf214d3cc`.
- S40 Release APK/AAB credential scans passed.
- `:feature:settings:connectedDebugAndroidTest` passed 8/8 S41 tests in 14.122 seconds. The complete Ollama model-discovery and save flow took 1.420 seconds; the disconnected public-provider flow took 1.191 seconds.
- Final S41 `./gradlew build :app:bundleRelease checkModuleBoundaries --max-workers=2`: 2,138 tasks succeeded in 2m30s, including Debug/Release tests, Lint, R8, the Fake Provider coverage gate, four-ABI native builds, signed APKs, and the signed Release AAB.
- S41 Debug APK: v2 signed, SHA-256 `f8af34b4a96a6764027f50eb8b662bdcfdc70bec6a4b46c04be9002e009fbc4e`.
- S41 Gradle-signed Release APK: v2 signed, SHA-256 `ae25a03bc49873db961b11df5aa1535a765ed1f79afb332782595de6768fc2ba`.
- S41 Gradle-signed Release AAB: SHA-256 `4bc13e20603480ed51bb8df2458eb7b77ca0ae387ace1a559890d5d85654cc61`.
- S41 Release APK/AAB and source-tree credential scans passed.

This evidence does not replace the physical-device requirements in `akasha_development_plan.md`: microphone quality and latency, 30-minute lock-screen survival and power, Bluetooth headset matrix, LE Audio, call interruption, and AudioPlaybackCapture still require real hardware.
