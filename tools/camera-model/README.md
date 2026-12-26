# The camera on Home and while pairing

`app/src/main/assets/hero/` holds what the hero shows, all of it made by the scripts here:

- `x100v.glb`: the model of the X100V, by `build_camera.py`. Others are named after their `id` in `RosterCamera`
- `shadow.glb`: the soft shadow on the ground, by the same script along with the X100V; all cameras share it. It ends 18 mm past
  the camera (`SHADOW_REACH` in `kit/gltf.py`), which `HeroFraming` in the app has to know for the shadow to stay inside its view
- `glow.glb`: the light around a lamp that is on, by the same script
- `studio_ibl.ktx`: the light of the studio around it, by `studio.py` and Filament's `cmgen`

No model, photograph, texture or logo from elsewhere is in them. The lettering is Blender's built-in font.

## Making them again

```bash
uv venv -p 3.13 venv && uv pip install -p venv bpy numpy pillow
venv/bin/python tools/camera-model/build_camera.py x100v

# FILAMENT: the unpacked desktop release of the version in gradle/libs.versions.toml
venv/bin/python tools/camera-model/studio.py /tmp/studio.hdr
$FILAMENT/bin/cmgen -q --size=128 --format=ktx --deploy=/tmp/ibl/studio /tmp/studio.hdr
cp /tmp/ibl/studio/studio_ibl.ktx app/src/main/assets/hero/
```

`preview_filament.py` renders the model with Filament's own viewer, in the app's light, without a phone:
`--stage away`, `nearby`, `connecting` or `connected` for how it stands in each state, `intro`, `prepare` or `found` for the steps of pairing that have a pose of their own, `--open 0.5` for the lens, `--hood round`, `lhx100` or `slotted` for a hood,
`--lamp` and `--level` for the lamp and how far its pulse is. The numbers for light and poses are copies of those in `HeroLight.kt` and `HeroStage.kt`.
`preview.py x100v OUT.png` does so with Blender. Set `HERO_SKYBOX` to any skybox `.ktx`, such as the one `cmgen` writes: the viewer insists on one. `tools/hero-shots.sh` takes pictures of the app itself on an emulator.

## How it is organised

What a camera is stands apart from how its parts are made:

- `bodies/<id>.py`: one body. Its measurements in mm as the dataclasses of `kit/spec.py`, each group with where it comes from, a
  `build()` that puts on the parts only this body has, and a `CAMERA` that holds it all together.
- `kit/`: for all bodies. `spec.py` says what can be measured, `parts.py` makes the shell, dials, buttons, windows, eyelets, lens,
  leaves, screen and lamps from it, `hoods.py` the lens hoods, `shapes.py` turned, skinned and cut shapes and the lettering,
  `materials.py` the materials with the reliefs of leather and knurling, `gltf.py` writes the files.
- `build_camera.py <id>` builds one, `compare.py <id> PHOTOS OUT` holds it against photographs.

Coordinates in a spec: x to the right for who looks at the lens, 0 in the middle of the body; d forwards, 0 at the flat front of the
body; z up, 0 at the bottom plate.

### Another body

1. Find square-on product photographs of the front, top, back and a side, the maker's dimensions and the manual. Keep them
   outside the repository, and take nothing from them but measurements.
2. Scale each photograph by a published dimension, and read off the outline, then the position of every part. Mind that a
   photograph is taken from a metre or two: what is 30 mm behind the plane that sets the scale looks 1 to 2 % too small.
3. Copy `bodies/x100v.py` to `bodies/<id>.py` with the `id` from `RosterCamera`, put in the numbers, and in `build()` keep, move or
   leave out parts. What a body needs that the kit has not, such as a hump over the lens, is made in its own file; it moves to
   `kit/parts.py` when a second body needs it. Dials with other marks get other node names (below).
4. Add the photographs to `VIEWS` and `ANGLES` in `compare.py`, run it, correct the spec, and again until the red edges lie on
   those of the photograph.
