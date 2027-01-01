"""What the X100V and the X100VI share, which is nearly everything, in silver. Each states in its own file how it differs.

The numbers here are the X100V's. Where they come from:

[A] Published: 128.0 x 74.8 x 53.3 mm, 32.7 mm at the thinnest (owner's manual, Specifications; product page).
    The width is that of the body without the strap eyelets, and the depth ends at the monitor, not at the eyepiece:
    only so do the photographs below agree with all three.
[B] Fujifilm's square-on product photographs of the front, top, back and grip side, scaled to the published width
    (front, top, back) or height (side). They were taken from two metres or so, not from infinity: a part 30 mm behind
    the plane that sets the scale looks 1 to 2 % too small, which is put right for the lens.
[C] The drawings on pages 2 and 3 of the owner's manual, for the side with the focus selector: a camera fitted to 13 points
    known from [B] gives places on it to two millimetres.
[D] Judged by eye from three-quarter photographs, chiefly what lies inside the outline: depths, bevels, curves.
[E] Fujifilm's square-on photograph of the bottom of the X100VI. Photographs of the X100V from below show the same parts in
    the same places, as far as they can be compared.
[F] A magazine's photograph of the X100VI from the side with the focus selector, scaled to the height of the leather there.

Nothing of these pictures is in the repository. See README.md.
"""

import copy
import math
from dataclasses import dataclass, replace

import numpy as np
from mathutils import Matrix, Vector

from kit import hoods
from kit.parts import (button, command_dial, iso_window, lamp_node, lug, on_barrel, screen_node, tunnel, window)
from kit.shapes import KNURL, TURN, behind, cut, lathe, loft, merge, mesh, place, ribbon, rounded_rect, slab, text, weld
from kit.spec import Button, Camera, Dial, Lens, Shell

BACK = 32.4  # how far behind the front the flat back is


@dataclass
class Version:
    """One of the cameras: what it has other than the X100V, in mm."""
    name: str
    title: str
    size: tuple
    depth: float  # at the thinnest
    numeral: str  # after X100, in red
    lettering: tuple  # of the name on the top plate: where it begins (x, d), how wide X100 is, x where the numeral begins, how wide that is
    plane: tuple  # x, d of the mark for the plane of the sensor
    behind: float = 0.0  # how much further back everything on the back is
    ring: tuple = (0.0, 0.0)  # how much further ahead the control ring of the lens begins and ends; what is in front of it goes along
    keys: tuple = ((10.0, 63.3), (-16.5, 63.3))  # x, z of the buttons DRIVE and AEL
    key_label: float = 3.3  # from the middle of such a button to its label
    power: tuple = ((-38.5, -13.6), (-43.4, -14.1))  # x, d of ON and OFF
    housing: float = 22.9  # x where the housing of the eyepiece ends
    sensor: tuple = (26.9, 5.9)  # x and width of the eye sensor in it
    monitor: tuple = (18.2, 84.4)  # x of the middle of its frame, and how wide that is
    eyecup: tuple = (43.5, 64.7, 1.0)  # x, z of its middle, and how round it is: its height for that of the X100V
    red_lever: bool = True  # the lever of the viewfinder selector has a red mark, or else three ribs
    bluetooth: bool = False  # whether the plate of the lowest button reaches further, for the sign next to it


# [B] the outline from the top view, the heights from the front and side views.
SHELL = Shell(
    front_right=[(64, -14.4), (64, -9), (64, -7.6), (63.2, -4.4), (61.4, -2.1), (59, -0.6), (56, 0), (53, 0)],
    front_left=[(-49, 2.95), (-52, 2.3), (-55, 1.4), (-58, 0.15), (-60.5, -1.7), (-62.5, -4.1), (-63.6, -6.5), (-64, -9.5), (-64, -13.9), (-64, -14.9), (-64, -15.8), (-64, -16.7), (-64, -17.7)],
    back_right=[(64, -18.5), (63.4, -23), (62, -26.8), (59.6, -30), (56.6, -31.9), (53, -32.4)],
    back_left=[(-49, -32.4), (-52, -32.4), (-55, -32.4), (-57.8, -31.9), (-60.4, -30.2), (-62.4, -26.8), (-63.6, -23), (-64, -19.5)],
    stations=[45, 30, 15, 0, -8, -12.6, -13.2, -13.7, -14.3, -15, -16, -17, -18.4, -20, -21.5, -26, -30, -32, -34, -36, -38, -40, -42.5, -46],
    front=[(-29.5, 0), (-32, 0.25), (-34, 0.95), (-36, 1.9), (-38, 2.75), (-40, 3.2), (-42.5, 3.4), (-46, 3.35), (-49, 2.95)],
    back_depth=-32.4,
    bulge=[(-49.5, 0), (-52, 0.45), (-54.5, 1.15), (-57, 1.1), (-60, 0.5), (-62.5, 0)],
    lean=0.222, lean_from=55.0,
    deck=[(-12.6, 74.6), (-13.2, 74.55), (-13.7, 74.25), (-14.3, 73.6), (-15, 72.6), (-16, 71.1), (-17, 69.95), (-18.4, 69.1), (-20, 68.7), (-21.5, 68.6)],
    seam_low=2.8, seam=53.4, seam_back=55.0, seam_step=(-17.7, -13.9),
    bevel=0.45,
    foot=[(2.3, 0.0), (1.1, 0.22), (0.4, 0.75), (0.08, 1.5), (0.0, 2.1)],
)

