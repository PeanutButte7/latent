"""Fujifilm X-T3, in silver, with the XF18-55mm F2.8-4 R LM OIS.

Where the numbers come from:

[A] Published: 132.5 x 92.8 x 58.8 mm, 35.4 mm without what stands out (owner's manual, Specifications). The width sets the scale of
    everything below; height and depth came out by themselves and are a check.
[B] Fujifilm's own square-on pictures of the silver X-T3 without a lens from the front, back and above, at ePHOTOzine.
[C] Ken Rockwell's five photographs of a black one from below and from angles. The eight cameras of [B] and [C] were solved together from some
    35 points that are seen from two sides or more. This gives the depths, the bottom and the sides.
[D] A photograph at Mirrorless Comparison straight from the side with the grip: the profile of the grip and the rest for the thumb.

Nothing of these pictures is in the repository. See README.md.
"""

import math

import numpy as np
from mathutils import Matrix, Vector

from kit import ilc, lenses
from kit.materials import M
from kit.parts import button, command_dial, lamp_node, lug, screen_node
from kit.shapes import TURN, common, curve, cut, flat, lathe, merge, place, prism, ribbon, slab, soften, text
from kit.spec import Button, Camera, Dial, Shell

DECK = 73.4
SIDE = 64.8  # of the metal; the leather stands proud of it
LEATHER_SIDE = 66.17
BACK = 32.45  # how far behind the front the back of the top plate is
REAR = 35.1  # and the black part below it
SEAM = 63.1
AXIS = (12.85, 37.1)  # x, z of the lens
FLANGE = 3.85

# [B] the deck from above, and the grip further down. [D] how the grip grows.
SHELL = Shell(
    front_right=[(SIDE, -15), (64.76, -10.6), (64.3, -6.9), (63.65, -4.15), (62.5, -2.3), (61.06, -1.04), (59.2, -0.37), (56.6, -0.05), (54, 0)],
    front_left=[(-28.6, 0), (-30.1, 0.22), (-31.2, 0.89), (-32.3, 1.85), (-34.15, 3.1), (-36.0, 3.7), (-38.2, 4.04), (-40.45, 4.08), (-44.9, 3.71), (-50.8, 2.6),
                (-56.75, 0.52), (-60.45, -1.18), (-62.3, -2.8), (-63.57, -5.4), (-64.2, -9.1), (-64.65, -15), (-SIDE, -19)],
    grip=([(-35.0, 0), (-39.1, 0.5), (-41.1, 2.3), (-42.2, 5.4), (-43.0, 8.0), (-44.1, 9.85), (-45.2, 10.7), (-46.7, 11.35), (-48.7, 11.65), (-51.4, 11.55), (-54.2, 11.0),
           (-56.95, 9.5), (-59.0, 7.7), (-60.7, 5.4), (-61.9, 2.9), (-62.9, -0.1), (-63.9, -3.9), (-64.4, -8.1), (-64.7, -13), (-SIDE, -19)],
          [(SEAM, 0), (61.9, 0.12), (59.7, 0.35), (57.8, 0.54), (56.2, 0.67), (54.4, 0.78), (52.6, 0.86), (50.3, 0.92), (48.0, 0.96), (43.3, 1.0), (30.0, 1.0), (17.2, 0.96), (5.4, 0.92)]),
    corner_left=26,
    flare=[(63.3, 0), (SEAM, 0.95), (61.8, 1.37), (6.5, 1.37), (5.42, 1.25), (5.38, 0.95), (1.5, 0.8), (0, 0.7)],
    back_right=[(SIDE, -19), (64.7, -22), (64.3, -26.1), (63.5, -28.4), (62.4, -30.2), (60.7, -31.5), (58.8, -32.1), (55.9, -BACK)],
    back_left=[(-28, -BACK), (-42, -BACK), (-55.3, -BACK), (-58.2, -32.1), (-61.2, -31.0), (-63.1, -29.1), (-64.2, -26.15), (-64.6, -21.9), (-SIDE, -19)],
    stations=[46, 30, 15, 0, -14, -24],
    back_depth=-BACK,
    deck=[(SIDE, DECK), (-SIDE, DECK)],
    seam_low=5.4, seam=SEAM, seam_back=SEAM,
    bevel=0.6,
    foot=[(1.5, 0.0), (0.75, 0.17), (0.3, 0.6), (0.08, 1.4), (0.0, 2.6)],
)

