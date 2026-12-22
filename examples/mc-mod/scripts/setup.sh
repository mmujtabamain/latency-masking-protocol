#!/usr/bin/env bash
# Turn this template into your project: prompt for details, rewrite __TOKENS__,
# rename the package + resource paths, then optionally hand off to scripts/setup_git.sh.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
cd_repo_root

case "${1:-}" in
-h | --help)
	printf '%s\n' "Usage: ./tools.sh setup - rewrite tokens, rename paths, then offer ./tools.sh setup_git."
	exit 0
	;;
'') ;;
*)
	fail "Unknown argument: $1"
	exit 1
	;;
esac

require perl

# refuse to run twice: a successful init leaves no tokens in gradle.properties
grep -q '__MC_VERSION__' gradle.properties 2>/dev/null ||
	{
		fail "no placeholder tokens left in gradle.properties - template already initialized."
		exit 1
	}

# script-local helpers (string derivation + the token rewriter)
slug() { printf '%s' "$1" | tr '[:upper:]' '[:lower:]' | sed -E 's/[^a-z0-9]+/-/g; s/^-+//; s/-+$//'; }
pascal() { printf '%s' "$1" | sed -E 's/[^A-Za-z0-9]+/ /g' |
	awk '{for(i=1;i<=NF;i++)$i=toupper(substr($i,1,1)) substr($i,2); print}' | tr -d ' '; }
# replace_tokens FILE MAPFILE  -- MAPFILE holds TAB-separated TOKEN<TAB>VALUE lines
replace_tokens() {
	MAP="$2" perl -e '
    open(my $m,"<",$ENV{MAP}) or die $!;
    my %map; while(<$m>){chomp; my($k,$v)=split(/\t/,$_,2); $map{$k}=defined($v)?$v:"";}
    local $/; open(my $in,"<",$ARGV[0]) or die $!; my $c=<$in>; close $in;
    for my $k (keys %map){ $c =~ s/\Q$k\E/$map{$k}/g; }
    open(my $out,">",$ARGV[0]) or die $!; print $out $c; close $out;
  ' "$1"
}
# rename SRC DST  -- mv when SRC exists, warn + skip otherwise (re-run friendly)
rename() { if [ -e "$1" ]; then run mv "$1" "$2"; else warn "$1 not found - skipped"; fi; }

# tokens rewritten here. GITHUB_OWNER/GITHUB_REPO are intentionally absent:
# setup_git.sh prompts for the owner/repo and fills __GITHUB_OWNER__/__GITHUB_REPO__
# once the repo slug is known (kept alongside the other Git steps).
# DATE stamps the "last updated: __DATE__" line in .github/copilot-instructions.md.
KEYS=(MOD_ID MOD_NAME MOD_DESCRIPTION PACKAGE MAIN_CLASS AUTHOR MC_VERSION LOADER_VERSION LOOM_VERSION FABRIC_API_VERSION CLOTH_CONFIG_VERSION MODMENU_VERSION MODRINTH_ID CURSEFORGE_ID DATE)

step "Step 1/5 - Project details"
AUTHOR="$(git config user.name 2>/dev/null || true)"
[ -n "$AUTHOR" ] || AUTHOR="${USER:-you}"

# defaults seed the first pass; each answer becomes the next pass's default, so
# choosing 'edit' at the summary lets you Enter through whatever you keep.
MOD_NAME='My Mod'
MOD_DESCRIPTION='A client-side Fabric mod.'
MC_VERSION='26.2'
LOADER_VERSION='0.19.3'
LOOM_VERSION='1.17-SNAPSHOT'
FABRIC_API_VERSION='0.153.0+26.2'
CLOTH_CONFIG_VERSION='26.2.155'
MODMENU_VERSION='20.0.1'
# mod id / main class / package are editable but default off name+author; prev_*
# let us refresh those defaults only when their inputs change, so a manual
# override survives further trips through 'edit'.
prev_name=''
prev_author=''
while :; do
	MOD_NAME="$(ask 'Mod display name' "$MOD_NAME")"
	MOD_DESCRIPTION="$(ask 'Short description' "$MOD_DESCRIPTION")"
	AUTHOR="$(ask 'Author' "$AUTHOR")"

	# mod id (lowercase-hyphens) + main class (PascalCase) default off the name
	if [ "$MOD_NAME" != "$prev_name" ]; then
		MOD_ID="$(slug "$MOD_NAME")"
		MAIN_CLASS="$(pascal "$MOD_NAME")"
	fi
	MOD_ID="$(slug "$(ask 'Mod id' "$MOD_ID")")"
	if [ -z "$MOD_ID" ]; then
		fail 'mod id is empty - use some letters or digits.'
		continue
	fi
	MAIN_CLASS="$(ask 'Main class' "$MAIN_CLASS")"

	# java package defaults off author + mod id
	if [ "$MOD_NAME" != "$prev_name" ] || [ "$AUTHOR" != "$prev_author" ]; then
		PACKAGE="com.$(printf '%s' "$AUTHOR" | tr '[:upper:]' '[:lower:]' | tr -cd '[:alnum:]').${MOD_ID//-/}"
	fi
	PACKAGE="$(ask 'Java package' "$PACKAGE")"
	prev_name="$MOD_NAME"
	prev_author="$AUTHOR"

	log "You can get versions from:"
	log "* ${GRAY}https://fabricmc.net/develop/"
	log "* ${GRAY}https://modrinth.com/mod/cloth-config/versions"
	log "* ${GRAY}https://modrinth.com/mod/modmenu/versions"

	log 'Versions (Enter to accept each default)'
	MC_VERSION="$(ask 'Minecraft version' "$MC_VERSION")"
	LOADER_VERSION="$(ask 'Fabric loader version' "$LOADER_VERSION")"
	LOOM_VERSION="$(ask 'Loom version' "$LOOM_VERSION")"
	FABRIC_API_VERSION="$(ask 'Fabric API version' "$FABRIC_API_VERSION")"
	CLOTH_CONFIG_VERSION="$(ask 'Cloth Config version' "$CLOTH_CONFIG_VERSION")"
	MODMENU_VERSION="$(ask 'Mod Menu version' "$MODMENU_VERSION")"

	cat <<SUM

  ${MOD_NAME}  (${MOD_ID})  by ${AUTHOR}
  package : ${PACKAGE}  ->  src/{main,client}/java/${PACKAGE//.//}/
  main    : ${MAIN_CLASS} (+ ${MAIN_CLASS}Client)
  mc ${MC_VERSION} · loader ${LOADER_VERSION} · loom ${LOOM_VERSION} · fabric-api ${FABRIC_API_VERSION}
  cloth ${CLOTH_CONFIG_VERSION} · modmenu ${MODMENU_VERSION}
SUM
	case "$(ask 'Proceed? (y=yes, e=edit, n=abort)' y)" in
	y | Y | yes | YES) break ;;
	e | E | edit | EDIT) continue ;;
	*)
		warn 'aborted.'
		exit 1
		;;
	esac
