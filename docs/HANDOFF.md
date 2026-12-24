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

## Next piece of work: performance, real and perceived

The owner's brief (2026-12-25), in their words: "go through it properly and maximize performance
both in the app and when connecting to the camera; for cases where we are absolutely bottlenecked
by the camera's connection and can't use any tricks to make it faster, create a perceived
performance increase via clever UI/UX tricks. This goes for every aspect of the app: the
viewfinder, the gallery, connecting, everything." A friend of theirs believes large gains are
available. Treat that as a prompt to look hard, not as a number to hit.

How the owner wants the work split: Opus subagents implement; the lead session plans, decides
and reviews. Use Material 3 Expressive as it ships, and the Emil Kowalski design-engineering and
gesture rules (already distilled into `docs/DESIGN.md`) only where Material has nothing.

Work from measurement. The camera's fixed costs, measured: about 6 s to bring up its access
point, about 140 ms per `GetObjectInfo`, about 1 s per 1 MB preview, one request at a time.
Everything else is ours.

Leads, not a checklist:

- **Connecting.** 7.4 s of the 16 s was Android joining the network. Check whether the
  remembered access point really skips the scan and dialog; whether the join can overlap the
  camera's start-up without hitting Android's scan throttle; whether a foreground service or
  companion-device association lets the link come up before the app is opened (connect when
  the camera is switched on). Perceived: the app should be useful during the wait: the cached
  library is browsable at once, the Bluetooth shutter works at once, and progress shows real
  steps with an honest sense of how long is left.
- **Gallery.** With 1,631 files at 140 ms each, never fetch info that is not needed for what is
  on screen. Check whether one request can return many objects' info or handles with dates;
  whether the first 64 KB of an original (EXIF with orientation, dimensions, date and an
  embedded thumbnail) is cheaper than info + thumbnail + preview; whether thumbnails can be
  fetched on the second socket or pipelined; decode cost, bitmap reuse, disk-cache hit path and
  recomposition during fling. Perceived: placeholders from a dominant colour or a tiny blurred
  thumbnail stored with the listing, a cached listing laid out before the camera answers,
  prefetch in the scroll direction, sharpening in place with no layout change.
- **Viewfinder.** Establish the real frame rate received and drawn (`[timing]` lines) and whether
  the camera offers a higher live-view size or quality (properties D173/D174 in the
  references). Check decode-to-screen latency, reuse of bitmaps, drawing straight to a surface
  rather than through recomposition. Perceived: instant press feedback, optimistic setting
  changes that reconcile with the camera, a held last frame with a capture cue instead of a
  frozen picture, the shot's thumbnail flying into the last-shot slot.
- **Capture.** Press-to-acknowledge latency, shot-to-shot time, and what the camera's device
  error after a quick second shot means.
- **Import.** Throughput per file, chunk size of partial reads, writing to MediaStore while
  reading, and whether auto-import can run without starving browsing.
- **App start.** Cold-start time, what runs on the main thread before the first frame (the
  blocking settings read), baseline profile, R8 for a release-like build.

Every change needs a before and after from the same measurement, on the real camera where the
camera is involved. Without the phone, measure what can be measured on the emulator with the
demo camera (its latencies are set to the real camera's) and say clearly which numbers are which.
