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

- Digital teleconverter while remote: still not offered. No reference names a shooting property for
  it (it only appears as a RAW-conversion field, D185). The nearest candidates, D16F (crop mode) and
  D01B (zoom), are read and logged once per connection as `live view offer:` lines; compare them with
  the teleconverter off and on.
- The self-timer countdown on the phone cannot be cancelled: no reference shows how.
- Imports still pause while Remote is open, because the camera cannot browse and shoot at once. The
  pause is now said in the status row, the notification and on the Remote screen, ends by itself when
  Remote is left, and the interrupted file carries on where it stopped.
- If the camera has forgotten the phone, the app shows a general error and then looks for the camera
  for ever. The fix is to pair again, which means forgetting the camera: a product decision.
- The 3D camera on Home (see below) has never been seen on a phone, only on an emulator. Its engine
  takes about a second for the first frame; coming back to Home a picture of the model stands in, a
  cold start shows the model fading in instead. A first failed connect makes it shake once: unit
  tested, never seen. Shots remaining, live battery over Wi-Fi, the aperture ring and photos taken
  while disconnected are not on the model, because Home does not know them.
- Every `// UNVERIFIED:` comment in `protocol/…/fuji` and `app/…/link/real` marks a guess about the
  camera that has not been checked. The work of 2026-12-25 added more; each says which log line
  settles it.

## Redesign of 2026-12-26: dark, and one Home page

The app is always dark, and Home is one scrolling page (status, model, buttons, a card, a row)
instead of three destinations in a navigation bar. The photos open full screen from the row. `docs/DESIGN.md`
has the rules. Compiled, unit tested and linted; the model was looked at in Filament's desktop viewer only.
Not done:

- Nobody has seen the app itself in its new look, neither on an emulator nor on a phone.
- `tools/cold-start.sh` no longer measures the grid, which needs a connection now; "grid drawn" in the tables below
  has no successor.
- The baseline profile was recorded with the old Home. The drivers in `:baselineprofile`, `tools/cold-start.sh` and
  `tools/hero-shots.sh` follow the new one, but have not been run. Run `EveryScreen`, then record the profile again.
- The tables below and the pictures in `docs/screenshots/hero` are from before.

## Geotagging and connection rules of 2026-12-26

Unit tested, compiled and linted. **Never run**, neither on an emulator nor on a phone. `docs/DESIGN.md` has the rules.

The phone used to look for its location every 30 s, satellites included, for as long as the camera was connected.
Now it looks only when the camera asks: first what it knows, then Wi-Fi and cell towers, and the satellites only if
those are worse than 30 m (`GeotagFixes`). `GeotagWatchdog` decides about the warning, `GeotagWarnings` shows it.

### With the phone and the camera

All lines have the tag `geo` in the diagnostics log. None contains a location.

| Do | Look for |
|---|---|
| Walk for 20 minutes with the camera on and the phone in a pocket, taking photos | `Location sent, … s old, within … m`: how often the camera asks, and whether locations are under a minute and 30 m. Then check the photos themselves |
| The same, in town and in the open | `Looked with Wi-Fi and cell towers/satellites for … ms`: how often it needs the satellites, and for how long |
| Leave both on a table for 20 minutes | `Looked with …` about every 3 minutes, not more. `The phone is moving` when you pick it up |
| Leave the screen off for an hour | `No request from the camera` means it does not ask by itself, and the app offers a location unasked. That timer stands still while the phone sleeps |
| Switch location off for a minute, with the warning on | `State: Waiting(reason=LocationOff…`, after 15 s `Warning: LocationOff`, and `Warning taken back` once it is on again |
| Take the phone to a cellar, with the warning on | A warning about 7 minutes after the last good location: that one is sent for 5 minutes, then come 2 of patience |
| Switch the camera off, or connect over Wi-Fi | No warning |
| Restart the phone, do not open the app, switch the camera on | `Started by …BOOT_COMPLETED`, `Service started, WithLocation`, `Location sent` |
| Turn "Show a notification while geotagging" off, then use "Hide it completely" | What Android shows after each. Locations must still be sent |
| Battery | Settings, Battery, Latent after a day; or `adb shell dumpsys location` for its use of `gps` |

