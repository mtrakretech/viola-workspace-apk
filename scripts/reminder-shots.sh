#!/bin/bash
# Photographs the reminder cards with example data: closed and open notifications, lock screen, overdue, empty.
#   bash scripts/reminder-shots.sh <debug apk> <folder for the pictures>
set -x
PKG=com.violakrd.workspace.test
OUT=$2; mkdir -p "$OUT"
adb wait-for-device; sleep 20
adb install -r -t "$1" || exit 1
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
demo() { adb shell am broadcast -f 32 -n $PKG/com.violakrd.workspace.ReminderDemo --ei count "$1" --ei seconds "$2"; sleep 3; }
state() { adb shell dumpsys notification --noredact | grep -cE "NotificationRecord.*pkg=$PKG"; }
failed=0; expect() { [ "$1" = "$2" ] || { echo "WRONG: $3: $1, not $2" | tee -a "$OUT/result.txt"; failed=1; }; }
api=$(adb shell getprop ro.build.version.sdk | tr -d '\r'); both=$([ "$api" -ge 36 ] && echo 2 || echo 1)

adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard; adb shell input keyevent KEYCODE_HOME
demo 6 5400; expect "$(state)" $both "notifications with six reminders"
shot 1-home
adb shell cmd statusbar expand-notifications; sleep 3; shot 2-shade
adb shell cmd statusbar collapse; sleep 1
for n in 2 3 4; do demo $n 5400; adb shell cmd statusbar expand-notifications; sleep 2; shot 2-with-$n; adb shell cmd statusbar collapse; done
# Swiped away: back at once, and still there afterwards.
demo 1 5400; adb shell cmd statusbar expand-notifications; sleep 2
posted() { adb shell dumpsys notification --noredact | grep -A60 "NotificationRecord.*pkg=$PKG" | grep -oE "mCreationTimeMs=[0-9]+|when=[0-9]+" | head -1; }
before=$(posted)
adb shell am broadcast -f 32 -n $PKG/com.violakrd.workspace.ReminderDemo --ez swipe true; sleep 3
after=$(posted); echo "swiped: $before -> $after" | tee -a "$OUT/result.txt"
[ -n "$after" ] && [ "$before" != "$after" ]; expect "$?" 0 "the card was taken away and drawn anew"
expect "$(state)" 1 "a reminder after it was swiped away"; shot 2-swiped
adb shell cmd statusbar collapse; sleep 1
demo 1 20; sleep 1
adb shell cmd statusbar expand-notifications; sleep 2; shot 3-one-soon
sleep 45; shot 4-one-overdue   # the phone's own alarm, nobody sent anything
adb shell cmd statusbar collapse
demo 3 -600; adb shell cmd statusbar expand-notifications; sleep 2; shot 5-overdue-first; adb shell cmd statusbar collapse
adb shell input keyevent KEYCODE_SLEEP; sleep 2; adb shell input keyevent KEYCODE_WAKEUP; sleep 3; shot 6-lock
adb shell wm dismiss-keyguard; sleep 1
demo 0 0; expect "$(state)" 0 "notifications without reminders"
adb shell dumpsys notification --noredact | grep -iE "promot" | head -5 > "$OUT/promoted.txt"
adb logcat -d | grep -E "AndroidRuntime|FATAL|violakrd" | tail -40 > "$OUT/logcat.txt"
grep -q FATAL "$OUT/logcat.txt" && failed=1
[ $failed = 0 ] && echo OK >> "$OUT/result.txt"
exit $failed
