#!/usr/bin/env bash
# One-time Git bootstrap: discard the template's own history (delete .git and
# re-init), prompt for the GitHub owner/repo and fill the __GITHUB_OWNER__/
# __GITHUB_REPO__ links setup.sh leaves behind, commit the scaffold, create the
# <mc>-staging / <mc>-main release branches, push, and apply the branch-protection
# ruleset via the gh CLI (authenticated with the repo's own .github-token PAT).
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
cd_repo_root

require git

MC="${SETUP_MC_VERSION:-$(prop minecraft_version)}"
[ -n "$MC" ] || MC="$(ask 'Minecraft version (for branch names)' '')"
[ -n "$MC" ] || {
	fail "could not determine the Minecraft version."
	exit 1
}
case "$MC" in *__*)
	fail "gradle.properties still has placeholder tokens - run ./tools.sh setup first."
	exit 1
	;;
esac
STAGING="${MC}-staging"
MAIN="${MC}-main"
NAME="${SETUP_MOD_NAME:-$(basename "$PWD")}"

step "Reset Git history"
if [ -e .git ]; then
	OLD_REMOTE="$(git remote get-url origin 2>/dev/null || true)"
	OLD_HEAD="$(git log -1 --oneline 2>/dev/null || true)"
	OLD_COUNT="$(git rev-list --count HEAD 2>/dev/null || true)"
	warn "This deletes the existing .git directory - the template's history is discarded and cannot be recovered."
	log "origin: ${OLD_REMOTE:-(none)}"
	if [ -n "$OLD_HEAD" ]; then
		log "HEAD:   ${OLD_HEAD}${OLD_COUNT:+  (${OLD_COUNT} commit(s))}"
	fi
	if confirm "Delete .git and start a fresh history?" n; then
		run rm -rf .git
	else
		fail "aborted - left the existing .git untouched."
		exit 1
	fi
fi
run git init

step "GitHub owner/repo"
require perl
# default owner from the git identity, repo from the mod name (same slug as mod id)
slug() { printf '%s' "$1" | tr '[:upper:]' '[:lower:]' | sed -E 's/[^a-z0-9]+/-/g; s/^-+//; s/-+$//'; }
DEF_AUTHOR="$(git config user.name 2>/dev/null || true)"
[ -n "$DEF_AUTHOR" ] || DEF_AUTHOR="${USER:-you}"
GITHUB="$(ask 'GitHub repository (owner/repo)' "$(slug "$DEF_AUTHOR")/$(slug "$NAME")")"
case "$GITHUB" in */*) ;; *)
	fail "expected owner/repo, got: $GITHUB"
	exit 1
	;;
esac
GITHUB_OWNER="${GITHUB%%/*}"
GITHUB_REPO="${GITHUB##*/}"
# fill the __GITHUB_OWNER__/__GITHUB_REPO__ tokens setup.sh intentionally left
# (README.md keeps them as documentation - skip it, like setup.sh does)
find . \( -name .git -o -name .gradle -o -name build -o -name run \) -prune \
	-o -type f -not -path './README.md' -not -name '*.jar' -not -name '*.png' -print0 |
	while IFS= read -r -d '' FILE; do
		GH_OWNER="$GITHUB_OWNER" GH_REPO="$GITHUB_REPO" perl -i -pe '
			s/__GITHUB_OWNER__/$ENV{GH_OWNER}/g;
			s/__GITHUB_REPO__/$ENV{GH_REPO}/g;
		' "$FILE"
	done
success "filled GitHub links for ${GITHUB_OWNER}/${GITHUB_REPO}"

step "Remote"
URL="$(ask "Git remote URL for origin (or 'skip' for local-only)" "git@github.com:${GITHUB_OWNER}/${GITHUB_REPO}.git")"
case "$URL" in
skip | none | -) warn "no remote - branches stay local." ;;
*) run git remote add origin "$URL" ;;
esac

step "Commit scaffold"
run git add -A
if git diff --cached --quiet; then
	log "nothing to commit (tree already clean)."
else
	run git commit -m "scaffold ${NAME}"
fi

step "Create ${STAGING} + ${MAIN}"
for BRANCH in "$STAGING" "$MAIN"; do
	if git show-ref --verify --quiet "refs/heads/$BRANCH"; then
		warn "branch $BRANCH already exists - leaving it."
	else
		run git branch "$BRANCH"
	fi
done

if git remote get-url origin >/dev/null 2>&1; then
	step "Push ${STAGING} + ${MAIN}"
	run git push -u origin "$STAGING" || warn "could not push ${STAGING} - push it once the remote is reachable."
	run git push -u origin "$MAIN" || warn "could not push ${MAIN} - a *-main ruleset can require creating it via a release PR."

	step "Apply branch-protection ruleset (gh)"
	# skipped when the ruleset file or the gh CLI is missing
	RULESET=".github/rulesets/protect-main-branches.json"
	if [ ! -f "$RULESET" ]; then
		warn "no $RULESET - skipping ruleset."
	elif ! need_cmd gh; then
		warn "gh CLI not found - apply it later: GH_TOKEN=... gh api --method POST repos/OWNER/REPO/rulesets --input $RULESET"
	else
		SLUG="$(git remote get-url origin | sed -E 's#\.git$##; s#^.*[:/]([^/]+/[^/]+)$#\1#')"
		# gh_repo attaches this repo's .github-token PAT - no global `gh auth login`
		run gh_repo api --method POST "repos/${SLUG}/rulesets" --input "$RULESET" &&
			success "ruleset applied to ${SLUG}" ||
			warn "could not apply ruleset (may already exist / needs admin) - do it manually if needed."
	fi
fi

run git switch "$STAGING"
success "on ${STAGING} - develop here; release with ./tools.sh release"
printf '%s\n' "Next: ./gradlew build   Publishing ids: ./tools.sh setup_publish"