Not solved: a link that drops cannot be told apart from a camera that was switched off, so nothing warns about it. If
the user stops the app in Android's settings, or the phone's maker does, it cannot restart itself nor warn.

To see the states without a camera: the `demo-geotag-fails` switch, see `DevSwitches.kt`.

### To look at on an emulator

- Home in each state, for calm changes: the `demo-away` switch, Cancel, Connect, Disconnect.
- Remote while connecting: only the message, its button and the shutter, then the controls fade in without moving.
- TalkBack on Home: status, buttons, model, card, row, with one announcement per change.

## Removed on purpose, 2026-12-26: photos already on the phone, and new photos

Gone are the "On this phone" row and list, recognising photos that other apps had brought (with the photo permissions it
needed), the card and the counts for new photos, and importing new photos automatically. Recognising them was not
reliable, the core of the app does not need it, and the permissions would have needed Google Play's approval.
It is in the git history at `ceb1df8` if it is wanted again.

What stays, and how it works now:

- The app asks for no storage or media permission. From Android 12, its `minSdk`, it may write to MediaStore and read back what it
  saved itself without any.
- "Imported" in the grid and the viewer needs two things: a line in `files/imports.txt`, and the photo with that id still in
  `DCIM/Latent` (`ImportedIndex`). Files are matched by name and capture time, because the camera only tells a file's size
  after sending it. After the app is reinstalled the record is gone, and its old photos count as not imported.
- While the card is read for the first time, which takes minutes, Home and `On camera` say "Reading the memory card". That
  reading stays: an import looks its file up in it.

Unit tested, compiled and linted, **not seen on an emulator or a phone**. To look at: Home connected and not, now that less is
below the model; importing one photo and a selection, and their mark afterwards, also after a restart; Share and Open in Photos on
Android 12 and on a current one, without any photo permission. The baseline profile still names some of the removed code, which does no harm;
record it again with the next one.

## The camera while pairing, 2026-12-26

The intro and all steps of pairing show the model from Home, with a pose for each step (`SetupStage`); `docs/DESIGN.md` has the
table. `SetupHero` is the one model behind the pages, `HeroView` what Home and pairing share. Unit tested (poses, framing and
shadow in every pose and in between, following the page), compiled and linted, and the poses were looked at in Filament's desktop viewer.
**Never run**, neither on an emulator nor on a phone. To look at, best with the `demo` switch and no camera paired:

- The first page: text and button at once, the model about a second later, nothing moves. Then each step forward and back.
- "Open library": the model should stay exactly where it is while Home fades in around it, stand still for about as long as an engine
  needs to stop and another to start, and then move on by itself. If it jumps up or down, `homeHeroTop()` is wrong. Somebody
  who presses the button before the camera has arrived in its last pose gets the model fading in instead, on purpose.
- The log has one `hero: model loaded` for pairing and one for Home, and never two engines at the same time.
- Settings, forget the camera: back to the intro, with its model.
- Scrolled pages (steps for pairing mode, a small phone, font size 200%): the model scrolls along and disappears behind the top bar.
- `debug.latent.no-hero`: the pages as they were before.
- `EveryScreen` taps the same texts as before. The baseline profile does not know the new code yet.

## One model per camera, 2026-12-26

The app loads `hero/<id>.glb` through a roster (`RosterCamera`), of which the X100V and the X100VI have a file. The paired camera chooses the
model, with a stand-in from its family, and the intro shows all there are, in a row (next section). `docs/DESIGN.md` has the rules,
`tools/camera-model/README.md` what a file needs. Unit tested, compiled and linted. The row was run on an emulator on 2026-12-26 with ten
files (two real, eight copies of the X100V): it moved by itself, followed a drag and two flicks, loaded each file in 50 to 90 ms with
pieces of at most 9 ms, drew at most 4 models at about 4 ms a frame on its thread, and did not crash. Not looked at on a phone.

