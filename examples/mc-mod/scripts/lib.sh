#!/usr/bin/env bash
# Central library for every template script. SOURCE this, don't execute it:
#   source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
# Provides: colors, log/step/success/warn/fail, run, require/need_cmd,
# ask/confirm, prop, ensure_gh_token/gh_repo, cd_repo_root, and a shared ERR trap.
# Keep it bash 3.2-safe (macOS stock bash).

if [ "${BASH_SOURCE[0]}" = "$0" ]; then
	printf '%s\n' "lib.sh is a library - source it, don't run it." >&2
	exit 1
fi

# repo layout, derived from this file's location (works before git init)
SCRIPTS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPTS_DIR/.." && pwd)"
cd_repo_root() { cd "$REPO_ROOT"; }

# colors - empty when stdout isn't a terminal or NO_COLOR is set
if [ -t 1 ] && [ -z "${NO_COLOR:-}" ]; then
	RED=$'\033[0;31m'
	GREEN=$'\033[0;32m'
	YELLOW=$'\033[0;33m'
	BLUE=$'\033[0;34m'
	GRAY=$'\033[0;90m'
	BOLD=$'\033[1m'
	RESET=$'\033[0m'
else
	RED=''
	GREEN=''
	YELLOW=''
	BLUE=''
	GRAY=''
	BOLD=''
	RESET=''
fi

log() { printf '%s\n' "${GRAY}> $* ${RESET}"; }
step() { printf '\n%s\n' "${BOLD}${BLUE}==> ${BOLD}$*${RESET}"; }
success() { printf '%s\n' "${GREEN}> $* ${RESET}"; }
warn() { printf '%s\n' "${YELLOW}> $* ${RESET}"; }
fail() { printf '%s\n' "${RED}> $* ${RESET}" >&2; }

# echo the command in gray/blue, then execute it
run() {
	printf '%s\n' "${GRAY}\$${BLUE} $*${RESET}"
	"$@"
}

# errtrace makes the ERR trap fire inside functions too - without it a failure
# in e.g. run() would abort silently
set -o errtrace
trap 'fail "Failed at ${BASH_SOURCE[0]:-?}:$LINENO. Aborting - nothing further will run."' ERR

need_cmd() { command -v "$1" >/dev/null 2>&1; }

# require CMD...  -- abort unless every listed command is installed
require() {
	local c
	for c in "$@"; do
		need_cmd "$c" || {
			fail "'$c' is required but not installed."
			exit 1
		}
	done
}

# ask "Prompt" "default"  -- prompt on stderr, echo the reply on stdout:
#   VALUE="$(ask 'Minecraft version' '26.2')"
ask() {
	local __prompt="$1" __default="${2:-}" __reply
	if [ -n "$__default" ]; then
		printf '%s %s[%s]%s: ' "$__prompt" "$BLUE" "$__default" "$RESET" >&2
	else printf '%s: ' "$__prompt" >&2; fi
	IFS= read -r __reply || true
	[ -n "$__reply" ] || __reply="$__default"
	printf '%s' "$__reply"
}

# confirm "Prompt" [default y|n]  -- returns 0 for yes
confirm() {
	case "$(ask "$1" "${2:-y}")" in y | Y | yes | YES) return 0 ;; *) return 1 ;; esac
}

# prop KEY [FILE]  -- value of KEY=... from gradle.properties (or FILE)
prop() { grep -E "^$1[[:space:]]*=" "${2:-gradle.properties}" 2>/dev/null | head -1 | cut -d= -f2- | tr -d '[:space:]'; }

# .github-token holds a per-repo GitHub PAT (gitignored). ensure_gh_token makes
# it available as $GH_TOKEN so gh/curl authenticate against THIS repo's account
# instead of any machine-global `gh auth login`.
GH_TOKEN_FILE="${GH_TOKEN_FILE:-.github-token}"

# gh_token_help  -- explain what the token is for and which scopes it needs.
# Shown (on stderr) whenever ensure_gh_token has to prompt for, or report a
# missing, token so the user knows exactly what to create and why.
gh_token_help() {
	printf '%s\n' \
		"GitHub token (per-repo PAT -> ${GH_TOKEN_FILE}, gitignored). Used for:" \
		"  - setup_git:     create the branch-protection ruleset  (needs admin on the repo)" \
		"  - setup_publish: write MODRINTH_TOKEN / CURSEFORGE_TOKEN to Actions secrets" \
		"  - release:       open + merge the release PR and read its status checks" \
		"Scope:  classic PAT      -> 'repo'" \
		"        fine-grained PAT -> this repo: Administration + Contents + Pull requests + Checks + Secrets (Read/Write)" \
		"Create: https://github.com/settings/tokens" >&2
}

# ensure_gh_token  -- export $GH_TOKEN from (in order) the environment, the
# .github-token file, or a one-time silent prompt that saves the file 0600.
# Honors an existing $GH_TOKEN/$GITHUB_TOKEN so CI can inject one. Returns
# non-zero WITHOUT aborting when no token is available - callers decide whether
# that's fatal (a release needs it; a best-effort ruleset step can skip).
ensure_gh_token() {
	if [ -n "${GH_TOKEN:-}" ]; then
		export GH_TOKEN
		return 0
	fi
	if [ -n "${GITHUB_TOKEN:-}" ]; then
		export GH_TOKEN="$GITHUB_TOKEN"
		return 0
	fi
	if [ -s "$GH_TOKEN_FILE" ]; then
		GH_TOKEN="$(tr -d '[:space:]' <"$GH_TOKEN_FILE")"
		if [ -n "$GH_TOKEN" ]; then
			export GH_TOKEN
			return 0
		fi
	fi
	[ -t 0 ] || {
		fail "no GitHub token - set \$GH_TOKEN or create ${GH_TOKEN_FILE}."
		gh_token_help
		return 1
	}
	gh_token_help
	local __pat
	printf '%s ' "GitHub PAT -> ${GH_TOKEN_FILE} [Enter to skip]:" >&2
	IFS= read -rs __pat || true
	printf '\n' >&2
	[ -n "$__pat" ] || {
		warn "no token entered."
		return 1
	}
	printf '%s' "$__pat" >"$GH_TOKEN_FILE"
	chmod 600 "$GH_TOKEN_FILE" 2>/dev/null || true
	export GH_TOKEN="$__pat"
	unset __pat
	success "saved ${GH_TOKEN_FILE}"
}

# gh_repo ARGS...  -- run the gh CLI with THIS repo's token attached for the
# single invocation. Nothing is written to gh's global config (no `gh auth
# login`), so it never clobbers a machine-global login or leaks between repos.
gh_repo() {
	need_cmd gh || {
		fail "gh CLI not installed - see https://cli.github.com"
		return 127
	}
	ensure_gh_token || return 1
	GH_TOKEN="$GH_TOKEN" gh "$@"
}
