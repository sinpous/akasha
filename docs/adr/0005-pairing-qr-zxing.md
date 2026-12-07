# ADR-0005: ZXing core for pairing QR rendering

## Status

Accepted

## Context

M1 bidirectional interpreting pairs two devices via a QR code carrying the LAN/
Tailscale endpoint plus a pre-shared key (development plan 11.2). The QR must be
rendered on-device from a short UTF-8 string. Android has no built-in QR encoder,
and the dependency list in the development plan (section 3) does not yet include
one, so this ADR records the addition as required by execution rule 5.

## Decision

Add `com.google.zxing:core:3.5.3` (pure-Java codec library) used **only** inside
`feature:pairing` for QR encoding via `QRCodeWriter` + a hand-rolled
`BitMatrix -> Bitmap` conversion (`QrRenderer`). No dependency on
`zxing-android-embedded`: camera-based scanning is deferred to step M1-scan and
will be evaluated separately (the paste-token path already works end to end, so
the camera permission and UI cost can be justified with data at that point).

## Consequences

- QR generation adds ~500 KB (zxing-core jar), acceptable for the feature.
- Pairing token contains a PSK and is only valid inside the user's own network;
  it is never logged (`PairingToken.toString` redacts `psk`) and never leaves
  the device except through the QR screen or clipboard.
- `feature:pairing` needs the kotlinx-serialization plugin for the token DTO.