# [B] radii from the top and front views, corrected for distance; [D] everything inside the front ring.
LENS = Lens(
    x=11.0, z=30.5,
    outside=[
        ("silver", [(29.1, -1.0), (29.0, 1.3), (28.6, 1.85), (27.4, 1.9)]),
        ("hollow", [(27.4, 1.9), (27.4, 2.25)]),
        ("silver", [(27.4, 2.25), (28.25, 2.35), (28.2, 3.2), (28.1, 5.6), (27.85, 6.4), (27.65, 6.65), (27.2, 6.7)]),  # the aperture ring
        ("hollow", [(27.2, 6.7), (27.2, 7.0)]),
        ("silver", [(27.2, 7.0), (27.8, 7.1), (27.75, 8.35), (27.5, 8.5), (27.0, 8.5)]),
        ("hollow", [(27.0, 8.5), (27.0, 9.0)]),
        ("silver", [(27.0, 9.0), (27.95, 9.25)]),
        ("knurl", 27.95, 9.25, 14.1),  # the control ring
        ("silver", [(27.95, 14.1), (27.45, 14.25), (27.35, 14.85), (26.6, 14.95)]),
        ("hollow", [(26.6, 14.95), (26.6, 15.2)]),
        ("silver", [(26.6, 15.2), (27.0, 15.3), (27.0, 16.05), (26.5, 16.15)]),
        ("hollow", [(26.5, 16.15), (26.5, 16.45)]),
        ("silver", [(26.5, 16.45), (26.95, 16.6), (26.9, 18.4), (26.5, 18.95)]),
        ("hollow", [(26.5, 18.95), (26.2, 18.8), (26.2, 19.2)]),
        ("silver", [(26.2, 19.2), (25.45, 19.55), (25.3, 20.15), (25.1, 20.3), (24.4, 20.3), (24.3, 20.2)]),
    ],
    inside=[
        ("black", [(24.3, 20.2), (24.2, 19.7), (23.6, 19.6), (23.5, 19.2), (22.75, 19.05), (22.6, 18.6)]),  # the silver ends before it
        ("black", [(22.6, 18.7), (22.2, 18.4), (18.45, 18.1), (18.4, 17.95), (18.25, 18.05), (16.3, 17.9)]
         + [p for i in range(8) for p in ((16.3 - 0.62 * i, 17.4 - 0.62 * i), (15.75 - 0.62 * i, 17.3 - 0.62 * i))] + [(11.2, 12.2)]),
        ("black_metal", [(11.2, 12.2), (10.9, 12.5), (10.4, 12.4), (10.05, 11.6), (10.0, 10.8)]),
        ("hollow", [(12.2, 7.3), (0.05, 7.2)]),
    ],
    leaf_reach=10.7, leaf_pivot=19.3, leaf_d=9.9,
    glass=(11.0, 7.3, 1.9), front_glass=(10.05, 11.2, 0.9),
    # The first line starts with the lens maker's name on the camera; it is left out, and the rest moved to the middle.
    lettering=[("ASPHERICAL LENS", 19.85, 18.35, 1.65, 90, True, 29.0), ("SUPER EBC f=23mm 1:2 II", 19.95, 18.35, 1.65, 270.5, False, 40.2)],
)

LOW, HIGH = 68.6, 74.6  # the two levels of the deck

# [B] the top view. Both turn in 22 steps; the marks are not spread evenly over the first.
SHUTTER = Dial(
    node="dial_shutter", x=-22.4, d=-14.8, z=LOW,
    neck=(10.9, 1.25), grip=(12.3, 1.9, 5.5), face=(11.35, 6.15),
    marks=[(0, "A", "ink_red")] + [(2 + i, mark, "black") for i, mark in enumerate(
        ("4000", "2000", "1000", "500", "250", "125", "60", "30", "15", "8", "4", "2", "1", "T", "B"))],
    ticks=[], steps=22, clockwise=False, index=0, text_radius=9.95, text_size=1.65, text_stretch=0.86, line_radius=10.8,
)
EXPOSURE = Dial(
    node="dial_ev", x=-54.9, d=-20.0, z=LOW,
    neck=(8.0, 1.0), grip=(9.0, 1.55, 4.35), face=(8.3, 4.85),
    marks=[(0, "0", "black"), (3, "+1", "black"), (6, "+2", "black"), (9, "+3", "black"), (11, "C", "black"),
           (-3, "-1", "black"), (-6, "-2", "black"), (-9, "-3", "black")],
    ticks=[*range(-9, 10), 11], steps=22, clockwise=True, index=0, text_radius=7.1, text_size=1.5, text_stretch=0.9, tick_radius=7.75,
)
RELEASE = (-42.6, -4.9)  # x, d of the shutter button