# [B] Nothing of them turns in the app: the steps are not the X100V's.
ISO = Dial(
    node="dial_sensitivity", x=48.8, d=-16.0, z=DECK,
    neck=(11.8, 4.5), grip=(12.2, 4.65, 9.6), face=(11.45, 10.1),
    marks=[(0, "A", "ink_red"), (1, "L", "black"), (2, "160", "black"), (3, "200", "black"), (6, "400", "black"), (9, "800", "black"), (12, "1600", "black"),
           (15, "3200", "black"), (18, "6400", "black"), (21, "12800", "black"), (22, "H", "black")],
    ticks=[*range(23)], steps=23, clockwise=False, index=180, text_radius=9.45, text_size=1.75, text_stretch=0.95, tick_radius=10.25,
    tick_size=(0.75, 0.42), outward=True, lock=(2.6, 1.35), pitch=1.5,
)
SHUTTER = Dial(
    node="dial_time", x=-20.0, d=-16.0, z=DECK,
    neck=(11.8, 4.5), grip=(12.2, 4.65, 9.6), face=(11.45, 10.1),
    marks=[(0, "A", "ink_red")] + [(1 + i, mark, "black") for i, mark in enumerate(
        ("8000", "4000", "2000", "1000", "500", "250x", "125", "60", "30", "15", "8", "4", "2", "1", "T", "B"))],
    ticks=[], steps=17, clockwise=False, index=0, text_radius=10.6, text_size=1.8, text_stretch=0.9, lock=(2.6, 1.35), pitch=1.5,
)
EXPOSURE = Dial(
    node="dial_exposure", x=-51.75, d=-20.0, z=DECK,
    neck=(9.5, 0.4), grip=(10.05, 0.5, 5.0), face=(9.3, 5.6),
    marks=[(0, "0", "black"), (3, "+1", "black"), (6, "+2", "black"), (9, "+3", "black"), (12, "C", "black"),
           (-3, "-1", "black"), (-6, "-2", "black"), (-9, "-3", "black")],
    ticks=[*range(-9, 10)], steps=24, clockwise=True, index=0, text_radius=7.9, text_size=1.8, text_stretch=0.95, tick_radius=8.55, tick_size=(0.75, 0.42), pitch=1.5,
)
RELEASE = (-39.0, -4.1)  # x, d of the shutter button

# [B] the housing of the viewfinder from the front and from above, [C] and [D] its slope.
LEFT, RIGHT = ((-9.2, 79.0), (-3.3, 90.6)), ((34.8, 79.0), (28.55, 90.6))  # its flanks
HUMP_FRONT = [(-12.8, 62.7), (38.5, 62.7), (38.2, 68.5), (37.3, 73.4), (36.4, 75.8), *RIGHT, (25.8, 92.25), (-0.5, 92.25), *LEFT[::-1], (-10.8, 75.8), (-11.7, 73.4), (-12.5, 68.5)]
HUMP_SIDE = [(2.85, 62.7), (2.85, 68.4), (2.4, 79.0), (-6.3, 92.25), (-25.9, 92.0), (-36.0, 88.8), (-36.35, 88.2), (-36.35, 62.9)]
HUMP_PLAN = [(-15, 5), (-15, -36.0), (-14.6, -36.35), (39.6, -36.35), (40, -36.0), (40, 5)]
SHOE = 12.75

LENS, barrel = lenses.xf18_55(*AXIS, FLANGE)


