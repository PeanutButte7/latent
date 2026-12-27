"""Fujifilm X-T4, in silver, with the XF18-55mm F2.8-4 R LM OIS.

Where the numbers come from:

[A] Published: 134.6 x 92.8 x 63.8 mm, 37.9 mm without what stands out (owner's manual, Specifications). The depth goes from the front of
    the grip to the eyecup; it sets the scale of everything below.
[B] Fujifilm's own square-on pictures of the silver X-T4 without a lens, from all six sides, at Photo Rumors. The six cameras were solved
    together, from points that are seen from more than one side, so a depth is measured and not guessed: most points agree to 0.1 mm.
[C] Fujifilm's angled pictures of the same: what lies inside the outline, bevels, curves. Judged by eye.

Nothing of these pictures is in the repository. See README.md.
"""

import math

import numpy as np
from mathutils import Matrix, Vector

from kit import ilc, lenses
from kit.materials import M
from kit.parts import button, command_dial, lamp_node, lug, screen_node
from kit.shapes import TURN, common, cut, lathe, place, prism, ribbon, slab, soften, text
from kit.spec import Button, Camera, Dial, Shell

DECK = 73.4
SIDE = 67.3
REAR = 38.4  # how far behind the front the black part of the back is
AXIS = (12.46, 37.3)  # x, z of the lens
FLANGE = 4.1

# [B] the deck from above; the grip from above, below and the side.
SHELL = Shell(
    front_right=[(SIDE, -14), (SIDE, -9), (67.1, -6.2), (66.4, -3.6), (65.1, -1.6), (63, -0.4), (60.8, 0), (58, 0)],
    front_left=[(-32.8, 0), (-33.3, 0.35), (-34.3, 1.75), (-35.9, 3.05), (-38, 3.95), (-40.6, 4.4), (-44.3, 3.95), (-52, 2.05), (-59, 0.28),
                (-63.0, -1.25), (-65.4, -3.8), (-66.8, -7.2), (-SIDE, -11), (-SIDE, -18)],
    grip=([(-36.4, 0), (-38.8, 0.9), (-41.2, 3.0), (-43.0, 6.7), (-44.2, 9.7), (-45.5, 12.35), (-47.9, 13.9), (-51.0, 14.35), (-54.4, 13.9), (-57.6, 12.55),
           (-60.6, 10.2), (-63.1, 6.9), (-65.0, 3.2), (-66.3, -0.8), (-67.0, -4.7), (-SIDE, -9.5), (-SIDE, -18)],
          [(63.1, 0), (61.3, 0.1), (58.2, 0.32), (55.9, 0.49), (53.6, 0.66), (51.8, 0.78), (50.1, 0.87), (48.3, 0.94), (46.6, 0.98), (44.7, 1.0)]),
    corner_left=26,
    back_right=[(SIDE, -19), (67.25, -27), (66.7, -30.6), (65.2, -33.6), (63, -35.3), (60, -35.9), (57, -35.9)],
    back_left=[(-32.8, -35.9), (-46, -35.9), (-57, -35.9), (-60, -35.9), (-63.2, -35.0), (-65.7, -32.4), (-66.8, -28.6), (-67.2, -25), (-SIDE, -19)],
    stations=[48, 30, 15, 0, -15, -28],
    back_depth=-35.9, lean=0.36, lean_from=64.0,
    deck=[(SIDE, DECK), (-SIDE, DECK)],
    seam_low=3.5, seam=63.1, seam_back=63.1,
    bevel=0.6,
    foot=[(1.7, 0.0), (0.8, 0.3), (0.3, 0.9), (0.06, 1.6), (0.0, 2.3)],
)

