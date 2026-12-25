#!/bin/sh

# Shared helpers for the root LMP core scripts (setup.sh, run.sh, tools/test_protocol.sh).

is_windows_host() {
    case "$(uname -s)" in
        MINGW*|MSYS*|CYGWIN*) return 0 ;;
        *) return 1 ;;
    esac
}

c3c_path() {
    suffix=""
    if is_windows_host; then
        suffix=".exe"
    fi
    if [ -x "$project_root/common/c3/c3c$suffix" ]; then
        printf '%s\n' "$project_root/common/c3/c3c$suffix"
        return 0
    fi
    for candidate in "$project_root"/common/c3/*/c3c"$suffix"; do
        if [ -x "$candidate" ]; then
            printf '%s\n' "$candidate"
            return 0
        fi
    done
    return 1
}
