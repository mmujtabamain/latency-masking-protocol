#!/usr/bin/env bash
# The speculative check: starts the dedicated server with the mod (its console sets up the cases), then
# two bots play whole actions over a real LMP route. Bob runs the mod's own hidden server: each action
# must show early, never twice, and end in the real server's world (SpeculativeCheck).
# Usage: ./tools-speculative-check.sh [port]   (needs JDK 25: JAVA_HOME or java on PATH)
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
  setsid bash -c "./gradlew runServer -PserverHeap=900m -Dorg.gradle.jvmargs=-Xmx384m --no-daemon -q ${LMP_TRACE:+-PlmpTrace} < '$CONSOLE'" > "$LOG" 2>&1 &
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
  for _ in $(seq 1 60); do listening || break; sleep 0.25; done # so the next check starts its own
  rm -f "$CONSOLE"
}
trap stop EXIT
set +e
./gradlew speculativeCheck -Dorg.gradle.jvmargs=-Xmx384m --no-daemon -q 2>&1 | tee run/speculative-check.log \
  | sed -uE 's/^\[[0-9:]+\] \[[^]]+\]: \[STDOUT\]: //' | grep --line-buffered -E '^  (ok|FAIL|shown)|LMP speculative|Exception|error:|^\s+at com.mmuj'
status=${PIPESTATUS[0]}

exit "$status"
