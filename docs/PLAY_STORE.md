# Publishing on Google Play

For the owner, in the order of the work. Play Console moves and renames its pages: if it asks something else than what is
here, go by what the code does. Checked against Google's help pages on 2027-01-01.

## 1. Before the first upload

- [ ] Make the repository public. It is renamed to `latent` and the work is on `main`; the privacy policy and the
      listing link to it, and they answer 404 until it is public.
- [ ] Open <https://github.com/PeanutButte7/latent/blob/main/PRIVACY.md> in a private window: it must load without an account.
- [x] The app links to its privacy policy from inside, in Settings under About. Google requires that, besides the link in the listing.
- [x] The app is usable without a camera, for Google's reviewers. See "App access" below.
- [ ] Try the release build on a phone with the camera.

## 2. The upload key

```bash
keytool -genkeypair -v -keystore ~/latent-upload.jks -alias upload -keyalg RSA -keysize 4096 -validity 10000
```

It asks for a password and a name; the name is visible in the certificate, and "Latent" will do. Then write
`keystore.properties` at the root of the repository. Git ignores it.

```properties
storeFile=/home/you/latent-upload.jks
storePassword=the password
keyAlias=upload
keyPassword=the same password
```

Give the full path: `~` is not understood. A backslash in the password must be doubled. Keep a copy of the key and the
password somewhere else than on this machine. On a build server, set `LATENT_STORE_FILE`, `LATENT_STORE_PASSWORD`,
`LATENT_KEY_ALIAS` and `LATENT_KEY_PASSWORD` instead.

```bash
./gradlew :app:bundleRelease   # app/build/outputs/bundle/release/app-release.aab
```

If it warns about the debug key, the file was not found or is incomplete.

Android installs an update only if it has the same signature. With an upload key, a release build no longer installs over a
debug build, nor over the app from Play, which Google signs with a key of its own. Uninstall first; the camera then has to be paired again.

## 3. Create the app

- [ ] Name: `Latent: camera companion`. No "Fujifilm" in the name: it is a trademark of FUJIFILM Corporation.
- [ ] Default language English (United States), app, **free**. A free app can never become a paid one.
- [ ] The application ID `io.github.peanutbutte7.latent` is fixed with the first upload.
- [ ] Accept Play App Signing and let Google generate the app signing key. The key from step 2 is only the upload key, and
      Google can replace it if it is lost.

## 4. Closed test

To verify in the console: a personal developer account created after 13 November 2023 must run a closed test with at least
12 testers, opted in for 14 days without a break, before it can apply for production. The console's dashboard says whether
this applies. The application asks how testers were found, what they said and what was changed.

Upload the bundle to a closed track, with `fastlane/metadata/android/en-US/changelogs/1.txt` as the release notes. Testers
with a Fujifilm camera are worth the most.

Each upload needs a higher `versionCode` in `app/build.gradle.kts`, and a changelog with that number.

## 5. App content

**Privacy policy:** `https://github.com/PeanutButte7/latent/blob/main/PRIVACY.md`

**Ads:** no. **Advertising ID:** no. **Government, financial, health, news:** no, none.

**App access:** choose that part of the app is restricted, since it needs hardware. Instructions:

> Latent controls a Fujifilm camera over Bluetooth and Wi-Fi. No account is needed. Without a camera, use the built-in demo
> camera:
>
> 1. On the first page, tap "Try with a demo camera". The app restarts and shows the demo camera.
> 2. Tap "Connect", and allow access to nearby devices if Android asks. Connecting takes about 15 seconds, as with a real camera.
> 3. Tap "On camera" for the photos. Open one and tap "Import", or press and hold photos to select several.
> 4. Go back and tap "Remote" for the live view, the camera's settings and the shutter.
> 5. To leave the demo, open Settings, turn off "Demo camera" and tap "Restart app".
>
> The demo simulates the photos, importing and the remote control. Geotagging sends nothing in the demo; the videos in the
> permission declarations show it with a real camera.

**Content rating:** category "Utility, productivity, communication or other". Answer no to violence, sexuality, language,
drugs, gambling, interaction between users, sharing of location with other users, and purchases.

**Target audience:** 13 to 15, 16 to 17, 18 and over. Not under 13, which would add the rules for families. Not
appealing to children.

### Data safety

Google defines collecting as sending data off the user's device. Latent sends the location to the user's own camera, and
Google's page does not say how it treats that. The answers below take the definition literally. The developer receives nothing.