def build(v, c, root, top, f):
    """The parts of this body. Returns what belongs to it, and what belongs to the barrel of the lens."""
    back, rear = f.back, BACK + v.behind
    p = []

    # --- Holes in the top plate [B]
    vf = (42.55, 0.0, 64.1)
    cut(top, slab("hole", 21.9, 15.1, 0.9, [(0, -6), (0, 2)], "black", vf, "front"))
    flash = (4.85, 0.0, 68.0)
    cut(top, slab("hole", 15.9, 3.9, 0.7, [(0, -0.9), (0, 2)], "black", flash, "front"))
    cut(top, slab("hole", 13.4, 3.6, 0.8, [(0, -9), (0, 9)], "hollow", (-42.15, 0, 60.95), "front"))
    at, way = back(-38.9, 63.2)
    cut(top, slab("hole", 12.3, 3.7, 0.7, [(0, -8), (0, 5)], "hollow", at, way))
    cut(top, lathe("pocket", [(12.75, 1.05), (12.75, 9)], "silver", (SHUTTER.x, -SHUTTER.d, LOW), segments=72, cap_start=True, cap_end=True))
    cut(top, slab("shoe", 21.4, 24, 0.5, [(0, 74.0), (0, 80)], "hollow", (3.45, 20.95, 0)))

    # --- Front [B], depths [D]
    p += window(vf, "front", 23.9, 16.8, 1.7, frame=1.0, depth=0.7)
    p += tunnel((vf[0], 0.7, vf[2]), "front", 21.9, 15.0, 0.9, [(0.0, 0.1), (1.3, 1.6), (2.0, 2.6), (2.7, 3.6), (3.6, 4.6)])
    p.append(slab("vf_pane", 21.9, 15.0, 0.9, [(0, -0.75), (0, -0.7)], "lens_front", vf, "front"))
    p.append(lathe("vf_lens", [(3.4, 0.05), (2.4, 0.3), (0.05, 0.42)], "lens_glass", (41.8, 5.2, 64), "front", 24))
    p += window(flash, "front", 16.9, 4.7, 0.8, frame=0.45, depth=0.35)
    p.append(slab("flash", 13.2, 3.3, 0.3, [(0, -0.9), (0, -0.45), (0.2, -0.35)], "flash", flash, "front"))
    for x in (-7.1, 7.1):
        p.append(slab("clip", 0.7, 3.3, 0.2, [(0, -0.9), (0.1, -0.3)], "silver_bright", (flash[0] + x, 0, flash[2]), "front", 1))
    lamp = (-9.8, 0.0, 68.0)
    p.append(lathe("lamp_ring", [(2.5, -0.4), (2.45, 0.12), (2.25, 0.2), (2.1, 0.05)], "silver_bright", lamp, "front", 32))
    p.append(lathe("lamp_well", [(2.1, 0.05), (1.9, 0.12), (1.2, -0.35)], "black", lamp, "front", 32))
    lamp_node("lamp_front", (lamp[0], 0.25, lamp[2]), "front", 1.25, root)
    p.append(lathe("screw", [(1.2, -0.1), (1.15, 0.1), (0.95, 0.05), (0.85, -0.15)], "silver_bright", (23.2, 0, 68), "front", 20))
    p.append(lathe("screw_in", [(0.85, 0.02), (0.05, 0.03)], "black_metal", (23.2, 0, 68), "front", 6))
    p += selector((-23.1, 0.0, 60.0), v.red_lever)
    p += command_dial((-42.15, 2.05, 60.95), "front", 6.8, 2.7, None)

    # --- Top [B]
    p += shoe_cover(back)
    for x in (10.6, -3.7):
        p.append(lathe("microphone", [(0.55, 0.015), (0.05, 0.015)], "hollow", (x, 4.9, HIGH), segments=14))
    p.append(slab("index", 2.9, 0.95, 0.25, [(0, 0), (0, 0.02)], "black", (-8.4, 14.8, HIGH), steps=2))
    p.append(slab("index", 4.3, 2.0, 0.9, [(0, 0), (0, 0.6), (0.35, 1.0)], "black", (-43.1, 20.0, LOW), steps=4))
    (x, d), wide, numeral, narrow = v.lettering
    p.append(text("X100", 2.0, (x, -d, HIGH + 0.02), turn=180, align="LEFT", width=wide))
    p.append(text(v.numeral, 2.0, (numeral, -d, HIGH + 0.02), mat="ink_red", turn=180, align="LEFT", width=narrow))
    p.append(lathe("plane", [(0.92, 0.02), (0.72, 0.02)], "black", (v.plane[0], -v.plane[1], HIGH), segments=24))
    p.append(slab("plane_line", 3.1, 0.2, 0.05, [(0, 0), (0, 0.025)], "black", (v.plane[0], -v.plane[1], HIGH), steps=1))
    p += power_collar(RELEASE)
    p.append(text("ON", 1.65, (v.power[0][0], -v.power[0][1], LOW + 0.02), turn=180, stretch=0.85))
    p.append(text("OFF", 1.65, (v.power[1][0], -v.power[1][1], LOW + 0.02), turn=180, stretch=0.85))
    fn = (-55.6, 5.5, LOW)
    p.append(lathe("fn_gap", [(2.8, 0.02), (2.3, 0.02)], "hollow", fn, segments=32))
    p.append(lathe("fn", [(2.35, 0), (2.35, 0.4), (2.15, 0.6), (0.05, 0.6)], "silver", fn, segments=32))

    # --- Sides [B], the focus selector [F]
    for side in (-1, 1):
        p.append(lug((side * 65.35, 8.55, 57.0), 3.0, 1.75, 3.1))
        p.append(slab("lug_foot", 3.4, 6.6, 1.0, [(0, -1.5), (0, 0.45), (0.4, 0.8)], "silver_bright", (side * 63.7, 8.55, 57.0),
                      ("left" if side < 0 else "right"), 3))
        p[-1].data.transform(Matrix.Translation((side * 63.7, 8.55, 57.0)) @ Matrix.Rotation(math.pi / 2, 4, "X") @ Matrix.Translation((-side * 63.7, -8.55, -57.0)))
    p += focus_selector(f)
    p += connector_door(f)

    # --- Back [B], depths [B] from the top and side views
    p += eyepiece(v, rear)
    for (x, z), label in zip(v.keys, ("DRIVE\nDELETE", "AEL\nAFL")):
        at, way = back(x, z)
        p += button(at, way, Button(x, z, 2.9, 2.45, 1.0))
        for k, line in enumerate(label.split("\n")):
            where, way = back(x + v.key_label, z + 1.0 - 2.0 * k, 0.02)
            p.append(text(line, 1.45, where, way, stretch=0.98, align="RIGHT"))
    at, way = back(-38.9, 62.8, -6.5)
    p += command_dial(at, way, 8.45, 3.0, None)
    at, way = back(-56.7, 62.3, 0.15)
    lamp_node("lamp", at, way, 1.05, root)
    p.append(lathe("lamp_rim", [(1.3, -0.2), (1.25, 0.08), (1.05, 0.05)], "silver_bright", at, way, 20))
    # The monitor lies in a black frame; it is not hinged here.
    p.append(slab("frame", v.monitor[1], 52.6, 1.0, [(0, -3), (0, 0.05), (0.2, 0.15)], "black", (v.monitor[0], rear, 29.0), "back"))
    aside = v.monitor[0] - 18.2
    screen_node(root, 18.45 + aside, 28.7, v.monitor[1] - 2.7, 52.3, -rear - 0.6, 0.55, glass=(18.15 + aside, 28.8, 76.2, 50.4), picture=(21.0 + aside, 28.55, 63.4, 42.27))
    p.append(slab("pull", 3.4, 11.8, 1.6, [(0, -2), (0, 0.1), (0.4, 0.4)], "black", (60.5, rear - 2.5, 12.9), Matrix.Rotation(math.radians(-32), 4, "Z") @ TURN["back"]))
    stick = (-30.4, rear, 45.5)
    p.append(lathe("stick_ring", [(4.35, -0.3), (4.35, 0.2), (4.1, 0.35), (3.85, 0.2), (3.7, -0.2)], "black_metal", stick, "back", 36))
    p.append(lathe("stick_well", [(3.8, 0.03), (0.05, 0.03)], "hollow", stick, "back", 24))
    p.append(lathe("stick_foot", [(2.7, 0.0), (1.7, 1.1), (1.3, 1.7)], "black", stick, "back", 24))
    star = [[((r + 0.12 * (i % 2)) * math.cos(math.pi * i / 10), (r + 0.12 * (i % 2)) * math.sin(math.pi * i / 10), z) for i in range(20)]
            for r, z in ((1.6, 1.55), (1.85, 1.7), (1.85, 2.05), (1.5, 2.25))]
    p.append(place(loft("stick", star, "black_metal", False, True), stick, "back"))
    for z, label in ((32.75, "MENU\nOK"), (21.6, "PLAY"), (10.4, "DISP\nBACK")):
        p += button((-30.5, rear, z), "back", Button(-30.5, z, 3.85, 3.1, 0.75, "black", "black_metal", label, 1.4))
    if v.bluetooth:
        p.append(slab("plate", 10.9, 7.7, 3.85, [(0, -1.5), (0, 0.1), (0.2, 0.2)], "black_metal", (-32.4, rear, 10.4), "back", 8))
    at = (-60.2, rear - 1.0, 50.5)
    way = Matrix.Rotation(math.radians(42), 4, "Z") @ TURN["back"]
    p += button(at, way, Button(-60.2, 50.5, 3.15, 2.5, 0.8, "black", "black_metal", "Q", 1.7))

    p += bottom_plate()
    return p, aperture_ring


