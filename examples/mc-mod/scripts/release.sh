#!/usr/bin/env bash
# One-shot release driver: merge <mc>-staging into <mc>-main through a PR and
# let publish.yml cut the release. Prompts for the changelog + artifact choice,
# opens (or reuses) the PR, waits for the required "block duplicate version"
# check, merges, then fast-forwards staging. --skip-publish promotes without
# releasing. Needs a GitHub PAT (repo scope) in .github-token (gitignored).
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
cd_repo_root

require git curl jq

# config
REPO="mmujtabamain/latency-masking-protocol"
MC_VERSION="26.4.1"
STAGING="${MC_VERSION}-staging"
MAIN="${MC_VERSION}-main"
REQUIRED_CHECK="block duplicate version"
POLL_INTERVAL=15 # seconds between check-run polls
POLL_MAX=40      # give up after POLL_INTERVAL * POLL_MAX seconds

case "$MC_VERSION" in *__*)
	fail "placeholders not stamped - run ./tools.sh setup first."
	exit 1
	;;
esac

usage() {
	cat <<EOF
Usage: ./tools.sh release [--skip-publish]

  -s, --skip-publish   Merge ${STAGING} into ${MAIN} WITHOUT cutting a release.
                       Adds "[skip publish]" to the PR title and merge commit, so
                       version-guard skips (reports green) and publish.yml does not
                       run - nothing is pushed to Modrinth, CurseForge or GitHub.
                       Also skips the changelog / sources-jar prompts.
  -h, --help           Show this help and exit.

Releasing (without --skip-publish) prompts for:
  * whether to upload the -sources jar alongside the main jar (default: no)
  * the changelog, as Markdown, terminated with Ctrl-D

Both are stamped into the merge commit - the "[sources]" marker in its subject,
the changelog in its body - and read back by .github/workflows/publish.yml.
EOF
}
SKIP_PUBLISH=false
for ARG in "$@"; do
	case "$ARG" in
	-s | --skip-publish) SKIP_PUBLISH=true ;;
	-h | --help)
		usage
		exit 0
		;;
	*)
		fail "Unknown argument: $ARG"
		usage >&2
		exit 1
		;;
	esac
done

# :: PR setup

# Mod version string (e.g. v1.1.4+mc-26.1)
# Read from gradle.properties
MOD_VERSION="$(prop mod_version || true)"
MC_VERSION_PROP="$(prop minecraft_version || true)"
LOADER_VERSION="$(prop loader_version || true)"
FABRIC_API_VERSION="$(prop fabric_api_version || true)"
[ -n "$MOD_VERSION" ] && [ -n "$MC_VERSION_PROP" ] || {
	fail "Could not read mod_version / minecraft_version from gradle.properties."
	exit 1
}
FULL_VERSION="v${MOD_VERSION}+mc-${MC_VERSION_PROP}"
PR_TITLE="$FULL_VERSION"

if [ "$SKIP_PUBLISH" = true ]; then
	PR_TITLE="[skip publish] ${PR_TITLE}"
fi

# release build metadata, rendered into the PR body
PR_META="$(printf '| Key | Info |\n|---|---|\n| Version | `%s` |\n| Minecraft | `%s` |\n| Fabric Loader | `%s` |\n| Fabric API | `%s` |\n| Merge | `%s` → `%s` |\n' \
	"$FULL_VERSION" "$MC_VERSION_PROP" "${LOADER_VERSION:-?}" "${FABRIC_API_VERSION:-?}" "$STAGING" "$MAIN")"

# :: GitHub PAT - env > .github-token > one-time prompt (see ensure_gh_token in lib.sh)
ensure_gh_token || {
	fail "a GitHub PAT (repo scope) is required to open the release PR."
	exit 1
}

OWNER="${REPO%%/*}"
API="https://api.github.com/repos/${REPO}"

TMP_BODY="$(mktemp)"
trap 'rm -f "$TMP_BODY"' EXIT
# api METHOD PATH [JSON_BODY] -> HTTP status in $HTTP_CODE, response body in $TMP_BODY
api() {
	local method="$1" path="$2" body="${3:-}"
	# --http1.1 dodges intermittent "HTTP2 framing layer" errors (curl exit 16);
	# --retry rides out transient network/5xx failures. Non-transient codes we
	# handle ourselves (e.g. 422) aren't errors to curl, so they aren't retried.
	local args=(
		--http1.1
		--retry 5
		--retry-delay 2
		--retry-all-errors
		-sS
		-o "$TMP_BODY"
		-w '%{http_code}'
		-X "$method"
		-H "Authorization: Bearer ${GH_TOKEN}"
		-H "Accept: application/vnd.github+json"
		-H "X-GitHub-Api-Version: 2022-11-28")
	if [ -n "$body" ]; then args+=(-d "$body"); fi
	HTTP_CODE="$(curl "${args[@]}" "${API}${path}")"
}

