#!/usr/bin/env bash
# Runs the hidden speculative server inside the real game client, with every mod loaded, and checks
# what it gives off (client/SelfTest.java). Ends before the window opens, so no display is needed.
# Usage: ./tools-client-check.sh   (needs JDK 25: JAVA_HOME or java on PATH)
set -uo pipefail
cd "$(dirname "$0")"
LOG=run/client-check.log
mkdir -p run
./gradlew runClient -PlmpSelfTest --no-daemon -q --offline -x downloadAssets -Dorg.gradle.jvmargs=-Xmx384m > "$LOG" 2>&1
sed -E 's/^\[[0-9:]+\] \[[^]]+\] (\([^)]*\) )?(\[STDOUT\]: )?//' "$LOG" | grep -E "^  (ok|FAIL|[0-9.]+ ms|hidden|first|memory)|LMP client check|^\s+at com.mmuj|Exception|error:" | cut -c1-400
grep -q "LMP client check: PASS" "$LOG"
