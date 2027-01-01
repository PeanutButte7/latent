# Latent

Android companion app for Fujifilm cameras. Tested on the X100V only; say so wherever other cameras are mentioned.

**Read `docs/DESIGN.md` before touching UI.**

## Build

Needs JDK 17 and the Android SDK, from `ANDROID_HOME` or `sdk.dir` in `local.properties`, with `platforms;android-37.1` and `build-tools;36.0.0`.

- App: `./gradlew :app:assembleDebug`
- Protocol tests: `./gradlew :protocol:test`
- App unit tests: `./gradlew :app:testDebugUnitTest`
- Lint: `./gradlew :app:lintDebug`
- For the phone: `./gradlew :app:assembleRelease`. Minified and compiled ahead of time by its baseline
  profile. The diagnostics log is there, in Settings, but not mirrored to logcat.
- For Google Play: `./gradlew :app:bundleRelease`. See `docs/PLAY_STORE.md`.
- To measure: `./gradlew :app:assembleBenchmarkRelease`. The release build, plus the dev switches
  and the logcat mirror.

Releases are signed with the upload key from `keystore.properties` or the `LATENT_*` variables. Without one they
get the debug key and a warning; only then do they install over a debug build and keep its data.

Every build has native code for `arm64-v8a`, `armeabi-v7a` and `x86_64`, so a release runs on an emulator too.

A debug build takes about twice as long to start as a release build: never judge speed by it.
R8 breaks things only at run time, so run `EveryScreen` after changing dependencies or keep rules.

These need one emulator, chosen with `ANDROID_SERIAL` if more devices are connected. They delete the
app's data. Start the emulator with `-gpu host`: with `swiftshader_indirect` it crashes when the 3D model is drawn.

- Every screen of the minified build: `./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest
  -Pandroid.testInstrumentationRunnerArguments.class=dev.latent.baselineprofile.EveryScreen`
- Cold start, with and without the profile: the same with `StartBenchmark`, or
  `tools/cold-start.sh` for any APK, debug builds included.
- Record the baseline profile again, after larger changes to a screen:
  `./gradlew :app:generateReleaseBaselineProfile`. Commit what it writes to `app/src/release/generated`.

Dev switches, such as the demo camera: see `DevSwitches.kt`.

`compileSdk` is 37.1 because current AndroidX requires it; `targetSdk` stays 36.

## Modules

- `:protocol`: pure Kotlin/JVM, no Android types. `dev.latent.camera`
  - `Camera.kt`: the contract. Do not change it casually; everything depends on it.
  - `fake/`: in-memory camera with realistic latency, used by demo mode and tests.
- `:app`: Android app. `dev.latent`
  - `AppGraph.kt`: hand-written dependencies. In composables use `LocalAppGraph.current`;
    elsewhere `(applicationContext as LatentApp).graph`.
  - `link/`: `CameraLink` contract, `link/fake` for demo mode, `link/real` for the real camera.
    `WifiKeeper` connects Wi-Fi when the app opens and lets go of it in the background.
  - `media/`: photos on the camera, request scheduling, caches, importing, and which photos this app imported.
  - `settings/AppSettings.kt`: DataStore preferences.
  - `ui/nav`: routes and nav graph. `ui/<screen>`: one package per screen.
  - `ui/home/hero`: the 3D model of the camera, drawn with Filament. Its files come from `tools/camera-model`,
    one `assets/hero/<id>.glb` per camera. `RosterCamera` in `ui/common/CameraRoster.kt` lists the cameras and maps the paired one to a
    model; one without a file is stood in for.
  - `ui/common`: helpers shared by more than one screen. `ui/theme`: the theme.
- `:baselineprofile`: drives the installed app on an emulator to record the profile and to benchmark.

## Conventions

- User-visible strings go in `strings.xml`.
- Icons are Material Symbols vector drawables in `res/drawable`; there is no icons dependency.
- Dependency versions live in `gradle/libs.versions.toml`.
