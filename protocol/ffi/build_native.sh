#!/usr/bin/env bash
set -euo pipefail

if [ -t 1 ] && [ -z "${NO_COLOR:-}" ]; then
	clear
	clear
	clear
fi

RED=$'\033[0;31m'
GREEN=$'\033[0;32m'
YELLOW=$'\033[0;33m'
BLUE=$'\033[0;34m'
GRAY=$'\033[0;90m'
BOLD=$'\033[1m'
RESET=$'\033[0m'
if [ ! -t 1 ] || [ -n "${NO_COLOR:-}" ]; then
	RED=""; GREEN=""; YELLOW=""; BLUE=""; GRAY=""; BOLD=""; RESET=""
fi

log()     { printf '%s\n' "${BLUE}> $* ${RESET}"; }
step()    { printf '\n%s\n' "${BOLD}${BLUE}==> ${BOLD}$*${RESET}"; }
success() { printf '%s\n' "${GREEN}$* ${RESET}"; }
warn()    { printf '%s\n' "${YELLOW}$* ${RESET}"; }
fail()    { printf '%s\n' "${RED}$* ${RESET}" >&2; }

trap 'fail "Failed at line $LINENO. Aborting — nothing further will run."' ERR

run() {
	log "${GRAY}\$ $*${RESET}"
	"$@"
}

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
ROOT=$(CDPATH= cd -- "$SCRIPT_DIR/../.." && pwd)
OUT_ROOT=${1:-"$ROOT/build/native"}

case "${2:-auto}" in
	auto)
		case "$(uname -s):$(uname -m)" in
			Darwin:arm64) PLATFORM=macos-aarch64; LIBRARY=liblmpjni.dylib; ;;
			Linux:x86_64) PLATFORM=linux-x86_64; LIBRARY=liblmpjni.so; ;;
			MINGW*:x86_64|MSYS*:x86_64|CYGWIN*:x86_64) PLATFORM=windows-x86_64; LIBRARY=lmpjni.dll; ;;
			*) fail "Unsupported host platform: $(uname -s) $(uname -m)"; exit 1 ;;
		esac
		;;
	*)
		PLATFORM=${2}
		case "$PLATFORM" in
			macos-aarch64) LIBRARY=liblmpjni.dylib ;;
			linux-x86_64) LIBRARY=liblmpjni.so ;;
			windows-x86_64) LIBRARY=lmpjni.dll ;;
			*) fail "Unknown platform: $PLATFORM"; exit 1 ;;
		esac
		;;
esac

java_home_probe=${JAVA_HOME:-}
if [ -n "$java_home_probe" ] && command -v cygpath >/dev/null 2>&1; then
	java_home_probe=$(cygpath -u "$java_home_probe" 2>/dev/null || printf '%s' "$java_home_probe")
fi
if [ -n "${JAVA_HOME:-}" ] && [ ! -f "$java_home_probe/include/jni.h" ]; then
	fail "JAVA_HOME does not contain include/jni.h: $JAVA_HOME"
	exit 1
fi
if [ -z "${JAVA_HOME:-}" ]; then
	if [ "$(uname -s)" = "Darwin" ] && [ -x /usr/libexec/java_home ]; then
		JAVA_HOME=$(/usr/libexec/java_home -v 25 2>/dev/null || /usr/libexec/java_home 2>/dev/null || true)
	elif command -v javac >/dev/null 2>&1; then
		javac_path=$(command -v javac)
		if command -v python3 >/dev/null 2>&1; then
			javac_path=$(python3 -c 'import os,sys; print(os.path.realpath(sys.argv[1]))' "$javac_path")
		fi
		JAVA_HOME=$(CDPATH= cd -- "$(dirname -- "$javac_path")/.." && pwd)
	fi
fi
java_home_probe=${JAVA_HOME:-}
if [ -n "$java_home_probe" ] && command -v cygpath >/dev/null 2>&1; then
	java_home_probe=$(cygpath -u "$java_home_probe" 2>/dev/null || printf '%s' "$java_home_probe")
fi
if [ -z "${JAVA_HOME:-}" ] || [ ! -f "$java_home_probe/include/jni.h" ]; then
	fail "JDK 25 with JNI headers is required. Set JAVA_HOME to a JDK 25 installation."
	exit 1
fi
export JAVA_HOME

if [ -n "${C3C:-}" ]; then
	C3C_BIN=$C3C
elif [ -x "$ROOT/common/c3/c3c" ]; then
	C3C_BIN="$ROOT/common/c3/c3c"
elif [ -x "$ROOT/common/c3/c3c.exe" ]; then
	C3C_BIN="$ROOT/common/c3/c3c.exe"
else
	C3C_BIN=$(find "$ROOT/common/c3" -maxdepth 2 -type f \( -name 'c3c' -o -name 'c3c.exe' \) -print 2>/dev/null | head -n 1 || true)
fi
if [ -n "${C3C_BIN:-}" ] && command -v cygpath >/dev/null 2>&1; then
	C3C_BIN=$(cygpath -u "$C3C_BIN" 2>/dev/null || printf '%s' "$C3C_BIN")
fi
if [ -z "${C3C_BIN:-}" ] || [ ! -x "$C3C_BIN" ]; then
	fail "C3 compiler not found. Install c3c v0.8.6 in common/c3 or set C3C."
	exit 1
fi
if [[ $C3C_BIN != /* ]]; then
	C3C_BIN="$(CDPATH= cd -- "$(dirname -- "$C3C_BIN")" && pwd)/$(basename -- "$C3C_BIN")"
fi

BUILD_DIR="$ROOT/build/ffi-native/$PLATFORM"
OBJ_DIR="$BUILD_DIR/obj"
LINK_DIR="$BUILD_DIR/out"
STAGE_DIR="$OUT_ROOT/$PLATFORM"

step "Step 1/4 — Resolve platform and toolchain"
log "Platform: $PLATFORM ($LIBRARY)"
log "C3: $C3C_BIN"
log "JDK: $JAVA_HOME"
log "Output: $STAGE_DIR/$LIBRARY"

step "Step 2/4 — Prepare output directories"
run mkdir -p "$OBJ_DIR" "$LINK_DIR" "$STAGE_DIR"

step "Step 3/4 — Build core-only JNI library"
run "$C3C_BIN" build lmpjni --path "$ROOT/protocol/ffi" \
	--build-dir "$OBJ_DIR" --output-dir "$LINK_DIR" --no-headers

step "Step 4/4 — Stage native library"
built=$(find "$LINK_DIR" -maxdepth 1 -type f \( -name 'lmpjni.*' -o -name 'liblmpjni.*' \) -print | head -n 1 || true)
if [ -z "$built" ]; then
	fail "Native library was not produced in $LINK_DIR"
	exit 1
fi
run cp "$built" "$STAGE_DIR/$LIBRARY"
if [ ! -s "$STAGE_DIR/$LIBRARY" ]; then
	fail "Staged native library is missing or empty: $STAGE_DIR/$LIBRARY"
	exit 1
fi
success "Built $STAGE_DIR/$LIBRARY"
