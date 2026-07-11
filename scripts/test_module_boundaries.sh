#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
fixture="$root/scripts/fixtures/forbidden_module_dependency.init.gradle"
expected=":core:common -> :feature:session (implementation)"

set +e
output="$("$root/gradlew" checkModuleBoundaries \
    --init-script "$fixture" \
    --max-workers=2 \
    --stacktrace 2>&1)"
status=$?
set -e

if [[ $status -eq 0 ]]; then
    echo "Module boundary check accepted a forbidden dependency" >&2
    exit 1
fi
if [[ "$output" != *"$expected"* ]]; then
    echo "Module boundary check failed for an unexpected reason" >&2
    printf '%s\n' "$output" >&2
    exit 1
fi

echo "Module boundary negative test passed: $expected was rejected"