def shoe_cover(back):
    """The hot shoe with the cover the camera comes with: its panel is level with the deck."""
    p = [slab("cover", 12.8, 19.4, 0.3, [(0, -0.6), (0, 0.0), (0.12, 0.1)], "silver", (3.15, 19.2, HIGH), steps=2)]
    for x, w in ((11.85, 4.2), (-5.3, 3.8)):
        p.append(slab("rail", w, 17.0, 0.5, [(0, -0.6), (0, 0.05), (0.12, 0.17)], "silver_bright", (x, 17.85, HIGH), steps=3))
    p.append(slab("cover_end", 20.9, 1.6, 0.2, [(0, -0.6), (0, -0.05), (0.15, 0.05)], "silver", (3.45, 27.6, HIGH), steps=2))
    at, way = back(3.45, 73.0)
    p.append(slab("cover_gap", 21.7, 3.4, 0.5, [(0, -0.2), (0, 0.03)], "hollow", at, way, 2))
    p.append(slab("cover_back", 21.1, 3.2, 0.4, [(0, -0.2), (0, 0.45), (0.2, 0.6)], "silver", at + Vector((0, 0, 0.12)), way, 2))
    return p


def selector(at, red):
    """The viewfinder selector with the Fn2 button in its middle."""
    p = [lathe("gap", [(5.7, 0.03), (5.1, 0.03)], "hollow", at, "front", 48),
         lathe("collar", [(5.3, 0.0), (5.3, 1.2), (5.0, 1.7), (4.45, 2.0), (4.15, 1.9), (4.1, 1.0)], "silver", at, "front", 48),
         lathe("gap", [(4.2, 1.2), (3.6, 1.2)], "hollow", at, "front", 32),
         lathe("fn2", [(3.75, 1.0), (3.75, 2.2), (3.5, 2.55), (2.3, 2.5), (2.2, 2.4), (0.05, 2.3)], "silver", at, "front", 48)]
    x, y, z = at
    p.append(slab("lever", 3.0, 5.0, 1.45, [(0, 0.1), (0, 2.6), (0.35, 3.1), (0.8, 3.25)], "silver", (x, y, z + 6.35), "front", 5))
    if red:
        p.append(slab("lever_mark", 1.35, 2.4, 0.65, [(0, 3.2), (0, 3.28)], "ink_red", (x, y, z + 6.6), "front", 4))
    else:
        p += [slab("rib", 0.5, 3.4, 0.2, [(0, 3.1), (0.1, 3.5)], "silver_bright", (x + k * 0.9, y, z + 6.6), "front", 2) for k in (-1, 0, 1)]
    return p