# [B] Nothing of them turns in the app: the steps are not the X100V's.
ISO = Dial(
    node="dial_sensitivity", x=49.4, d=-16.0, z=DECK,
    neck=(11.9, 4.8), grip=(12.35, 5.0, 10.2), face=(12.0, 10.5),
    marks=[(0, "A", "ink_red"), (1, "160", "black"), (2, "200", "black"), (5, "400", "black"), (8, "800", "black"), (11, "1600", "black"),
           (14, "3200", "black"), (17, "6400", "black"), (20, "12800", "black"), (21, "C", "black")],
    ticks=[*range(22)], steps=22, clockwise=False, index=180, text_radius=10.5, text_size=2.0, text_stretch=0.8, tick_radius=11.2,
    tick_size=(0.8, 0.32), outward=True, lock=(2.6, 1.1), pitch=1.5,
)
SHUTTER = Dial(
    node="dial_time", x=-20.6, d=-16.0, z=DECK,
    neck=(11.9, 4.8), grip=(12.35, 5.0, 10.2), face=(12.0, 10.5),
    marks=[(0, "A", "ink_red")] + [(1 + i, mark, "black") for i, mark in enumerate(
        ("8000", "4000", "2000", "1000", "500", "250x", "125", "60", "30", "15", "8", "4", "2", "1", "T", "B"))],
    ticks=[], steps=17, clockwise=False, index=0, text_radius=11.2, text_size=2.1, text_stretch=0.75, lock=(2.6, 1.1), pitch=1.5,
)
EXPOSURE = Dial(
    node="dial_exposure", x=-53.4, d=-20.9, z=DECK,
    neck=(9.6, 0.6), grip=(10.05, 0.9, 6.1), face=(9.7, 6.5),
    marks=[(0, "0", "black"), (3, "+1", "black"), (6, "+2", "black"), (9, "+3", "black"), (12, "C", "black"),
           (-3, "-1", "black"), (-6, "-2", "black"), (-9, "-3", "black")],
    ticks=[*range(-9, 10)], steps=24, clockwise=True, index=0, text_radius=8.0, text_size=2.05, text_stretch=0.85, tick_radius=8.8, tick_size=(0.9, 0.3), pitch=1.5,
)
RELEASE = (-40.25, -3.9)  # x, d of the shutter button

# [B] the housing of the viewfinder from the front, from the side and from above.
LEFT, RIGHT = ((-12.7, 78.4), (-3.65, 92.2)), ((37.6, 78.4), (28.6, 92.2))  # its flanks
HUMP_FRONT = [(-13.8, 63.2), (38.6, 63.2), (37.6, 70), *RIGHT, *LEFT[::-1], (-12.7, 70)]
HUMP_SIDE = [(0.02, 63.2), (0.02, 66), (1.6, 79.7), (1.77, 82.8), (-11.0, 92.2), (-28.1, 92.2), (-35.1, 90.0), (-38.0, 89.2), (-38.6, 82.4), (-37.6, 78.5), (-37.6, 63.2)]
HUMP_PLAN = [(-15, 5), (-15, -36), (-13.0, -37.4), (-10.6, -39.2), (35.2, -39.2), (37.7, -37.4), (40, -36), (40, 5)]

LENS, barrel = lenses.xf18_55(*AXIS, FLANGE)


