# Release checklist

- [ ] Run `./gradlew build bundleRelease` and `scripts/scan_release_secrets.sh` against the release artifact.
- [ ] Run Macrobenchmark on representative flagship and mid-range physical devices; archive raw JSON results.
- [ ] Capture a 30-minute session with Battery Historian and record CPU and battery values in the KPI JSON.
- [ ] Run `scripts/check_kpi.py <device-metrics.json>`; every KPI must pass before promotion.
- [ ] Verify Android 10-15 permissions: microphone, foreground service, notifications, Bluetooth, and optional overlay denial.
- [ ] Repeat route tests with classic A2DP/HFP, dual-mode TWS, and LE Audio hardware.
- [ ] Confirm privacy notice, privacy-policy URL, Play Data safety answers, and third-party SDK disclosure.
- [ ] For telemetry-enabled channels, verify the HTTPS endpoint and certificate pin described in `docs/release/anonymous-telemetry.md`; for other channels, verify both values are absent and the UI reports telemetry unavailable.
- [ ] For organization-sync channels, verify the endpoint/pin pair, encrypted Bearer-token setup, redirect refusal, manual-only behavior, and offline-mode block described in `docs/release/glossary-sync.md`.
- [ ] Confirm sherpa-onnx, Silero, ONNX Runtime, RNNoise, SpeexDSP, and model licenses/attributions in the distribution.
- [ ] Build each channel with `./gradlew bundleRelease -PdistributionChannel=<channel>` and retain mapping/native symbols.
- [ ] Sign through the protected release keystore workflow documented in `docs/release/signing.md`; no signing material belongs in this repository, and the local debug-key fallback must not be promoted.

Device-only evidence is mandatory for power, audio routing, foreground-service survival, and Bluetooth fallback KPIs.