def power_collar(where):
    x, d = where
    at = (x, -d, LOW)
    p = [lathe("neck", [(6.4, -0.2), (6.4, 1.3), (6.9, 1.4), (6.95, 1.7), (6.65, 4.9), (6.4, 5.25), (5.9, 5.3), (5.35, 5.1), (4.5, 4.3), (4.2, 3.4), (4.1, 2.0)],
               "silver", at, segments=64),
         lathe("floor", [(4.2, 2.6), (3.0, 2.6)], "hollow", at, segments=32)]
    p.append(slab("tab", 7.2, 2.8, 0.5, [(0, 5.0), (0, 7.5), (0.35, 8.0)], "silver", (at[0] - 0.3, at[1], LOW + 2.55), "front", 2))
    p.append(slab("tab_grip", 5.7, 2.2, 0.3, [(0, 7.8), (0, 8.5), (0.3, 8.8)], "knurl", (at[0] - 0.3, at[1], LOW + 2.55), "front", 2, uv=True))
    p.append(slab("pointer", 0.8, 1.7, 0.2, [(0, 6.2), (0, 7.15), (0.1, 7.2)], "ink_white", (at[0], at[1], LOW + 2.7), "back", 2))
    return p


def focus_selector(f):
    """On the side at +x, where the corner of the front begins. [F]"""
    middle = 28.6

    def lying(name, mat, half, lift):
        """A patch that follows the side. [half]: depths, and half its height there."""
        v, last = [], len(half) - 1
        for d, h in half:
            x = float(np.interp(-d, [2.1, 4.4, 7.6, 20], [61.4, 63.2, 64, 64]))
            v += [(x + lift, -d, middle - h), (x + lift, -d, middle + h)]
        return mesh(name, v, [(2 * i, 2 * i + 2, 2 * i + 3, 2 * i + 1) for i in range(last)], mat)
    p = [lying("plate", "black", [(-3.0, 7.6), (-3.3, 8.7), (-4.1, 9.5), (-5.2, 9.7), (-7.6, 9.7), (-14.2, 9.7)], 0.12),
         lying("recess", "hollow", [(-4.1, 7.8), (-4.5, 8.5), (-7.6, 8.5), (-10.1, 8.5), (-10.5, 7.8)], 0.16)]
    way = Matrix.Rotation(math.radians(6), 4, "Y")
    way = f.side(64, -10, middle)[1] @ way
    put = lambda o, right, up: place(o, Vector((63.2, 7.3, middle)) + way.to_3x3() @ Vector((right, up, 0)), way)
    p += [put(slab("slide", 6.1, 12.2, 0.6, [(0, 0), (0, 0.45), (0.2, 0.6)], "black_metal"), 0, 0.2),
          put(slab("index", 2.8, 0.75, 0.35, [(0, 0.6), (0, 0.63)], "ink_white", steps=3), 1.4, 0)]
    for up, high in ((3.7, 5.0), (-3.7, 4.2)):
        p.append(put(slab("half", 6.0, high, 0.6, [(0, 0.5), (0.3, 0.8)], "black_metal", steps=2), 0, up))
        for k in range(5):
            p.append(put(slab("rib", 5.6, 0.4, 0.15, [(0, 0.8), (0.1, 1.1)], "black_metal", steps=1), 0, up + (k - 2) * high / 5.4))
    way = f.side(64, -12, middle)[1]
    for k, mark in ((1, "M"), (0, "C"), (-1, "S")):
        p.append(place(text(mark, 1.55, (0, 0, 0), mat="ink_white", stretch=0.9), Vector((64.14, 12.9, middle + 2.35 * k)), way))
        p.append(place(slab("dot", 0.75, 0.75, 0.37, [(0, 0), (0, 0.02)], "ink_white", steps=3), Vector((64.12, 11.2, middle + 2.0 * k)), way))
    return p


