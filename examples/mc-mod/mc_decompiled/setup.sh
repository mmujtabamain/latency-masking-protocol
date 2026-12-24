#!/usr/bin/env bash
# Fetch the Minecraft client jar for the stamped version and decompile it with
# CFR into mc_decompiled/sources/<version>/client_src (gitignored).
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/../scripts/lib.sh"
cd_repo_root

require curl jq java jar

VERSION="26.4.1"
case "$VERSION" in *__*)
	fail "no Minecraft version stamped - run ./tools.sh setup first."
	exit 1
	;;
esac

# Decompile $1 into $2, turning CFR's per-class "Processing" lines into a bar.
# CFR emits one "Processing" per top-level class, so the denominator counts
# .class entries excluding inner classes (those containing '$').
decompile() {
	local jar="$1" outdir="$2"
	local total count=0 percent filled width=40
	local FULL='########################################'
	local BLANK='........................................'

	total=$(jar tf "$jar" | grep '\.class$' | grep -vc '\$' || true)
	((total > 0)) || total=1

	printf '%s\n' "${GRAY}\$${BLUE} java -jar cfr.jar $jar --outputdir $outdir${RESET}"

	java -jar cfr.jar "$jar" --outputdir "$outdir" 2>&1 |
		while IFS= read -r line; do
			[[ $line == Processing\ * ]] || continue
			count=$((count + 1))
			percent=$((count * 100 / total))
			((percent > 100)) && percent=100
			filled=$((percent * width / 100))
			printf '\r%s[%s%s]%s %3d%% (%d/%d)' \
				"$GREEN" "${FULL:0:filled}" "${BLANK:0:width-filled}" "$RESET" \
				"$percent" "$count" "$total"
		done
	printf '\n'
}

# download KEY OUTFILE  -- fetch the URL at KEY in version.json (skip if absent)
download() {
	local key="$1"
	local outfile="$2"

	# filter URL from version.json
	local url
	url=$(jq -r "$key // empty" version.json)

	# if url exists
	if [[ -n "$url" ]]; then
		log "Downloading $outfile"
		run curl -fL --retry 3 --retry-delay 2 "$url" -o "$outfile"
	else
		warn "$outfile not present"
	fi
}

run mkdir -p "mc_decompiled/sources/$VERSION"
run cd "mc_decompiled/sources/$VERSION"

log "Fetching Version Manifest ..."

MANIFEST="https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
VERSION_JSON_URL=$(
	curl -fsS --retry 3 --retry-delay 2 "$MANIFEST" |
		jq -r --arg v "$VERSION" '
        .versions[]
        | select(.id==$v)
        | .url
    '
)

if [[ -z "$VERSION_JSON_URL" || "$VERSION_JSON_URL" == "null" ]]; then
	fail "Unknown Minecraft version: $VERSION"
	exit 1
fi

run curl -fsS --retry 3 --retry-delay 2 "$VERSION_JSON_URL" -o version.json

step "Downloading JARs ..."

if [[ -f client.jar ]]; then
	warn "Deleting existing client.jar"
	run rm client.jar
fi
download '.downloads.client.url' client.jar
[[ -f client.jar ]] || {
	fail "client.jar was not downloaded - cannot decompile."
	exit 1
}

if [[ ! -f cfr.jar ]]; then
	log "Downloading CFR ..."
	run curl -fL --retry 3 --retry-delay 2 "https://www.benf.org/other/cfr/cfr-0.152.jar" -o cfr.jar
fi

step "Decompiling ..."

log "Decompiling client ..."
decompile client.jar client_src

step "Cleaning up ..."
run rm cfr.jar

success "Decompiled Minecraft $VERSION into mc_decompiled/sources/$VERSION/client_src"
