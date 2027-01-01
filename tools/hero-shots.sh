#!/usr/bin/env bash
# Pictures of the camera model while pairing and on Home in every state, and what it costs, from one emulator.
#
#   tools/hero-shots.sh <apk> <directory for the pictures>
#
# Needs a build with dev switches (debug or benchmarkRelease) and ANDROID_SERIAL if several devices are
# connected. Deletes the app's data. Takes about four minutes. Ends with the log lines about the model.
set -euo pipefail

apk=$1 out=$2
app=io.github.peanutbutte7.latent
adb=${ANDROID_HOME:?}/platform-tools/adb
[[ $("$adb" get-serialno) == emulator-* ]] || { echo "Only for emulators: this deletes the app's data" >&2; exit 1; }
mkdir -p "$out"

switch() { "$adb" shell setprop "debug.latent.$1" "$2"; }
cleanup() {
    for s in demo demo-paired demo-away; do switch $s 0; done
    "$adb" shell settings put system font_scale 1.0
}
trap cleanup EXIT

read -r width height < <("$adb" shell wm size | tail -1 | grep -oE '[0-9]+x[0-9]+' | tr x ' ')
x() { echo $((width * $1 / 100)); }
y() { echo $((height * $1 / 100)); }
# The middle of what says $1. Its place depends on the size of the screen and on what the card says.
place() {
    "$adb" shell uiautomator dump /sdcard/window.xml >/dev/null
    "$adb" shell cat /sdcard/window.xml | tr '>' '\n' | grep -F "text=\"$1\"" | head -1 |
        sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' | awk '{ print int(($1 + $3) / 2), int(($2 + $4) / 2) }'
}
tap() {
    local at
    at=$(place "$1")
    if [[ -n $at ]]; then "$adb" shell input tap $at; else echo "Nothing says \"$1\"" >&2; fi
}
start() { "$adb" shell am force-stop $app; "$adb" shell am start -W -n $app/dev.latent.MainActivity >/dev/null; }
swipe() { "$adb" shell input swipe "$(x "$1")" "$(y "$2")" "$(x "$3")" "$(y "$4")" "$5"; }
shot() {
    "$adb" exec-out screencap -p >"$out/$1.png"
    if command -v convert >/dev/null; then convert "$out/$1.png" -resize 720x "$out/$1.png"; fi
    echo "$1"
}

"$adb" uninstall $app >/dev/null || true
"$adb" install -g "$apk" >/dev/null
switch demo 1; switch demo-paired 0; switch demo-away 0
"$adb" logcat -c

start; sleep 6; shot 0a-intro
tap "Get started"; sleep 4; shot 0b-prepare
tap "Find camera"; sleep 6; shot 0c-found
tap "X100V"; sleep 7; shot 0d-paired
tap "Open library"; sleep 1; shot 0e-home-at-once
sleep 5; shot 0f-home

switch demo-paired 1; switch demo-away 1

start; sleep 6; shot 1-away
switch demo-away 0
start; sleep 10; shot 2-connecting
tap Cancel; sleep 3; shot 3-nearby
start; sleep 45; shot 4-connected
swipe 80 33 25 33 250; sleep 3; shot 5-spun
"$adb" shell "input tap $(x 50) $(y 33); input tap $(x 50) $(y 33)"; sleep 2; shot 6-double-tapped
tap "On camera"; sleep 2; shot 7-photos
"$adb" shell input keyevent BACK; sleep 2; shot 8-back
"$adb" shell settings put system font_scale 2.0; sleep 5; shot 9-large-text

"$adb" logcat -d -v time -s RF:D AndroidRuntime:E Filament:W | grep -E 'hero|AndroidRuntime|Filament' || echo "Nothing about the model in the log"
