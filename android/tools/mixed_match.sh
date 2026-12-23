#!/usr/bin/env bash
# Run from any directory after installing server npm and Android engine test dependencies.
set -euo pipefail
umask 077

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
server="$root/server"
wrangler="$server/node_modules/.bin/wrangler"
if [[ ! -x "$wrangler" ]]; then
    printf '%s\n' 'Install the server dependencies with npm ci in server/ first.' >&2
    exit 1
fi

export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export PATH="$JAVA_HOME/bin:$PATH"

work="$(mktemp -d /private/tmp/tavli-mixed-match.XXXXXX)"
worker_pid=
kotlin_pid=
cleanup() {
    for pid in "$kotlin_pid" "$worker_pid"; do
        if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; fi
    done
    wait 2>/dev/null || true
    rm -rf -- "$work"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
mkdir "$work/home" "$work/signals"
export CLANG_MODULE_CACHE_PATH="$work/swift-modules"
export SWIFTPM_MODULECACHE_OVERRIDE="$CLANG_MODULE_CACHE_PATH"

# Reuse the Worker entry point and local bindings. Run Wrangler with an empty
# home/config environment and an explicit allowlist of development variables.
node - "$server" "$work/wrangler.json" <<'JS'
const {readFileSync, writeFileSync} = require("node:fs");
const path = require("node:path");
const [server, destination] = process.argv.slice(2);
const ts = require(path.join(server, "node_modules/typescript"));
const configFile = path.join(server, "wrangler.jsonc");
const {config, error} = ts.parseConfigFileTextToJson(configFile, readFileSync(configFile, "utf8"));
if (error || config.vars.ENVIRONMENT !== "development") throw Error("Expected local Worker config");

writeFileSync(destination, JSON.stringify({
    name: "tavtav-mixed-match",
    main: path.join(server, config.main),
    compatibility_date: config.compatibility_date,
    durable_objects: config.durable_objects,
    migrations: config.migrations,
    ratelimits: config.ratelimits,
    d1_databases: config.d1_databases.map(({binding, database_name, database_id, migrations_dir}) => ({
        binding, database_name, database_id, migrations_dir: path.join(server, migrations_dir)
    })),
    vars: {ENVIRONMENT: "development", GIT_COMMIT: "mixed-match"}
}));
JS

run_wrangler() {
    cd "$work"
    exec env -i HOME="$work/home" PATH="$PATH" WRANGLER_SEND_METRICS=false \
        "$wrangler" "$@" --config "$work/wrangler.json"
}

# Build both test runners before starting the timed match handoffs.
(cd "$root/ios/TavliEngine" && swift build --disable-sandbox --build-tests --scratch-path "$work/swift")
(cd "$root/android" && ./gradlew --offline :engine:testClasses)

(run_wrangler d1 migrations apply DB --local --persist-to "$work/state") >"$work/migrations.log" 2>&1 || {
    cat "$work/migrations.log" >&2
    exit 1
}
port="$(python3 - <<'PY'
import socket
with socket.socket() as sock:
    sock.bind(("127.0.0.1", 0))
    print(sock.getsockname()[1])
PY
)"
export TAVLI_MIXED_MATCH_URL="http://127.0.0.1:$port"
export TAVLI_MIXED_MATCH_SIGNALS="$work/signals"
run_wrangler dev --local --ip 127.0.0.1 --port "$port" \
    --inspector-ip 127.0.0.1 --inspector-port 0 --persist-to "$work/state" \
    --show-interactive-dev-session=false --log-level error >"$work/worker.log" 2>&1 &
worker_pid=$!

healthy=
for _ in {1..100}; do
    if curl --noproxy '*' -fsS --max-time 1 "$TAVLI_MIXED_MATCH_URL/health?deep=1" 2>/dev/null |
        python3 -c 'import json, sys; h=json.load(sys.stdin); sys.exit(h.get("environment") != "development" or h.get("commit") != "mixed-match")' 2>/dev/null; then
        healthy=yes
        break
    fi
    if ! kill -0 "$worker_pid" 2>/dev/null; then break; fi
    sleep 0.2
done
if [[ -z "$healthy" ]]; then
    printf '%s\n' 'The local Wrangler Worker did not become healthy.' >&2
    cat "$work/worker.log" >&2
    exit 1
fi

(cd "$root/android" && exec ./gradlew --offline :engine:test --tests tavtav.online.MixedMatchTest --rerun) &
kotlin_pid=$!
swift_status=0
(cd "$root/ios/TavliEngine" && swift test --disable-sandbox --skip-build --scratch-path "$work/swift" --filter MixedMatchTests) || swift_status=$?
kotlin_status=0
wait "$kotlin_pid" || kotlin_status=$?
kotlin_pid=
if (( swift_status != 0 || kotlin_status != 0 )); then exit 1; fi
printf '%s\n' 'Swift and Kotlin passed the Portes invite, opening, live previews, turn exchange, lost-reply retry, and resignation over local Wrangler HTTP.'
