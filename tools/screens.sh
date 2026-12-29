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
adb install -r "$APK"
adb shell pm grant $PKG android.permission.RECORD_AUDIO
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
shot() { sleep "${2:-3}"; adb exec-out screencap -p > "$OUT/$1.png"; echo "shot $1"; }
# Taps the first thing on screen whose words contain $1. Says so if it is not there.
tap() {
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
for s in night check done catchup habits settings past; do open "$s"; shot "$s" 4; done
open settings; sleep 2; adb shell input swipe 540 1800 540 500 300; shot settings-lower 2
adb shell input keyevent BACK; sleep 60   # the saved tick should go out by itself now
adb shell am start -n $PKG/.MainActivity >/dev/null; shot today-after-signal 5
adb logcat -d -s AndroidRuntime:E | tail -60
echo "----SHOTS-BEGIN----"
tar -C "$OUT" -czf - . | base64 -w 4000
echo "----SHOTS-END----"
