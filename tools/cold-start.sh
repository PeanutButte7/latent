#!/usr/bin/env bash
# Median cold start of one APK on an emulator, with the demo camera and a library visited once before.
#
#   [CARD=full] tools/cold-start.sh <apk> <none|profile|as-installed> [runs]
#
# none: nothing compiled ahead of time. profile: compiled by the profiles inside the APK, which is what
# a phone has after installing and a night on the charger. as-installed: use this for debug builds.
# Needs a build with dev switches (debug or benchmarkRelease) and ANDROID_SERIAL if several devices are
# connected. Counts from the launch to the first frame of Home; the photos only follow once the camera is
# connected. Deletes the app's data. Compare its numbers with each other only, never with a phone's.
set -euo pipefail

apk=$1 mode=$2 runs=${3:-12}
app=io.github.peanutbutte7.latent
adb=${ANDROID_HOME:?}/platform-tools/adb
switches="demo demo-paired"
visit=75
# As many photos as the real card, which takes the demo camera four minutes to list.
if [[ ${CARD:-} == full ]]; then switches+=" demo-full" visit=300; fi

launch() { "$adb" shell am start -W -n $app/dev.latent.MainActivity; }

[[ $("$adb" get-serialno) == emulator-* ]] || { echo "Only for emulators: this deletes the app's data" >&2; exit 1; }
results=$(mktemp)
cleanup() { for s in $switches; do "$adb" shell setprop debug.latent.$s 0; done; rm -f "$results"; }
trap cleanup EXIT
"$adb" uninstall $app >/dev/null || true
"$adb" install -g "$apk" >/dev/null
for s in $switches; do "$adb" shell setprop debug.latent.$s 1; done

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

for run in $(seq $((runs + 2))); do
    "$adb" shell am force-stop $app
    sleep 1.5
    first=$(launch | sed -n 's/^TotalTime: \([0-9]*\).*/\1/p')
    [[ -n $first ]] || { echo "Did not start; see: adb logcat -s RF AndroidRuntime" >&2; exit 1; }
    # The first two only warm up the system.
    if ((run > 2)); then echo "$first" | tee -a "$results"; fi
done
median() { sort -n "$results" | awk '{v[NR] = $1} END {print (v[int((NR + 1) / 2)] + v[int(NR / 2) + 1]) / 2}'; }
echo "$(basename "$apk") $mode: first frame $(median) ms (median of $runs)"
