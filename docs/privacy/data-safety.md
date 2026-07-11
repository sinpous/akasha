# Akasha data safety

## Data boundaries

- Original microphone PCM is never persisted. It exists only in a bounded in-memory ring buffer and is discarded after at most 30 seconds.
- Session timestamps and redacted text may be stored locally in the app database. Users can delete this data from settings.
- Before text is uploaded or persisted, Akasha redacts email addresses, mainland China phone numbers, identity numbers, bank-card-like numbers, and order identifiers. Likely Chinese-name redaction is optional because heuristic matches can remove ordinary words.
- In online modes, redacted text and/or current speech audio is sent directly to providers configured by the user. Akasha does not control provider retention, training, access, or deletion policies.
- API keys are stored with Android encrypted preferences and are never included in exports.
- User terminology is stored under `noBackupFilesDir`, capped at 5,000 entries, and never enters anonymous telemetry. The runtime injects at most 30 context-relevant terms into ASR and translation requests.

## Optional organization glossary sync

- Builds without both a pinned HTTPS organization endpoint and certificate pin cannot construct a sync request. Sync is manual only; there is no background timer.
- Before the first exchange, the user must enter a separate Bearer token. It is stored in the Android Keystore-backed encrypted key store and excluded from backup and exports.
- A manual exchange sends the current local source/target terms and timestamps to the configured organization endpoint, then merges returned terms using newest-update-wins semantics.
- Redirects, invalid schemas, oversized responses, and more than 5,000 remote entries are rejected. `offlineOnly` blocks the request before socket I/O.

## Optional anonymous telemetry

- Anonymous telemetry is disabled by default. Builds without both an app-owned endpoint and certificate pin expose the feature as unavailable and cannot construct an upload request.
- After explicit opt-in, Akasha sends only ASR and translation latency percentiles, dropped-frame totals, and counters keyed by a fixed error-code enum. Payloads contain no transcript, translation, explanation, provider/model name, device identifier, account identifier, audio, or arbitrary string field.
- Error counters are process-local aggregates. They are not a second event log and are discarded when the process exits.
- The opt-in preference is excluded from Android cloud backup and device transfer, so a new device requires a fresh user choice.
- The optional endpoint must use HTTPS and a configured SHA-256 certificate pin. `offlineOnly` remains authoritative and blocks the telemetry transport before socket I/O.

## Network controls

- `offlineOnly` is enforced by a transport interceptor shared by every OkHttp client. When enabled, requests fail before socket I/O.
- HTTPS is required for public endpoints. Certificate pins are supported for user-controlled/self-hosted endpoints and are not imposed on third-party services whose certificates rotate outside the user's control.
- On Android 12 and later, local Chinese-to-English fallback uses only a system translation capability reported as on-device. Akasha does not download translation models or add a translation SDK; users manage the system-owned model through an explicit settings action.

## Logging and release checks

- Structured fields named `apiKey`, `Authorization`, or `text` are removed by `SafeLogTree`.
- Debug and verbose Android/Timber calls are removed from minified release builds.
- `scripts/scan_release_secrets.sh` inspects the release APK for common key and authorization-token patterns. Release artifacts must pass this check before distribution.