- With one file alone: intro, pairing and Home exactly as before, but for the words of the intro. No row.
- `debug.latent.demo-model` gives the demo camera another name: `X-T5`, `X-T30 II`, `GFX100S`. The hood is gone from Settings then.
- "Open library" for a camera that is not the X100V: Home has to take over with the same model.

## The row of cameras in the intro, 2026-12-26

Replaces the change every six seconds and the name below it. `docs/DESIGN.md` has the rules. `RowPhysics` is how it moves, `RowLayout` its shape, `RowCast`
who stands in it and what is loaded, `HeroRow` puts them together, and `HeroRenderer` draws a `HeroRowFrame`. Unit tested: the physics, the shape, the loading
with ten cameras over two minutes against a made-up renderer. The shape and the haze were looked at in Filament's desktop viewer with copies of the X100V.
**Never run in the app**, neither on an emulator nor on a phone. To try it with one file, copy `x100v.glb` to the other ids of the roster (**not to be committed**). To look at:

- Ten copies: no camera pops up or is missing, by itself and in the hardest flick. The neighbours' darkest parts and their shadows must melt into the page: if they are
  lighter or bluish, `HAZE_COLOR` is off. That it becomes the page's colour is measured for the desktop viewer only.
- The log: `hero: xt5 loaded ahead in … ms; longest piece … ms; load …, … models there` (never more than 6), and about every ten seconds
  `hero: at rest after … frames …, … us each on its thread, … at worst, up to … models` (3 or 4 on a phone).
- Leave it for ten laps and compare `dumpsys meminfo`: it must not grow.
- "Get started" at rest, in the middle of a move, in a spin and with a finger on it; back at once and later; turning the phone.
- Two copies, and "remove animations".
- An upright drag that starts on the cameras scrolls the page, also on a row that was just caught.

If it feels wrong: `HeroRow.STAY` is the rest, `RowPhysics.PUSH` and `PUSHED_HOLD` the move by itself, `FRICTION` how far a flick goes, `HOLD` and `DAMPING` the stop after it,
`RowLayout.STEP`, `BACK` and `TURN` the shape, and `HeroRenderer`'s `HAZE` how much the sides fade.

## The X100V measured, 2026-12-26

The model of the X100V was made again from measurements (`tools/camera-model/bodies/_x100.py`), and the generator split into
bodies and a kit, so that `build_camera.py <id>` can make others. `tools/camera-model/README.md` has the sources, what is
uncertain, and how to add a body. Looked at in Filament's viewer in every stage, **not yet in the app**. What changed for the app:

- `DialMarks.kt`: both dials have 22 stops as the real ones, there is no 180x mark, and plus is to the right.
- The lamp at the front is the real one next to the flash, no longer one next to the viewfinder. A test keeps it in sight.
- A third hood, `LensHood.Vented`: Fujifilm's LH-X100. What Settings called that before is a SmallRig, and is now named so. What was
  chosen stays chosen.
- `HeroFraming` knows the new footprint of the shadow.

## The X100VI, 2026-12-26

`x100vi.glb` is the second body. It is built by the X100V's code (`bodies/_x100.py`), told where the two differ. Lens, leather, lettering,
bottom, focus selector and the LH-X100 were improved for both. The dials have the same marks and stops, so `DialMarks.kt` holds
for both. The unit tests know its size. Looked at in Filament's viewer in every stage, **not yet in the app**: see that the intro really
changes between two cameras that look so much alike without it seeming a mistake.

## The X-T5, 2026-12-26

