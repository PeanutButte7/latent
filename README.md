# Latent

An Android app for Fujifilm cameras: browse and import the photos on the card, shoot remotely with live view, and
geotag photos from the phone's location. Free, open source, no account, no ads, no analytics, no server.

The code was written entirely with AI, and then went through an in-depth review of every part of the app: we
measured and optimised performance, hunted down bugs, and tested as many edge cases as we could. It is still an
open source side project, so it comes with no guarantee that everything works.

It is also a little faster than Fujifilm's own XApp, timed on the same X100V:

| | Fujifilm XApp | Latent | |
|---|---|---|---|
| Open the camera's photos | 13.9 s | 10.9 s | 22% faster |
| Import 5 photos | 26.9 s | 25.2 s | 6% faster |
| Start live view | 13.7 s | 12.8 s | 6% faster |

Unofficial. Not affiliated with FUJIFILM Corporation.

![Home, the photos on the camera, one photo, and the remote control](docs/screenshots/overview.png)

## Status

Developed against one camera, an X100V (firmware 3.01), on a Pixel 7 Pro. Other Fujifilm bodies with Bluetooth
speak the same protocol and may work; nobody has tried. If something does not work, please open an issue with
the diagnostics log (Settings, Share diagnostics log).

Proven on the real camera: pairing, time sync, geotag writes, the handover to Wi-Fi, the gallery, the viewer,
live view and capture. Written but only ever run against the built-in demo camera: a good part of the rest,
including everything from the release pass. [docs/HANDOFF.md](docs/HANDOFF.md) keeps the exact list.

Needs Android 12 or later.

## Try it without a camera

Install a build, and on the first page choose "Try with a demo camera". It simulates an X100V with 240 photos,
live view and the camera's latencies. Turn it off again in Settings.

## Build

JDK 17 and the Android SDK (`ANDROID_HOME`, or `sdk.dir` in `local.properties`) with `platforms;android-37.1` and
`build-tools;36.0.0`.

```bash
./gradlew :app:assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease      # minified; signed with the debug key unless you add keystore.properties
./gradlew :protocol:test :app:testDebugUnitTest :app:lintDebug
```

A debug build starts about twice as slowly as a release build. Do not judge speed by it.

## Layout

- `protocol/`: pure Kotlin, no Android. The camera contract (`Camera.kt`), Fujifilm's PTP over IP (`fuji/`), and a
  fake camera with realistic latency (`fake/`) that the demo mode and the tests run on.
- `app/`: the Android app, Compose and Material 3. `link/` is Bluetooth, Wi-Fi and geotagging, `media/` is
  listing, caching and importing, `ui/` has one package per screen.
- `baselineprofile/`: drives the installed app on an emulator to record the baseline profile and to check
  every screen of the minified build.
- `tools/camera-model/`: the Blender scripts that generate the 3D cameras on Home.

[CLAUDE.md](CLAUDE.md) has the commands and conventions in full, and [docs/DESIGN.md](docs/DESIGN.md) the rules for the
interface. Read that one before changing UI.

## Contributing

The most useful thing is a report from a camera that is not an X100V. Guesses about the camera that were never
checked are marked `// UNVERIFIED:` in the code, each with the log line that would settle it; confirming or
refuting one is a good first patch. CI runs the tests and lint on every pull request.

## Privacy

Your location goes to your own camera over Bluetooth, only while geotagging is on. Nothing else leaves the phone.
[PRIVACY.md](PRIVACY.md) is the whole policy.

## Credits and licence

MIT, see [LICENSE](LICENSE). Fujifilm does not document the protocol; what Latent knows comes from
[libfuji](https://github.com/petabyt/libfuji), [furble](https://github.com/gkoh/furble),
[fuji-cam-wifi-tool](https://github.com/hkr/fuji-cam-wifi-tool), [libgphoto2](https://github.com/gphoto/libgphoto2)
and [Fudge](https://github.com/petabyt/fudge). [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) says what came from where.