def build(c, root, top, f):
    """The parts of this body. Returns what belongs to it, and what belongs to the barrel of the lens."""
    back = f.back
    p = []

    # --- Top [B]
    cut(top, slab("hole", 19.0, 5.0, 0.7, [(0, -12), (0, 12)], "hollow", (-39.8, 0, 66.4), "front"))
    at, way = back(-37.4, 69.7)
    cut(top, slab("hole", 15.2, 4.0, 0.8, [(0, -9), (0, 5)], "hollow", at, way))
    p += command_dial((-39.8, 4.05, 66.4), "front", 9.6, 3.35, None, pitch=1.5)
    at, way = back(-37.4, 69.7, -7.9)
    p += command_dial(at, way, 11.0, 3.0, None, pitch=1.1)
    house = ilc.hump(HUMP_FRONT, HUMP_SIDE, HUMP_PLAN)
    cut(house, slab("hole", 21.0, 6.0, 0.4, [(0, 88.6), (0, 99)], "silver", (12.4, 37.9, 0)))  # open to the back
    p += [house, *ilc.hot_shoe(house, 12.4, -17.9, -35.2, 93.4, 21.0, 88.9, rail=(3.9, 1.2), block=(7.7, -22, -35.7))]
    p += [slab("seam", 0.3, 9.8, 0.1, [(0, -0.05), (0, 0.02)], "hollow", (x, 0, 68.3), "front", 1) for x in (-32.6, 38.5)]
    p += ilc.ring_dial((ISO.x, -ISO.d, DECK), 13.1, 0.4, 4.75, [
        (8, (2.8, 2.0), "black"), (28.5, "ADV.", "black"), (48.2, "BKT", "black"), (62.7, "CH", "black"), (77.4, "CL", "black"), (89, "S", "black"), (103, "HDR", "black"),
    ], 2.2, 0.58, lever=(-90, 5.4, 2.1, 0.5, 5.2))
    p += ilc.ring_dial((SHUTTER.x, -SHUTTER.d, DECK), 13.1, 0.4, 4.75, [
        (74, "STILL", "black"), (90, None, "black"), (110, None, "ink_red"), (127, "MOVIE", "black"),
    ], 2.2, 0.62, lever=(-90, 5.4, 2.1, 0.5, 5.2))
    p += ilc.collar((RELEASE[0], -RELEASE[1], DECK), 5.8, scale=1.02)
    line = lambda x, d, w, h, z=DECK, mat="black": slab("index", w, h, 0.1, [(0, 0), (0, 0.02)], mat, (x, -d, z), steps=1)
    p += [line(ISO.x, -30.3, 0.45, 1.3), line(SHUTTER.x, -30.3, 0.45, 1.3), line(-41.25, EXPOSURE.d, 3.6, 0.45)]
    for (x, d), mark, (tx, td) in (((-37.4, -11.9), "ON", (-36.6, -13.8)), ((-40.2, -12.4), "OFF", (-41.2, -14.3))):
        p.append(lathe("dot", [(0.42, 0.02), (0.05, 0.02)], "black", (x, -d, DECK), segments=14))
        p.append(text(mark, 1.55, (tx, -td, DECK + 0.02), turn=180, stretch=0.85))
    fn = (-55.1, 5.1, DECK)
    p += [lathe("fn_gap", [(3.5, 0.02), (2.3, 0.02)], "hollow", fn, segments=32), lathe("fn_ring", [(3.45, 0), (3.4, 0.12), (2.75, 0.12), (2.65, 0)], "silver", fn, segments=32),
          lathe("fn", [(2.45, 0), (2.45, 0.35), (2.2, 0.5), (0.05, 0.5)], "silver", fn, segments=32)]
    p += slopes()

    # --- Front [B]
    p += ilc.mount((AXIS[0], 0, AXIS[1]), (34.45, 3.9), 27.4, FLANGE, boss=(-15.4, 16.75, 5.7, 3.8),
                   profile=[(34.8, -0.3), (34.75, 0.3), (34.1, 0.6), (32.7, 1.45), (32.5, 1.3), (31.3, 1.6), (31.1, 2.3), (27.4, 2.8)])
    lamp = (-21.25, 0.0, 68.1)
    p += [lathe("lamp_ring", [(2.95, -0.4), (2.9, 0.12), (2.7, 0.2), (2.55, 0.05)], "silver_bright", lamp, "front", 32),
          lathe("lamp_well", [(2.55, 0.05), (2.25, 0.1), (1.3, -0.4)], "black", lamp, "front", 32)]
    lamp_node("lamp_front", (lamp[0], 0.25, lamp[2]), "front", 1.3, root)
    p += ilc.round_button((-24.9, 0, 53.3), "front", 4.15, 2.6, 0.8)
    p += ilc.screw_cap((55.3, 0, 53.85), "front", 4.5, 2.0)
    p += ilc.focus_switch((51.95, 0, 15.7), 6.75, 1.5, ring=0.68)
    for part, x, wide in (("X-", 44.1, 6.2), ("T4", 50.5, 7.5)):
        p.append(text(part, 2.5, (x, -0.02, 68.1), "front", align="LEFT", width=wide))

    p += sides(f)
    p += rear(root, back)
    p += bottom()
    return p, barrel


def slopes():
    """[B] what is on the flanks of the housing: the button for the view mode, the wheel for the dioptre, the marks of the dials."""
    p = []
    at, way = ilc.slope(*LEFT, (0.45, -31))
    p += ilc.round_button(at, way, 2.75, 2.0, 0.6, rim="silver", mat="silver")
    at, way = ilc.slope(*LEFT, (0.72, -31))
    p.append(place(text("VIEWMODE", 1.2, (0, 0, 0.02), stretch=0.95), at, way))
    at, way = ilc.slope(*RIGHT, (0.38, -29.0))
    wheel = ilc.screw_cap(at, way, 4.4, 2.2, 30)
    for o in wheel:
        o.data.materials[0] = M["silver"]
    p += wheel
    for sign, d in (("+", -26.6), ("-", -31.2)):
        at, way = ilc.slope(*RIGHT, (0.8, d))
        p.append(place(text(sign, 1.6, (0, 0, 0.02)), at, way))
    for side, share in ((RIGHT, 0.4), (LEFT, 0.68)):
        at, way = ilc.slope(*side, (share, ISO.d))
        p.append(place(slab("index", 0.6, 2.6, 0.1, [(0, 0), (0, 0.03)], "black", steps=1), at, way))
    at, way = ilc.slope(*RIGHT, (0.56, -13.3))
    p += [place(lathe("plane", [(0.92, 0.02), (0.72, 0.02)], "black", segments=24), at, way), place(slab("plane_line", 0.2, 2.9, 0.05, [(0, 0), (0, 0.025)], "black", steps=1), at, way)]
    for flank in (LEFT, RIGHT):
        at, way = ilc.slope(*flank, (0.24, -5.2))
        p.append(lathe("microphone", [(0.6, 0.03), (0.05, 0.03)], "hollow", at, way, 14))
    return p