def build(c, root, top, f):
    """The parts of this body. Returns what belongs to it, and what belongs to the barrel of the lens."""
    back = f.back
    p = []

    # --- Top [B]
    cut(top, slab("hole", 16.5, 4.2, 0.6, [(0, -12), (0, 12)], "hollow", (-37.5, 0, 66.45), "front"))
    cut(top, slab("hole", 15.2, 4.3, 0.5, [(0, -9), (0, 5)], "hollow", (-36.0, BACK, 66.5), "back"))
    p += command_dial((-37.45, 2.9, 66.6), "front", 8.2, 3.2, None, pitch=1.15)
    p += command_dial((-36.0, 27.15, 66.55), "back", 7.5, 3.0, None, pitch=1.1)
    house = ilc.hump(HUMP_FRONT, HUMP_SIDE, HUMP_PLAN)
    cut(house, slab("hole", 20.9, 6.0, 0.4, [(0, 88.7), (0, 99)], "silver", (SHOE, 38.5, 0)))  # open to the back
    p += [house, *ilc.hot_shoe(house, SHOE, -15.95, -36.0, 92.0, 21.1, 88.8, rail=(4.7, 1.2))]
    p += shoe_cover()
    p += [slab("seam", 51.4, 0.3, 0.1, [(0, -0.05), (0, 0.02)], "hollow", (12.85, -2.85, 68.45), "front", 1)]
    p += [slab("seam", 0.3, 5.4, 0.1, [(0, -0.05), (0, 0.02)], "hollow", (x, 0, 65.6), "front", 1) for x in (-13.1, 38.7)]
    p += ilc.ring_dial((ISO.x, -ISO.d, DECK), 12.0, 0.3, 4.2, [
        (27.5, film, "black"), (43.9, "BKT", "black"), (59.4, "CH", "black"), (74.6, "CL", "black"), (90.6, "S", "black"), (106.7, frames, "black"),
        (123.3, "ADV.", "black"), (139.8, (1.9, 1.9), "black"),
    ], 1.9, 0.68, lever=(-90, 6.2, 2.1, 0.9, 5.4))
    p += ilc.ring_dial((SHUTTER.x, -SHUTTER.d, DECK), 12.0, 0.3, 4.2, [
        (56.7, meter("spot"), "black"), (73.3, meter("centre"), "black"), (89.5, meter("multi"), "black"), (106.0, meter("average"), "black"),
    ], lever=(-90, 6.2, 2.1, 0.9, 5.4))
    p += collar()
    line = lambda x, d, w, h, z=DECK, mat="black": slab("index", w, h, 0.1, [(0, 0), (0, 0.02)], mat, (x, -d, z), steps=1)
    p += [line(ISO.x, -29.1, 0.75, 1.2), line(SHUTTER.x, -29.1, 0.75, 1.2), line(-40.6, EXPOSURE.d, 2.6, 0.5)]
    for (x, d), mark, (tx, td), wide in (((-35.55, -11.5), "ON", (-34.1, -13.6), 3.5), ((-38.55, -12.1), "OFF", (-39.35, -14.3), 4.5)):
        p.append(lathe("dot", [(0.5, 0.02), (0.05, 0.02)], "black", (x, -d, DECK), segments=14))
        p.append(text(mark, 1.8, (tx, -td, DECK + 0.02), turn=180, width=wide))
    fn = (-36.5, 25.2, DECK)
    p += [lathe("fn_gap", [(3.05, 0.02), (2.2, 0.02)], "hollow", fn, segments=32), lathe("fn_ring", [(3.05, 0), (3.0, 0.12), (2.6, 0.12), (2.5, 0)], "silver", fn, segments=32),
          lathe("fn", [(2.35, 0), (2.35, 0.45), (2.1, 0.6), (0.05, 0.6)], "silver", fn, segments=32),
          text("Fn", 1.6, (fn[0], fn[1], DECK + 0.63), turn=180, stretch=0.85)]
    p += slopes()

    # --- Front [B]
    p += ilc.mount((AXIS[0], 0, AXIS[1]), (30.9, 3.95), 27.2, FLANGE, boss=(-15.25, 16.95, 5.7, 3.75),
                   profile=[(31.4, -0.3), (31.2, 0.2), (30.5, 0.75), (29.4, 2.5), (28.9, 3.0), (28.5, 3.15), (27.2, 3.1)])
    p.append(slab("mount_foot", 15.7, 3.0, 0.3, [(0, -0.5), (0, 0.8), (0.2, 1.0)], "silver", (12.65, 0, 6.85), "front", 2))
    lamp = (-20.65, 0.0, 63.2)
    p += [lathe("lamp_ring", [(2.86, -0.4), (2.82, 0.1), (2.6, 0.2), (1.95, 0.2), (1.75, 0.0), (1.3, -0.4)], "black_metal", lamp, "front", 32)]
    lamp_node("lamp_front", (lamp[0], 0.25, lamp[2]), "front", 1.55, root)
    fn = (-24.75, 0, 51.7)
    p += [lathe("fn_rim", [(4.17, -0.5), (4.17, 0.15), (3.95, 0.35), (3.25, 0.45), (2.85, 0.2), (2.75, -0.4)], "silver", fn, "front", 40), lathe("gap", [(2.8, -0.2), (2.0, -0.2)], "hollow", fn, "front", 32),
          lathe("fn_front", [(2.3, -0.3), (2.3, 0.8), (2.05, 1.05), (0.05, 0.95)], "black", fn, "front", 36)]
    p += ilc.screw_cap((53.4, 0, 53.55), "front", 4.55, 1.95)
    p += ilc.focus_switch((51.85, 0, 15.7), 7.03, 1.95, size=1.55, ring=0.67)
    for part, x, wide in (("X-", 44.0, 6.1), ("T3", 50.5, 7.6)):
        p.append(text(part, 2.5, (x, -0.02, 67.9), "front", align="LEFT", width=wide))

    p += sides(f)
    p += rear(root, back)
    p += bottom()
    return p, barrel