done
# publish ids don't exist at scaffold time - set them later via ./tools.sh setup_publish
MODRINTH_ID=''
CURSEFORGE_ID=''

step "Step 2/5 - Rewrite placeholders"
DATE="$(date +%F)"
MAP_FILE="$(mktemp)"
trap 'rm -f "$MAP_FILE"' EXIT
for KEY in "${KEYS[@]}"; do
	printf '__%s__\t%s\n' "$KEY" "${!KEY}" >>"$MAP_FILE"
done
# every text file gets rewritten EXCEPT: this script + the lib (currently
# running/sourced) and tools.sh + README.md (template docs, no tokens).
# scripts/release.sh and the *_decompiled fetchers carry tokens on purpose -
# they MUST be included here.
find . \( -name .git -o -name .gradle -o -name build -o -name run \) -prune \
	-o -type f \
	-not -path './scripts/setup.sh' -not -path './scripts/lib.sh' \
	-not -path './tools.sh' -not -path './README.md' \
	-not -name '*.jar' -not -name '*.png' -print0 |
	while IFS= read -r -d '' FILE; do replace_tokens "$FILE" "$MAP_FILE"; done
rm -f "$MAP_FILE"
success "placeholders rewritten"

step "Step 3/5 - Rename package + resource paths"
PKG_PATH="${PACKAGE//.//}"
# move the __PACKAGE__ dir contents into the real package path, per source set
for SRC_ROOT in src/main/java src/client/java; do
	if [ ! -d "$SRC_ROOT/__PACKAGE__" ]; then
		warn "$SRC_ROOT/__PACKAGE__ not found - skipped"
		continue
	fi
	run mkdir -p "$SRC_ROOT/$PKG_PATH"
	find "$SRC_ROOT/__PACKAGE__" -mindepth 1 -maxdepth 1 -exec mv {} "$SRC_ROOT/$PKG_PATH/" \;
	run rm -rf "$SRC_ROOT/__PACKAGE__"
done
rename "src/main/java/$PKG_PATH/__MAIN_CLASS__.java" "src/main/java/$PKG_PATH/${MAIN_CLASS}.java"
rename "src/client/java/$PKG_PATH/client/__MAIN_CLASS__Client.java" "src/client/java/$PKG_PATH/client/${MAIN_CLASS}Client.java"
rename "src/main/resources/__MOD_ID__.mixins.json" "src/main/resources/${MOD_ID}.mixins.json"
rename "src/client/resources/__MOD_ID__.client.mixins.json" "src/client/resources/${MOD_ID}.client.mixins.json"
rename "src/main/resources/assets/__MOD_ID__" "src/main/resources/assets/${MOD_ID}"
success "paths renamed"

step "Step 4/5 - Finalize"
# per-version knowledge-index dirs for the decompiled-source workflow
run mkdir -p "mc_decompiled/.index/${MC_VERSION}" "fabric_decompiled/.index/${FABRIC_API_VERSION}"
: >"mc_decompiled/.index/${MC_VERSION}/.gitkeep"
: >"fabric_decompiled/.index/${FABRIC_API_VERSION}/.gitkeep"
run chmod +x gradlew tools.sh scripts/setup.sh scripts/setup_git.sh scripts/setup_publish.sh scripts/release.sh scripts/create_mc_version.sh mc_decompiled/setup.sh fabric_decompiled/setup.sh
run rm -f .gitmodules # submodules are gone; the decompiled setup.sh scripts self-fetch
success "project generated for ${MOD_NAME}"

step "Step 5/5 - Done"
printf '%s\n' "Build: ./gradlew build | decompiled sources: ./tools.sh get_decomps | publish ids: ./tools.sh setup_publish"
printf '%s\n' "CI stays off (.github/active=false) until ./tools.sh setup_publish flips it on."
if confirm "Continue to Git setup now (./tools.sh setup_git)?" y; then
	export SETUP_MOD_NAME="$MOD_NAME" SETUP_MC_VERSION="$MC_VERSION"
	exec "$SCRIPTS_DIR/setup_git.sh"
fi
printf '%s\n' "Run ./tools.sh setup_git when ready to init the repo + create ${MC_VERSION}-staging/-main."