def connector_door(f):
    """Its outline on the side at -x, and the notch to open it."""
    p = []
    out = lambda k: (Vector(f.at(k - 1, 20)) - Vector(f.at(k + 1, 20))).cross(Vector((0, 0, 1)))
    lines = []
    for d in (-10.2, -28.0):
        points, k = f.line(d, 3.2, 52.8, right=False)
        lines.append(k)
        p.append(ribbon("door", points, 0.3, "hollow", lambda i, k=k: out(k), 0.03))
    for z in (3.3, 52.6):
        ks = list(range(lines[0], lines[1] + 1))
        p.append(ribbon("door", [f.at(k, z) for k in ks], 0.3, "hollow", lambda i: out(ks[i]), 0.03))
    points, k = f.line(-14.4, 2.9, 53.3, right=True)
    p.append(ribbon("side_line", points, 0.25, "hollow", lambda i: out(k), 0.03))
    at, way = f.side(-62.2, -27.2, 28.5)
    p.append(slab("catch", 2.6, 11.0, 0.9, [(0, -1), (0.1, 0.9), (0.6, 1.25)], "black", at, way, 3))
    return p


def eyepiece(v, rear):
    """The black housing, the eyecup in front of it, the eye sensor and the wheel for the dioptre."""
    end = Matrix.Rotation(math.radians(-32), 4, "Z") @ TURN["back"]  # along the corner of the body
    p = [slab("housing", 56.8 - v.housing, 19.2, 2.6, [(0, -4.2), (0, -0.05), (0.35, 0.3)], "black", ((56.8 + v.housing) / 2, rear, 64.9), "back"),
         slab("housing_end", 4.6, 19.2, 1.6, [(0, -3.0), (0, 0.1), (0.4, 0.5)], "black", (58.3, rear - 1.2, 64.9), end),
         slab("sensor", v.sensor[1], 10.2, 0.8, [(0, 0.2), (0, 0.33)], "window", (v.sensor[0], rear, 64.0), "back"),
         slab("block", 24.4, 18.0, 2.6, [(0, 0.0), (0.4, 1.9), (0.9, 2.8), (1.9, 3.3)], "black", (43.9, rear, 64.9), "back")]
    wheel, turned = (59.5, rear - 4.8, 66.0), Matrix.Rotation(math.radians(27), 4, "Z") @ TURN["right"]
    p.append(slab("wheel_slot", 2.4, 13.4, 1.0, [(0, 0.45), (0, 0.53)], "hollow", (58.5, rear - 1.3, 65.9), end))
    for shape in ([(r, z) for k in range(7) for r, z in ((6.0, -0.95 + 0.29 * k), (5.85, -0.85 + 0.29 * k))][:-1],
                  [(6.0, 0.95), (4.5, 0.95)], [(4.5, -0.95), (6.0, -0.95)]):
        p.append(behind(lathe("wheel", shape, "black_metal", wheel, turned, 40), rear - 3.4))  # the rest is inside the body
    # Nearly round, flattened above and below. Heights from the housing.
    rings = [(20.4, 18.6, 9.2, 2.6), (20.8, 19.0, 9.4, 3.2), (20.6, 18.8, 9.3, 4.9), (19.8, 18.0, 8.9, 5.55), (18.4, 16.6, 8.2, 5.7), (16.6, 14.8, 7.3, 5.2),
             (15.4, 13.4, 6.6, 3.4), (14.2, 12.2, 6.0, 3.0), (13.8, 11.8, 5.8, 1.8), (12.6, 10.4, 5.1, 1.5), (12.2, 10.0, 4.9, 0.6)]
    cup = loft("eyecup", [[(x, y, z) for x, y in rounded_rect(w, h * v.eyecup[2], r * v.eyecup[2], 8)] for w, h, r, z in rings], "black", False, False)
    p.append(place(cup, (v.eyecup[0], rear, v.eyecup[1]), "back"))
    p.append(slab("eye_glass", 12.4, 10.2, 5.0, [(0, 3.3), (0, 3.4)], "window", (v.eyecup[0], rear, v.eyecup[1]), "back"))
    return p


