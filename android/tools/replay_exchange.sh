#!/usr/bin/env bash
# Exchange complete Portes replays using the two clients' test runners.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
# SwiftPM copies this generated resource directory for every test target build.
# The replay tests generate their own inputs and need none of its Core ML files.
mkdir -p "$root/ios/TavliEngine/Tests/TavliEngineTests/Fixtures"
export PORTES_EXCHANGE_DIR
PORTES_EXCHANGE_DIR="$(mktemp -d "${TMPDIR:-/tmp}/portes-exchange.XXXXXX")"
trap 'rm -rf -- "$PORTES_EXCHANGE_DIR"' EXIT

swift_tests() (
    cd "$root/ios/TavliEngine"
    PORTES_EXCHANGE_STAGE="$1" swift test --filter AndroidReplayTests
)

kotlin_tests() (
    cd "$root/android"
    PORTES_EXCHANGE_STAGE="$1" ./gradlew :engine:test --tests tavtav.portes.WireReplayTest --rerun-tasks
)

swift_tests write
kotlin_tests exchange
swift_tests exchange
test -s "$PORTES_EXCHANGE_DIR/kotlin-from-swift.json"
kotlin_tests verify
printf '%s\n' 'Portes replay exchange passed in both directions.'
