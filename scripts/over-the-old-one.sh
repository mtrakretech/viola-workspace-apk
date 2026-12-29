#!/bin/bash
# Installs the app that people have now, opens it, installs the new one over it and looks whether that opens and stays open.
set -euo pipefail
PKG=com.violakrd.workspace; mkdir -p shots
adb wait-for-device; sleep 30
look() { # name
  adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 > /dev/null; sleep 15
  adb exec-out screencap -p > "shots/$1.png"
  adb shell pidof $PKG > /dev/null || { echo "$1: not running"; adb logcat -d -b crash | tail -60; exit 1; }
}
adb install old/*.apk; look 1-old
adb shell am force-stop $PKG; adb logcat -c
adb install -r out/*.apk; look 2-new
adb shell am force-stop $PKG; look 3-new-again
if adb logcat -d -b crash | grep -q "$PKG"; then adb logcat -d -b crash | tail -60; exit 1; fi
adb shell dumpsys package $PKG | grep -E "versionCode|versionName" | head -2