if [ "$SKIP_PUBLISH" = true ]; then
	warn "skip-publish mode ON - will merge ${STAGING} → ${MAIN} but NOT publish a release."
fi

# Collected here, carried to publish.yml in the merge commit: "[sources]" in the
# subject, the changelog in the body.
CHANGELOG=""
INCLUDE_SOURCES=false
COMMIT_TITLE="$PR_TITLE"

step "Step 1/6 - Release details"
if [ "$SKIP_PUBLISH" = true ]; then
	PR_BODY="$(printf 'Automated release PR — **no release will be published** (`[skip publish]`).\n\n## Build info\n\n%s\n| Sources | `%s` |\n' \
		"$PR_META" "Not included")"
	log "skip-publish mode - no changelog or artifact selection needed"
else
	[ -t 0 ] || {
		fail "No terminal on stdin - the changelog must be entered interactively (or pass --skip-publish)."
		exit 1
	}

	printf '%s' "${BOLD}Upload the -sources jar too? [y/N] ${RESET}"
	read -r ANSWER || ANSWER=""
	case "$ANSWER" in
	[yY] | [yY][eE][sS]) INCLUDE_SOURCES=true ;;
	*) INCLUDE_SOURCES=false ;;
	esac
	if [ "$INCLUDE_SOURCES" = true ]; then
		COMMIT_TITLE="${PR_TITLE} [sources]"
		success "will upload the main jar AND the -sources jar"
	else
		log "will upload the main jar only"
	fi

	git fetch --quiet origin "$MAIN" 2>/dev/null || true
	printf '\n%s\n' "${BOLD}Changelog for ${PR_TITLE} (Markdown).${RESET}"
	if git rev-parse --verify --quiet "origin/${MAIN}" >/dev/null; then
		printf '%s\n' "${GRAY}Commits on ${STAGING} not yet in ${MAIN}:${RESET}"
		git log --oneline --no-decorate --no-merges "origin/${MAIN}..${STAGING}" 2>/dev/null | sed 's/^/  /' || true
	fi
	printf '%s\n' "${GRAY}Type or paste the release notes, then press Ctrl-D on a blank line:${RESET}"
	CHANGELOG="$(cat)"
	CHANGELOG="$(printf '%s\n' "$CHANGELOG" | sed -e '/./,$!d')"

	[ -n "$CHANGELOG" ] || {
		fail "Empty changelog - aborting. Re-run and provide release notes (or pass --skip-publish)."
		exit 1
	}
	case "$CHANGELOG" in
	*"[skip publish]"*)
		fail "The changelog contains '[skip publish]', which would suppress the release. Remove it and re-run."
		exit 1
		;;
	esac

	if [ "$INCLUDE_SOURCES" = true ]; then SOURCES_LABEL="Included"; else SOURCES_LABEL="Not included"; fi
	PR_BODY="$(printf '## Changelog\n\n%s\n\n## Build info\n\n%s\n| Sources | `%s` |\n' \
		"$CHANGELOG" "$PR_META" "$SOURCES_LABEL")"
	printf '\n'
	success "changelog captured"
fi

step "Step 2/6 - Validate project"
run ./gradlew build
success "project validated"

step "Step 3/6 - Push ${STAGING} to remote"
run git switch "$STAGING"
run git push origin "$STAGING"
success "${STAGING} pushed"

step "Step 4/6 - Open PR ${STAGING} → ${MAIN} and wait for '${REQUIRED_CHECK}'"
api POST "/pulls" "$(jq -n --arg t "$PR_TITLE" --arg b "$PR_BODY" --arg h "${OWNER}:${STAGING}" --arg base "$MAIN" \
	'{title:$t, body:$b, head:$h, base:$base}')"
if [ "$HTTP_CODE" = "201" ]; then
	# PR success
	PR_NUMBER="$(jq -r '.number' "$TMP_BODY")"
	PR_URL="$(jq -r '.html_url' "$TMP_BODY")"
	success "opened PR #${PR_NUMBER} - ${PR_URL}"
