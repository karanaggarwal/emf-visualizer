#!/bin/bash
# Builds the Android app and, if a phone is connected over USB (with USB debugging on), installs and starts it.
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
export JAVA_HOME="${JAVA_HOME:-$(ls -d ~/Library/Java/JavaVirtualMachines/jdk-17*/Contents/Home | head -1)}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
ADB="$ANDROID_HOME/platform-tools/adb"
cd "$HERE"
./gradlew assembleDebug --console=plain -q
cp app/build/outputs/apk/debug/app-debug.apk "$HERE/EMFProbe.apk"
echo "Built $HERE/EMFProbe.apk"
if "$ADB" get-state >/dev/null 2>&1; then
  "$ADB" install -r "$HERE/EMFProbe.apk"
  # Optional: lets the app read the Wi-Fi chip's channel-busy counter (dumpsys wifi). Survives reinstalls with -r.
  "$ADB" shell pm grant local.emfvisualizer.probe android.permission.DUMP 2>/dev/null \
    && echo "Granted channel-busy access (DUMP)." || echo "Couldn't grant DUMP; channel busy % stays off."
  "$ADB" shell am start -n local.emfvisualizer.probe/.MainActivity
  # Lets the Mac open the phone's dashboard at http://127.0.0.1:8766 (8765 is the Mac app's own port).
  "$ADB" forward tcp:8766 tcp:8765
  echo "Installed. Phone dashboard on this Mac: http://127.0.0.1:8766"
else
  echo "No phone connected. Plug one in with USB debugging on and run this again, or copy EMFProbe.apk to the phone."
fi
