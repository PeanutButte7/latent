# Rangefinder

Personal Android companion app for the Fujifilm X100V. One user, never published.

**Read `docs/DESIGN.md` before touching UI.**

## Build

Needs JDK 17 and `ANDROID_HOME=/opt/homebrew/share/android-commandlinetools`
(or `sdk.dir` in `local.properties`) with `platforms;android-37.1` and `build-tools;36.0.0`.

- App: `./gradlew :app:assembleDebug`
- Protocol tests: `./gradlew :protocol:test`
- App unit tests: `./gradlew :app:testDebugUnitTest`
- Lint: `./gradlew :app:lintDebug`

`compileSdk` is 37.1 because current AndroidX requires it; `targetSdk` stays 36.

## Modules

- `:protocol`: pure Kotlin/JVM, no Android types. `dev.rangefinder.camera`
  - `Camera.kt`: the contract. Do not change it casually; everything depends on it.
  - `fake/`: in-memory camera with realistic latency, used by demo mode and tests.
- `:app`: Android app. `dev.rangefinder`
  - `AppGraph.kt`: hand-written dependencies. In composables use `LocalAppGraph.current`;
    elsewhere `(applicationContext as RangefinderApp).graph`.
  - `link/`: `CameraLink` contract, `link/fake` for demo mode, `link/real` for the real camera.
    `WifiKeeper` connects Wi-Fi when the app opens and lets go of it in the background.
  - `media/`: photos on the camera and on the phone, request scheduling, caches, importing.
  - `settings/AppSettings.kt`: DataStore preferences.
  - `ui/nav`: routes and nav graph. `ui/<screen>`: one package per screen.
  - `ui/common`: helpers shared by more than one screen. `ui/theme`: the theme.

## Conventions

- User-visible strings go in `strings.xml`.
- Icons are Material Symbols vector drawables in `res/drawable`; there is no icons dependency.
- Dependency versions live in `gradle/libs.versions.toml`.