def bottom_plate():
    """[E] doors and marks as thin as a line. The doors, the thread and the speaker are where the X100V has them too."""
    flat = lambda name, w, h, r, x, d, mat="hollow", lift=0.02, steps=3: slab(name, w, h, r, [(0, 0), (0, lift)], mat, (x, -d, 0.0), "down", steps)
    p = [flat("door", 48.6, 22.9, 4.6, -34.5, -13.3, steps=6), flat("door_edge", 9.0, 22.9, 0.4, -14.7, -13.3, steps=1), flat("door_in", 47.9, 22.2, 4.3, -34.5, -13.3, "silver", 0.035, 6),
         flat("hinge", 4.9, 22.2, 0.3, -13.05, -13.3, "silver_bright", 0.06, 1), flat("door_line", 0.5, 22.2, 0.1, -10.9, -13.3, lift=0.07, steps=1),
         flat("cable", 5.5, 7.2, 0.5, -55.4, -13.6, lift=0.05), flat("cable_in", 5.1, 6.8, 0.4, -55.4, -13.6, "silver", 0.07),
         flat("latch_in", 6.4, 6.4, 2.9, -36.7, -13.2, "silver_bright", 0.12, 6)]
    p.append(lathe("latch", [(5.6, 0.04), (5.5, 0.06), (3.6, 0.06)], "silver_bright", (-36.7, 13.2, 0), "down", 40))
    p.append(lathe("latch_gap", [(3.6, 0.07), (0.05, 0.07)], "hollow", (-36.7, 13.2, 0), "down", 32))
    p.append(lathe("tripod", [(3.9, 0.0), (3.85, 0.06), (3.3, 0.06), (3.15, -0.3)], "silver_bright", (0, 8.5, 0), "down", 32))
    p.append(lathe("thread", [(3.15, 0.03), (0.05, 0.03)], "hollow", (0, 8.5, 0), "down", 24))
    for x, d in ((56.8, -25.2), (16.7, -25.2), (56.8, -8.5), (16.7, -8.5), (6.3, -8.5), (-6.6, -8.5), (-61.0, -16.8), (-40.3, 0.8)):
        p.append(lathe("screw_gap", [(1.7, 0.02), (1.4, 0.02)], "hollow", (x, -d, 0), "down", 16))
        p.append(lathe("screw", [(1.45, 0.03), (1.35, 0.06), (0.05, 0.06)], "silver_bright", (x, -d, 0), "down", 16))
        p += [flat("cross", w, h, 0.05, x, d, lift=0.08, steps=1) for w, h in ((1.5, 0.4), (0.4, 1.5))]
    for x, d in ((58.3, -29.2), (58.3, -3.1), (-58.2, -29.2), (-49.6, 0.2)):
        p.append(lathe("foot", [(1.05, 0), (1.0, 0.3), (0.8, 0.35), (0.05, 0.35)], "silver", (x, -d, 0), "down", 16))
    for x, d in ((51.4, -19.1), (53.4, -16.9), (49.5, -16.9), (51.4, -14.7)):
        p.append(flat("speaker", 3.0, 0.95, 0.47, x, d))
    return p


