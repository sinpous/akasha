# ADR-0006: Java-WebSocket for the LAN peer transport

## Status

Accepted

## Decision date

2026-12-07

## Context

M1 bidirectional interpreting pairs two devices on the LAN/Tailscale and needs a
low-latency, ordered, full-duplex frame pipe (`PeerTransport`) carrying
`ControlFrame` bytes. One device hosts a listener (port + PSK from the pairing
QR), the other connects as a client. Android has no built-in WebSocket server;
OkHttp only provides a client. The transport must run identically in JVM unit
tests (loopback) and on device.

## Decision

Add `org.java-websocket:Java-WebSocket:1.5.7` (pure Java, Apache-2.0, no Android
APIs) used **only** inside `engine:bidirectional` (`LanPeerTransport`), which
implements both roles:

- `WebSocketServer` on the host device, `WebSocketClient` on the joining device.
- PSK authentication at the transport layer, before any business frame:
  client sends the text frame `akasha-auth <psk>` immediately after the WS
  handshake; the server compares with `MessageDigest.isEqual` (constant time)
  and replies `akasha-ok` or closes with policy violation. Keeping auth out of
  `ControlFrame` means a wrong key can never reach the controller.
- Single-peer sessions: a second concurrent client is rejected.
- `ws://` cleartext is intentional: the pipe exists only inside the user's own
  network/Tailscale, guarded by the 256-bit PSK. The app manifest will need a
  cleartext exception for LAN hosts (wired at M1-app; `NetworkEndpointPolicy`
  already gates which hosts may be cleartext).

Rejected alternatives: raw `ServerSocket` + custom framing (reinvents WS
framing/keepalive); ktor (heavy transitive stack for one pipe); NanoHTTPD+WS
(two libraries); WebRTC (overkill, ICE latency on LAN).

## Consequences

- ~120 KB dependency, same library both sides keeps framing symmetric.
- Server socket needs `INTERNET` permission only; no mDNS discovery in v1 —
  the pairing QR carries the host address (Tailscale IP works anywhere).
- Opus compression of relayed audio remains a later optimization (plan 11.5);
  v1 relays base64 PCM inside `ControlFrame.RemoteAudio`.
