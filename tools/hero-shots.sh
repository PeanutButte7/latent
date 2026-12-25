#!/usr/bin/env bash
# Pictures of the camera model on Home in every state, and what it costs, from one emulator.
#
#   tools/hero-shots.sh <apk> <directory for the pictures>
#
# Needs a build with dev switches (debug or benchmarkRelease) and ANDROID_SERIAL if several devices are
# connected. Deletes the app's data. Takes about three minutes. Ends with the log lines about the model.
set -euo pipefail

apk=$1 out=$2
app=dev.rangefinder
adb=${ANDROID_HOME:?}/platform-tools/adb
[[ $("$adb" get-serialno) == emulator-* ]] || { echo "Only for emulators: this deletes the app's data" >&2; exit 1; }
mkdir -p "$out"

switch() { "$adb" shell setprop "debug.rangefinder.$1" "$2"; }
cleanup() {
    for s in demo demo-paired demo-away; do switch $s 0; done
    "$adb" shell cmd uimode night no >/dev/null
    "$adb" shell settings put system font_scale 1.0
}
trap cleanup EXIT

read -r width height < <("$adb" shell wm size | tail -1 | grep -oE '[0-9]+x[0-9]+' | tr x ' ')
density=$("$adb" shell wm density | tail -1 | grep -oE '[0-9]+')
x() { echo $((width * $1 / 100)); }
y() { echo $((height * $1 / 100)); }
start() { "$adb" shell am force-stop $app; "$adb" shell am start -W -n $app/.MainActivity >/dev/null; }
swipe() { "$adb" shell input swipe "$(x "$1")" "$(y "$2")" "$(x "$3")" "$(y "$4")" "$5"; }
shot() {
    "$adb" exec-out screencap -p >"$out/$1.png"
    if command -v convert >/dev/null; then convert "$out/$1.png" -resize 720x "$out/$1.png"; fi
    echo "$1"
}

"$adb" uninstall $app >/dev/null || true
"$adb" install -g "$apk" >/dev/null
switch demo 1; switch demo-paired 1; switch demo-away 1
"$adb" shell cmd uimode night no >/dev/null
"$adb" logcat -c

start; sleep 6; shot 1-away
switch demo-away 0
start; sleep 10; shot 2-connecting
# "Cancel" under the message. Does not work yet: the app connects again, so this shows connecting.
"$adb" shell input tap "$(x 50)" "$(y 71)"; sleep 3; shot 3-nearby
start; sleep 45; shot 4-connected
swipe 80 33 25 33 250; sleep 3; shot 5-spun
"$adb" shell "input tap $(x 50) $(y 33); input tap $(x 50) $(y 33)"; sleep 2; shot 6-double-tapped
# "On camera", the middle one in the navigation bar.
"$adb" shell input tap "$(x 50)" "$(y 94)"; sleep 2; shot 7-photos
"$adb" shell input keyevent BACK; sleep 2; shot 8-back
"$adb" shell cmd uimode night yes >/dev/null; sleep 5; shot 9-dark
"$adb" shell settings put system font_scale 2.0; sleep 5; shot 10-dark-large-text

"$adb" logcat -d -v time -s RF:D AndroidRuntime:E Filament:W | grep -E 'hero|AndroidRuntime|Filament' || echo "Nothing about the model in the log"
