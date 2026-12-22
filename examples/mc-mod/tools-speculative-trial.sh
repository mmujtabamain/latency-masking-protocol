#!/usr/bin/env bash
# The speculative server trial: starts the dedicated server with the mod (needed: its console sets up the
# cases), then runs SpeculativeTrial, which prints how a client-side server compares with it.
# CASES=SURE runs only the cases that must match (about a minute). TERRAIN=1 uses a world with normal terrain and a view distance of 10 (for the memory figures).
# Usage: ./tools-speculative-trial.sh [port]   (needs JDK 25: JAVA_HOME or java on PATH)
set -euo pipefail
cd "$(dirname "$0")"
PORT="${1:-25565}"
LOG="run/server-check.log"
CONSOLE="run/server-console"
mkdir -p run/server
# A local offline-mode test server: the bots have no Mojang accounts.
[ -f run/server/eula.txt ] || { echo "Accept the Minecraft EULA first: echo eula=true > run/server/eula.txt" >&2; exit 2; }
props=run/server/server.properties
[ ! -f "$props.keep" ] || mv "$props.keep" "$props" # left by a killed TERRAIN run
if [ -f "$props" ]; then
  sed -i "s/^online-mode=.*/online-mode=false/; s/^white-list=.*/white-list=false/; s/^enforce-secure-profile=.*/enforce-secure-profile=false/; s/^server-port=.*/server-port=$PORT/" "$props"
else
  printf 'online-mode=false\nwhite-list=false\nenforce-secure-profile=false\nserver-port=%s\nlevel-type=minecraft\\:flat\ngamemode=creative\nview-distance=6\n' "$PORT" > "$props"
fi

VIEW=6
if [ -n "${TERRAIN:-}" ]; then
  VIEW=10
  cp "$props" "$props.keep"
  sed -i "s/^level-name=.*/level-name=terrain/; s/^level-type=.*/level-type=minecraft\\\\:normal/; s/^view-distance=.*/view-distance=10/; s/^simulation-distance=.*/simulation-distance=6/" "$props"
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
  [ ! -f "$props.keep" ] || mv "$props.keep" "$props"
  [ -n "$started" ] || return 0
  exec 3>&- 2>/dev/null || true
  kill -- "-$started" 2>/dev/null || true
  rm -f "$CONSOLE"
}
trap stop EXIT
set +e
./gradlew speculativeTrial -Dorg.gradle.jvmargs=-Xmx384m --no-daemon -q -Pview=$VIEW ${CASES:+-Pcases=$CASES} 2>&1 | tee run/speculative-trial.log | sed -uE 's/^\[[0-9:]+\] \[[^]]+\]: \[STDOUT\]: //' | grep --line-buffered -E '^T |Exception|error:'
status=${PIPESTATUS[0]}

exit "$status"
