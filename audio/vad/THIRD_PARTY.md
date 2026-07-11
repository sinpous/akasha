# VAD third-party assets

- `src/main/assets/silero_vad.onnx` is the official Silero VAD model downloaded from
  `snakers4/silero-vad/src/silero_vad/data/silero_vad.onnx`.
  SHA-256: `1a153a22f4509e292a94e67d6f9b85e8deb25b4988682b7e174c65279d8788e3`.
- Native libraries under `src/main/jniLibs/` come from the official sherpa-onnx
  `v1.10.30` Android release. `arm64-v8a` and `armeabi-v7a` support devices;
  `x86_64` supports emulator verification.
- `com.k2fsa.sherpa.onnx.Vad` follows the official v1.10.30 Kotlin JNI binding and
  retains its upstream copyright notice.

Silero VAD is distributed under the MIT License. sherpa-onnx is distributed
under the Apache License 2.0. Full texts are retained under `LICENSES/`.
