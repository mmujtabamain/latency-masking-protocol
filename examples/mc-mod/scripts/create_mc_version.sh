#!/usr/bin/env bash
# Create a new Minecraft-version release line from an existing one:
#   <base>-staging  ->  <new>-staging   (development)
#   <base>-main     ->  <new>-main      (release)
#
# Usage: ./tools.sh create_mc_version <new-mc-version> [base-mc-version]
# The base version is auto-detected from your current branch when not given.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
cd_repo_root

require git perl

# read a key=value from gradle.properties on a given branch (no working-tree change)
branch_prop() { # branch_prop BRANCH KEY
	git show "$1:gradle.properties" | grep -E "^$2=" | cut -d= -f2- | tr -d '[:space:]'
}
# rewrite a key=value line in the working-tree gradle.properties (env-passed, injection-safe)
set_prop() { # set_prop KEY VALUE
	log "\$ gradle.properties: $1=$2"
	K="$1" V="$2" perl -i -pe 's/^\Q$ENV{K}\E=.*/"$ENV{K}=$ENV{V}"/e' gradle.properties
}
# rewrite a VAR="value" line at the top level of a script (env-passed, injection-safe)
stamp() { # stamp FILE VAR VALUE
	if [ -f "$1" ]; then
		log "\$ $1: $2=$3"
		K="$2" V="$3" perl -i -pe 's/^\Q$ENV{K}\E=".*?"/"$ENV{K}=\"$ENV{V}\""/e' "$1"
	else
		warn "$1 not found - skipping its $2 update."
	fi
}
# rewrite the version facts + date in .github/copilot-instructions.md, matching by
# structure so the old values don't matter (env-passed, injection-safe).
bump_copilot() { # bump_copilot MC FABRIC LOADER LOOM DATE
	local file=".github/copilot-instructions.md"
	if [ ! -f "$file" ]; then
		warn "$file not found - skipping its version update."
		return 0
	fi
	log "\$ $file: mc=$1 fabric=$2 loader=$3 loom=$4 date=$5"
	MC="$1" FABRIC="$2" LOADER="$3" LOOM="$4" DATE="$5" perl -i -pe '
		s{(\*\*Minecraft Version:\*\* ).*}{$1$ENV{MC}};
		s{(\*\*Mod Loader:\*\* Fabric \(Loader `)[^`]*(`, API `)[^`]*(`, Loom `)[^`]*(`\))}{$1$ENV{LOADER}$2$ENV{FABRIC}$3$ENV{LOOM}$4};
		s{(mc_decompiled/sources/)[^/\s`]+(/client_src)}{$1$ENV{MC}$2};
		s{(fabric_decompiled/sources/)[^/\s`]+}{$1$ENV{FABRIC}};
		s{(<!-- last updated: )\S*( -->)}{$1$ENV{DATE}$2};
	' "$file"
}

usage() {
	cat <<EOF
Usage: ./tools.sh create_mc_version <new-mc-version> [base-mc-version]

Creates <new-mc-version>-staging/-main from an existing pair, bumps the versions
in gradle.properties + fabric.mod.json, stamps the new versions into
scripts/release.sh + the *_decompiled fetchers, commits on the new staging
branch, pushes both, and switches you to it.

  base-mc-version   Which existing line to branch from. Defaults to the version
                    of your current branch (e.g. on 26.2-staging -> base 26.2).
  -h, --help        Show this help and exit.

Example:
  ./tools.sh create_mc_version 26.3          # from the current line
  ./tools.sh create_mc_version 26.3 26.2     # explicitly from the 26.2 line
EOF
}

NEW_MC=""
BASE_MC=""
for ARG in "$@"; do
	case "$ARG" in
	-h | --help)
		usage
		exit 0
		;;
	-*)
		fail "Unknown option: $ARG"
		usage >&2
		exit 1
		;;
	*) if [ -z "$NEW_MC" ]; then
		NEW_MC="$ARG"
	elif [ -z "$BASE_MC" ]; then
		BASE_MC="$ARG"
	else
		fail "too many arguments."
		usage >&2
		exit 1
	fi ;;
	esac
done
[ -n "$NEW_MC" ] || {
	fail "missing <new-mc-version>."
	usage >&2
	exit 1
}

git rev-parse --is-inside-work-tree >/dev/null 2>&1 || {
	fail "not inside a git repository."
	exit 1
}

# resolve the base line from the current branch when not passed explicitly
CURRENT="$(git rev-parse --abbrev-ref HEAD)"
if [ -z "$BASE_MC" ]; then
	case "$CURRENT" in
	*-staging) BASE_MC="${CURRENT%-staging}" ;;
	*-main) BASE_MC="${CURRENT%-main}" ;;
	*)
		fail "current branch '${CURRENT}' isn't a <mc>-staging/-main branch - pass the base explicitly: ./tools.sh create_mc_version ${NEW_MC} <base-mc>"
		exit 1
		;;
	esac
fi

BASE_STAGING="${BASE_MC}-staging"
BASE_MAIN="${BASE_MC}-main"
NEW_STAGING="${NEW_MC}-staging"
NEW_MAIN="${NEW_MC}-main"

[ "$NEW_MC" != "$BASE_MC" ] || {
	fail "new version equals base version (${NEW_MC})."
	exit 1
}
for BRANCH in "$BASE_STAGING" "$BASE_MAIN"; do
	git show-ref --verify --quiet "refs/heads/$BRANCH" || {
		fail "base branch '$BRANCH' not found. Existing lines:"
		git branch --list '*-staging' '*-main' >&2
		exit 1
	}
done
for BRANCH in "$NEW_STAGING" "$NEW_MAIN"; do
	! git show-ref --verify --quiet "refs/heads/$BRANCH" || {
		fail "branch '$BRANCH' already exists."
		exit 1
	}
done

step "Step 1/4 - versions for MC ${NEW_MC}"
# defaults read from the base staging branch so we don't depend on the current one
LOADER="$(branch_prop "$BASE_STAGING" loader_version)"
FABRIC="$(branch_prop "$BASE_STAGING" fabric_api_version)"
CLOTH="$(branch_prop "$BASE_STAGING" cloth_config_version)"
MODMENU="$(branch_prop "$BASE_STAGING" modmenu_version)"
LOOM="$(branch_prop "$BASE_STAGING" loom_version)"

log "You can get versions from:"
log "* ${GRAY}https://fabricmc.net/develop/"
log "* ${GRAY}https://modrinth.com/mod/cloth-config/versions"
log "* ${GRAY}https://modrinth.com/mod/modmenu/versions"

LOADER="$(ask 'Fabric loader version' "$LOADER")"
FABRIC="$(ask 'Fabric API version' "$FABRIC")"
CLOTH="$(ask 'Cloth Config version' "$CLOTH")"
MODMENU="$(ask 'Mod Menu version' "$MODMENU")"
LOOM="$(ask 'Loom version' "$LOOM")"

cat <<SUM
  new line    : ${NEW_STAGING} + ${NEW_MAIN}   (from ${BASE_STAGING} / ${BASE_MAIN})
  minecraft   : ${NEW_MC}      fabric-api: ${FABRIC}
  loader/loom : ${LOADER} / ${LOOM}
  cloth / mm  : ${CLOTH} / ${MODMENU}
SUM
confirm 'Proceed?' y || {
	warn "aborted."
	exit 1
}

step "Step 2/4 - create ${NEW_STAGING} + ${NEW_MAIN}"
run git branch "$NEW_MAIN" "$BASE_MAIN"          # new-main from base-main (no switch)
run git switch -c "$NEW_STAGING" "$BASE_STAGING" # new-staging from base-staging (switch here)
success "created ${NEW_STAGING} + ${NEW_MAIN}"

step "Step 3/4 - bump versions on ${NEW_STAGING}"
set_prop minecraft_version "$NEW_MC"
set_prop loader_version "$LOADER"
set_prop fabric_api_version "$FABRIC"
set_prop cloth_config_version "$CLOTH"
set_prop modmenu_version "$MODMENU"
set_prop loom_version "$LOOM"

# fabric.mod.json: the exact "minecraft" dependency
log "\$ fabric.mod.json: minecraft=${NEW_MC}"
V="$NEW_MC" perl -i -pe 's/("minecraft":\s*")[^"]*(")/$1.$ENV{V}.$2/e' src/main/resources/fabric.mod.json

# scripts/release.sh: stamp the hardcoded MC_VERSION so releases target THIS line
stamp scripts/release.sh MC_VERSION "$NEW_MC"

# *_decompiled fetchers: stamp the versions so ./tools.sh get_decomps targets THIS line
stamp mc_decompiled/setup.sh VERSION "$NEW_MC"
stamp fabric_decompiled/setup.sh TAG "$FABRIC"

# .github/copilot-instructions.md: refresh the versions + "last updated" date
bump_copilot "$NEW_MC" "$FABRIC" "$LOADER" "$LOOM" "$(date +%F)"

# per-version knowledge-index dirs for the decompiled-source workflow
run mkdir -p "mc_decompiled/.index/${NEW_MC}" "fabric_decompiled/.index/${FABRIC}"
: >"mc_decompiled/.index/${NEW_MC}/.gitkeep"
: >"fabric_decompiled/.index/${FABRIC}/.gitkeep"

run git add gradle.properties src/main/resources/fabric.mod.json
run git add "mc_decompiled/.index/${NEW_MC}" "fabric_decompiled/.index/${FABRIC}"
for FILE in scripts/release.sh mc_decompiled/setup.sh fabric_decompiled/setup.sh .github/copilot-instructions.md; do
	if [ -f "$FILE" ]; then run git add "$FILE"; fi
done
run git commit -m "mc ${NEW_MC}: bump versions"
success "versions bumped + committed"

step "Step 4/4 - push ${NEW_STAGING} + ${NEW_MAIN}"
if git remote get-url origin >/dev/null 2>&1; then
	run git push -u origin "$NEW_STAGING" || warn "could not push ${NEW_STAGING}."
	run git push -u origin "$NEW_MAIN" || warn "could not push ${NEW_MAIN} - a *-main ruleset can require creating it via PR."
else
	warn "no 'origin' remote - ${NEW_STAGING}/${NEW_MAIN} exist locally only; push them yourself."
fi
success "on ${NEW_STAGING}"

printf '\n%s\n' "${GREEN}${BOLD}MC ${NEW_MC} line ready - you are on ${NEW_STAGING}.${RESET}"
cat <<NEXT

Next:
  1. Verify the build:  ./gradlew build
  2. Make your MC-${NEW_MC} changes and commit on ${NEW_STAGING}.
  3. Release:  ./tools.sh release   (its MC_VERSION now targets ${NEW_MAIN}) or ./tools.sh get_decomps
NEXT