def trace(f, points, side, width=0.35, mat="hollow"):
    """A line on the side of the body along [points] (d, z), round its corners."""
    half = [(d, abs(x)) for x, d in f.points if x * side > 40]
    half = sorted((d, max(x for e, x in half if e == d)) for d in {d for d, _ in half})
    at = lambda d: float(np.interp(d, [a for a, _ in half], [b for _, b in half]))
    fine = [points[0]]
    for (a, b), (c, e) in zip(points, points[1:]):
        n = max(1, math.ceil(abs(c - a) / 1.5))
        fine += [(a + (c - a) * i / n, b + (e - b) * i / n) for i in range(1, n + 1)]

    def out(i):
        d = fine[i][0]
        return Vector((side, (at(d + 0.2) - at(d - 0.2)) / 0.4, 0)).normalized()
    return ribbon("line", [(side * at(d), -d, z) for d, z in fine], width, mat, out, 0.04)


def sides(f):
    """[B] the doors and the eyelets."""
    p = []
    for side in (-1, 1):
        p.append(lug((side * 69.0, 12.2, 68.35), 3.55, 1.45, 3.4))
        p.append(slab("lug_foot", 7.2, 3.9, 1.0, [(0, -1.5), (0, 0.3), (0.4, 0.7)], "silver_bright", (side * SIDE, 12.2, 68.35), "left" if side < 0 else "right", 3))
    upper = [(-30.4, 62.1), (-9.15, 62.1), (-9.15, 39.9), (-15.7, 34.3), (-30.4, 34.3)]
    lower = [(-30.4, 33.4), (-15.9, 33.4), (-15.9, 4.6), (-30.4, 4.6)]
    p += [trace(f, points, 1) for points in (upper, lower)]
    for d in (-9.0, -11.8):
        p.append(slab("speaker", 3.6, 1.2, 0.5, [(0, 0), (0, 0.1)], "hollow", (SIDE, -d, 20.9), "right", 3))
    p.append(trace(f, [(-9.8, 4.0), (-9.8, 63.0)], -1, 0.5))
    p += [slab("recess", 9.3, 6.7, 1.2, [(0, 0), (0, 0.06)], "hollow", (-SIDE, 24.6, 32.8), "left", 3),
          slab("latch", 8.6, 2.2, 1.0, [(0, 0), (0, 0.1), (0.2, 0.25)], "black", (-SIDE, 24.8, 32.8), "left", 3)]
    return p


CORNER = [(-56.8, -REAR - 0.1), (-60.0, -REAR - 0.1), (-62.6, -38.3), (-64.6, -37.4), (-66.0, -35.2), (-66.9, -30.5), (-SIDE - 0.02, -24.0)]


