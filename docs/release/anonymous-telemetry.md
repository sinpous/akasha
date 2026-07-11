# Anonymous telemetry backend

Anonymous telemetry is optional and unavailable in a default Akasha build. To
enable it, configure both values through environment variables:

```bash
export AKASHA_TELEMETRY_ENDPOINT=https://telemetry.example.com/v1/events
export AKASHA_TELEMETRY_CERTIFICATE_PIN=sha256/BASE64_SHA256_SPKI_DIGEST=
./gradlew :app:assembleRelease
```

The equivalent user-level Gradle properties are `akashaTelemetryEndpoint` and
`akashaTelemetryCertificatePin`. A partial configuration, a cleartext URL, URL
credentials, or an invalid SHA-256 pin fails the build. The client disables HTTP
redirects so a request cannot leave the pinned host.

After explicit user opt-in, the app sends an immediate snapshot and another
snapshot every 15 minutes while the activity is running. The endpoint receives
an unauthenticated `POST` with `Content-Type: application/json` and must return a
2xx response. Counters are cumulative for the current app process.

Example schema:

```json
{
  "schema_version": 1,
  "asr_first_result_p50_ms": 120,
  "asr_first_result_p95_ms": 450,
  "translation_p50_ms": 600,
  "translation_p95_ms": 1200,
  "dropped_frames": 2,
  "error_counts": {
    "asr_provider": 1,
    "tts_playback": 3
  }
}
```

Nullable latency fields are omitted until samples exist. The schema has no
free-form string value, identifier, transcript, translation, model, provider,
route, or audio field. See `docs/privacy/data-safety.md` for the data boundary.
