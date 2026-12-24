#!/usr/bin/env bash

# Clone the fabric-api sources into
# fabric_decompiled/sources/<tag> (gitignored)
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/../scripts/lib.sh"
cd_repo_root

require git

REPO="https://github.com/FabricMC/fabric-api.git"
TAG="0.170.0+26.4.1"
DEST="fabric_decompiled/sources/$TAG"
case "$TAG" in *__*)
	fail "no Fabric API version stamped - run ./tools.sh setup first."
	exit 1
	;;
esac

step "Remove Existing ... "
run rm -rf "$DEST"

step "Cloning ... "
run git clone \
	--branch "$TAG" \
	--depth 1 \
	--single-branch \
	"$REPO" \
	"$DEST"

step "Removing Git ... "
run rm -rf "$DEST/.git"

success "Fabric API $TAG cloned into $DEST"
