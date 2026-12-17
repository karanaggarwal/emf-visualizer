#!/bin/bash
# Builds the Mac app and ad-hoc signs it.
#
#   mac/build.sh          developer build: mac/build/EMFProbe.app, this Mac's CPU only. It reads the dashboard
#                         from ../web and writes logs to ../logs, so dashboard edits show up on reload.
#   mac/build.sh --dist   shareable build: mac/dist/EMFProbe-mac-<version>.zip. Universal (Intel + Apple Silicon),
#                         macOS 13+, dashboard bundled inside the app, logs in ~/Library/Application Support/EMF Probe.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(dirname "$HERE")"
FRAMEWORKS=(-framework Cocoa -framework CoreWLAN -framework CoreBluetooth -framework CoreLocation -framework IOBluetooth -framework Network -framework WebKit)

if [ "${1:-}" != "--dist" ]; then
  APP="$HERE/build/EMFProbe.app"
  rm -rf "$APP"
  mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
  cp "$HERE/EMFProbe/Info.plist" "$APP/Contents/Info.plist"
  /usr/libexec/PlistBuddy -c "Set :EMFHome $ROOT" "$APP/Contents/Info.plist"
  swiftc -O "$HERE"/EMFProbe/*.swift -o "$APP/Contents/MacOS/EMFProbe" "${FRAMEWORKS[@]}"
  codesign --force --sign - "$APP"
  echo "Built $APP"
  exit 0
fi

VERSION="$(/usr/libexec/PlistBuddy -c "Print :CFBundleShortVersionString" "$HERE/EMFProbe/Info.plist")"
OUT="$HERE/dist"
APP="$OUT/EMFProbe.app"
TMP="$(mktemp -d)"
rm -rf "$OUT"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources/web"
cp "$HERE/EMFProbe/Info.plist" "$APP/Contents/Info.plist"
/usr/libexec/PlistBuddy -c "Delete :EMFHome" "$APP/Contents/Info.plist"
cp -R "$ROOT/web/." "$APP/Contents/Resources/web/"

# One slice per CPU, then glue them together. -file-prefix-map keeps this Mac's folder paths out of the binary.
for ARCH in x86_64 arm64; do
  swiftc -O -target "$ARCH-apple-macos13.0" -file-prefix-map "$ROOT=." "$HERE"/EMFProbe/*.swift \
    -o "$TMP/EMFProbe-$ARCH" "${FRAMEWORKS[@]}"
done
lipo -create -output "$APP/Contents/MacOS/EMFProbe" "$TMP/EMFProbe-x86_64" "$TMP/EMFProbe-arm64"
rm -rf "$TMP"

codesign --force --sign - "$APP"
ditto -c -k --keepParent "$APP" "$OUT/EMFProbe-mac-$VERSION.zip"
echo "Built $OUT/EMFProbe-mac-$VERSION.zip ($(lipo -archs "$APP/Contents/MacOS/EMFProbe"), macOS 13+)"

# Drag-to-install disk image: the app next to a shortcut to /Applications.
"$HERE/make_dmg.sh" "$APP" "$OUT/EMFProbe-mac-$VERSION.dmg"
