#!/usr/bin/env bash
# Puts the Deezer module into a Mochy checkout (GeneMusic or realidkroo/mochy-music):
#   1. copies this module to <mochy>/modules/deezer
#   2. applies docs/mochy-app.patch (settings include, app dependency, ModuleRegistry, file:// rule, test)
# Usage: ./install.sh /path/to/GeneMusic
# Works from a clone of this repo (module files at the root) and from the release zip
# (module files under modules/deezer/).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
SRC="$HERE"
if [ -f "$HERE/modules/deezer/build.gradle.kts" ]; then
    SRC="$HERE/modules/deezer"
fi
DEST="${1:?usage: ./install.sh /path/to/your/mochy/checkout}"
DEST="$(cd "$DEST" && pwd)"
PATCH="$HERE/docs/mochy-app.patch"

if [ ! -f "$DEST/settings.gradle.kts" ] || [ ! -d "$DEST/modules/api" ]; then
    echo "error: $DEST is not a Mochy checkout (no settings.gradle.kts or modules/api)" >&2
    exit 1
fi
if [ -e "$DEST/modules/deezer" ]; then
    echo "error: $DEST/modules/deezer already exists; remove it first to reinstall" >&2
    exit 1
fi
if grep -q ':modules:deezer' "$DEST/settings.gradle.kts"; then
    echo "error: settings.gradle.kts already includes :modules:deezer (patch applied before?)" >&2
    exit 1
fi

# check first, so a patch that doesn't fit leaves the checkout untouched
git -C "$DEST" apply --check "$PATCH"

mkdir -p "$DEST/modules/deezer"
cp "$SRC/build.gradle.kts" "$SRC/pack.json" "$DEST/modules/deezer/"
cp -R "$SRC/src" "$DEST/modules/deezer/"
git -C "$DEST" apply "$PATCH"

echo "Deezer module installed in $DEST/modules/deezer and docs/mochy-app.patch applied."
echo "Check it: cd \"$DEST\" && ./gradlew :modules:deezer:test :app:compileArm64FossDebugKotlin"
