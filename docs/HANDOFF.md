# Handoff: state on 2026-12-25

Read `CLAUDE.md` and `docs/DESIGN.md` first. This note says what is proven, what is not, and
what to do next.

## Proven on the real camera

X100V firmware 3.01, Pixel 7 Pro, Android 17, with the build of 2026-12-24:

- Bluetooth pairing (legacy flow), time sync, geotag writes.
- Wi-Fi handover: the camera indicates `0x8001` on the wifi-status characteristic about 6 s after
  the trigger; the "wifi-allowed" characteristic reads 00 throughout and means nothing.
- The Wi-Fi session uses the XApp flow (client state 22). The phone got 192.168.152.2/16.
- Gallery listing (1,631 files), thumbnails (about 40 KB), previews (about 1 MB, about 1 s),
  the viewer, remote entry (1.4 s to first frame), live view, one capture.
- `GetObjectInfo` costs about 140 ms per file.
- Connect took 16.1 s: 1.4 s before the trigger, 5.7 s for the camera's access point, 7.4 s for
  Android to join, 1.5 s of protocol setup.

## Written since then, never run on the real camera

Everything below passes unit tests and was checked on an emulator with the demo camera only.

- Capture no longer waits up to 8 s for an event; failed shots are reported; the last-shot
  thumbnail is fetched when the camera announces the preview.
- Auto-connect on launch, one automatic reconnect, 60 s background release, faster Bluetooth
  reconnect, remembered access point for later joins.
- Recovery when the camera is left in Wi-Fi mode and stops answering over Bluetooth.
- Grid: whole photos in 1 and 2 columns, square crops in 3; never-sideways orientation handling;
  visible thumbnails first.
- Remote: viewfinder rotation with Auto as the default; shutter speed and aperture read-only if
  the camera answers for them.
- Diagnostics: location, pairing token and Wi-Fi password are no longer logged; `[timing]` lines.

## Next session with the phone plugged in

Debug builds mirror the diagnostics trace to logcat under tag `RF`
(`adb logcat -v time -s RF:D AndroidRuntime:E`).

1. Install and run one full pass: connect, grid at each density, viewer, remote, five shots.
   Fill in the real "after" timings from the `[timing]` lines.
2. Settle camera orientation: in Remote on Auto, hold the camera level, turned left, level,
   turned right, 5 s each, and take one photo in each position. Look for
   `orientation candidate …` lines that change with each turn. Today Auto falls back to the
   orientation of the last photo, so it lags by one shot.
3. Check what the real thumbnails carry: the first `[media]` lines after connecting give pixel
   size and EXIF orientation. If they carry none, never-seen vertical photos wait for their
   preview; reading the first 64 KB of the original would be faster.
4. Check whether live view really updates only every ~2 s (compare `live view received` with
   `live view drawn`).
5. Do not force-stop the app in the middle of a Wi-Fi handover without power-cycling the camera
   afterwards, until the Wi-Fi-mode recovery is proven.

## Known gaps

- Digital teleconverter while remote is not attempted.
- No self-timer countdown on the phone.
- Imports pause while the Remote screen is open.
- Cycling grid density 3 → 2 → 1 → 3 far down the list can land about a row off.
- Every `// UNVERIFIED:` comment in `protocol/…/fuji` and `app/…/link/real` marks a guess
  about the camera that has not been checked.

## Tooling

- A debug-only switch forces the demo camera on an emulator:
  `adb shell run-as dev.rangefinder touch files/demo`.
- Protocol knowledge comes from Fudge/libfuji (GPL-3.0), furble and fuji-cam-wifi-tool. Keep the
  repository private.
