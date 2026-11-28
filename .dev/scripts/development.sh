#!/bin/sh

# Shared preset resolution and build helpers for setup.sh and run.sh.

resolve_development_preset() {
    requested_preset=${1:-debug}
    if [ -z "$requested_preset" ]; then
        requested_preset=debug
    fi

    case "$requested_preset" in
        debug|release) printf '%s\n' "$requested_preset" ;;
        *)
            echo "Error: Choose the debug or release development preset." >&2
            exit 1
            ;;
    esac
}

preset_opt_flag() {
    case "$1" in
        debug) printf '%s\n' "-O0" ;;
        release) printf '%s\n' "-O3" ;;
        *)
            echo "Error: Unknown development preset '$1'." >&2
            exit 1
            ;;
    esac
}

build_target() {
    target=$1
    preset=$2
    opt_flag=$(preset_opt_flag "$preset")
    build_dir="$project_root/build/$preset"

    printf '%s\n' "-- Building $target ($preset)"
    mkdir -p "$build_dir/obj/$target" "$project_root/lib"
    "$project_root/.c3/c3c" build "$target" "$opt_flag" -q \
        --build-dir "$build_dir/obj/$target" \
        --output-dir "$build_dir"
}

build_development_project() {
    project_root=$1
    preset=$2
    target=${3:-all}

    if [ "$target" = "all" ]; then
        build_target server "$preset"
        build_target client "$preset"
    else
        build_target "$target" "$preset"
    fi

    build_dir="$project_root/build/$preset"
    if [ -d "$project_root/assets" ]; then
        printf '%s\n' "-- Copying assets beside the executables"
        rm -rf "$build_dir/assets"
        mkdir -p "$build_dir/assets"
        cp -R "$project_root/assets/." "$build_dir/assets/"
    fi
}
