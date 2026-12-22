#!/usr/bin/env bash
# The headless two-client check: starts the dedicated server with the mod (unless one already
# listens on the port), runs two LMP bots against it (./gradlew botCheck) and stops what it started.
# Usage: ./tools-bot-check.sh [port]   (needs JDK 25: JAVA_HOME or java on PATH)
set -euo pipefail
cd "$(dirname "$0")"
PORT="${1:-25565}"
LOG="run/server-check.log"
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
  # Its own process group, so stopping it stops Gradle and the server JVM and nothing else.
  setsid bash -c 'sleep 100000 | ./gradlew runServer --no-daemon -q' > "$LOG" 2>&1 &
  started=$!
  for _ in $(seq 1 120); do
    grep -q "LMP server core ready" "$LOG" 2>/dev/null && break
    if grep -q "Failed to start" "$LOG" 2>/dev/null; then echo "Server failed to start; see $LOG" >&2; exit 1; fi
    sleep 1
  done
  grep -q "LMP server core ready" "$LOG" || { echo "Server did not report the LMP core; see $LOG" >&2; exit 1; }
fi
stop() {
  [ -n "$started" ] || return 0
  kill -- "-$started" 2>/dev/null || true
}
trap stop EXIT
./gradlew botCheck --no-daemon -q --args="127.0.0.1 $PORT" 2>&1 | grep -E "^\[t|^\[end|  ok  |  FAIL|LMP bot check" | sed -E 's/^\[[0-9:]+\] \[[^]]+\]: (\[STDOUT\]: )?//'
exit "${PIPESTATUS[0]}"
