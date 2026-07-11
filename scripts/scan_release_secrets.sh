#!/usr/bin/env bash
set -euo pipefail

apk="${1:-app/build/outputs/apk/release/app-release.apk}"
test -f "$apk" || { echo "APK not found: $apk" >&2; exit 2; }

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
unzip -qq "$apk" -d "$tmp"

pattern='(sk-[A-Za-z0-9_-]{16,}|Bearer[[:space:]]+[A-Za-z0-9._-]{16,}|api[_-]?key[[:space:]]*[:=][[:space:]]*[A-Za-z0-9._-]{12,})'
if find "$tmp" -type f -print0 | xargs -0 strings 2>/dev/null | grep -Eaiq "$pattern"; then
    echo "Potential credential material found in release APK" >&2
    exit 1
fi
echo "Release APK credential scan passed"