# --- The signs on the rings below the dials -------------------------------------------------------

def film(ink):
    """The camera for films."""
    box = lambda x, y, w, h: flat("icon", [(x - w / 2, y - h / 2), (x + w / 2, y - h / 2), (x + w / 2, y + h / 2), (x - w / 2, y + h / 2)], ink, (0, 0, 0), "up")
    reel = lambda x: lathe("icon", [(0.48, 0), (0.05, 0)], ink, (x, 0.55, 0), segments=14)
    return merge([box(-0.25, -0.4, 1.8, 1.0), reel(-0.7), reel(0.3), flat("icon", [(0.75, -0.5), (1.2, -0.85), (1.2, 0.05), (0.75, -0.3)], ink, (0, 0, 0), "up")])


def frames(ink):
    """Two pictures, one over the other."""
    square = lambda x, y, w, h: [(x - w / 2, y - h / 2), (x + w / 2, y - h / 2), (x + w / 2, y + h / 2), (x - w / 2, y + h / 2)]
    return merge([ilc.groove(square(-0.4, 0.3, 1.5, 1.2), 0.22, (0, 0, 0), "up", ink), flat("icon", square(0.42, -0.3, 1.5, 1.2), ink, (0, 0, 0), "up")])


def meter(kind):
    """The signs for how the light is measured: brackets with what is in them."""
    def sign(ink):
        half, high = 1.05, 0.93
        side = lambda s: ilc.groove([(s * (half - 0.45), high), (s * half, high), (s * half, -high), (s * (half - 0.45), -high)], 0.24, (0, 0, 0), "up", ink, closed=False)
        parts = [side(-1), side(1)]
        if kind != "average":
            parts.append(lathe("icon", [(0.42, 0), (0.05, 0)], ink, segments=16))
        if kind == "centre":
            parts.append(lathe("icon", [(0.78, 0), (0.58, 0)], ink, segments=20))
        if kind == "multi":
            for x in (-1, 1):
                for y in (-1, 1):
                    parts.append(flat("icon", [(x * 0.62 - 0.16, y * 0.5 - 0.16), (x * 0.62 + 0.16, y * 0.5 - 0.16), (x * 0.62 + 0.16, y * 0.5 + 0.16), (x * 0.62 - 0.16, y * 0.5 + 0.16)], ink, (0, 0, 0), "up"))
        return merge(parts)
    return sign


# --- On the top plate ----------------------------------------------------------------------------

def shoe_cover():
    """[B] the black cover that Fujifilm's pictures of this camera have in the shoe: a tongue between the rails and a thick end behind them."""
    p = [slab("cover", 11.6, 17.0, 0.4, [(0, 88.9), (0, 92.35), (0.25, 92.6)], "black", (SHOE, 24.8, 0), steps=2),
         slab("cover_end", 20.7, 3.4, 0.5, [(0, 88.75), (0, 92.6), (0.35, 92.95)], "black", (SHOE, 34.5, 0), steps=3)]
    p += [lathe("dot", [(0.5, 92.55), (0.45, 92.95), (0.3, 93.1), (0.05, 93.1)], "black", (SHOE + 3.0 * k, 31.4, 0), segments=14) for k in (-1, 0, 1)]
    return p


