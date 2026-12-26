#!/usr/bin/env bash
# Median cold start of one APK on an emulator, with the demo camera and a library visited once before.
#
#   [CARD=full] tools/cold-start.sh <apk> <none|profile|as-installed> [runs]
#
# none: nothing compiled ahead of time. profile: compiled by the profiles inside the APK, which is what
# a phone has after installing and a night on the charger. as-installed: use this for debug builds.
# Needs a build with dev switches (debug or benchmarkRelease) and ANDROID_SERIAL if several devices are
# connected. Both times count from the launch; the second includes a tap on "On camera", since Home opens
# without the photos. Deletes the app's data. Compare its numbers with each other only, never with a phone's.
set -euo pipefail

apk=$1 mode=$2 runs=${3:-12}
app=dev.rangefinder
adb=${ANDROID_HOME:?}/platform-tools/adb
switches="demo demo-paired"
visit=75
# As many photos as the real card, which takes the demo camera four minutes to list.
if [[ ${CARD:-} == full ]]; then switches+=" demo-full" visit=300; fi

# The middle of what says $1 on Home. Its place depends on the size of the screen and on what the card says.
place() {
    "$adb" shell uiautomator dump /sdcard/window.xml >/dev/null
    "$adb" shell cat /sdcard/window.xml | tr '>' '\n' | grep -F "text=\"$1\"" | head -1 |
        sed -E 's/.*bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/' | awk '{ print int(($1 + $3) / 2), int(($2 + $4) / 2) }'
}
browse() { "$adb" shell input tap $row; }
launch() { "$adb" logcat -c; "$adb" shell am start -W -n $app/.MainActivity; }

[[ $("$adb" get-serialno) == emulator-* ]] || { echo "Only for emulators: this deletes the app's data" >&2; exit 1; }
results=$(mktemp)
cleanup() { for s in $switches; do "$adb" shell setprop debug.rangefinder.$s 0; done; rm -f "$results"; }
trap cleanup EXIT
"$adb" uninstall $app >/dev/null || true
"$adb" install -g "$apk" >/dev/null
for s in $switches; do "$adb" shell setprop debug.rangefinder.$s 1; done

# The app stores the list for its next start once it has read the whole card.
launch >/dev/null
sleep $visit

case $mode in
    none) "$adb" shell cmd package compile -m verify -f $app >/dev/null ;;
    profile)
        "$adb" shell am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE \
            $app/androidx.profileinstaller.ProfileInstallReceiver >/dev/null
        "$adb" shell am force-stop $app
        "$adb" shell cmd package compile -m speed-profile -f $app >/dev/null
        ;;
    as-installed) ;;
    *) echo "Unknown mode $mode" >&2; exit 1 ;;
esac

# As Home looks right after a start: later the card about new photos moves the rows down.
"$adb" shell am force-stop $app
launch >/dev/null
sleep 3
row=$(place "On camera")
[[ -n $row ]] || { echo "No row \"On camera\" on Home" >&2; exit 1; }

for run in $(seq $((runs + 2))); do
    "$adb" shell am force-stop $app
    sleep 1.5
    first=$(launch | sed -n 's/^TotalTime: \([0-9]*\).*/\1/p')
    browse
    grid=
    for _ in $(seq 60); do
        grid=$("$adb" logcat -d -v epoch -s ActivityTaskManager:I RF:D | awk '
            /START u0.*rangefinder/ && !launched { launched = $1 }
            /grid: .* without the camera, .* have a picture/ && launched && !done { printf "%d", ($1 - launched) * 1000; done = 1 }')
        [[ -n $grid ]] && break
        sleep 0.25
    done
    [[ -n $grid && -n $first ]] || { echo "No grid within 15 s; see: adb logcat -s RF AndroidRuntime" >&2; exit 1; }
    # The first two only warm up the system.
    if ((run > 2)); then echo "$first $grid" | tee -a "$results"; fi
done
median() { cut -d' ' -f"$1" "$results" | sort -n | awk '{v[NR] = $1} END {print (v[int((NR + 1) / 2)] + v[int(NR / 2) + 1]) / 2}'; }
echo "$(basename "$apk") $mode: first frame $(median 1) ms, every picture $(median 2) ms (median of $runs)"
