#!/bin/sh
# Runs the LMP core's JUnit tests (package com.mmujtabamain.lmpnetplay.lmp) without Minecraft or
# Gradle: the core has no Minecraft imports. Needs Java 21+; downloads JUnit and Gson once.
set -eu
here=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
cache=${XDG_CACHE_HOME:-$HOME/.cache}/lmp-junit
mkdir -p "$cache"
[ -f "$cache/junit.jar" ] || curl -sfL -o "$cache/junit.jar" https://repo1.maven.org/maven2/org/junit/platform/junit-platform-console-standalone/1.10.0/junit-platform-console-standalone-1.10.0.jar
[ -f "$cache/gson.jar" ] || curl -sfL -o "$cache/gson.jar" https://repo1.maven.org/maven2/com/google/code/gson/gson/2.11.0/gson-2.11.0.jar
out=$here/build/lmp-test
rm -rf "$out" && mkdir -p "$out"
cd "$here"
javac -d "$out" -cp "$cache/junit.jar:$cache/gson.jar" \
    src/main/java/com/mmujtabamain/lmpnetplay/lmp/*.java src/test/java/com/mmujtabamain/lmpnetplay/lmp/*.java
java -jar "$cache/junit.jar" execute -cp "$out:$cache/gson.jar" --select-package com.mmujtabamain.lmpnetplay.lmp \
    --disable-banner --details=tree "$@"
