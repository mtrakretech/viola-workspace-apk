#!/bin/bash
# Installs the APK, launches it in light and dark mode, and screenshots every second.
APK=$(ls $1 | head -1)
mkdir -p shots
PKG=com.violakrd.workspace
adb wait-for-device; sleep 45   # let the emulator finish booting background apps
adb shell settings put global window_animation_scale 0
adb install -r "$APK" || exit 1
closedialogs() { adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1; adb shell input keyevent KEYCODE_WAKEUP; }
for MODE in no yes; do
  T=$([ $MODE = yes ] && echo dark || echo light)
  adb shell cmd uimode night $MODE; sleep 8; closedialogs
  adb shell am force-stop $PKG; sleep 1; closedialogs
  adb shell am start -W -n $PKG/.MainActivity > shots/$T-start.txt
  for i in 1 2 3 4 5 6 7 8 9 10 11 12 13 14; do
    adb exec-out screencap -p > shots/$T-$(printf %02d $i).png; sleep 0.7
  done
done
adb shell pidof $PKG > shots/alive.txt
adb logcat -d | grep -E "com.violakrd|AndroidRuntime|FATAL" | tail -40 > shots/logcat.txt
ls shots | head -40
