# The camera on Home and while pairing

`app/src/main/assets/hero/` holds what the hero shows, all of it made by the scripts here:

- `x100v.glb`, `x100vi.glb`, `xt5.glb`, `xt4.glb`, `xt3.glb`, `xt30.glb`, `xs10.glb`, `xe4.glb`, `gfx100s.glb`, `gfx50s2.glb`: the models of the X100V, the X100VI, the X-T5, the X-T4, the X-T3, the X-T30, the X-S10, the X-E4, the GFX100S and the GFX50S II, by `build_camera.py`. They are named after their `id` in `RosterCamera`
- `shadow.glb`: the soft shadow on the ground, by the same script along with the X100V; all cameras share it that do not bring their own (`ground_shadow`, below). It ends 18 mm past
  the camera (`SHADOW_REACH` in `kit/gltf.py`), which `HeroFraming` in the app has to know for the shadow to stay inside its view
- `glow.glb`: the light around a lamp that is on, by the same script
- `studio_ibl.ktx`: the light of the studio around it, by `studio.py` and Filament's `cmgen`

No model, photograph, texture or logo from elsewhere is in them. The lettering is Blender's built-in font.

## Making them again

```bash
uv venv -p 3.13 venv && uv pip install -p venv bpy numpy pillow
venv/bin/python tools/camera-model/build_camera.py x100v
venv/bin/python tools/camera-model/build_camera.py x100vi
venv/bin/python tools/camera-model/build_camera.py xt5
venv/bin/python tools/camera-model/build_camera.py xt4
venv/bin/python tools/camera-model/build_camera.py xt3
venv/bin/python tools/camera-model/build_camera.py xt30
venv/bin/python tools/camera-model/build_camera.py xs10
venv/bin/python tools/camera-model/build_camera.py xe4
venv/bin/python tools/camera-model/build_camera.py gfx100s
venv/bin/python tools/camera-model/build_camera.py gfx50s2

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
- `bodies/_x100.py`: what the X100V and the X100VI share. A name with `_` in front is no camera of its own. Its `Version` lists all in
  which the two differ, and `bodies/x100v.py` and `bodies/x100vi.py` are one `Version` each. `bodies/_gfx.py` does the same for the GFX100S and the GFX50S II.
- `kit/`: for all bodies. `spec.py` says what can be measured, `parts.py` makes the shell, dials, buttons, windows, eyelets, lens,
  leaves, screen and lamps from it, `hoods.py` the lens hoods, `shapes.py` turned, skinned and cut shapes and the lettering,
  `materials.py` the materials with the reliefs of leather and knurling, `gltf.py` writes the files.
- `kit/ilc.py`: what cameras with a finder in the middle and a mount have more: `hump`, `hot_shoe`, `mount`, `ring_dial` below a dial, `collar`
  for the power switch, `eyecup`, `rear_corner` with the thumb rest, `selector_pad`, `focus_stick`, `focus_switch`, and small things. All take
  their measurements as arguments. In `spec.py`, `Shell.grip` gives the shell a second outline further down, `Shell.flare` lets the leather stand proud of the metal at the sides, `Dial.lock` the button in a dial.
  `Shell.sections` instead gives the outline at as many heights as wanted, for a grip that is another shape at each (`back_depth` in one moves its back), and `Camera.dress` puts another material in the place of one, as black paint for the silver.
- `kit/lenses.py`: interchangeable lenses, placed by the axis and the flange of a body. So far `xf18_55`, `xc15_45` (drawn in; black, or silver as an option) `xf27` (black; `out` is how far its inner barrel stands out), and for the GFX mount `gf80` and `gf35_70` (drawn in).
- `build_camera.py <id>` builds one, `compare.py <id> PHOTOS OUT` holds it against photographs.

Coordinates in a spec: x to the right for who looks at the lens, 0 in the middle of the body; d forwards, 0 at the flat front of the
body; z up, 0 at the bottom plate.

### Another body

1. Find square-on product photographs of the front, top, back and a side, the maker's dimensions and the manual. Keep them
   outside the repository, and take nothing from them but measurements.
2. Scale each photograph by a published dimension, and read off the outline, then the position of every part. Mind that a
   photograph is taken from a metre or two: what is 30 mm behind the plane that sets the scale looks 1 to 2 % too small.
3. Copy `bodies/_x100.py` to `bodies/<id>.py` with the `id` from `RosterCamera`, put in the numbers, and in `build()` keep, move or
   leave out parts. What a body needs that the kit has not is made in its own file; it moves to
   the kit when a second body needs it. For one with a mount start from `bodies/xt5.py`. Dials with other marks get other node names (below).
4. Add the photographs to `VIEWS` and `ANGLES` in `compare.py` (a view from below is possible as well), run it, correct the spec, and again until the red edges lie on
   those of the photograph.
   The fitted camera of an angled photograph is only as good as its points: take some near and far, high and low, and look whether the
   distance it prints makes sense. Leave the parts out that the photograph is to check.
5. `build_camera.py <id>`, and look at every `--stage` with `preview_filament.py --model`. At most about 85,000 triangles and 3 MB.

What the kit does by itself, so that all bodies look alike:

- `Lens.glass` and `front_glass` give a lens of several elements: the rim of the large one, a ring that holds the next, and two small ones
  with coatings of different colours, one curved outwards and one inwards, so that they reflect different parts of the studio. The colours are
  `lens_glass`, `lens_glass_edge` and `lens_glass_inner` in `materials.py`.
- Lettering has the weight of the camera's: strokes of 0.17 of a capital's height. `bold` changes it, `width` makes letters wide without
  making their strokes wide, and `arc_text` writes round the lens.
- The leather is of round pebbles of 0.7 to 1.4 mm, the same on all bodies, and the same bytes in each file.

## Where the X100V comes from

The letters are those in `bodies/_x100.py`. None of these pictures is in the repository, nor anything cut from them.

| | Source | What was taken |
| --- | --- | --- |
| A | [Owner's manual](https://fujifilm-dsc.com/en/manual/x100v/x100v_omw_en_s_f.pdf), Specifications, and the [product page](https://www.fujifilm-x.com/global/products/cameras/x100v/) | 128.0 x 74.8 x 53.3 mm, 32.7 mm at the thinnest |
| B | Fujifilm's product photographs [front](https://media.imaging-resource.com/legacy/PRODS/fuji-x100v/ZPR-fuji-x100v-front.jpg), [back](https://media.imaging-resource.com/legacy/PRODS/fuji-x100v/ZPR-fuji-x100v-back.jpg), [top](https://media.imaging-resource.com/legacy/PRODS/fuji-x100v/ZPR-fuji-x100v-top.jpg) and [side](https://media.imaging-resource.com/legacy/PRODS/fuji-x100v/ZPR-fuji-x100v-side_ports.jpg), as shown by [Imaging Resource](https://www.imaging-resource.com/cameras/fujifilm-x100v-review/) | the outline and where everything is |
| C | the same manual, drawings on pages 2 and 3 | a check of the side with the focus selector |
| E, F | the X100VI from below and from the side, see there | the bottom plate and the focus selector |
| D | three-quarter photographs on [Wikimedia Commons](https://commons.wikimedia.org/wiki/Category:Fujifilm_X100V) | depths, bevels, materials, and a check of [B] |
| | [SmallRig 5849](https://www.smallrig.com/eu/uv-filter-lens-hood-kit-for-fujifilm-x100vi-x100v-99-light-transmission-with-shading-hood.html?sku=5849) | `hood_round`: 56.8 x 27.2 mm |
| | [Fujifilm LH-X100](https://www.fujifilm-x.com/global/products/accessories/lh-x100/) | `hood_lhx100`; its 65 x 18 mm are from a used-camera shop, its three slots from Fujifilm's photograph of it on an X100VI |

`compare.py` expects the photographs of [B] as `ir/ZPR-fuji-x100v-*.jpg`, two of [D] as `wm/a.jpg` and `wm/e.jpg` and the hood on the
camera as `hood/fp/sr5849.webp`, below the folder it is given.

Known to differ from the real camera, on purpose: no maker's name or badge on it, nor "FUJINON" on the lens, whose first line is therefore
moved to the middle; the ISO window is dark with light figures, as the app draws them; no split rings in the eyelets; the cover is on the
hot shoe. Not certain: that the bottom and the focus selector are the X100VI's to the millimetre, how deep the lens is inside, and
`hood_slotted`, for which no measured picture of a product was found.

## Where the X100VI comes from

It is the X100V but for what `bodies/x100vi.py` says. Everything else was compared with the photographs below and is within their error.

| Source | What was taken |
| --- | --- |
| [Owner's manual](https://fujifilm-dsc.com/en/manual/x100vi/x100vi_manual_en_s_f.pdf) and [product page](https://www.fujifilm-x.com/global/products/cameras/x100vi/) | 128.0 x 74.8 x 55.3 mm, 33.2 mm at the thinnest |
| Fujifilm's slide in [Photo Rumors](https://photorumors.com/2024/02/20/fujifilm-x100vi-camera-officially-announced/) | of the 2 mm it is deeper, 1.5 are in front and 0.5 behind |
| Fujifilm's square-on pictures from the front, back, top and bottom, and from an angle with the LH-X100, as shown by [Newsshooter](https://www.newsshooter.com/2024/02/19/fujifilm-x100vi-camera-with-40mp-sensor-ibis/); the front larger at [Imaging Resource](https://media.imaging-resource.com/2025/06/03221517/fujifilm_x100vi_silver.jpg) | where the parts are, and the bottom of both cameras |
| Photographs in [Digital Camera World](https://www.digitalcameraworld.com/buying-guides/fujifilm-x100vi-vs-x100v-comparing-two-generations-of-premium-compact) and [TechRadar](https://www.techradar.com/cameras/mirrorless-cameras/fujifilm-x100vi-review) | the focus selector of both, and a check from two angles |
| [Wikimedia Commons](https://commons.wikimedia.org/wiki/Category:Fujifilm_X100VI) | a check of the back from above |

`compare.py` expects them as `ns/front-large.jpg`, `ns/back.png`, `ns/top.png`, `ns/bottom.png`, `ns/angle-hood.png`, `dcw/side.jpg`,
`dcw/angle.jpg` and `wm/c.jpg`.

Different on purpose: as with the X100V, and the sign for Bluetooth next to the lowest button is left out, as it is a logo. Not certain:
which of the rings on the lens have moved by how much (the control ring begins 0.25 mm further ahead and ends 1.5 mm further). Fujifilm's
square-on pictures of it have no perspective, and in them the lens is 1.6 % wider than here, 0.45 mm all round; in a photograph of both
cameras side by side it is as large as the X100V's, which was kept.

## Where the X-T5 comes from

It is silver, with the black XF18-55mm F2.8-4 R LM OIS, which is on it in all of Fujifilm's pictures of the silver one with a lens that were found.
The letters are those in `bodies/xt5.py`.

| | Source | What was taken |
| --- | --- | --- |
| A | [Specifications](https://www.fujifilm-x.com/global/products/cameras/x-t5/specifications/) | 129.5 x 91.0 x 63.8 mm, 37.9 mm at the thinnest |
| B | Fujifilm's photographs of the black one without a lens, [front](https://media.imaging-resource.com/legacy/PRODS/fuji-x-t5/ZPR-fuji-xt5-Front.jpg), [back](https://media.imaging-resource.com/legacy/PRODS/fuji-x-t5/ZPR-fuji-xt5-back.jpg) and [top](https://media.imaging-resource.com/legacy/PRODS/fuji-x-t5/ZPR-fuji-xt5-Top.jpg), as shown by [Imaging Resource](https://www.imaging-resource.com/cameras/fujifilm-x-t5-review/) | the outline and where everything is |
| C | Fujifilm's photographs of the silver one with the lens, from [above](https://cdn.mos.cms.futurecdn.net/3ubWrp6paeCVGuXAFwvkqJ.jpg) and the [side](https://cdn.mos.cms.futurecdn.net/uRZwPPwaayh8vbHEih2eQF.jpg), as shown by [Tom's Guide](https://www.tomsguide.com/reviews/fujifilm-xt5) | depths, and the outside of the lens |
| D | Photographs in the same reviews and on [Wikimedia Commons](https://commons.wikimedia.org/wiki/Category:Fujifilm_X-T5) | bevels, curves, materials |
| E | [Owner's manual](https://fujifilm-dsc.com/en/manual/x-t5/x-t5_manual_en_s_f.pdf), drawings on pages 2 and 3 | the bottom and the side with the cards, to 2 mm or so |
| | Two angled pictures of Fujifilm's at Tom's Guide and one from Wikimedia Commons | a check |
| | [Specifications of the lens](https://www.fujifilm-x.com/global/products/lenses/xf18-55mmf28-4-r-lm-ois/specifications/), and its photographs at [Imaging Resource](https://www.imaging-resource.com/lenses/fujinon-xf-18-55mm-f-2-8-4-r-lm-ois/) | 65.0 x 70.4 mm, the rings, switches and front |

`compare.py` expects them below the folder it is given as `VIEWS` and `ANGLES` in it say. `top-body` is without the lens, `top` with it.

Its dials have other marks than the X100V's, so they are called `dial_sensitivity`, `dial_time` and `dial_exposure`, and stand at A, A and 0.

Different on purpose: no maker's name on the finder or the lens, whose lettering is spread over the place; the signs for Bluetooth and the
aperture are left out or an O; the monitor does not tilt. Not certain: the bottom; the side with the cards; the inside of the lens; that
the published 65.0 mm of the lens include its switches, its rings being 64 in the photographs. Simpler than the real one: no bayonet for a hood, the doors
are only lines, and the edges of the recess around the monitor are straight.

## Using another model

Put it at `app/src/main/assets/hero/<id>.glb`, with the `id` its camera has in `RosterCamera`
(`ui/common/CameraRoster.kt`): `x100v`, `x100vi`, `xt5`, `xt4`, `xt3`, `xt30`, `xs10`, `xe4`, `gfx100s`, `gfx50s2`. That is all: the
app looks which files are there when it starts. For any other camera, add an entry there as well.

It has to be one self-contained binary glTF, with its pictures as PNG or JPEG inside. In metres, as in life: the app scales each model to
fit, but the intro compares their sizes. The lens has to face +Z and the top +Y, as is usual in glTF. The origin of the file
does not matter, as the app goes by the box around everything but the hoods; no node may stick out of the camera unseen. Its lowest
point is where the ground is. The shadow is stretched to the footprint, so a lens that is much longer than the X100V's stretches it as well, and the darkest of it
is then in the wrong place. Such a camera brings its own: `own_shadow=True` in its `CAMERA`, with its `footprint`. A node the model does not have is left alone. These are used:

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
| `ground_shadow` | optional: a flat picture on the ground, shown instead of `shadow.glb`. It does not count for the size of the camera. It has to end within 0.13 of the camera's width past its footprint, as `kit/gltf.py` makes it |
| `lamp`, `lamp_front` | their material `lamp` lights up through its emissive colour, with `glow.glb` in front of it |

The origin of a node is what it turns around. A dial with other marks than those of the X100V needs another name, or it would point
to the wrong ones. The hoods are only shown on a camera with `takesHoods` in the roster. The marks are in `DialMarks.kt` and `bodies/_x100.py`.

## Where the X-T4 comes from

It is silver, with the same XF18-55mm as the X-T5: it is on the silver X-T4 in Fujifilm's own pictures from the front, above and an angle.
The letters are those in `bodies/xt4.py`.

| | Source | What was taken |
| --- | --- | --- |
| A | [Owner's manual](https://fujifilm-dsc.com/en/manual/x-t4/x-t4_omw_en_s_f.pdf), Specifications | 134.6 x 92.8 x 63.8 mm, 37.9 mm without what stands out |
| B | Fujifilm's pictures of the silver one without a lens from all six sides, as shown by [Photo Rumors](https://photorumors.com/2020/02/21/fujifilm-x-t4-camera-press-photos-leaked/): `https://photorumors.com/wp-content/uploads/2020/02/Fujifilm-X-T4-camera-N.jpg` with N = 36 (front), 5 (back), 11 (top), 6 (bottom), 8 and 10 (sides) | the outline, where everything is, and depths |
| C | the same with N = 32, 29 and 34, from an angle | curves and bevels by eye; the places of the parts only as a check |
| | the same with N = 31 (front) and 30 (top), with the lens | a check of the lens |

