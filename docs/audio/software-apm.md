# Software microphone preprocessing

Akasha uses RNNoise only as a microphone fallback. The implementation is lazy:
the native library and model are not loaded while Android AEC and NS are usable.
Any library-load, state-creation, frame-shape, or processing error opens a
session-local circuit breaker and returns the original PCM frame. Native failure
therefore cannot turn into a retry loop on the realtime capture thread.
When fallback is needed, native state is prepared before `AudioRecord` starts so
model initialization cannot consume or delay the first captured frame.

## Pinned upstream inputs

- RNNoise `v0.2`, commit `904a876dce1f9ab8860c0a5000ed151f9f6eef58`, from
  `https://gitlab.xiph.org/xiph/rnnoise`.
- Full RNNoise model `rnnoise_data-0b50c45.tar.gz`, from
  `https://media.xiph.org/rnnoise/models/rnnoise_data-0b50c45.tar.gz`.
- Model archive SHA-256:
  `4ac81c5c0884ec4bd5907026aaae16209b7b76cd9d7f71af582094a2f98f4b43`.
- SpeexDSP `SpeexDSP-1.2.1`, commit
  `1b28a0f61bc31162979e1f26f3981fc3637095c8`, from
  `https://gitlab.xiph.org/xiph/speexdsp`.

Only the upstream files required by the scalar/SSE2/NEON RNNoise build and the
standalone SpeexDSP resampler are vendored. `os_support.h` is a local two-macro
adapter from RNNoise's `OPUS_CLEAR` name to its bundled `RNN_CLEAR` helper. No
algorithm or model weights are changed.

Both projects use BSD-3-Clause terms. Their original `COPYING` files are kept
beside the source and are also packaged as `assets/licenses/rnnoise.txt` and
`assets/licenses/speexdsp.txt` in the application.

## Audio path

The capture contract remains mono PCM16 at 16 kHz in 20 ms (320-sample) frames.
SpeexDSP quality 3 resamples each frame to 960 samples at 48 kHz. RNNoise then
processes two native 480-sample frames, and SpeexDSP converts the result back to
exactly 320 samples. Resampler and denoiser state are retained for the capture
session and destroyed on cancellation, source replacement, pause, or service
shutdown.

The native target is built for `arm64-v8a`, `armeabi-v7a`, `x86`, and `x86_64`.
Release R8 rules retain the JNI entry-point class and native member names.

## A/B modes

- `Auto`: enable Android AEC/NS/AGC; use RNNoise only when AEC or NS is reported
  unsupported or fails to attach.
- `System`: enable Android AEC/NS/AGC and always bypass RNNoise.
- `RNNoise`: disable Android AEC/NS/AGC and force RNNoise.

The selection is available only on the diagnostics page and lasts for the
current foreground-service session. Switching modes rebuilds only a microphone
capture source. Playback capture is left unchanged.

Diagnostics expose backend state, processed/bypassed/failed frame totals, and
mean processing time. They never retain PCM, transcript text, or provider data.

## Verification

`RnnoiseNativeDeviceTest` runs on API 35 x86_64 and verifies 500 consecutive
20 ms frames, bounded voice probabilities, non-empty transformed output, invalid
input rejection, and 20 create/destroy cycles. Its performance gate requires an
average processing time below 2 ms per frame after 50 warm-up frames. The API 35
x86_64 runs measured 0.244-0.404 ms across 500 frames; the final run was 404,358
ns. A separate stationary-noise run reduced aggregate PCM magnitude from
65,377,699 to 23 after warm-up. Physical device listening tests and the OEM/route
matrix remain release requirements.
