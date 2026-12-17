#!/bin/bash
# Packs an app into a compressed drag-to-install disk image: the app next to a shortcut to /Applications.
#
#   mac/make_dmg.sh path/to/EMFProbe.app path/to/EMFProbe-mac-<version>.dmg
set -euo pipefail
APP="$1"; DMG="$2"
STAGE="$(mktemp -d)"
trap 'rm -rf "$STAGE"' EXIT

ditto "$APP" "$STAGE/$(basename "$APP")"   # ditto keeps the code signature and extended attributes intact
ln -s /Applications "$STAGE/Applications"
rm -f "$DMG"
hdiutil create -quiet -volname "EMF Probe" -srcfolder "$STAGE" -fs HFS+ -format UDZO -imagekey zlib-level=9 -ov "$DMG"
hdiutil verify -quiet "$DMG"
echo "Built $DMG"
