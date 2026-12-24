#!/usr/bin/env bash
# Set the Modrinth / CurseForge project ids in the publish workflow, flip
# .github/active to `true` so the CI workflows (build, publish, version-guard)
# start running, and push the MODRINTH_TOKEN / CURSEFORGE_TOKEN publishing tokens
# into the repo's Actions secrets (via gh). Run this once the projects actually
# exist. Safe to re-run:
#   ./tools.sh setup_publish
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
cd_repo_root

require perl

WORKFLOW=".github/workflows/publish.yml"
[ -f "$WORKFLOW" ] || {
	fail "$WORKFLOW not found."
	exit 1
}

# current value of an `env:` key, quotes stripped, for use as the prompt default
cur() { grep -E "^[[:space:]]*$1:" "$WORKFLOW" | head -1 | sed -E "s/^[^:]*:[[:space:]]*//; s/^'//; s/'\$//"; }

step "Publishing ids"
log "Find them on your Modrinth / CurseForge project pages (leave blank to unset)."
MODRINTH="$(ask 'Modrinth project id' "$(cur MODRINTH_ID)")"
CURSEFORGE="$(ask 'CurseForge project id' "$(cur CURSEFORGE_ID)")"

# MODRINTH_ID unquoted, CURSEFORGE_ID single-quoted, matching the template's style
M="$MODRINTH" perl -i -pe 's/^(\s*MODRINTH_ID:).*/"$1 ".$ENV{M}/e' "$WORKFLOW"
C="'$CURSEFORGE'" perl -i -pe 's/^(\s*CURSEFORGE_ID:).*/"$1 ".$ENV{C}/e' "$WORKFLOW"

success "updated $WORKFLOW  (MODRINTH_ID=${MODRINTH:-<empty>}, CURSEFORGE_ID=${CURSEFORGE:-<empty>})"

step "Activate CI"
# .github/active gates every workflow; flipping the bare boolean line to `true`
# is what turns build/publish/version-guard on for this repo.
ACTIVE=".github/active"
if [ -f "$ACTIVE" ]; then
	perl -i -pe 's/^\s*(true|false)\s*$/true/' "$ACTIVE"
	success "CI enabled ($ACTIVE = true) - build, publish and version-guard now run."
else
	warn "$ACTIVE not found - create it containing 'true' to enable the workflows."
fi

step "Repo Actions secrets"
# MODRINTH_TOKEN / CURSEFORGE_TOKEN authenticate the publish workflow against each
# platform. Push them straight into the repo's Actions secrets with gh (uses this
# repo's own .github-token PAT) instead of clicking through Settings > Secrets.

# set_secret SECRET_NAME "Label" "create-url"  -- silent prompt, then gh secret set
set_secret() {
	local __name="$1" __label="$2" __url="$3" __val
	printf '%s %s(create: %s)%s\n' "${__label} -> ${__name}" "$GRAY" "$__url" "$RESET" >&2
	printf '%s ' "  paste token [Enter to skip]:" >&2
	IFS= read -rs __val || true
	printf '\n' >&2
	[ -n "$__val" ] || {
		warn "skipped ${__name} - leaving any existing secret unchanged."
		return 0
	}
	# pipe the value in on stdin so it never lands in the process list / shell history
	if printf '%s' "$__val" | gh_repo secret set "$__name" --repo "$SLUG"; then
		success "set ${__name} on ${SLUG}"
	else
		warn "could not set ${__name} - add it under repo Settings > Secrets and variables > Actions."
	fi
	unset __val
}

MANUAL="Set MODRINTH_TOKEN + CURSEFORGE_TOKEN manually under repo Settings > Secrets and variables > Actions."
if ! git remote get-url origin >/dev/null 2>&1; then
	warn "no git remote 'origin' - can't reach GitHub. $MANUAL"
elif ! need_cmd gh; then
	warn "gh CLI not found (https://cli.github.com). $MANUAL"
# resolve the PAT up front: the later `gh secret set` reads the token value from
# stdin, so we must not let ensure_gh_token's own prompt read from that same pipe.
elif ! ensure_gh_token; then
	warn "no GitHub token. $MANUAL"
else
	SLUG="$(git remote get-url origin | sed -E 's#\.git$##; s#^.*[:/]([^/]+/[^/]+)$#\1#')"
	log "Adding Actions secrets to ${SLUG} (blank prompt keeps the existing secret)."
	set_secret MODRINTH_TOKEN "Modrinth token" "https://modrinth.com/settings/pats"
	set_secret CURSEFORGE_TOKEN "CurseForge token" "https://legacy.curseforge.com/account/api-tokens"
fi