`compare.py` expects them as `pr/N.jpg`. For the views in `BARE` it hides the lens.

The six cameras of [B] were solved together from some 30 points that are seen from two sides or more, the scale being the published width. Most points agree to
1 pixel, 0.1 mm. The depth then comes out as 64.2 mm (63.8 published) and the height as 93.4 at the rails of the hot shoe (92.8 published); the pictures were
followed, not the numbers.

`mount` in `kit/ilc.py` takes its stepped base and the slotted button beside it as options (`profile`, a fourth number in `boss`).

Different on purpose: no maker's name, no sign on the door for the connectors, and the monitor does not swing out: it lies in its recess with the hinge beside
it. Not certain: the lens, whose rings are 65 mm in these pictures and 64 in those of the X-T5, from which it was made and kept. Simpler than the
real one: the back of the top plate is flat where the real one is hollow below its edge, the shoe has no springs, the doors are lines.

## Where the X-T3 comes from

It is silver, with the same XF18-55mm as the X-T4: it is on the silver X-T3 in Fujifilm's own pictures from the front, above and an angle.
The letters are those in `bodies/xt3.py`.

| | Source | What was taken |
| --- | --- | --- |
| A | [Owner's manual](https://fujifilm-dsc.com/en/manual/x-t3/x-t3_omw_en_s_f.pdf), Specifications, and the [same online](https://www.fujifilm-x.com/global/products/cameras/x-t3/specifications/) | 132.5 x 92.8 x 58.8 mm, 35.4 mm without what stands out |
| B | Fujifilm's pictures of the silver one without a lens from the front, back and above, as shown by [ePHOTOzine](https://www.ephotozine.com/article/fujifilm-x-t3-mirrorless-aps-c-camera-announced--32681) | the outline and where everything is |
| C | [Ken Rockwell's](https://www.kenrockwell.com/fuji/x-t3.htm) photographs of a black one from below and four angles | depths, the bottom, the sides |
| D | A photograph at [Mirrorless Comparison](https://mirrorlesscomparison.com/fujifilm-vs-fujifilm/fuji-xt2-vs-xt3/) from the side with the grip | the profile of the grip and of the rest for the thumb, the doors |
| | Fujifilm's pictures at an angle, as shown by [Digicame Watch](https://dc.watch.impress.co.jp/docs/news/1141/712/) (silver) and digicame-info (black) | only a check |

`compare.py` expects those of [B] at half their size (4547 pixels wide is more than it needs) as `half/front.jpg`, `back`, `top`, and with the lens `front-lens` and
`top-lens`; of [D] the camera on the right, x 490 to 850, three times enlarged, as `half/side-grip.jpg`; the others as `ANGLES` says.

There are no square-on pictures of its bottom and sides, so the cameras of [B] and five of [C] were solved together from some 35 points. Pictures that are nearly square-on
hardly tell how far to the side the camera stood, and that error goes into the depth of everything. What settled it is the sensor: it lies 17.7 mm behind the flange, on the axis of the lens.
The depth from grip to eyecup then comes out as 58.4 mm (58.8 published). The height is 92.9 from the feet to the roof (92.8 published), and 0.9 more with the cover in the shoe.

Different on purpose: no maker's name, and the monitor, which tilts three ways, is fixed. The black cover is in the shoe as in Fujifilm's pictures. Not certain: depths, to 0.5 mm; the
bottom and the side with the connectors, to 1 mm. Simpler than the real one: the doors are lines, and the parts that hold the monitor are plain blocks.

What the kit got for it, all of it optional: `Shell.flare`, a drawn sign instead of a word in `ring_dial`, and an `eyecup` with a `waist` and without a foot or a notch.

## Where the X-T30 comes from

It is silver, with the black XC15-45mm drawn in as it is when the camera is off: the smaller of the two kits, and the lens on the silver X-T30 in one of Fujifilm's own pictures
from the front. The letters are those in `bodies/xt30.py`.

| | Source | What was taken |
| --- | --- | --- |
| A | Specifications of the [X-T30](https://fujifilm-x.com/global/products/cameras/x-t30/specifications/) and of the [lens](https://fujifilm-x.com/global/products/lenses/xc15-45mmf35-56-ois-pz/specifications/) | 118.4 x 82.8 x 46.8 mm, 31.9 mm without what stands out; the lens 62.6 x 44.2 mm |
| B | Fujifilm's pictures of the silver one from the front, back, above and the side, in its [Nordic press room](https://www.mynewsdesk.com/se/fujifilm-nordic/pressreleases/fujifilm-x-t30-2836182) | the outline and where everything is |
| C | Pictures of the silver X-T30 II from all six sides, [without](https://fotokoeberl.at/shop/fujifilm-x-t30-ii-silber/) and [with the lens](https://fotokoeberl.at/shop/fujifilm-x-t30-ii-xc-15-45mm-ois-pz-silber/), at Foto Koeberl | depths, the bottom, the grip and the rest for the thumb, the outside of the lens |
| | the same from an angle, one of the X-T30 with another lens at [New Atlas](https://newatlas.com/fujifilm-x-t30-mirrorless-camera/58484/), and one of the X-T30 III from a dealer | only a check |

`compare.py` expects those of [B] at half their size, turned straight by some hundredths to two tenths of a degree, as `views/front.jpg`, `back`, `top`, `side` and `front-lens`, and those of [C] at half
their size as `half/`. The X-T30 II has the same body; only its monitor is 0.6 mm thicker, and here it is that of [B]. The cameras of the views were solved together from some 45 points that are seen
from two sides or more, and agree to 0.1 mm.

Different on purpose: no maker's name, on the lens neither, and the monitor, which tilts, is fixed and closed, as is the flash. Not certain: the lens is 1 % smaller in the pictures of [C] from the side and
above than published, and was made as published. Its inside has the right radii, but the depths are by eye. Simpler than the real one: the doors are lines, the shoe has no springs and a plainer block of
contacts, the parts that hold the monitor are plain blocks, the finder's block has sharper edges.

What the kit got for it: only the lens, `xc15_45`.

## Where the X-S10 comes from

There is no silver one. It has the XF18-55mm, the lens on it in most of Fujifilm's own pictures; it was sold with the XC15-45mm and the XF16-80mm too. The letters are those in `bodies/xs10.py`.

| | Source | What was taken |
| --- | --- | --- |
| A | Fujifilm's table of specifications, shown by [Newsshooter](https://www.newsshooter.com/2020/10/16/fujifilm-announces-the-x-s10-mirrorless-camera-xf10-24mm-f4-r-ois-wr-lens/) | 126.0 x 85.1 x 65.4 mm |
| B | Fujifilm's pictures from all six sides, and with the lens from the front and the side, at [Photo Rumors](https://photorumors.com/2020/10/13/more-fujifilm-x-s10-camera-leaks/), and with the lens from above at Newsshooter | everything |
| | two of Fujifilm's from an angle, and photographs at [Cameralabs](https://www.cameralabs.com/fujifilm-xs10-review/), [Imaging Resource](https://www.imaging-resource.com/cameras/fujifilm-x-s10-review/) and [Wikimedia Commons](https://commons.wikimedia.org/wiki/Category:Fujifilm_X-S10) | only a check |

`VIEWS` and `ANGLES` in `compare.py` say how the files are called. The cameras of the six views were solved together, and agree to 0.1 mm, 0.25 at worst.

Different on purpose: no maker's name on the finder or the lens; the monitor, which swings out to the side, is fixed and closed with its picture outwards, as is the flash. The paint is a little lighter than
in the pictures, or it would sink into the black of the app. Not certain: the inside of the lens, how deep the recess for the thumb beside the monitor is, and the pattern of the leather, which is coarser
than the real one. Simpler than the real one: the doors are lines, the hinge is plain blocks.

What the kit got for it, all of it optional: `Shell.sections`, `Camera.dress`, the materials `paint` and `knurl_black`, `without` for `screen_node`, and `look`, which sets by hand how a surface takes the light.

## Where the X-E4 comes from

It has the XF27mm F2.8 R WR, the lens it was sold with and the one on it in Fujifilm's own pictures. The letters are those in `bodies/xe4.py`.

| | Source | What was taken |
| --- | --- | --- |
| A | Fujifilm's specifications of the [camera](https://www.fujifilm-x.com/global/products/cameras/x-e4/specifications/) and the [lens](https://www.fujifilm-x.com/global/products/lenses/xf27mmf28-r-wr/specifications/) | 121.3 x 72.9 x 32.7 mm; 62 x 23 mm, a 39 mm filter, 7 blades |
| B | Fujifilm's square-on pictures, without a lens from the front, the back, above and both sides, and with it from the front, the side and above, at [Fuji Rumors](https://www.fujirumors.com/fujifilm-x-e4-leaked-images-price-and-press-release/), [Photo Rumors](https://photorumors.com/2021/01/25/fujifilm-x-e4-specifications-and-pictures-leaked/) and [Imaging Resource](https://www.imaging-resource.com/cameras/fujifilm-x-e4-review/) | nearly everything |
| C | a photograph of the bottom by [Ken Rockwell](https://www.kenrockwell.com/fuji/x-e4.htm) | the bottom |
| | Fujifilm's from an angle, and photographs at [Wikimedia Commons](https://commons.wikimedia.org/wiki/Category:Fujifilm_X-E4) and [Digicame Watch](https://dc.watch.impress.co.jp/docs/review/newproduct/1301748.html) | only a check |

`VIEWS` and `ANGLES` in `compare.py` say how the files are called.

Different on purpose: no maker's name on the camera or the lens; the monitor is fixed and closed; the aperture has the nine leaves the app moves, not seven. The inner barrel of the lens stands out by 6.2 mm, as in
all of Fujifilm's pictures; the published 23 mm are with it drawn in. Not certain: the inside of the lens, and the pattern of the leather, which is coarser than the real one. Simpler than the real one: nothing
is behind the lens in the mount, and the doors are lines.

What the kit got for it: the lens, `xf27`, and `back_depth` in `Shell.sections`, which is optional.

## Where the GFX100S and the GFX50S II come from

They share a casing: 150.0 x 104.2 x 87.2 mm in both tables of specifications. `bodies/_gfx.py` is both, and its `Version` lists all in which they differ: the badge on the side with the doors ("GFX", and on the
GFX50S II a grey "50SII" under it, with the "GFX" 0.5 mm higher), the sign for RAW on the display on top, and the lens. Fujifilm's pictures of the two from the back, from above and from the side were laid over
each other to find these; the fronts could not be compared that way.

The GFX100S has the GF80mm F1.7 R WR, which is on it in Fujifilm's own pictures, the GFX50S II the GF35-70mm F4.5-5.6 WR it was sold with, drawn in.

| | Source | What was taken |
| --- | --- | --- |
| A | Fujifilm's specifications of the [GFX100S](https://www.fujifilm-x.com/global/products/cameras/gfx100s/specifications/), the [GFX50S II](https://www.fujifilm-x.com/global/products/cameras/gfx50s-ii/specifications/), the [GF80mm](https://www.fujifilm-x.com/global/products/lenses/gf80mmf17-r-wr/specifications/) and the [GF35-70mm](https://www.fujifilm-x.com/global/products/lenses/gf35-70mmf45-56-wr/specifications/) | the size of the body; 94.7 x 99.2 and 84.9 x 73.9 mm, 9 blades each |
| B | Fujifilm's square-on pictures of the GFX100S, as shown by [ePHOTOzine](https://www.ephotozine.com/article/new-100mp-fujifilm-gfx100s-announced--35222), [Fuji Rumors](https://www.fujirumors.com/?p=100193), Fujifilm [Colombia](https://fujifilmcolombia.com/producto/gfx100s/) and [The Phoblographer](https://www.thephoblographer.com/wp-content/uploads/2021/01/600022103_PT16_GFX100S_top_GF80.jpg) | the outline, where everything is, and the GF80mm |
| C | the same of the GFX50S II with its kit, from the front, back, side, above and below, at shops | the GF35-70mm, the badge, the bottom of both |
| D | the manuals of the [GFX100S](https://fujifilm-dsc.com/en/manual/gfx100s/gfx100s_manual_en_s_f.pdf) and the [GFX50S II](https://fujifilm-dsc.com/en/manual/gfx50s-ii/gfx50s2_manual_en_s_f.pdf) | what each part is |
| | pictures from an angle, among them photographs at [Digicame Watch](https://dc.watch.impress.co.jp/docs/review/pview/1348333.html) | only a check |

`VIEWS` and `ANGLES` in `compare.py` say how the files are called. The bottom is only known from one picture of the GFX50S II, and its camera was found by matching the outline.

Different on purpose: no maker's name on the camera or the lenses; the monitor, which tilts, is fixed and closed; the paint is a little lighter than in the pictures, as with the X-S10. The front opening of the
GF80mm is 1.2 mm narrower all round than the real one, so that the app's leaves, which turn only 30 degrees, are out of sight when open. The GF80mm hangs 1 mm below the bottom plate, so the GFX100S floats by that
much. Not certain: the inside of both lenses, by eye; the bottom, to 1 mm. Simpler than the real ones: the doors are lines, that of the cards has a straight edge at the back; the eyepiece is plain; there is no
bayonet or sensor behind the lens.

What the kit got for them, all of it optional: the two lenses, `Camera.lift`, which raises a camera whose lens reaches below it, and `teeth` that go all the way round.