def aperture_ring(at):
    """[B] the engraving, the index in front of it and the two tabs."""
    p = [on_barrel("A", 1.75, 28.2, 4.35, 90 - 50.4, at, "ink_red")]
    for k, stop in enumerate(("16", "11", "8", "5.6", "4", "2.8", "2")):
        p.append(on_barrel(stop, 1.75, 28.2, 4.35, 90 + (k - 3) * 12.55, at))
    p.append(place(slab("index", 1.1, 1.15, 0.05, [(0, 0), (0, 0.04)], "black", steps=1), (at[0], 7.75 * -1, at[2] + 27.79)))
    for turn in (-1.5, 181.5):
        # Made at the +x side of the lens, looking along x, then turned round the lens.
        foot = tab([(27.0, 19.4, 2.4, 6.7), (28.6, 18.8, 2.7, 7.6), (30.4, 16.2, 4.2, 8.0), (31.0, 15.4, 4.6, 7.9)], "silver")
        grip = tab([(30.9, 14.8, 4.75, 7.75), (31.6, 14.6, 4.8, 7.7), (31.75, 14.2, 5.0, 7.5)], "knurl")
        for o in (foot, grip):
            o.data.transform(Matrix.Rotation(math.radians(turn), 4, "Z"))
            p.append(place(o, at, "front"))
    return p


def tab(levels, mat):
    """A block on the barrel. [levels]: radius, length along the ring, and from which depth to which."""
    rings, steps = [], 8
    for r, length, low, high in levels:
        half = length / 2 / r
        angles = np.linspace(-half, half, steps + 1)
        rings.append([(r * math.cos(a), r * math.sin(a), low) for a in angles[::1]] + [(r * math.cos(a), r * math.sin(a), high) for a in angles[::-1]])
    uv = lambda k, i: (rings[k][i % len(rings[k])][1] / KNURL, rings[k][i % len(rings[k])][2] / KNURL)
    o = loft("tab", rings, mat, False, False, uv=uv if mat == "knurl" else None)
    last = rings[-1]  # the lid, in strips as it is curved
    n = len(last)
    faces = [(i, i + 1, n - 2 - i, n - 1 - i) for i in range(steps)]
    lid = mesh("lid", last, faces, mat, [(last[i][1] / KNURL, last[i][2] / KNURL) for q in faces for i in q])
    return weld(merge([o, lid]))


def release():
    """The shutter button. It is threaded for a cable."""
    x, d = RELEASE
    at = (x, -d, LOW)
    return at, [lathe("release", [(3.75, 2.6), (3.75, 5.7), (3.6, 6.05), (3.3, 6.2), (2.3, 6.15), (1.85, 6.02), (1.6, 5.7), (1.5, 4.2)], "silver_bright", at, segments=48),
                lathe("thread", [(1.55, 4.4), (0.05, 4.4)], "hollow", at, segments=16)]


def dial_extras(dial, root):
    """The window for the ISO in the dial for the shutter speed."""
    return iso_window(dial, middle=50, spread=47, inner=4.3, outer=9.3, root=root) if dial.node == "dial_shutter" else ([], None)


AHEAD = 16.45  # where a hood's ring begins, once the front ring is off


def deeper(outline, by):
    """An [outline] of the back whose flat part is [by] further back, and which leaves the sides where it did."""
    side = -18.0
    return [(x, d - by * min(max((side - d) / (side + BACK), 0), 1)) for x, d in outline]


def longer(lens, ring):
    """The [lens] with a control ring that begins and ends further ahead, by [ring]."""
    _, _, start, end = next(p for p in lens.outside if p[0] == "knurl")
    go = lambda d: d + float(np.interp(d, [start - 1.0, start, end], [0, *ring]))
    move = lambda parts: [(p[0], p[1], go(p[2]), go(p[3])) if p[0] == "knurl" else (p[0], [(r, go(d)) for r, d in p[1]]) for p in parts]
    by = ring[1]
    r, d, bulge = lens.front_glass
    return replace(lens, outside=move(lens.outside), inside=[(m, [(r, d + by) for r, d in line]) for m, line in lens.inside],
                   leaf_d=lens.leaf_d + by, glass=(lens.glass[0], lens.glass[1] + by, lens.glass[2]), front_glass=(r, d + by, bulge),
                   lettering=[(t, r, d + by, *more) for t, r, d, *more in lens.lettering])


def camera(v):
    shell = copy.deepcopy(SHELL)
    shell.back_depth -= v.behind
    shell.back_right, shell.back_left = deeper(shell.back_right, v.behind), deeper(shell.back_left, v.behind)
    # The upper edge stays where it is, so that the back leans a little more.
    shell.lean += v.behind / (HIGH - shell.lean_from)
    front = AHEAD + v.ring[1]
    return Camera(
        name=v.name, title=v.title, size=v.size, depth=v.depth,
        shell=shell, lens=longer(LENS, v.ring), dials=[SHUTTER, EXPOSURE], build=lambda *of: build(v, *of), release=release, dial_extras=dial_extras,
        footprint=(136.7, 20.3 + v.ring[1], -38.1 - v.behind),
        hoods=[
            ("hood_round", hoods.on(hoods.faceted, front)),  # SmallRig 5849: 56.8 x 27.2 mm by its maker
            ("hood_lhx100", hoods.on(hoods.vented, front)),  # Fujifilm LH-X100: 65 x 18 mm by a used-camera shop
            ("hood_slotted", hoods.on(hoods.square, front)),
        ],
    )