def rear(root, back):
    """[B] the back."""
    p = []
    plan = [(-67.1, -27.0), (-66.8, -31.0), (-66.3, -33.8), (-65.3, -36.3), (-64.0, -37.7), (-62.4, -REAR)]
    plan = [*plan, *[(-x, d) for x, d in plan[::-1]], (60, -20), (-60, -20)]
    panel = prism("panel", [(-33.0, 3.6), (-37.9, 3.6), (-REAR, 5.8), (-REAR, 60.3), (-35.95, 63.4), (-33.0, 63.4)], -70, 70, "black", "side")
    common(panel, prism("plan", plan, 0, 70, "black"))
    cut(panel, slab("recess", 82.4, 55.0, 1.2, [(0, -2.0), (0, 9)], "hollow", (16.8, REAR, 31.65), "back"))
    cut(panel, slab("recess", 14, 54.0, 1.2, [(0, -4.0), (0, 9)], "hollow", (64.8, REAR, 31.9), "back"))
    cut(panel, slab("notch", 8.0, 16.8, 1.8, [(0, -1.3), (0, 9)], "black", (-26.6, REAR, 21.6), "back", 4))  # for the finger that opens the monitor
    p.append(soften(panel, 0.3, 1, 30))
    # The bottom plate under it.
    lip = prism("lip", [(-31, 0.02), (-33.4, 0.02), (-35.3, 0.25), (-36.6, 1.1), (-37.4, 2.2), (-37.7, 3.6), (-31, 3.6)], -70, 70, "silver", "side")
    common(lip, prism("plan", plan, -1, 5, "silver"))
    common(lip, prism("round", [(-SIDE, 3.7), (-SIDE, 2.2), (-66.4, 0.7), (-65.0, 0.02), (65.0, 0.02), (66.4, 0.7), (SIDE, 2.2), (SIDE, 3.7)], -40, -20, "silver", "front"))
    p.append(soften(lip, 0.25, 2, 30))
    middle = prism("lip", [(-31, 0.02), (-34.2, 0.02), (-36.1, 0.25), (-37.4, 1.1), (-38.2, 2.2), (-38.45, 3.6), (-31, 3.6)], -70, 70, "silver", "side")
    common(middle, prism("plan", [(-34.5, -30), (-34.5, -37.6), (-29.5, -39), (30.5, -39), (35.5, -37.6), (35.5, -30)], -1, 5, "silver"))
    p.append(soften(middle, 0.2, 1, 30))

    # The hinge at the side of the monitor, in three parts, and the arm that turns with it.
    for low, high, d in ((4.9, 19.7, 38.15), (20.05, 42.65, 38.45), (43.0, 58.0, 38.15)):
        part = slab("hinge", 9.0, high - low, 0.8, [(0, -7.2), (0, -0.4), (0.4, 0)], "black", (62.4, d, (low + high) / 2), "back", 3)
        p.append(soften(common(part, prism("plan", plan, 0, 70, "black")), 0.3, 2, 30))
    p.append(slab("arm", 4.4, 4.1, 0.6, [(0, -1), (0, 0.2), (0.3, 0.45)], "black_metal", (56.1, 38.2, 31.8), "back", 3))

    # The covering, with the rest for the thumb.
    leather = REAR + 0.1
    bump = [CORNER[0], (-58.0, -39.0), (-59.6, -41.0), (-61.4, -42.2), (-65.3, -41.6), (-66.7, -37.8), CORNER[-1]]
    p.append(ilc.rear_corner(CORNER, bump, [(39.1, 0), (41.2, 0.2), (43.6, 0.52), (45.9, 0.8), (51.1, 0.97), (57.2, 1), (59.1, 0.62), (60.3, 0)], 3.6, 63.1, (60.3, 2.4)))
    x, z, ring = -43.0, 24.77, 11.35
    arc = [(x - ring * math.cos(a), z + ring * math.sin(a)) for a in np.radians(np.linspace(94, -94, 19))]
    edge = [(-37.25, 60.3), (-37.25, 49.4), (-39.6, 45.6), (-39.8, 36.7), *arc, (-39.8, 12.6), (-39.8, 3.6)]
    p.append(ilc.covering([(-a, b) for a, b in edge] + [(56.8, 3.6), (56.8, 60.3)], (0, leather, 0)))
    tilt = Matrix.Rotation(math.atan2(2.4, 2.8), 4, "X") @ TURN["back"]
    p.append(ilc.covering([(37.25, 0), (56.8, 0), (56.8, 3.6), (37.25, 3.6)], (0, leather, 60.3), tilt))
    lamp = Matrix.Rotation(math.radians(8), 4, "Z") @ TURN["back"]
    lamp_node("lamp", (-63.0, 42.2, 56.3), lamp, 0.7, root)
    p.append(ribbon("door", [(-66.3, 34.4, 4.2), (-66.3, 34.4, 39.0)], 0.35, "hollow", lambda i: (-1, 0.6, 0), 0.06))

    # The keys on the slope of the top plate.
    for x, kind in ((56.6, "delete"), (45.3, "play")):
        at, way = back(x, 68.9)
        p += button(at, way, Button(x, 68.9, 3.5, 2.8, 0.7))
        at, way = back(x, 68.9, 0.74)
        p += ilc.icon(kind, 2.7 if kind == "delete" else 2.2, at, way)
    for x, label, size in ((-22.8, "AF\nON", 1.6), (-51.6, "Q", 1.9)):
        at, way = back(x, 68.9)
        p += button(at, way, Button(x, 68.9, 3.5, 2.8, 0.7, label=label, label_size=size, ink="black", stretch=0.9))
    # Those on the black part, and the stick.
    p += button((-31.0, REAR, 54.5), "back", Button(-31.0, 54.5, 3.1, 2.6, 0.7, "black", "black_metal", "AEL", 1.75))
    p += ilc.focus_stick((-32.6, REAR, 43.1), "back", 4.8, 2.1)
    p += ilc.selector_pad((-43.0, REAR, 24.77), "back", 11.0, (5.4, 9.5), 76, 3.55, 0.4, size=1.75)
    p += button((-30.4, REAR, 9.33), "back", Button(-30.4, 9.33, 2.75, 2.3, 0.7, "black", "black_metal"))
    for z, word in ((10.4, "DISP"), (8.15, "BACK")):
        p.append(text(word, 1.7, (-34.1, REAR + 0.02, z), "back", mat="ink_white", align="LEFT", stretch=0.86))

    screen_node(root, 16.87, 31.76, 81.2, 53.8, -38.4, 2.0, glass=(16.64, 31.77, 74.2, 49.6), picture=(18.8, 31.87, 63.45, 42.3), edge=(0.7, 0.5), corner=0.9)
    # The eyecup, on the housing of the viewfinder.
    p.append(slab("neck", 31.0, 24.0, 6.0, [(0, 0), (0, 3.2)], "black", (12.43, 38.2, 75.2), "back", 5))
    p += ilc.eyecup((12.43, 40.3, 74.4), 48.2, 28.6, 13.5, 9.7, (0.0, 0.1, 9.2), 1.4, (7.2, 12.2), (26.0, 3.7, -12.45))
    return p


