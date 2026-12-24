#!/bin/sh
# Runs the mod's Minecraft-free JUnit tests (native FFI contracts/flow, coverage gate, settings,
# delay stage) without Gradle. Needs Java 25, a C3 compiler (common/c3/c3c or C3C) and JDK
# headers for the host native library; downloads JUnit and Gson once.
set -eu
here=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
cache=${XDG_CACHE_HOME:-$HOME/.cache}/lmp-junit
mkdir -p "$cache"
[ -f "$cache/junit.jar" ] || curl -sfL -o "$cache/junit.jar" https://repo1.maven.org/maven2/org/junit/platform/junit-platform-console-standalone/1.10.0/junit-platform-console-standalone-1.10.0.jar
[ -f "$cache/gson.jar" ] || curl -sfL -o "$cache/gson.jar" https://repo1.maven.org/maven2/com/google/code/gson/gson/2.11.0/gson-2.11.0.jar
out=$here/build/lmp-test
rm -rf "$out" && mkdir -p "$out"
cd "$here"
# The config and delay-stage tests need Fzzy Config, Kotlin and Netty from Gradle's cache
# (./gradlew compileJava fetches them once).
jar() { find "${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2" -name "$1" -not -name "*sources*" 2>/dev/null | head -1; }
libs=""
for j in "fzzy-config-*.jar" "kotlin-stdlib-2*.jar" "netty-transport-4*.jar" "netty-common-4*.jar" "netty-buffer-4*.jar" "netty-resolver-4*.jar"; do
    f=$(jar "$j"); [ -n "$f" ] || { echo "missing $j: run ./gradlew compileJava once" >&2; exit 2; }
    libs="$libs:$f"
done
bash "$here/../../protocol/ffi/build_native.sh" "$here/build/native" >/dev/null
native=$(find "$here/build/native" -type f \( -name 'liblmpjni.dylib' -o -name 'liblmpjni.so' -o -name 'lmpjni.dll' \) -print | head -n 1)
[ -n "$native" ] || { echo "native library was not staged" >&2; exit 2; }
javac -d "$out" -cp "$cache/junit.jar:$cache/gson.jar$libs" \
    src/main/java/com/mmujtabamain/lmpnetplay/lmp/*.java src/test/java/com/mmujtabamain/lmpnetplay/lmp/*.java \
    src/main/java/com/mmujtabamain/lmpnetplay/natives/NativeLmp.java src/test/java/com/mmujtabamain/lmpnetplay/natives/*.java \
    src/main/java/com/mmujtabamain/lmpnetplay/config/Settings.java src/test/java/com/mmujtabamain/lmpnetplay/config/*.java \
    src/main/java/com/mmujtabamain/lmpnetplay/action/*.java src/test/java/com/mmujtabamain/lmpnetplay/action/*.java \
    src/main/java/com/mmujtabamain/lmpnetplay/net/DelayHandler.java src/test/java/com/mmujtabamain/lmpnetplay/net/*.java
java -Dlmp.native.path="$native" -jar "$cache/junit.jar" execute -cp "$out:$cache/gson.jar$libs" \
    --select-package com.mmujtabamain.lmpnetplay.lmp --select-package com.mmujtabamain.lmpnetplay.natives \
    --select-package com.mmujtabamain.lmpnetplay.config --select-package com.mmujtabamain.lmpnetplay.net \
    --select-package com.mmujtabamain.lmpnetplay.action --disable-banner --details=tree "$@"
