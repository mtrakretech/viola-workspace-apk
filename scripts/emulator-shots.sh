#!/bin/bash
# Installs the APK, launches it in light and dark mode, and screenshots splash + dashboard.
set -x
APK=$(ls $1 | head -1)
mkdir -p shots
adb install -r "$APK"
PKG=com.violakrd.workspace
for MODE in no yes; do
  adb shell cmd uimode night $MODE; sleep 2
  adb shell am force-stop $PKG; adb shell pm clear $PKG >/dev/null; sleep 1
  adb shell monkey -p $PKG -c android.intent.category.LAUNCHER 1 >/dev/null
  T=$([ $MODE = yes ] && echo dark || echo light)
  sleep 1.2; adb exec-out screencap -p > shots/$T-1-splash.png
  sleep 1.5; adb exec-out screencap -p > shots/$T-2-splash.png
  sleep 9;   adb exec-out screencap -p > shots/$T-3-loaded.png
done
adb logcat -d | grep -iE "viola|chromium.*(error|console)|AndroidRuntime" | tail -60 > shots/logcat.txt
ls -la shots