`xt5.glb` is the third body and the first with a finder in the middle and an interchangeable lens, the XF18-55mm. What the X-T4, X-T3, X-T30 and X-S10
need as well is in `kit/ilc.py` and `kit/lenses.py`. With the lens it is more than twice as deep as an X100V, and the shared shadow stretched to that looked wrong: the file has its
own, `ground_shadow`, which `HeroRenderer` shows instead, and `HeroFraming` knows of (`HeroModel.hasOwnShadow`). Its dials stand still.
Looked at in Filament's viewer in every stage, **not yet in the app**.

## The X-T4, 2026-12-27

`xt4.glb`, made from the X-T5's kit with every measure taken again from Fujifilm's pictures of all six sides; the same XF18-55mm is on it. Its dials stand still, and it brings
its own shadow. The monitor is closed: it does not swing out. The unit tests know its size. Looked at in Filament's viewer in every stage, **not yet in the app**.

## The X-T3, 2026-12-27

`xt3.glb`, in silver with the same XF18-55mm, measured afresh. No square-on pictures of its sides and bottom were found, so depths are good to about 0.5 mm, the bottom to 1 mm. Its dials
stand still, its monitor is fixed, and it brings its own shadow. Its front lamp sits lower than the X-T4's: when connected, the lens covers its lower half on Home.
Not tried on a phone or an emulator, only in Filament's desktop viewer.

## The X-T30, 2026-12-27

`xt30.glb`, in silver with the XC15-45mm (`xc15_45` in `kit/lenses.py`, ready for the X-S10 and others). All six sides were measured from square-on pictures, two of them only of the X-T30 II. Its dials
stand still, monitor and flash are closed, and it brings its own shadow. The lens is short, so the front lamp is in full sight on Home when found and connected; while connecting the housing of the finder
covers a third of it. The roster shows the X-T30 II and III with this model too. The unit tests know its size. Looked at in Filament's viewer in every stage, **not yet in the app**.

## The X-S10, 2026-12-27

`xs10.glb`, the first black body, with the XF18-55mm. Measured from Fujifilm's square-on pictures of all six sides. Its dials stand still, monitor and flash are closed, and it brings its own shadow. The front
lamp is where it really is: in full sight on Home while connecting and when found, and when connected the lens covers its lower half. Its paint is a shade lighter than the real one, to be seen on black. The unit
tests know its size. Looked at in Filament's viewer in every stage, **not yet in the app**.

## The X-E4, 2026-12-27

`xe4.glb`, silver, with the XF27mm F2.8 R WR of its kit. Measured from Fujifilm's square-on pictures of five sides. Its dials stand still, the monitor is closed, and it brings its own shadow. The front lamp
is in full sight on Home while connecting, when found and when connected. The lens is as in Fujifilm's pictures, with its inner barrel out, as when the camera is on. The roster shows the X-E5, X-M5, X-Pro3
and GFX 50R with this model too. The unit tests know its size. Looked at in Filament's viewer in every stage, **not yet in the app**.

## The GFX100S and the GFX50S II, 2026-12-27

`gfx100s.glb`, with the GF80mm F1.7, and `gfx50s2.glb`, with the GF35-70mm of its kit drawn in: one casing, in `bodies/_gfx.py`, which differs in the badge, the display on top and the lens. Measured from Fujifilm's
square-on pictures; the bottom only from one of the GFX50S II. Their dial stands still, the monitor is closed, and they bring their own shadow. The front lamp is in full sight on Home while connecting, when found and
when connected. The roster shows every other GFX with a finder on top with one of these. The unit tests know their sizes. Looked at in Filament's viewer in every stage, **not yet in the app**.

Bodies made so far: X100V, X100VI, X-T5, X-T4, X-T3, X-T30, X-S10, X-E4, GFX100S, GFX50S II. None in the roster is without a file.

Each model adds 2 to 3 MB to the APK. That wants a decision at about ten cameras: smaller pictures, compressed shapes, or
models that are fetched when needed.

