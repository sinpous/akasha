#!/usr/bin/env bash
set -euo pipefail

artifact="${1:-app/build/outputs/apk/release/app-release.apk}"
test -f "$artifact" || { echo "Release artifact not found: $artifact" >&2; exit 2; }

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
unzip -qq "$artifact" -d "$tmp"

pattern='(sk-[A-Za-z0-9_-]{16,}|Bearer[[:space:]]+[A-Za-z0-9._-]{16,}|api[_-]?key[[:space:]]*[:=][[:space:]]*[A-Za-z0-9._-]{12,})'
if find "$tmp" -type f -print0 | xargs -0 strings 2>/dev/null | grep -Eaiq "$pattern"; then
    echo "Potential credential material found in release artifact: $artifact" >&2
    exit 1
fi
echo "Release artifact credential scan passed: $artifact"
