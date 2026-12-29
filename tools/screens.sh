#!/usr/bin/env bash
# Runs the app on GitHub's test phone, takes a picture of each screen, and tries a tick
# with signal and one in flight mode. The pictures go into the run's log (packed as text)
# so they can be read back without publishing anything. Uses the practice copies only.
set -uo pipefail
APK="$1"
OUT="$RUNNER_TEMP/shots"; mkdir -p "$OUT"
PKG=app.onepeace
adb shell wm size 1080x2340
adb shell wm density 480
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
sleep 20; calm
adb install -r "$APK"
adb shell pm grant $PKG android.permission.RECORD_AUDIO
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
# The test phone's own home screen sometimes hangs and puts a box over the app. Tap "Wait".
calm() {
  for _ in 1 2 3; do
    adb exec-out uiautomator dump /dev/tty 2>/dev/null | grep -q "isn't responding" || return 0
    adb shell input tap 250 920; sleep 2
  done
}
shot() { sleep "${2:-3}"; calm; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
# Taps the first thing on screen whose words contain $1. Says so if it is not there.
tap() {
  calm
  adb exec-out uiautomator dump /dev/tty > "$RUNNER_TEMP/ui.xml" 2>/dev/null
  python3 - "$1" "$RUNNER_TEMP/ui.xml" <<'PY'
import re, subprocess, sys
want, path = sys.argv[1], sys.argv[2]
xml = open(path, encoding="utf-8", errors="ignore").read()
for m in re.finditer(r'<node[^>]*?text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
    if want.lower() in m.group(1).lower():
        x = (int(m.group(2)) + int(m.group(4))) // 2; y = (int(m.group(3)) + int(m.group(5))) // 2
        subprocess.run(["adb", "shell", "input", "tap", str(x), str(y)])
        print("tapped", want, x, y); break
else:
    print("NOT FOUND on screen:", want)
    print(sorted(set(re.findall(r'text="([^"]+)"', xml)))[:60])
PY
}
open() { adb shell am start -n $PKG/.MainActivity --es open shot --es screen "$1" >/dev/null; }

adb shell am start -n $PKG/.MainActivity
shot today-first 6
sleep 25                      # time for the habit list to arrive from the practice copy
shot today 1
tap "Metamucil"; shot today-ticked 2
adb shell input swipe 540 1800 540 600 300; shot today-lower 2
adb shell input swipe 540 1800 540 600 300; shot today-bottom 2
sleep 20                      # let the tick reach Notion
adb shell cmd connectivity airplane-mode enable; sleep 5
adb shell input swipe 540 600 540 1800 300; adb shell input swipe 540 600 540 1800 300; sleep 1
tap "Go outside"; shot today-flight-mode 3
adb shell cmd connectivity airplane-mode disable
for s in check done catchup habits settings past; do open "$s"; shot "$s" 4; done
open check; sleep 3; adb shell input swipe 540 1900 540 400 400; shot check-lower 2
adb shell input swipe 540 1900 540 400 400; shot check-bottom 2
open settings; sleep 3; adb shell input swipe 540 1900 540 400 400; shot settings-lower 2
adb shell input swipe 540 1900 540 400 400; shot settings-bottom 2
open habits; sleep 3; tap "Exercise"; shot habit-edit 3
adb shell input keyevent BACK; adb shell input keyevent BACK; sleep 1
tap "Quests"; shot quests-soon 3
# A short recording with the screen turned off part of the way through.
open night; shot night 4
tap "Start recording"; shot recording 8
adb shell input keyevent 26; sleep 25             # screen off
adb shell input keyevent 224; adb shell wm dismiss-keyguard; shot recording-after-screen-off 3
tap "Next question"; shot recording-q2 2
tap "Finish for the day"; shot after-recording 6
sleep 40; shot after-recording-later 1
adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 20   # the flight mode tick should have gone out by itself
adb shell input keyevent BACK; adb shell input keyevent BACK; shot today-after-signal 4
adb shell input swipe 540 1900 540 300 300; adb shell input swipe 540 1900 540 300 300; adb shell input swipe 540 1900 540 300 300; shot today-end 2
adb logcat -d -s AndroidRuntime:E | tail -60
echo "----SHOTS-BEGIN----"
tar -C "$OUT" -czf - . | base64 -w 4000
echo "----SHOTS-END----"
