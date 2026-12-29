#!/usr/bin/env bash
# Installs karaoke.apk on GitHub's Android emulator and checks that the karaoke page really opens.
set -uo pipefail
APK="$1"
PKG=io.github.nukky2611png.karaoke
adb install -r "$APK" || { echo "::error::APK did not install"; exit 1; }
adb logcat -c
adb shell am start -W -n "$PKG/.MainActivity"
for i in $(seq 1 12); do
  sleep 5
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  if adb shell cat /sdcard/ui.xml 2> /dev/null | grep -q 'KARAOKE'; then
    echo "::notice::Android app opens and shows the karaoke page"
    exit 0
  fi
done
CRASH="$(adb logcat -d -s AndroidRuntime:E chromium:E | tail -15 | tr '\n' '|' | tail -c 1500)"
echo "::error::The karaoke page did not appear. $CRASH"
exit 1