elif [ "$HTTP_CODE" = "422" ]; then
	# 422 = a PR for this head/base already exists, or there are no commits to merge.
	api GET "/pulls?state=open&base=${MAIN}&head=${OWNER}:${STAGING}"
	PR_NUMBER="$(jq -r '.[0].number // empty' "$TMP_BODY")"
	PR_URL="$(jq -r '.[0].html_url // empty' "$TMP_BODY")"
	if [ -z "$PR_NUMBER" ]; then
		fail "GitHub returned 422 and no open PR exists (usually: no commits between ${STAGING} and ${MAIN})."
		jq -r '.message // (.errors | tostring)' "$TMP_BODY" 2>/dev/null || cat "$TMP_BODY"
		exit 1
	fi
	warn "reusing existing PR #${PR_NUMBER} - ${PR_URL}"
	# normalise its title to the current mode (adds/removes the [skip publish] marker)
	api PATCH "/pulls/${PR_NUMBER}" "$(jq -n --arg t "$PR_TITLE" '{title:$t}')"
else
	# PR fail
	fail "PR creation failed (HTTP ${HTTP_CODE})."
	cat "$TMP_BODY"
	exit 1
fi

# wait for the required check. On [skip publish] PRs the guard step is skipped,
# so the job still reports green here and the merge proceeds.
api GET "/pulls/${PR_NUMBER}"
HEAD_SHA="$(jq -r '.head.sha' "$TMP_BODY")"
log "polling '${REQUIRED_CHECK}' on ${HEAD_SHA:0:7} (every ${POLL_INTERVAL}s, up to $((POLL_INTERVAL * POLL_MAX))s)"
ATTEMPT=0
while :; do
	# A single failed poll shouldn't kill the release - just retry the loop.
	if ! api GET "/commits/${HEAD_SHA}/check-runs"; then
		warn "GitHub API temporarily unavailable - retrying…"
		sleep 5
		continue
	fi
	CHECK_STATUS="$(jq -r --arg c "$REQUIRED_CHECK" '[.check_runs[]? | select(.name==$c)] | last | .status // empty' "$TMP_BODY")"
	CHECK_CONCLUSION="$(jq -r --arg c "$REQUIRED_CHECK" '[.check_runs[]? | select(.name==$c)] | last | .conclusion // empty' "$TMP_BODY")"
	if [ "$CHECK_STATUS" = "completed" ]; then
		if [ "$CHECK_CONCLUSION" = "success" ]; then
			success "'${REQUIRED_CHECK}' passed"
			break
		fi
		fail "'${REQUIRED_CHECK}' concluded '${CHECK_CONCLUSION}' - refusing to merge. See ${PR_URL}"
		exit 1
	fi
	ATTEMPT=$((ATTEMPT + 1))
	if [ "$ATTEMPT" -ge "$POLL_MAX" ]; then
		fail "Timed out waiting for '${REQUIRED_CHECK}'. Merge later from ${PR_URL}"
		exit 1
	fi
	printf '%s\n' "${GRAY}  … ${CHECK_STATUS:-queued} (attempt ${ATTEMPT}/${POLL_MAX})${RESET}"
	sleep "$POLL_INTERVAL"
done

if [ "$SKIP_PUBLISH" = true ]; then
	step "Step 5/6 - Merge PR #${PR_NUMBER} into ${MAIN} (publish skipped)"
	MERGE_BODY="$(jq -n --arg m merge --arg t "$PR_TITLE" '{merge_method:$m, commit_title:$t}')"
else
	step "Step 5/6 - Merge PR #${PR_NUMBER} into ${MAIN} (triggers publish)"
	MERGE_BODY="$(jq -n --arg m merge --arg t "$COMMIT_TITLE" --arg b "$CHANGELOG" \
		'{merge_method:$m, commit_title:$t, commit_message:$b}')"
fi
api PUT "/pulls/${PR_NUMBER}/merge" "$MERGE_BODY"
if [ "$HTTP_CODE" = "200" ]; then
	if [ "$SKIP_PUBLISH" = true ]; then
		success "merged - publish skipped ([skip publish] in merge commit); no release cut"
	else
		success "merged - publish.yml will now build and release from ${MAIN}"
	fi
else
	fail "Merge failed (HTTP ${HTTP_CODE}). See ${PR_URL}"
	cat "$TMP_BODY"
	exit 1
fi

step "Step 6/6 - Fast-forward ${STAGING} to ${MAIN}"
run git fetch
run git switch "$STAGING"
run git merge "origin/${MAIN}" --ff-only
run git push origin "$STAGING"
success "${STAGING} fast-forwarded to ${MAIN}"

if [ "$SKIP_PUBLISH" = true ]; then
	printf '\n%s\n' "${GREEN}${BOLD}Done. ${STAGING} merged into ${MAIN}; publish was skipped (no release).${RESET}"
else
	printf '\n%s\n' "${GREEN}${BOLD}Done. ${STAGING} merged into ${MAIN}; the release is publishing.${RESET}"
fi