def bottom():
    """[B] doors, thread, screws and feet."""
    thin = lambda name, w, h, r, x, d, mat="hollow", lift=0.02: slab(name, w, h, r, [(0, 0), (0, lift)], mat, (x, -d, 0.0), "down", 4)
    p = [thin("door", 49.3, 28.2, 1.6, -36.8, -16.2), thin("door_in", 48.7, 27.6, 1.3, -36.8, -16.2, "silver", 0.035),
         thin("door_line", 0.4, 27.6, 0.1, -15.4, -16.2, "hollow", 0.05), thin("latch_gap", 7.7, 9.6, 1.2, -42.4, -16.2, "hollow", 0.05), thin("latch_in", 7.2, 9.1, 1.0, -42.4, -16.2, "silver", 0.07), thin("latch", 3.4, 8.6, 0.8, -42.4, -16.2, "silver_bright", 0.3),
         thin("contacts", 26.7, 18.9, 1.4, 39.8, -14.8), thin("contacts_in", 26.0, 18.2, 1.1, 39.8, -14.8, "black_metal", 0.05),
         lathe("tripod", [(3.75, 0.0), (3.7, 0.1), (3.3, 0.1), (3.15, -0.3)], "silver_bright", (12.24, 26.4, 0), "down", 40),
         lathe("thread", [(3.2, 0.03), (0.05, 0.03)], "hollow", (12.24, 26.4, 0), "down", 24)]
    for x, d in ((-50.3, 6.8), (55.5, -27.8)):
        p.append(lathe("hole", [(1.5, 0.03), (0.05, 0.03)], "hollow", (x, -d, 0), "down", 20))
    for x, d in ((-4.7, -8.1), (-4.7, -26.4), (7.3, -22.3), (17.2, -30.5)):
        p.append(lathe("screw", [(1.35, 0.02), (1.2, 0.15), (0.05, 0.2)], "silver_bright", (x, -d, 0), "down", 20))
    for x, d in ((-56.4, 8.3), (-62.3, -32.0), (62.2, -5.3), (62.2, -32.0)):
        p.append(lathe("foot", [(0.95, 0), (0.95, 0.3), (0.75, 0.42), (0.05, 0.42)], "silver", (x, -d, 0), "down", 16))
    return p


def release():
    """The shutter button. It is threaded for a cable."""
    at = (RELEASE[0], -RELEASE[1], DECK)
    return at, [lathe("release", [(3.7, 1.6), (3.7, 6.1), (3.55, 6.55), (3.25, 6.8), (2.2, 6.7), (1.6, 6.5), (1.25, 6.1), (1.15, 4.7)], "silver_bright", at, segments=48),
                lathe("thread", [(1.2, 5.0), (0.05, 5.0)], "hollow", at, segments=16)]


CAMERA = Camera(
    name="xt4", title="Fujifilm X-T4", size=(134.6, 92.8, 63.8), depth=37.9,
    shell=SHELL, lens=LENS, dials=[ISO, SHUTTER, EXPOSURE], build=build, release=release,
    footprint=(145.0, 74.5, -50.1), own_shadow=True,
)
