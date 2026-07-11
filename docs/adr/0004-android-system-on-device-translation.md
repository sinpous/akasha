# ADR 0004: Android system on-device translation

- Status: Accepted
- Date: 2026-07-11

## Context

S09 requires a local machine-translation fallback when its model is already
downloaded, but the approved dependency and model tables do not define a local
MT runtime or artifact. Bundling another vendor SDK would add a large native
payload and background transport components solely for this fallback.

## Decision

On Android 12 and later, use the platform `TranslationManager` and request only
capabilities whose state is `STATE_ON_DEVICE`. Akasha never starts a translation
model download. Settings reports whether the Chinese-to-English model is ready,
downloading, or available to download, and opens the system-owned model settings
only after an explicit user action.

On Android 10 and 11, and on devices without a compatible system translation
service, local MT is reported as unavailable. The existing cloud primary and
fallback routes continue to work on those devices.

## Consequences

No translation SDK, network transport, telemetry component, or model binary is
added to Akasha. Model availability and download behavior belong to the device's
system translation provider, so exact coverage varies by Android build. Physical
device validation must therefore include the target OEM images as well as Android
versions.