| Question | Answer |
| --- | --- |
| Does the app collect or share any of the required user data types? | Yes |
| Is all of the collected data encrypted in transit? | No. The X100V takes the location over a Bluetooth connection that is not bonded |
| Do users create an account? | No |
| Can users request that data is deleted? | No. The developer has none |
| Location, precise | Collected, not shared. Not processed ephemerally: the camera keeps it in the photos. Optional: users choose. Purpose: app functionality |
| Location, approximate | No: Latent uses only the precise one |
| Photos and videos | No. They go from the camera to the phone and are not sent on. Sharing one through Android's share sheet is the user's own action |
| App info and performance: crash logs, diagnostics | No. The log stays in memory unless the user shares it |
| Device or other IDs | No. The phone's name and a random number that only the camera gets identify the phone to the camera, not to anybody else |
| Everything else | No |

### Location permissions

Under "Sensitive app permissions". Google approves background location only for a core feature with a clear use, and describes
one feature only. This is the step most likely to be refused. Without the permission, geotagging would still work in the
background after being started on screen, but would stop after a restart of the phone until the app is opened.

Main purpose of the app:

> Latent is a companion app for a Fujifilm camera. It shows and imports the camera's photos, controls the camera remotely, and
> adds the phone's location to photos as they are taken.

The feature that needs background location:

> Geotagging. The camera has no GPS receiver. While the user photographs, the phone is in a pocket with the screen off. The
> camera asks the phone for its location over Bluetooth, and Latent answers, so that the camera writes the location into each
> photo. This cannot work with the app on screen only, because the user is then holding the camera and not the phone. It must
> also go on after the phone restarts, or photos silently get no location. The feature is off until the user turns it on,
> after a dialog that explains the use in the background. The location is sent to the user's own camera only.

The video, at most 30 seconds, on YouTube (unlisted will do), recorded on an Android phone with a real camera:

1. Settings in Latent, turn on "Add location to photos".
2. The explanation about location in the background, long enough to read.
3. Android's permission prompts: "While using the app", then "Allow all the time".
4. Leave the app and lock the phone. Take a photo with the camera.
5. The photo's location, in a gallery app.

### Foreground services

One declaration for each type: what it does, what happens if it is delayed or interrupted, a use case and a video.

**connectedDevice.** Use case: continuous data transfer to an external device. Two services have this type, and one
declaration covers both.

> The external device is the user's Fujifilm camera. (1) Geotagging: keeps the Bluetooth connection to the camera, so that the
> camera can ask for the location at any time. The user starts it with a switch in the app. If it is delayed or interrupted,
> the connection drops and photos taken in the meantime get no location, which cannot be made up for. (2) Importing: transfers
> the photos the user has selected from the camera to the phone, over the camera's own Wi-Fi network. It starts only when the
> user presses Import, and ends with the last photo. If it is delayed or interrupted, the camera's Wi-Fi connection drops and
> the import stops halfway. A notification shows each of them, for importing with the progress and a button to cancel.

Video: pairing the camera in the app, turning geotagging on, the notification, and a photo with a location. Then connecting,
selecting some photos, pressing Import, leaving the app, the notification with its progress, and the photos in the gallery.

**location.** Use case: background location, user-initiated sharing. If that does not fit, "other".

> Reads the phone's location when the camera asks for it, and sends it to the camera over Bluetooth for the photo about to be
> taken. The user starts it with a switch in the app, and a notification shows it. If it is delayed or interrupted, photos get
> no location or an old one.

Video: the one for background location.

## 6. Store listing

The texts are in `fastlane/metadata/android/en-US/`. Category: Photography. Contact: an e-mail address is mandatory and public, so
use one made for this. To verify in the console: what of a personal account's name and address Google shows.

| Asset | Size | State |
| --- | --- | --- |
| Icon | 512 x 512, PNG, at most 1 MB | `images/icon.png` there |
| Feature graphic | 1024 x 500, PNG without transparency or JPEG | `images/featureGraphic.png` there |
| Phone screenshots | 2 to 8, PNG without transparency or JPEG, each side 320 to 3840 px, at most 8 MB, long side at most 2.3 times the short one | missing |

The pictures in `docs/screenshots/hero` show an old design. Put new ones in `images/phoneScreenshots/1.png` and so on, and the
graphic in `images/featureGraphic.png`. Take them with the demo camera, or with photos of your own that show nobody's face and
no location. No Fujifilm logo, and no picture made by Fujifilm.

## 7. Production

- [ ] Apply for production after the closed test, if the console asks for it.
- [ ] Roll out to a small share first. Look at "Android vitals" for crashes: the app itself reports none.
- [ ] Every August Google raises the `targetSdk` that updates need. 36 is enough for now. Going to 37 also means asking for
      `ACCESS_LOCAL_NETWORK`, without which the app cannot talk to the camera.
