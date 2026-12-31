#!/bin/bash
# Opens the real app on a virtual phone and tries the parts a browser test can't reach.
P=org.dailyplanner.app; mkdir -p screens; FAIL=0
shot(){ adb exec-out screencap -p > "screens/$1.png"; }
alive(){ if adb logcat -d -b crash | grep -q "$P"; then echo "FAIL $1: crashed"; adb logcat -d -b crash | tail -40; FAIL=1; adb logcat -c -b crash; elif [ -z "$(adb shell pidof $P)" ]; then echo "FAIL $1: not running"; FAIL=1; else echo "PASS $1"; fi; }
has(){ if grep -q "$2" <<<"$3"; then echo "PASS $1"; else echo "FAIL $1"; FAIL=1; fi; }
open(){ adb shell am start -W -n $P/.MainActivity >/dev/null; sleep "${1:-6}"; }
put(){ adb push "$1" /data/local/tmp/x >/dev/null; adb shell chmod 644 /data/local/tmp/x; adb shell "run-as $P sh -c 'mkdir -p files && cat /data/local/tmp/x > files/$2'"; }
adb root; adb wait-for-device; adb logcat -c
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant $P android.permission.POST_NOTIFICATIONS; adb shell pm grant $P android.permission.READ_CALENDAR
open 15; alive "first open"; shot 1-first
D=$(adb shell date +%Y-%m-%d | tr -d '\r'); M=$(adb shell date -d "@$(($(adb shell date +%s | tr -d '\r')+120))" +%H:%M | tr -d '\r')
echo "{\"v\":1,\"items\":{\"a\":{\"title\":\"Test task\",\"date\":\"$D\",\"time\":\"$M\",\"kind\":\"task\",\"source\":\"me\"},\"bad\":{\"title\":5}},\"set\":{\"seen\":1,\"tips\":2,\"rem\":\"0\",\"cal\":1},\"rout\":[{\"id\":\"r1\",\"title\":\"Walk\",\"from\":\"2026-01-01\",\"time\":\"\",\"days\":[0,1,2,3,4,5,6]},{\"id\":\"r2\",\"title\":\"Broken\",\"days\":[]}],\"some\":[{\"id\":\"s\",\"title\":\"Fix gate\"}]}" > good.json
adb shell am force-stop $P; put good.json planner.json; open; alive "opens with a damaged entry"; shot 2-data
has "alarm set" "$P" "$(adb shell dumpsys alarm | grep -A3 "$P/.Reminders" ; adb shell dumpsys alarm | grep "$P")"
has "saved" "Test task" "$(adb shell run-as $P cat files/planner.json)"
adb shell input keyevent HOME; sleep 150
N=$(adb shell dumpsys notification --noredact | grep -A30 "pkg=$P"); has "reminder arrived" "Test task" "$N"
adb shell am force-stop $P; echo '{"v":1,"items":{"a' > bad.json; put good.json planner-backup.json; put bad.json planner.json; open; alive "opens with a damaged file"
has "damaged file recovered" "Test task" "$(adb shell run-as $P cat files/planner.json; adb shell run-as $P cat files/planner-backup.json | head -c 0)"; shot 3-recovered
adb shell cmd uimode night yes; sleep 6; alive "dark mode while open"; shot 4-dark
adb shell settings put system user_rotation 1; adb shell settings put system accelerometer_rotation 0; sleep 4; alive "rotated"; adb shell settings put system user_rotation 0; sleep 2
adb shell am broadcast -a android.intent.action.BOOT_COMPLETED -p $P >/dev/null; sleep 2; alive "restart signal"
adb shell am broadcast -a android.appwidget.action.APPWIDGET_UPDATE -n $P/.TodayWidget >/dev/null; sleep 2; alive "widget update"
adb shell svc wifi disable; adb shell svc data disable; adb shell am force-stop $P; open; alive "opens with no signal"
adb shell input keyevent BACK; sleep 1; open 4; alive "back and reopen"
adb logcat -d | grep -E "chromium.*(Uncaught|Error)|AndroidRuntime" | tail -20
echo "RESULT fail=$FAIL"; exit $FAIL