## Release pass of 2027-01-01

The app was renamed to Latent and made ready for GitHub and Google Play (`docs/PLAY_STORE.md`). Everything here passes unit tests
and lint where there are any for it. **Never run on a phone or a real camera:**

With the camera:

- Pairing waits for a bonding that the camera itself has started, instead of failing. Pair anew and see that it works the first time.
- A camera that advertises no name is called what it says over Bluetooth, and no longer by its address.
- Forgetting the camera also clears the address of its access point and its connect times. The next connect may bring up Android's
  dialog again, and its progress has no end in sight the first time.
- The log hides names, addresses and the network's name. Share it after pairing and connecting, and search it for the serial number.
- A link that drops while the session is being closed no longer ends the app: switch the camera off in Remote, or while leaving it.
- One file the camera cannot describe no longer hides the others, and a file listed twice appears once.
- A movie whose start is interrupted can still be stopped: press record and leave Remote at once.
- After a photo the last frame stays dimmed until the next one comes, however long that takes: try an exposure of 15 s.
- Remote's settings cannot be changed before the camera has listed them, and Photo / Video not during a press of the shutter.
- A camera without remote control is offered no Remote on Home, and the Remote screen says so. That needs such a camera; the X100V is none.
- Files are saved under another name if theirs is taken: import a photo, reinstall the app, import it again. It should be
  `DSCF0001 (1).JPG`, and marked as imported.
- RAW files, movies and HEIF: those the camera refuses, and those of an unknown type, say that their type cannot be imported.

On a phone:

- Importing runs as a foreground service of the type `connectedDevice`, no longer `dataSync`. Import many photos, leave the app and
  switch the screen off: the notification must stay until the last one. `adb shell dumpsys activity services` shows the type.
- Geotagging explains itself before Android's first question about the location. Turn it on after a fresh install, with the
  location allowed already, and declining at each step.
- "Try with a demo camera" on the first page restarts the app on Home with the demo camera, also in a release build. Turn it off in Settings,
  and after forgetting the demo camera on the first page.
- The rows for the privacy policy and the source code in Settings. They lead nowhere until the repository is public.
- The screen may go off while Remote shows nothing live and is not connecting: leave it open with the camera off.
- On a narrow phone, or with large text, Remote's top bar leaves out what does not fit, and its messages scroll.
- The selection in the grid survives turning the phone; what could not be imported yet stays selected.
- The viewer closes after a swipe and with the back gesture, also right after opening, and comes back after Android has ended the app
  (`adb shell am kill io.github.peanutbutte7.latent` in the background).
- A photo never seen before is assumed to be landscape and no longer portrait. Scroll through a card with many portrait ones in 1 and 2 columns.
- An empty card says so, with no empty page before it.
- No model, and no crash, where Filament cannot run: with OpenGL ES 2 only, with no native library for the phone, and after two
  crashes in native code since the app was installed. Turn the phone and leave Home often, for its surface is now freed by one thread.
- With the phone's storage full, settings stay as they were, and the log says that it cannot be shared.
- On a phone without one of Android's settings pages, its button opens another page or does nothing.

The build:

- The code for 32-bit phones and for emulators is new in release builds. No 32-bit phone has run it.
- Signing with an upload key, and the bundle for Google Play.
- The baseline profile was renamed with the packages and not recorded again. Run `EveryScreen`, then record it.

## Tooling

- A debug-only switch forces the demo camera on an emulator:
  `adb shell run-as io.github.peanutbutte7.latent touch files/demo`. The `benchmarkRelease` build takes
  `adb shell setprop debug.latent.demo 1` instead; `DevSwitches.kt` lists the others.
- Emulators need 4 to 5 GB of memory each. Run one. Start it with `-gpu host`: with
  `-gpu swiftshader_indirect` the emulator itself crashes as soon as the 3D model is drawn.
