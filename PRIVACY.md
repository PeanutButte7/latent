# Latent: privacy policy

In effect from 1 January 2027. This policy is for Latent, an Android app (`io.github.peanutbutte7.latent`), published
by PeanutButte7.

Latent has no server, no accounts, no ads, no analytics and no crash reporting. The developer receives no data from
the app. What leaves your phone goes to your own camera, or to where you choose to share it.

## Location

Geotagging is off until you turn it on in Settings. While it is on and your camera is connected over Bluetooth:

- Latent reads your phone's precise location, **also while the app is closed or not in use**, so that photos get a
  location while the phone is in your pocket.
- It sends the location, with the altitude and the time, to your camera over Bluetooth. The camera writes it into the
  photos you take. Depending on the camera, this Bluetooth connection may not be encrypted.
- Latent does not store your location, and sends it to nobody else.

Photos that were given a location carry it in their file, so anybody you give such a photo to can read it.

To stop, turn geotagging off in Settings, or take away the location permission in Android's settings.

## Your camera

To pair and connect, Latent sends your phone's name, the time and a random number made for this purpose to the camera.
It stores on your phone the camera's name, Bluetooth address, pairing data, and the name, address and password, if there
is one, of the camera's Wi-Fi network.

The app has Android's internet permission because Android requires it for any network connection. Latent uses it only to
talk to the camera on the camera's own Wi-Fi network.

## Photos

Latent copies the photos you import from the camera to `DCIM/Latent` on your phone. It keeps a list of what it has
imported, and small versions and details of the photos on the camera, so that it can show them quickly. It does not ask
for access to your other photos. It does not upload photos.

## Diagnostics log

While it runs, Latent keeps a log of connection and camera events in memory. It contains no location, pairing data or
password. It can contain the camera's model and settings, names and dates of photo files, and local network addresses.

The log stays on your phone unless you choose "Share diagnostics log" in Settings. Then Android asks you where to send
it, with the app and Android versions and the model of your phone. A copy of what you last shared stays in the app's
cache. If you attach the log to a public issue on GitHub, everybody can read it.

## Deleting your data

Uninstalling Latent deletes everything it stored, except the photos you imported. Those are yours and stay until you
delete them. "Clear storage" in Android's settings for the app does the same. Latent takes no part in Android's backups.

## Changes and contact

Changes to this policy appear in this file, and its history is public. Questions: open an issue at
<https://github.com/PeanutButte7/latent/issues>. Issues are public, so leave out anything private.
