# The camera on Home and while pairing

`app/src/main/assets/hero/` holds what the hero shows, all of it made by the scripts here:

- `x100v.glb`: the model of the X100V, by `build_camera.py`. Others are named after their `id` in `RosterCamera`
- `shadow.glb`: the soft shadow on the ground, by the same script. It ends 18 mm past the camera (`SHADOW_REACH`), which
  `HeroFraming` in the app has to know for the shadow to stay inside its view
- `glow.glb`: the light around a lamp that is on, by the same script
- `studio_ibl.ktx`: the light of the studio around it, by `studio.py` and Filament's `cmgen`

No model, photograph, texture or logo from elsewhere is in them. The lettering is Blender's built-in font.

## Making them again

```bash
uv venv -p 3.13 venv && uv pip install -p venv bpy numpy pillow
venv/bin/python tools/camera-model/build_camera.py

# FILAMENT: the unpacked desktop release of the version in gradle/libs.versions.toml
venv/bin/python tools/camera-model/studio.py /tmp/studio.hdr
$FILAMENT/bin/cmgen -q --size=128 --format=ktx --deploy=/tmp/ibl/studio /tmp/studio.hdr
cp /tmp/ibl/studio/studio_ibl.ktx app/src/main/assets/hero/
```

`preview_filament.py` renders the model with Filament's own viewer, in the app's light, without a phone:
`--stage away`, `nearby`, `connecting` or `connected` for how it stands in each state, `intro`, `prepare` or `found` for the steps of pairing that have a pose of their own, `--open 0.5` for the lens, `--hood round` or `slotted` for a hood,
`--lamp` and `--level` for the lamp and how far its pulse is. The numbers for light and poses are copies of those in `HeroLight.kt` and `HeroStage.kt`.
`preview.py` does so with Blender. `tools/hero-shots.sh` takes pictures of the app itself on an emulator.

## Using another model

Put it at `app/src/main/assets/hero/<id>.glb`, with the `id` its camera has in `RosterCamera`
(`ui/common/CameraRoster.kt`): `x100v`, `x100vi`, `xt5`, `xt4`, `xt3`, `xt30`, `xs10`, `xe4`, `gfx100s`, `gfx50s2`. That is all: the
app looks which files are there when it starts. For any other camera, add an entry there as well.

It has to be one self-contained binary glTF, with its pictures as PNG or JPEG inside. In metres, as in life: the app scales each model to
fit, but the intro compares their sizes. The lens has to face +Z and the top +Y, as is usual in glTF. The origin of the file
does not matter, as the app goes by the box around everything but the hoods; no node may stick out of the camera unseen. Its lowest
point is where the ground is. The shadow is stretched to the footprint, so a lens that is much longer than the X100V's stretches it as well. A node the model does not have is left alone. These are used:

| Node | What the app does with it |
| --- | --- |
| `lens` | opens Remote; dips when pressed |
| `hood_round`, `hood_slotted` | below `lens`; the one chosen in Settings is shown, if any; opens Remote as well |
| `iris_0` to `iris_8` | below `lens`; the leaves that close it. Each turns 30 degrees clockwise around its own Z axis to open |
| `shutter_button` | opens Remote; travels down when pressed and with each photo |
| `rear_screen` | opens the newest photo; its material `screen` shows it, 3:2, through the emissive texture |
| `dial_shutter` | turned around its own Y axis: `A` at rest, then a step of 360/17 degrees for each mark |
| `iso_window` | its material `iso` shows the ISO through the emissive texture |
| `dial_ev` | turned likewise: 0 at rest, a step of 18 degrees for each third |
| `lamp`, `lamp_front` | their material `lamp` lights up through its emissive colour, with `glow.glb` in front of it |

The origin of a node is what it turns around. A dial with other marks than those of the X100V needs another name, or it would point
to the wrong ones. The hoods are only shown on a camera with `takesHoods` in the roster. The marks are in `DialMarks.kt` and `build_camera.py`.
