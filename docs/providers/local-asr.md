# Local ASR model lifecycle

Akasha uses the pinned sherpa-onnx Chinese Zipformer mobile model for offline
speech recognition. Open **Settings > Routing policy** to see its current state
and start or retry installation. The UI distinguishes an absent model, a
Wi-Fi-policy block, an active download, a verified installation, and a failed
installation.

The default large-transfer policy requires a validated Wi-Fi connection. The
download is resumable, is verified against the descriptor's SHA-256 digest,
and is extracted through a traversal- and link-rejecting archive reader before
the installation marker is written. Cancelling the screen operation interrupts
network I/O and retains any partial archive for the next attempt.

The production descriptor is:

```text
ID:     sherpa-onnx-streaming-zipformer-zh-14M-2023-02-23-mobile
Source: official k2-fsa/sherpa-onnx GitHub release
SHA-256: d394cab72b17f788b8b09ffc610f5f070e610fecf022eedca2eae9e38be4f20a
```

The settings UI and session runtime share one model controller, so background
warm-up and a manual retry cannot create competing downloads. Inference remains
on the dedicated `asr-local` thread. Downloaded models live under
`files/models/` and are excluded from cloud backup and device transfer because
they are reproducible, integrity-checked artifacts.

`LocalAsrProviderDeviceTest` is an optional large-artifact instrumentation test.
It skips when the official model is absent; when a verified model is installed
in the target app data, it loads the real JNI engine and recognizes the bundled
16 kHz Chinese sample.
