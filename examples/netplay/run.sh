#!/bin/bash

set -euo pipefail

if [[ -t 1 && -z ${NO_CLEAR:-} && -z ${NO_COLOR:-} ]]; then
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

if [[ ! -t 1 || -n ${NO_COLOR:-} ]] && [[ -z ${FORCE_COLOR:-} ]]; then
    RED=''
    GREEN=''
    YELLOW=''
    BLUE=''
    GRAY=''
    BOLD=''
    RESET=''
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

project_root=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
repo_root=$(CDPATH= cd -- "$project_root/../.." && pwd)
. "$project_root/scripts/development.sh"

python_cmd=""
preset_lines=""

find_python() {
    local candidate
    for candidate in python3 python; do
        if command -v "$candidate" >/dev/null 2>&1 &&
            "$candidate" -c 'import sys; raise SystemExit(0 if sys.version_info >= (3, 8) else 1)' >/dev/null 2>&1; then
            printf '%s\n' "$candidate"
            return 0
        fi
    done
    return 1
}

if ! python_cmd=$(find_python); then
    python_cmd=""
fi
if [[ -n $python_cmd ]]; then
    if ! preset_lines=$("$python_cmd" "$project_root/scripts/run_preset.py" --list); then
        preset_lines=""
    fi
fi

require_python() {
    if [[ -z $python_cmd ]]; then
        fail "Python 3.8 or newer is required for run presets."
        exit 1
    fi
}

preset_exists() {
    local wanted=$1 line
    while IFS= read -r line; do
        if [[ ${line%%[[:space:]]*} == "$wanted" ]]; then
            return 0
        fi
    done <<< "$preset_lines"
    return 1
}

print_presets() {
    local line name description
    if [[ -z $preset_lines ]]; then
        warn "Preset list is unavailable (Python 3.8 or newer is required)."
        return 0
    fi
    while IFS= read -r line; do
        [[ -n $line ]] || continue
        name=${line%%[[:space:]]*}
        description=${line#"$name"}
        description=${description#"${description%%[![:space:]]*}"}
        printf '  %s%-12s%s %s\n' "${GREEN}${BOLD}" "$name" "${RESET}" "$description"
    done <<< "$preset_lines"
}

usage() {
    printf '%s\n' "${BOLD}${BLUE}Usage:${RESET}"
    printf '  %srun.sh%s %s<server|client>%s %s[debug|release]%s %s[--] [args...]%s\n' \
        "${BOLD}" "${RESET}" "${BOLD}" "${RESET}" "${GRAY}" "${RESET}" "${GRAY}" "${RESET}"
    printf '  %srun.sh%s %s--<preset>%s %s[debug|release] [no-lmp|relay|mesh|random|adaptive] [--spatial]%s\n' \
        "${BOLD}" "${RESET}" "${GREEN}${BOLD}" "${RESET}" "${GRAY}" "${RESET}"
    printf '  %srun.sh%s %s--list%s\n' "${BOLD}" "${RESET}" "${GREEN}${BOLD}" "${RESET}"
    printf '\n%s\n' "${BOLD}${BLUE}Presets:${RESET}"
    print_presets
    printf '\n%s\n' "${GRAY}Presets open a local server and several automatically connected clients${RESET}"
    printf '%s\n' "${GRAY}in a tiled desktop layout. Add 'release' for an optimized build, and an LMP${RESET}"
    printf '%s\n' "${GRAY}mode for the clients (default adaptive; no-lmp runs them server-only), e.g. run.sh --server-1x2 no-lmp.${RESET}"
}

if [[ $# -lt 1 ]]; then
    usage
    exit 1
fi

case "$1" in
    --help|-h)
        usage
        exit 0
        ;;
    --list)
        require_python
        printf '%s\n' "${BOLD}${BLUE}Presets:${RESET}"
        print_presets
        exit 0
        ;;
esac

if ! c3c=$(c3c_path); then
    fail "Development dependencies are not set up. Run setup.sh first."
    exit 1
fi

case "$1" in
    --?*)
        preset_name=${1#--}
        shift
        requested_preset=debug
        lmp_mode=adaptive
        spatial=
        while [[ $# -gt 0 ]]; do
            case "$1" in
                debug|release)
                    requested_preset=$1
                    shift
                    ;;
                server|relay|mesh|random|adaptive)
                    lmp_mode=$1
                    shift
                    ;;
                --spatial)
                    spatial=--spatial
                    shift
                    ;;
                no-lmp|--no-lmp)
                    lmp_mode=server
                    shift
                    ;;
                *)
                    usage
                    exit 1
                    ;;
            esac
        done
        require_python
        if ! preset_exists "--$preset_name"; then
            fail "Unknown preset '--$preset_name'."
            usage
            exit 1
        fi
        preset=$(resolve_development_preset "$requested_preset")
        step "Building server and client ($preset)"
        run build_development_project "$project_root" "$preset" all
        success "Built server and client ($preset)."
        step "Starting preset --$preset_name ($preset)"
        log "${GRAY}\$ run_preset.py --$preset_name --build-preset $preset --mode $lmp_mode${spatial:+ $spatial}${RESET}"
        cd "$project_root"
        exec "$python_cmd" "$project_root/scripts/run_preset.py" "$preset_name" \
            --root "$project_root" --build-preset "$preset" --mode "$lmp_mode" ${spatial:+"$spatial"}
        ;;
esac

target=$1
shift
case "$target" in
    server|client) ;;
    *)
        fail "Unknown target '$target'. Choose server or client."
        usage
        exit 1
        ;;
esac

requested_preset=debug
if [[ $# -gt 0 ]]; then
    case "$1" in
        debug|release)
            requested_preset=$1
            shift
            ;;
    esac
fi

if [[ $# -gt 0 && $1 == "--" ]]; then
    shift
fi

preset=$(resolve_development_preset "$requested_preset")
step "Building $target ($preset)"
run build_development_project "$project_root" "$preset" "$target"
success "Built $target ($preset)."

suffix=""
if is_windows_host; then
    suffix=".exe"
fi
executable_path="$project_root/build/$preset/$target$suffix"
if [[ ! -x $executable_path ]]; then
    fail "Built executable not found at $executable_path."
    exit 1
fi

step "Running $target ($preset)"
log "${GRAY}\$ $executable_path $*${RESET}"
cd "$project_root/build/$preset"
exec "$executable_path" "$@"