def collar():
    """[B] the switch for the power, in three steps, and its lever."""
    x, y, z = at = (RELEASE[0], -RELEASE[1], DECK)
    p = [lathe("neck", [(7.45, -0.2), (7.4, 1.5), (7.15, 1.9), (6.8, 1.95)], "silver", at, segments=72),
         lathe("collar", [(6.7, 2.0), (6.95, 2.15), (6.95, 3.85), (6.75, 4.15), (6.35, 4.3), (6.25, 4.5), (6.25, 6.15), (5.95, 6.5), (4.95, 6.5), (4.6, 6.2), (4.55, 2.0)], "silver", at, segments=72),
         lathe("floor", [(4.6, 2.1), (3.0, 2.1)], "hollow", at, segments=32),
         slab("tab", 6.3, 4.0, 0.7, [(0, 5.0), (0, 7.0), (0.5, 7.4)], "silver", (x, y, z + 4.25), "front", 3)]
    for k in range(7):
        p.append(slab("rib", 0.5, 3.3, 0.15, [(0, 7.1), (0.1, 7.85)], "silver", (x + (k - 3) * 0.78, y, z + 4.25), "front", 1))
    p.append(slab("pointer", 0.95, 1.5, 0.35, [(0, 0), (0, 0.03)], "black", (x, y + 5.45, z + 6.5), steps=3))
    return p


def slopes():
    """[B] what is on the flanks of the housing: the button for the view mode, the wheel for the dioptre, the marks of the dials."""
    p = []
    at, way = ilc.slope(*LEFT, (0.47, -29.0))
    p += ilc.round_button(at, way, 2.75, 2.1, 0.4, rim="silver", mat="silver")
    at, way = ilc.slope(*LEFT, (0.80, -29.0))
    p.append(place(text("VIEWMODE", 1.1, (0, 0, 0.02), length=9.4), at, way))
    at, way = ilc.slope(*RIGHT, (0.30, -26.2))
    wheel = ilc.screw_cap(at, way, 4.35, 3.0, 30)
    for o in wheel:
        o.data.materials[0] = M["silver"]
    p += wheel
    for sign, d in (("+", -24.6), ("-", -29.2)):
        at, way = ilc.slope(*RIGHT, (0.78, d))
        p.append(place(text(sign, 1.4, (0, 0, 0.02)), at, way))
    for side, share in ((RIGHT, 0.36), (LEFT, 0.12)):
        at, way = ilc.slope(*side, (share, ISO.d))
        p += [place(slab("index", 1.45, 3.3, 0.7, [(0, 0), (0, 0.03)], "black", steps=2), at, way), place(slab("index", 0.95, 2.9, 0.45, [(0, 0.03), (0, 0.05)], "ink_white", steps=2), at, way)]
    at, way = ilc.slope(*RIGHT, (0.62, -11.8))
    p += [place(lathe("plane", [(0.92, 0.02), (0.72, 0.02)], "black", segments=24), at, way), place(slab("plane_line", 0.2, 2.9, 0.05, [(0, 0), (0, 0.025)], "black", steps=1), at, way)]
    for flank in (LEFT, RIGHT):
        at, way = ilc.slope(*flank, (0.42, -7.3))
        p.append(place(slab("microphone", 1.3, 0.75, 0.35, [(0, 0), (0, 0.03)], "hollow", steps=3), at, way))
    return p


# --- The sides and the back ----------------------------------------------------------------------

# The covering round the corner of the back at -x, the rest for the thumb on it, and how much of that there is at which height. [B] from above, [D] the heights.
CORNER = [(-53.5, -REAR - 0.1), (-56.5, -35.05), (-59.4, -34.2), (-62.0, -32.5), (-64.3, -29.6), (-65.6, -25.5), (-LEATHER_SIDE - 0.02, -19)]
REST = [(-53.5, -REAR - 0.1), (-55.0, -36.0), (-56.5, -37.1), (-57.9, -38.4), (-59.6, -39.05), (-62.4, -39.05), (-63.7, -38.2), (-64.15, -36.5), (-64.6, -32.5), (-65.7, -26.5), (-LEATHER_SIDE - 0.02, -19)]
SHARE = [(42.0, 0), (44.0, 0.07), (46.0, 0.27), (48.0, 0.52), (49.8, 0.75), (51.6, 0.92), (55.3, 1), (57.5, 0.97), (58.8, 0.85), (60.75, 0.42), (62.4, 0)]