- `tools/hero-shots.sh` takes the pictures in `docs/screenshots/hero/app-*.png`. Its "nearby" step
  did not work when it was last run (the cancel was followed by a new connect), so that picture is missing.
- Latent is under the MIT licence. Protocol knowledge comes from libfuji and furble (MIT), fuji-cam-wifi-tool (Unlicense),
  libgphoto2 (LGPL-2.1) and the Fudge app (GPL-3.0). `THIRD_PARTY_NOTICES.md` says what came from where. Take no code from the
  last two.

## Performance work of 2026-12-25

The owner's brief, in their words: "go through it properly and maximize performance both in the app
and when connecting to the camera; for cases where we are absolutely bottlenecked by the camera's
connection and can't use any tricks to make it faster, create a perceived performance increase via
clever UI/UX tricks. This goes for every aspect of the app: the viewfinder, the gallery, connecting,
everything."

Done without the camera or the phone. **Every number below is from an x86 emulator with software
rendering and the demo camera** (whose latencies are set to the real camera's). They are good for
before/after only. Nothing here has run on the real camera.

| What | Before | After |
|---|---|---|
| Grid, first visit, 3 columns: every cell at least in its photo's colour | 19.5 s | 2.8 s |
| Grid, first visit, 3 columns: every cell has its picture | 19.5 s, 37 requests | 16.9 s, 34 requests (3.0 s if the camera's file info tells orientation, see below) |
| Grid, first visit, 2 columns / 1 column: colour | 10.9 s / 3.6 s | 0.8 s / 0.2 s |
| Grid fling, 3 columns, cached | 1 % janky | 1 % janky (no change; nothing of ours was slow) |
| Shutter press to feedback on screen | 40 to 50 ms | 7 to 12 ms |
| Photos from 6 rapid presses | 3 | 4 |
| Viewfinder decode / main thread per frame | 1 to 3 ms / 1.7 ms | unchanged: already cheap, only measured better now |
| Connecting, what is shown | an endless bar for 16 s | a bar that fills from the times of the last five connects |
| Import, 20 MB file at 2 MB/s | 11.05 s | 10.05 s (the camera no longer idles about 1 s between files) |
| Import after one interruption by browsing | starts the file again (13 to 19 s) | carries on (10.5 s) |
| Leaving Remote until the import moves again | 1.4 to 1.5 s, file starts again | 0.56 s, file carries on |
| Cold start, debug build: first frame / grid drawn | 1.91 s / 2.41 s | 1.37 s / 1.53 s |
| Cold start, minified build: first frame / grid drawn | 0.79 s / 0.83 s | 0.74 s / 0.78 s |
| Minified build with the baseline profile | | 0.74 s / 0.87 s: no gain on the emulator; measure on the phone |
| APK | 41 MB (debug only) | 4.7 MB (`release`, R8), then 12.5 MB with the 3D model (6.7 MB of it Filament's native code) |

The model's own cost, measured later the same day with `-gpu host` (so compare these only with each
other), same APK with and without `debug.latent.no-hero`:

| What | Without the model | With it |
|---|---|---|
| Cold start, minified: first frame / grid drawn (median of 10) | 214 ms / 240 ms | 210 ms / 236 ms |
| Grid fling, 3 columns, 10 flings | 1.9 % janky, 90th percentile 17 ms | 1.3 % janky, 17 ms |
| Memory (PSS) on Home, connected | 72 MB | 141 MB |
| Model visible after Home is composed | | about 1.0 s at a cold start; at once when coming back (stand-in picture), was 1.5 s |

`EveryScreen` passes on the minified build with the model, and the baseline profile was recorded
again afterwards.

What changed, by area:

- **Gallery.** Each photo's average colour is stored with its shape and shown until the picture
  comes. Off-screen cells no longer compete with visible ones; requests that nothing on screen needed
  are gone; the grid loads two viewports ahead in the scroll direction and the viewer two photos
  ahead. Cycling the density 3 → 2 → 1 → 3 now comes back to the same place. Orientation is taken
  from the file info once a preview has proved that the camera fills it in.
- **Remote.** The shutter dims in the frame after the touch; one press during a photo is kept and
  taken next; a photo refused right after another is tried once more; the self-timer counts down on
  screen; Remote opens laid out with the last known values; the new photo flies to the last-shot
  button.
- **Connecting.** Progress from history (`ConnectProgress`). The remembered access point is no longer
  marked proven too early nor forgotten after one miss. "Turn on Wi-Fi" when the phone's Wi-Fi is
  off, before the camera is asked. If the camera reports its access point gone while joining, it is
  asked again once (after three seconds' grace).
- **Imports.** The phone prepares the next file and publishes the last while the camera sends; a
  download gives way after the 1 MB piece under way and carries on from that offset, checked against
  the file's size and first 64 KB; background previews no longer slip in between two files.
- **App start and build.** Less on the main thread before the first frame; no flash of the connect
  page before the cached library; a `release` build type with R8; a
  `benchmarkRelease` build that keeps the demo switches; a `:baselineprofile` module with a
  generated profile. See `CLAUDE.md` for the tasks, `tools/cold-start.sh` for the measurement.

- **The camera on Home.** A 3D model of the X100V (made by `tools/camera-model`, drawn with
  Filament, `ui/home/hero`) that follows the link and can be turned, pinched and tapped.
  `docs/DESIGN.md` has the rules.

Looked at and not done, with reasons:

- Joining the camera's Wi-Fi while its access point is still starting: only a gain if the access
  point is visible 2 to 3 s before the camera says so, which nobody has measured, and a wrong guess
  costs Android's 10 s rescan wait.
- Connecting before the app is opened (companion-device presence): bringing Wi-Fi up unasked would
  take the camera away from shooting. Only the Bluetooth connect time could be saved; read
  `bluetooth: connected after` first.
- Hardware bitmaps in the grid: worse on the emulator (5 % janky against 2 %). Try on the phone.
- Pipelining info and thumbnail, many infos in one request, reading the first 64 KB of an original
  for orientation, larger read pieces than 1 MB: all need the camera to try.

### With the camera: what to read in the log

Besides the list under "Next session with the phone plugged in":

| Question | Log line |
|---|---|
| Does the X100V say the orientation in its file info? (decides 17 s or 3 s for a first screen) | `Orientation in the file info is proven/wrong`, after browsing past a portrait photo |
| How long a screen of the grid really takes | `[timing] grid:` |
| Is the join by address quick (about 3 s)? | `network: requested by address`, then `network: available` |
| Where the join's time goes | `adb shell cmd wifi set-verbose-logging enabled`, then `logcat -s WifiNetworkFactory WifiClientModeImpl DhcpClient` |
| Is the access point visible before the camera says so? | `cmd wifi start-scan` / `list-scan-results` during a connect |
| Protocol setup | `set up: client state … preparing the gallery …` |
| Larger or faster live view on offer? | `live view offer:` |
| What the error after a quick second shot means | `capture: refused, …` and the lines after it |
| Does the camera count down for a phone-triggered timer shot? | `capture: … done after` |
| Does the camera carry on a download at an offset? | `carrying on at … same beginning`, or `The camera did not carry on with …` |
| Real import rate and our share of it | `[timing] import …` and `download …` |
| Cold start on the phone | `start: first frame`, `start: a picture in every cell` |
| How long the 3D model takes on the phone | `hero: model loaded after`, `hero: first frame after`; `hero: no model:` if the engine fails |
| Does the model's shutter dial show what the camera chose when its dial is at A? | `[hero] dials: shutter …`, after opening Remote once |

If later joins stay slow, check first that the location permission is granted and location is on:
without them Android hides the access point's address and nothing is remembered.
