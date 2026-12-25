#!/bin/sh

# Shared preset resolution and build helpers for the netplay example's setup.sh and run.sh.
# project_root is the example directory (examples/netplay); repo_root is the repository root.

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

is_windows_host() {
    case "$(uname -s)" in
        MINGW*|MSYS*|CYGWIN*) return 0 ;;
        *) return 1 ;;
    esac
}

host_platform() {
    case "$(uname -s):$(uname -m)" in
        Darwin:arm64) host_platform=macos-aarch64 ;;
        Linux:x86_64) host_platform=linux-x86_64 ;;
        MINGW*:x86_64|MSYS*:x86_64|CYGWIN*:x86_64) host_platform=windows-x86_64 ;;
        *)
            echo "Error: Unsupported GPUI host platform: $(uname -s) $(uname -m)." >&2
            exit 1
            ;;
    esac
    printf '%s\n' "$host_platform"
}

host_library_name() {
    case "$1" in
        macos-aarch64) printf '%s\n' "libgpui_dotnet.dylib" ;;
        linux-x86_64) printf '%s\n' "libgpui_dotnet.so" ;;
        windows-x86_64) printf '%s\n' "gpui_dotnet.dll" ;;
    esac
}

c3c_path() {
    suffix=""
    if is_windows_host; then
        suffix=".exe"
    fi
    if [ -x "$repo_root/common/c3/c3c$suffix" ]; then
        printf '%s\n' "$repo_root/common/c3/c3c$suffix"
        return 0
    fi
    for candidate in "$repo_root"/common/c3/*/c3c"$suffix"; do
        if [ -x "$candidate" ]; then
            printf '%s\n' "$candidate"
            return 0
        fi
    done
    return 1
}

build_target() {
    target=$1
    preset=$2
    opt_flag=$(preset_opt_flag "$preset")
    build_dir="$project_root/build/$preset"
    c3c=$(c3c_path)

    printf '%s\n' "-- Building $target ($preset)"
    mkdir -p "$build_dir/obj/$target" "$repo_root/common/lib"
    set -- "$opt_flag" -q \
        --build-dir "$build_dir/obj/$target" \
        --output-dir "$build_dir"
    if is_windows_host; then
        windows_common_controls="type='win32' name='Microsoft.Windows.Common-Controls' version='6.0.0.0' processorArchitecture='*' publicKeyToken='6595b64144ccf1df' language='*'"
        set -- "$@" --wincrt=dynamic -z /manifest:embed -z "/manifestdependency:$windows_common_controls"
    fi
    (cd "$project_root" && "$c3c" build "$target" "$@")
}

build_development_project() {
    example_root=$1
    preset=$2
    target=${3:-all}

    if [ "$target" = "all" ]; then
        build_target server "$preset"
        build_target client "$preset"
    else
        build_target "$target" "$preset"
    fi

    build_dir="$example_root/build/$preset"
    if [ -d "$repo_root/common/assets" ]; then
        printf '%s\n' "-- Copying assets beside the executables"
        rm -rf "$build_dir/assets"
        mkdir -p "$build_dir/assets"
        cp -R "$repo_root/common/assets/." "$build_dir/assets/"
    fi

    platform=$(host_platform)
    library=$(host_library_name "$platform")
    host_library="$repo_root/common/native/prebuilt/$platform/$library"
    if [ -f "$host_library" ]; then
        printf '%s\n' "-- Staging GPUI native host beside the executables"
        cp "$host_library" "$build_dir/$library"
    fi
}