def trace(f, points, side, width=0.35, mat="hollow"):
    """A line on the side of the body along [points] (d, z), round its corners."""
    shell = [f.outline(i, 30.0) for i in range(len(f.points))]
    half = [(d, abs(x)) for x, d in shell if x * side > 40]
    half = sorted((d, max(x for e, x in half if e == d)) for d in {d for d, _ in half})
    corner, rest = np.array(curve(CORNER, 26)), np.array(curve(REST, 26))

    def at(d, z):
        look = lambda table: float(np.interp(d, [a for a, _ in table], [b for _, b in table]))
        if side > 0 or d > -19:
            return look(half)
        share = float(np.interp(z, [a for a, _ in SHARE], [b for _, b in SHARE]))
        return look([(q[1], -q[0]) for q in corner + (rest - corner) * share if q[0] < -61])
    fine = [points[0]]
    for (a, b), (c, e) in zip(points, points[1:]):
        n = max(1, math.ceil(math.hypot(c - a, e - b) / 1.5))
        fine += [(a + (c - a) * i / n, b + (e - b) * i / n) for i in range(1, n + 1)]

    def out(i):
        d, z = fine[i]
        return Vector((side, (at(d + 0.2, z) - at(d - 0.2, z)) / 0.4, 0)).normalized()
    return ribbon("line", [(side * at(d, z), -d, z) for d, z in fine], width, mat, out, 0.1)


def sides(f):
    """[C], [D] the doors and the eyelets."""
    p = []
    for side in (-1, 1):
        eyelet = lug((side * 68.3, 12.4, 67.0), 2.95, 1.35, 2.8)
        eyelet.data.materials[0] = M["silver"]
        p.append(eyelet)
        p.append(slab("lug_foot", 7.2, 3.8, 1.0, [(0, -1.5), (0, 0.4), (0.5, 0.9)], "silver", (side * SIDE, 12.4, 67.0), "left" if side < 0 else "right", 3))
    p += [trace(f, points, -1, 0.5) for points in (
        [(-32.0, 50.2), (-5.7, 50.2), (-5.7, 8.0), (-32.0, 8.0), (-32.0, 50.2)], [(-12.1, 62.8), (-12.1, 50.2)], [(-27.6, 62.6), (-30.4, 57.9), (-32.0, 56.5), (-32.0, 50.2)])]
    p.append(trace(f, [(-6.7, 49.2), (-6.7, 8.8)], -1, 0.8))
    p += [slab("recess", 9.0, 6.4, 0.7, [(0, -0.6), (0, 0.06)], "hollow", (-LEATHER_SIDE, 21.3, 28.9), "left", 3),
          slab("latch", 8.4, 2.1, 0.5, [(0, 0), (0, 0.25), (0.25, 0.45)], "black", (-LEATHER_SIDE, 21.2, 28.9), "left", 3)]
    p += [trace(f, points, 1) for points in ([(-10.5, 5.8), (-10.5, 62.8)], [(-28.4, 5.8), (-28.4, 62.0)])]
    # Where the finger opens the door over the connectors.
    p.append(slab("door_grip", 16.5, 7.0, 2.0, [(0, -1.8), (0.4, 0.2), (1.4, 0.5)], "black", (LEATHER_SIDE, 21.0, 30.0), "right", 4))
    return p


