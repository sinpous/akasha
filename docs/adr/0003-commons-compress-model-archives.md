# ADR-0003: Commons Compress for model archives

## Status

Accepted

## Context

The official sherpa-onnx mobile ASR models are distributed as `.tar.bz2` files.
Android and the Java standard library do not provide BZip2 or TAR readers. S08
requires resumable model download, checksum verification, and on-device extraction.

## Decision

Use Apache Commons Compress 1.28.0 only inside `provider:local-asr`. Extraction
rejects symbolic links and entries resolving outside the temporary model directory.
The artifact is Apache-2.0 licensed and is already compatible with the project's
minimum Android API.

## Consequences

The local ASR module gains a small Java dependency, but avoids custom archive code
and can consume the official model artifacts without repackaging them.
