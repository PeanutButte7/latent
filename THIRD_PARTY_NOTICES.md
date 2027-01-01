# Third-party notices

Latent itself is under the [MIT licence](LICENSE). It builds on the work of others.

## Protocol knowledge

Fujifilm does not document how its cameras talk to a phone. What Latent knows comes from these projects. The head of each source
file says which of them it draws on.

| Project | Licence | What Latent took from it |
| --- | --- | --- |
| [petabyt/libfuji](https://github.com/petabyt/libfuji) | MIT | Ported: Bluetooth pairing, the handover to Wi-Fi, setting up a session, reading files, and the layout of packets and live view |
| [gkoh/furble](https://github.com/gkoh/furble) | MIT | Ported: Bluetooth pairing of both kinds, geotagging and the shutter |
| [hkr/fuji-cam-wifi-tool](https://github.com/hkr/fuji-cam-wifi-tool) | Unlicense (public domain) | Remote shooting, the values of the camera's settings, and how files are numbered |
| [gphoto/libgphoto2](https://github.com/gphoto/libgphoto2) | LGPL-2.1 | Facts only: names and values of properties, and the order of steps when connecting and shooting |
| [petabyt/fudge](https://github.com/petabyt/fudge) | GPL-3.0 | Facts only: how Android's Bluetooth and Wi-Fi have to be used with these cameras |

### petabyt/libfuji

```text
MIT License

Copyright (c) 2026 Daniel Cook

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

### gkoh/furble

```text
MIT License

Copyright (c) 2020 Guo-Rong Koh

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Libraries in the app

With what they depend on in turn. Versions are in `gradle/libs.versions.toml`.

| Library | Licence |
| --- | --- |
| [AndroidX](https://github.com/androidx/androidx), with Jetpack Compose and Material 3 | Apache 2.0 |
| [Kotlin](https://github.com/JetBrains/kotlin), its standard library | Apache 2.0 |
| [kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines) and [kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization) | Apache 2.0 |
| [Coil](https://github.com/coil-kt/coil), with [Okio](https://github.com/square/okio) | Apache 2.0 |
| [Filament](https://github.com/google/filament), with gltfio and its utilities | Apache 2.0 |

The [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0). Filament's native code contains libraries of its own, listed with their licences
[in its repository](https://github.com/google/filament/tree/main/third_party).

The icons are [Material Symbols](https://github.com/google/material-design-icons) by Google, Apache 2.0.

Fujifilm and the names of its cameras are trademarks of FUJIFILM Corporation, which has nothing to do with this app.