def rear(root, back):
    """[B] the back."""
    p = []
    plan = [(-62.6, -25), (-62.0, -29.0), (-60.4, -31.8), (-58.0, -33.6), (-54.5, -REAR), (59.8, -REAR), (61.6, -34.3), (63.0, -32.7), (63.9, -30.4), (64.4, -25), (60, -20), (-60, -20)]
    panel = prism("panel", [(-31.0, 2.6), (-33.3, 2.6), (-REAR, 5.4), (-REAR, 60.9), (-32.6, 62.95), (-31.0, 62.95)], -70, 70, "black", "side")
    common(panel, prism("plan", plan, 0, 70, "black"))
    cut(panel, slab("recess", 95.0, 62.0, 0.8, [(0, -2.1), (0, 9)], "hollow", (23.2, REAR, 27.65), "back"))
    p.append(soften(panel, 0.3, 1, 30))
    # The bottom plate next to the monitor.
    lip = prism("lip", [(-30, 0.02), (-32.2, 0.02), (-33.4, 0.35), (-34.4, 1.3), (-34.9, 2.8), (-35.1, 5.45), (-30, 5.45)], -70, -24.45, "silver", "side")
    common(lip, prism("plan", [(-24.4, -20), (-24.4, -40), (-55.0, -40), (-55.0, -REAR), (-58.5, -34.2), (-61.0, -32.8), (-63.0, -30.8), (-64.4, -28.4), (-65.3, -25), (-65.65, -20)], -1, 6, "silver"))
    common(lip, prism("round", [(-65.8, 6), (-65.7, 2.6), (-65.45, 1.3), (-64.9, 0.5), (-64.0, 0.02), (-20, 0.02), (-20, 6)], -45, -15, "silver", "front"))
    p.append(soften(lip, 0.25, 2, 30))

    # The covering, with the rest for the thumb.
    leather = REAR + 0.1
    p.append(ilc.rear_corner(CORNER, REST, SHARE, 5.4, SEAM, (61.0, 2.45)))
    x, z, ring = -37.5, 24.6, 11.75
    arc = [(x - ring * math.cos(a), z + ring * math.sin(a)) for a in np.radians(np.linspace(107, -100, 21))]
    edge = [(-34.5, 61.0), (-34.5, 49.3), (-35.1, 48.3), (-37.0, 46.9), (-37.9, 44.8), (-37.9, 37.3), *[q for q in arc if q[0] < -38.0], (-39.65, 12.2), (-39.65, 5.4)]
    p.append(ilc.covering([(-a, b) for a, b in edge] + [(53.5, 5.4), (53.5, 61.0)], (0, leather, 0)))
    rise = SEAM - 61.0
    tilt = Matrix.Rotation(math.atan2(2.45, rise), 4, "X") @ TURN["back"]
    long = math.hypot(2.45, rise)
    p.append(ilc.covering([(34.5, 0), (53.5, 0), (53.5, long), (34.5, long)], (0, leather, 61.0), tilt))
    lamp = Matrix.Rotation(math.radians(4), 4, "Z") @ TURN["back"]
    lamp_node("lamp", (-60.95, 39.0, 56.0), lamp, 0.65, root)

    # The keys on the top plate.
    for x, kind in ((53.65, "delete"), (43.1, "play")):
        p += button((x, BACK, 67.85), "back", Button(x, 67.85, 3.3, 2.65, 0.8))
        p += ilc.icon(kind, 2.75 if kind == "delete" else 2.3, (x, BACK + 0.84, 67.85), "back")
    for x, label, at in ((-21.4, "AE-L", -15.2), (-50.45, "AF-L", -57.05)):
        p += button((x, BACK, 67.75), "back", Button(x, 67.75, 3.45, 2.85, 0.8))
        p.append(text(label, 1.95, (at, BACK + 0.02, 67.8), "back", width=5.0))
    # Those on the black part, and the stick.
    p += button((-30.05, REAR, 53.85), "back", Button(-30.05, 53.85, 3.0, 2.35, 0.7, "black", "black_metal", "Q", 1.95, stretch=0.95))
    p += ilc.focus_stick((-32.1, REAR, 42.8), "back", 4.75, 1.95)
    p += ilc.selector_pad((-37.3, REAR, 24.6), "back", 11.3, (5.5, 9.2), 78, 3.85, 0.8, size=1.55)
    p += button((-30.0, REAR, 10.25), "back", Button(-30.0, 10.25, 3.05, 2.4, 0.7, "black", "black_metal"))
    for z, word, wide in ((11.35, "DISP", 4.7), (9.15, "BACK", 5.3)):
        p.append(text(word, 1.65, (-33.8, REAR + 0.02, z), "back", mat="ink_white", align="LEFT", width=wide))

    # The monitor, which tilts three ways, closed. Next to it the grip to pull it by, and what holds it.
    screen_node(root, 18.65, 29.3, 85.2, 56.6, -36.7, 3.5, glass=(18.9, 29.35, 74.7, 51.3), picture=(16.4, 29.25, 63.1, 42.07), edge=(2.1, 1.5), corner=0.7)
    p.append(soften(prism("monitor_grip", [(60.0, 16.3), (63.1, 19.0), (63.1, 42.0), (60.0, 44.9)], -35.1, -33.0, "black", "front"), 0.3, 2, 30))
    for x, z, w, h in ((62.0, 51.4, 1.6, 6.0), (63.4, 34.7, 2.0, 5.6), (62.0, 7.9, 1.8, 6.4)):
        p.append(slab("holder", w, h, 0.4, [(0, -3.0), (0, 0), (0.25, 0.25)], "black", (x, 33.4, z), "back", 2))
    # The eyecup, on the housing of the viewfinder.
    p.append(slab("neck", 32.0, 24.0, 6.0, [(0, 0), (0, 2.4)], "black", (12.9, 36.0, 74.6), "back", 5))
    p += ilc.eyecup((13.2, 37.6, 74.2), 45.6, 28.3, 11.5, 9.15, (0.1, 0.5, 9.1), 2.1, None, None, waist=1.9)
    gap = [(13.3, 37.6 + h, 74.7 - r) for r, h in ((9.0, 5.0), (10.0, 5.5), (10.9, 5.85), (11.9, 6.6))]
    p.append(ribbon("eye_sensor", gap, 6.8, "window", lambda i: (0, 1, 0.7), 0.3))
    return p


