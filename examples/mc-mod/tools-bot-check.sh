#!/usr/bin/env bash
# The headless two-client check: starts the dedicated server with the mod (unless one already
# listens on the port), runs two LMP bots against it (./gradlew botCheck) and stops what it started.
# Usage: ./tools-bot-check.sh [port]   (needs JDK 25: JAVA_HOME or java on PATH)
set -euo pipefail
cd "$(dirname "$0")"
PORT="${1:-25565}"
LOG="run/server-check.log"
CONSOLE="run/server-console"
mkdir -p run/server
# A local offline-mode test server: the bots have no Mojang accounts.
[ -f run/server/eula.txt ] || { echo "Accept the Minecraft EULA first: echo eula=true > run/server/eula.txt" >&2; exit 2; }
props=run/server/server.properties
if [ -f "$props" ]; then
  sed -i "s/^online-mode=.*/online-mode=false/; s/^white-list=.*/white-list=false/; s/^enforce-secure-profile=.*/enforce-secure-profile=false/; s/^server-port=.*/server-port=$PORT/" "$props"
else
  printf 'online-mode=false\nwhite-list=false\nenforce-secure-profile=false\nserver-port=%s\nlevel-type=minecraft\\:flat\ngamemode=creative\nview-distance=6\n' "$PORT" > "$props"
fi

listening() { (exec 3<>"/dev/tcp/127.0.0.1/$PORT") 2>/dev/null; }
started=""
if ! listening; then
  echo "Starting the server (log: $LOG)…"
  # Its own process group, so stopping it stops Gradle and the server JVM and nothing else. Its
  # console reads a FIFO, so this script can type server commands (/config server …) into it.
  rm -f "$CONSOLE" && mkfifo "$CONSOLE"
  setsid bash -c "./gradlew runServer --no-daemon -q < '$CONSOLE'" > "$LOG" 2>&1 &
  started=$!
  exec 3>"$CONSOLE"
  for _ in $(seq 1 120); do
    grep -q "LMP server core ready" "$LOG" 2>/dev/null && break
    if grep -q "Failed to start" "$LOG" 2>/dev/null; then echo "Server failed to start; see $LOG" >&2; exit 1; fi
    sleep 1
  done
  grep -q "LMP server core ready" "$LOG" || { echo "Server did not report the LMP core; see $LOG" >&2; exit 1; }
fi
stop() {
  [ -n "$started" ] || return 0
  exec 3>&- 2>/dev/null || true
  kill -- "-$started" 2>/dev/null || true
  rm -f "$CONSOLE"
}
trap stop EXIT
set +e
./gradlew botCheck --no-daemon -q --args="127.0.0.1 $PORT" 2>&1 | grep -E "^\[t|^\[end|  ok  |  FAIL|LMP bot check" | sed -E 's/^\[[0-9:]+\] \[[^]]+\]: (\[STDOUT\]: )?//'
status=${PIPESTATUS[0]}

# /config server from the console (a server this script started): set, refuse, switch LMP off and on.
if [ -n "$started" ]; then
  console() { echo "$1" >&3; }
  expect() { # pattern, description
    for _ in $(seq 1 20); do grep -qE "$1" "$LOG" && { echo "  ok    $2"; return 0; }; sleep 0.5; done
    echo "  FAIL  $2"; status=1
  }
  console "config server serverWaitMs 80"
  expect "set server serverWaitMs = 80" "/config server serverWaitMs 80 applies"
  console "config server simulatedProcessingDelayMs 99999"
  expect "simulatedProcessingDelayMs must be within 0..5000" "/config server refuses a value out of range"
  console "config server enabled false"
  expect "LMP switched off on this server" "/config server enabled false switches LMP off live"
  console "config server enabled true"
  expect "LMP switched on on this server" "/config server enabled true switches it on again"
  console "config server serverWaitMs 50"
  expect "set server serverWaitMs = 50" "/config server restores serverWaitMs"
  grep -q "serverWaitMs = 50" run/server/config/lmp-netplay/server.toml 2>/dev/null \
    && echo "  ok    the change is saved to config/lmp-netplay/server.toml" \
    || { echo "  FAIL  the change is saved to config/lmp-netplay/server.toml"; status=1; }
fi
exit "$status"
