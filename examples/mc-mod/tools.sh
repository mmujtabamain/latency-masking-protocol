#!/usr/bin/env bash
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/scripts/lib.sh"
cd_repo_root

usage() {
	cat <<EOF
${BOLD}${BLUE}tools.sh${RESET} - run a template task. ${BOLD}Usage:${RESET} ./tools.sh <command> [args]

-  ${BOLD}setup${RESET}             turn the template into your project${RESET}
-  ${BOLD}setup_git${RESET}         bootstrap the repo + release branches${RESET}
-  ${BOLD}get_decomps${RESET}       fetch + decompile MC and Fabric sources${RESET}
-  ${BOLD}setup_publish${RESET}     set the Modrinth / CurseForge ids${RESET}
-  ${BOLD}release${RESET}           promote staging to main and publish${RESET}
-  ${BOLD}create_mc_version${RESET} <ver> [base]   start a new Minecraft version line${RESET}
EOF
}

CMD="${1:-}"
shift || true

case "$CMD" in
setup) scripts/setup.sh "$@" ;;
setup_git) scripts/setup_git.sh "$@" ;;
setup_publish) scripts/setup_publish.sh "$@" ;;
release) scripts/release.sh "$@" ;;
create_mc_version) scripts/create_mc_version.sh "$@" ;;
get_decomps)
	mc_decompiled/setup.sh
	fabric_decompiled/setup.sh
	;;
'' | -h | --help | help) usage ;;
*)
	fail "Unknown command: $CMD"
	usage >&2
	exit 1
	;;
esac
