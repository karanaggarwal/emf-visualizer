#!/bin/bash
# Builds mac/build/EMFProbe.app and ad-hoc signs it.
# Usage: mac/build.sh        (then: open mac/build/EMFProbe.app)
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(dirname "$HERE")"
APP="$HERE/build/EMFProbe.app"

rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$HERE/EMFProbe/Info.plist" "$APP/Contents/Info.plist"
/usr/libexec/PlistBuddy -c "Set :EMFHome $ROOT" "$APP/Contents/Info.plist"

swiftc -O "$HERE"/EMFProbe/*.swift -o "$APP/Contents/MacOS/EMFProbe" \
  -framework Cocoa -framework CoreWLAN -framework CoreBluetooth \
  -framework CoreLocation -framework IOBluetooth -framework Network

codesign --force --sign - "$APP"
echo "Built $APP"
