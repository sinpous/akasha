# Organization glossary sync

Organization glossary sync is an optional, manually triggered S18 capability.
Default builds contain no endpoint and cannot create a sync request.

## Build configuration

Configure both values through protected Gradle properties or environment
variables:

```text
akashaGlossarySyncEndpoint=https://sync.example.com/v1/glossary/exchange
akashaGlossarySyncCertificatePin=sha256/BASE64_SHA256_PIN
```

The environment equivalents are `AKASHA_GLOSSARY_SYNC_ENDPOINT` and
`AKASHA_GLOSSARY_SYNC_CERTIFICATE_PIN`. A partial pair, HTTP URL, URL containing
credentials, or malformed pin fails Gradle configuration. Do not put production
values in this repository.

After installing an enabled build, the user must enter a separate Bearer token
from Settings > Terminology. It is stored in the Android Keystore-backed API-key
store, excluded from backup and exports, and never added to the glossary file.
The Sync action remains disabled until the endpoint, token, and non-offline
routing state are all present.

## Exchange contract

Akasha sends one authenticated `POST` only after the user taps Sync:

```json
{
  "schema_version": 1,
  "entries": [
    {"source": "GPU", "target": "图形处理器", "updated_at_ms": 1783790000000}
  ]
}
```

The response uses the same envelope. The backend must enforce the Bearer token,
return at most 5,000 valid entries, and reject bodies larger than its configured
limit. Akasha rejects non-2xx responses, redirects, unknown schema versions,
responses above 3 MiB, invalid fields, and more than 5,000 remote entries.

Local and remote entries are merged case-insensitively by source term. The entry
with the newest `updated_at_ms` wins, the result is capped at 5,000, and the
merged file is replaced atomically. There is no background timer or device/account
identifier in the protocol.

## Transport boundary

- HTTPS and the configured SHA-256 certificate pin are mandatory.
- HTTP and HTTPS redirects are disabled.
- `offlineOnly` is checked again by the global interceptor immediately before
  socket I/O.
- Local terms are user content and are not anonymous telemetry. The first-run
  privacy notice explicitly discloses this manual transfer.
- The local file is stored under Android `noBackupFilesDir`; the Bearer token is
  in encrypted preferences excluded from backup and device transfer.