5. `build_camera.py <id>`, and look at every `--stage` with `preview_filament.py --model`. At most about 85,000 triangles and 3 MB.

## Where the X100V comes from

The letters are those in `bodies/x100v.py`. None of these pictures is in the repository, nor anything cut from them.

| | Source | What was taken |
| --- | --- | --- |
| A | [Owner's manual](https://fujifilm-dsc.com/en/manual/x100v/x100v_omw_en_s_f.pdf), Specifications, and the [product page](https://www.fujifilm-x.com/global/products/cameras/x100v/) | 128.0 x 74.8 x 53.3 mm, 32.7 mm at the thinnest |
| B | Fujifilm's product photographs [front](https://media.imaging-resource.com/legacy/PRODS/fuji-x100v/ZPR-fuji-x100v-front.jpg), [back](https://media.imaging-resource.com/legacy/PRODS/fuji-x100v/ZPR-fuji-x100v-back.jpg), [top](https://media.imaging-resource.com/legacy/PRODS/fuji-x100v/ZPR-fuji-x100v-top.jpg) and [side](https://media.imaging-resource.com/legacy/PRODS/fuji-x100v/ZPR-fuji-x100v-side_ports.jpg), as shown by [Imaging Resource](https://www.imaging-resource.com/cameras/fujifilm-x100v-review/) | the outline and where everything is |
| C | the same manual, drawings on pages 2 and 3 | the bottom plate |
| D | three-quarter photographs on [Wikimedia Commons](https://commons.wikimedia.org/wiki/Category:Fujifilm_X100V) | depths, bevels, materials, and a check of [B] |
| | [SmallRig 5849](https://www.smallrig.com/eu/uv-filter-lens-hood-kit-for-fujifilm-x100vi-x100v-99-light-transmission-with-shading-hood.html?sku=5849) | `hood_round`: 56.8 x 27.2 mm, and the marks of the focus selector |
| | [Fujifilm LH-X100](https://www.fujifilm-x.com/global/products/accessories/lh-x100/) | `hood_lhx100`; its 65 x 18 mm are from a used-camera shop |

`compare.py` expects the photographs of [B] as `ir/ZPR-fuji-x100v-*.jpg`, two of [D] as `wm/a.jpg` and `wm/e.jpg` and the hood on the
camera as `hood/fp/sr5849.webp`, below the folder it is given.

Known to differ from the real camera, on purpose: no maker's name or badge on it, nor "FUJINON" on the lens, whose first line is therefore
moved to the middle; the ISO window is dark with light figures, as the app draws them; no split rings in the eyelets; the cover is on the
hot shoe. Not certain: everything on the bottom (within a millimetre or two), the focus selector, how deep the lens is inside, and
`hood_slotted`, for which no measured picture of a product was found.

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
| `hood_round`, `hood_lhx100`, `hood_slotted` | below `lens`; the one chosen in Settings is shown, if any; opens Remote as well |
| `iris_0` to `iris_8` | below `lens`; the leaves that close it. Each turns 30 degrees clockwise around its own Z axis to open |
| `shutter_button` | opens Remote; travels down when pressed and with each photo |
| `rear_screen` | opens the newest photo; its material `screen` shows it, 3:2, through the emissive texture |
| `dial_shutter` | turned around its own Y axis: `A` at rest, 360/22 degrees for each of its stops; the marks begin at the second, as on the camera |
| `iso_window` | its material `iso` shows the ISO through the emissive texture |
| `dial_ev` | turned likewise: 0 at rest, 360/22 degrees for each third, plus to the right |
| `lamp`, `lamp_front` | their material `lamp` lights up through its emissive colour, with `glow.glb` in front of it |

The origin of a node is what it turns around. A dial with other marks than those of the X100V needs another name, or it would point
to the wrong ones. The hoods are only shown on a camera with `takesHoods` in the roster. The marks are in `DialMarks.kt` and `bodies/x100v.py`.
