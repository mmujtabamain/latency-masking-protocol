#!/usr/bin/env bash
# Local-only Fabric server and two offline clients, tiled side by side. Requires JDK 25.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p run/server run/demo
if ! grep -Eq '^eula=true[[:space:]]*$' run/server/eula.txt 2>/dev/null; then
    echo 'Read https://aka.ms/MinecraftEULA. If you agree, set eula=true in run/server/eula.txt.' >&2
    exit 2
fi

props=run/server/server.properties
if [[ ! -f "$props" ]]; then
    printf '%s\n' server-ip=127.0.0.1 online-mode=false enforce-secure-profile=false \
        white-list=false view-distance=5 simulation-distance=4 gamemode=creative \
        level-type=minecraft:flat > "$props"
fi
if ! grep -qx 'server-ip=127.0.0.1' "$props" || ! grep -qx 'online-mode=false' "$props" ||
   ! grep -qx 'enforce-secure-profile=false' "$props" || ! grep -qx 'white-list=false' "$props" ||
   grep '^server-port=' "$props" | grep -qv '^server-port=25565$'; then
    echo "Use server-ip=127.0.0.1, server-port=25565, online-mode=false, enforce-secure-profile=false and white-list=false in $props." >&2
    exit 2
fi
if (exec 3<>/dev/tcp/127.0.0.1/25565) 2>/dev/null; then
    echo 'Port 25565 is already in use. Stop the existing server before launching the demo.' >&2
    exit 1
fi

# The two demo clips are operators so /lmp-config server works from either client;
# offline UUIDs are UUID.nameUUIDFromBytes("OfflinePlayer:" + name) for the fixed usernames.
cat > run/server/ops.json <<'OPS'
[
  {
    "uuid": "10920508-d5d8-3eed-93d2-92f193afe7d7",
    "name": "Alice",
    "level": 4,
    "bypassesPlayerLimit": false
  },
  {
    "uuid": "faa5dca3-c3d4-354b-ae1b-dde9e5a14b3b",
    "name": "Bob",
    "level": 4,
    "bypassesPlayerLimit": false
  }
]
OPS

flags=(--console=plain -PtileDemo)
trace=
for arg in "$@"; do
    case "$arg" in
        --cached) flags+=(--offline -x downloadAssets) ;;
        --trace) trace=1 ;; # pack server and client diagnostics logs on exit
        *) echo "Usage: ./run_demo.sh [--cached] [--trace]" >&2; exit 2 ;;
    esac
done
echo 'Preparing the native core, Minecraft and the Fabric mod…'
./gradlew "${flags[@]}" buildNative clientClasses configureClientLaunch
pids=()
cleanup() {
    for pid in "${pids[@]}"; do kill "$pid" 2>/dev/null || true; done
    if [[ -n "$trace" ]]; then
        tar -czf run/demo/lmp-trace.tar.gz -C run/demo runServer.log runClientAlice.log runClientBob.log 2>/dev/null || true
        echo "Diagnostics logs: $PWD/run/demo/lmp-trace.tar.gz"
    fi
}
trap cleanup EXIT
trap 'exit 130' INT TERM
launch() {
    echo "Starting $1 (run/demo/$1.log)"
    : > "run/demo/$1.log"
    ./gradlew "${flags[@]}" "$1" >> "run/demo/$1.log" 2>&1 &
    pids+=("$!")
}
launch runServer
until grep -q 'Done (' run/demo/runServer.log; do
    if ! kill -0 "${pids[0]}" 2>/dev/null; then tail -40 run/demo/runServer.log; exit 1; fi
    sleep 1
done
if grep -q 'LMP server preview disabled' run/demo/runServer.log; then
    echo 'The native LMP core failed to load on the server; see run/demo/runServer.log.' >&2
    grep 'LMP native' run/demo/runServer.log | tail -5 >&2 || true
    exit 1
fi
launch runClientAlice
launch runClientBob
echo 'Press Ctrl+C to stop the demo.'
while kill -0 "${pids[0]}" 2>/dev/null; do
    if ! kill -0 "${pids[1]}" 2>/dev/null && ! kill -0 "${pids[2]}" 2>/dev/null; then
        wait "${pids[1]}" || { tail -40 run/demo/runClientAlice.log; exit 1; }
        wait "${pids[2]}" || { tail -40 run/demo/runClientBob.log; exit 1; }
        exit 0
    fi
    sleep 2
done