def bottom():
    """[C] doors, thread, screws and feet."""
    thin = lambda name, w, h, r, x, d, mat="hollow", lift=0.02: slab(name, w, h, r, [(0, 0), (0, lift)], mat, (x, -d, 0.0), "down", 4)
    outline = [(-58.3, -1.9), (-16.3, -1.9), (-16.3, -24.7), (-30.3, -24.7), (-30.3, -30.6), (-58.3, -30.6)]
    p = [ilc.groove([(x, d) for x, d in outline], 0.4, (0, 0, -0.03), "down"),
         thin("fold", 28.0, 0.35, 0.1, -44.3, -26.4), thin("tab", 3.4, 10.6, 0.5, -60.2, -12.3), thin("tab_in", 2.7, 9.9, 0.4, -60.2, -12.3, "silver", 0.05),
         thin("latch_gap", 9.7, 6.8, 0.9, -38.2, -11.6, "hollow", 0.04), thin("latch", 8.8, 3.6, 0.6, -38.2, -10.4, "silver_bright", 0.25),
         thin("contacts", 21.8, 19.3, 1.2, 36.45, -14.6), thin("contacts_in", 21.1, 18.6, 1.0, 36.45, -14.6, "black_metal", 0.05), thin("contacts_nick", 6.8, 1.2, 0.3, 35.8, -23.3, "hollow", 0.07),
         lathe("tripod", [(3.75, 0.0), (3.7, 0.1), (3.3, 0.1), (3.15, -0.3)], "silver_bright", (12.5, 15.3, 0), "down", 40),
         lathe("thread", [(3.2, 0.03), (0.05, 0.03)], "hollow", (12.5, 15.3, 0), "down", 24)]
    for x, d in ((-59.6, 2.5), (55.3, -22.75)):
        p.append(lathe("hole", [(1.95, 0.03), (0.05, 0.03)], "hollow", (x, -d, 0), "down", 20))
    for d in (5.4, 2.0):
        p.append(thin("speaker", 3.8, 1.3, 0.5, -51.3, d, "hollow", 0.03))
    for x, d in ((16.5, -10.3), (8.1, -20.5)):
        p.append(lathe("screw", [(1.4, 0.02), (1.25, 0.15), (0.05, 0.2)], "silver_bright", (x, -d, 0), "down", 20))
    for x, d in ((-54.0, 8.0), (-62.0, -29.7), (60.3, -4.2), (58.1, -29.4)):
        p.append(lathe("foot", [(1.05, 0), (1.05, 0.5), (0.85, 0.65), (0.05, 0.65)], "silver", (x, -d, 0), "down", 16))
    return p


def release():
    """The shutter button. It is threaded for a cable."""
    at = (RELEASE[0], -RELEASE[1], DECK)
    return at, [lathe("release", [(3.65, 2.0), (3.65, 6.7), (3.5, 7.1), (3.2, 7.25), (2.2, 7.15), (1.7, 7.0), (1.4, 6.6), (1.2, 5.2)], "silver_bright", at, segments=48),
                lathe("thread", [(1.25, 5.5), (0.05, 5.5)], "hollow", at, segments=16)]


CAMERA = Camera(
    name="xt3", title="Fujifilm X-T3", size=(132.5, 92.8, 58.8), depth=REAR,
    shell=SHELL, lens=LENS, dials=[ISO, SHUTTER, EXPOSURE], build=build, release=release,
    footprint=(142.4, 74.8, -47.2), own_shadow=True,
)
