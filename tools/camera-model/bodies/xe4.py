"""Fujifilm X-E4, in silver, with the XF27mm F2.8 R WR it was sold with.

Where the numbers come from:

[A] Published: 121.3 x 72.9 x 32.7 mm (fujifilm-x.com, Specifications). The width sets the scale; the other two came out by themselves, to 0.1 mm.
[B] Fujifilm's own square-on pictures of the silver X-E4 without a lens, from the front, the back, above and both sides. Their five cameras were
    solved together from the points that are seen from two sides or more, which fit to 0.1 mm. This gives nearly everything below.
[C] A photograph of the bottom by Ken Rockwell, whose camera was found from the mount and the feet that [B] shows as well.

Nothing of these pictures is in the repository. See README.md.
"""

import math

import bmesh
import bpy
import numpy as np
from mathutils import Matrix, Vector

from kit import ilc, lenses
from kit.parts import button, lamp_node, screen_node, window
from kit.shapes import TURN, common, cut, lathe, mesh, place, prism, ribbon, slab, soften, text, toothed
from kit.spec import Button, Camera, Dial, Shell

HIGH, LOW = 72.5, 67.28  # the two levels of the deck
SIDE = 60.65
REAR = 32.62  # how far behind the front the covering of the back is
SEAM, SEAM_LOW = 57.02, 2.96
AXIS = (8.31, 32.5)  # x, z of the lens
FLANGE = 4.49
BACK_LEAN = 0.258

# [B] in front both corners are alike, and so are those at the back; there the top plate, which leans forward, is less deep at its foot than what is below it.
FRONT_CORNER = [(45, 0), (50, 0), (52, -0.05), (54, -0.25), (55.9, -0.95), (57.6, -2.05), (59.2, -3.4), (60.4, -5.15), (SIDE, -7.2), (SIDE, -12)]
BACK_CORNER = [(SIDE, -20.3), (60.4, -23.3), (59.65, -25.4), (58.6, -27.0), (57.45, -28.5), (56.05, -29.5), (54.6, -30.47), (53.1, -30.87), (48.5, -31.0), (45, -31.0)]
BACK_CORNER_LOW = [(SIDE, -20), (60.6, -23.5), (60.1, -25.7), (59.2, -27.7), (57.75, -29.3), (56.2, -30.95), (54.4, -32.24), (52, -REAR), (45, -REAR)]
mirror = lambda points: [(-x, d) for x, d in points[::-1]]
BELOW = {"back_right": BACK_CORNER_LOW, "back_left": mirror(BACK_CORNER_LOW), "back_depth": -REAR}

SHELL = Shell(
    front_right=FRONT_CORNER[::-1], front_left=mirror(FRONT_CORNER[::-1]),
    back_right=BACK_CORNER, back_left=mirror(BACK_CORNER),
    stations=[30, 10, -8, -14.1, -14.9, -30],
    back_depth=-31.0,
    lean=BACK_LEAN, lean_from=57.0,
    deck=[(SIDE, 71.4), (52.2, HIGH), (-14.1, HIGH), (-14.9, LOW), (-SIDE, LOW)],
    seam_low=SEAM_LOW, seam=SEAM, seam_back=SEAM,
    bevel=0.4,
    foot=[(1.4, 0.0), (0.85, 0.1), (0.4, 0.4), (0.1, 0.9), (0.0, 1.5)],
    sections=[(0.0, BELOW), (56.9, BELOW), (57.0, {})],
)

# [B] Neither turns in the app: the marks are not the X100V's.
TIME = Dial(
    node="dial_time", x=-22.0, d=-14.2, z=LOW,
    neck=(9.9, 0.7), grip=(10.4, 1.0, 4.65), face=(10.0, 5.2), line_radius=9.75,
    marks=[(0, "A", "ink_red")] + [(27 + 18 * k, mark, "black") for k, mark in enumerate(
        ("4000", "2000", "1000", "500", "250", "180x", "125", "60", "30", "15", "8", "4", "2", "1", "T", "B"))] + [(333, "P", "black")],
    ticks=[], steps=360, clockwise=False, index=0, text_radius=8.95, text_size=1.8, text_stretch=0.86, pitch=1.3,
)
RECESS = 66.0  # what the dial for the exposure compensation stands on
THIRD = 16.3  # degrees from one of its ticks to the next
EXPOSURE = Dial(
    node="dial_exposure", x=-50.55, d=-20.6, z=RECESS,
    neck=(8.1, 0.8), grip=(8.55, 1.0, 4.0), face=(8.2, 4.4), line_radius=7.85,
    marks=[(0, "0", "black"), (3 * THIRD, "+1", "black"), (6 * THIRD, "+2", "black"), (9 * THIRD, "+3", "black"), (180, "C", "black"),
           (-3 * THIRD, "-1", "black"), (-6 * THIRD, "-2", "black"), (-9 * THIRD, "-3", "black")],
    ticks=[180, *(k * THIRD for k in range(-9, 10))], steps=360, clockwise=True, index=0, text_radius=6.4, text_size=1.75, text_stretch=0.95,
    tick_radius=6.95, tick_size=(0.6, 0.42), pitch=1.3,
)
RELEASE = (-39.4, -7.2)  # x, d of the shutter button

LENS, barrel = lenses.xf27(*AXIS, FLANGE)


def build(c, root, top, f):
    """The parts of this body. Returns what belongs to it, and what belongs to the barrel of the lens."""
    p = deck(top)
    p += front_dial(top)
    p += collar()
    p += signs()

    # --- Front [B]
    x, z = -6.05, 67.75
    cut(top, slab("hole", 4.6, 4.5, 0.6, [(0, -1.8), (0, 5)], "hollow", (x, 0, z), "front"))
    p += window((x, 0, z), "front", 5.0, 4.9, 0.8, frame=0.75, depth=1.2, rim="black_metal")
    p.append(lathe("lamp_ring", [(2.05, -1.2), (1.9, -0.95), (1.6, -1.05)], "black_metal", (x, 0, z), "front", 28))
    lamp_node("lamp_front", (x, 0.9, z), "front", 1.6, root)
    p += name((0, -0.02, 63.55))
    p += socket()

    p += rear(root, top, f)
    p += sides(f)
    p += finder(top)
    p += bottom()
    return p, barrel


# --- The outline, to put things along it ---------------------------------------------------------

def way_round(f, a, b, z=30.0, step=0.8):
    """Points and which way is out along the outline at height [z], from the point of it next to [a] to that next to [b], both (x, d), the shorter way."""
    ring = [Vector((x, -d)) for x, d in (f.outline(i, z) for i in range(len(f.points)))]
    fine, along = [], [0.0]
    for p, q in zip(ring, ring[1:] + ring[:1]):
        n = max(1, math.ceil((q - p).length / 0.1))
        fine += [p.lerp(q, k / n) for k in range(n)]
    for p, q in zip(fine, fine[1:] + fine[:1]):
        along.append(along[-1] + (q - p).length)
    whole = along.pop()
    start, end = (along[min(range(len(fine)), key=lambda i: (fine[i] - Vector((x, -d))).length)] for x, d in (a, b))
    far = (end - start + whole / 2) % whole - whole / 2
    n = max(1, round(abs(far) / step))
    at = lambda s: fine[int(np.searchsorted(along, s % whole, "right")) - 1]
    out = []
    for k in range(n + 1):
        s = start + far * k / n
        t = at(s + 0.4) - at(s - 0.4)
        out.append((at(s), Vector((-t.y, t.x)).normalized()))
    return out


def strip(f, a, b, low, high, mat, lift=0.05):
    """A band on the outline from [a] to [b], between the heights [low] and [high]."""
    points = way_round(f, a, b)
    rows = [[(p.x + o.x * lift, p.y + o.y * lift, z) for p, o in points] for z in (low, high)]
    n = len(points)
    o = mesh("strip", rows[0] + rows[1], [(i, i + 1, n + i + 1, n + i) for i in range(n - 1)], mat)
    face = o.data.polygons[0]
    if face.normal.x * points[0][1].x + face.normal.y * points[0][1].y < 0:
        o.data.flip_normals()
    return o


def side_point(side, d):
    """A point next to the outline on the side at the depth [d]."""
    low = BACK_CORNER_LOW + [(SIDE, -12)]
    order = sorted(low, key=lambda q: q[1])
    return side * float(np.interp(d, [b for _, b in order], [a for a, _ in order])), d


def trace(f, points, side, width=0.3, mat="hollow", lift=0.06):
    """A line on the side of the body along [points] (d, z), round its corners."""
    path, normals = [], []
    for (d, z), (e, y) in zip(points, points[1:]):
        steps = way_round(f, side_point(side, d), side_point(side, e)) if abs(d - e) > 0.05 else way_round(f, side_point(side, d), side_point(side, d + 0.01))[:1] * 2
        for k, (p, o) in enumerate(steps):
            path.append(Vector((p.x, p.y, z + (y - z) * k / (len(steps) - 1))))
            normals.append(Vector((o.x, o.y, 0)))
    return ribbon("line", path, width, mat, lambda i: normals[i], lift)


# --- On the top plate ----------------------------------------------------------------------------

def deck(top):
    """[B] the step between the two levels, which makes room for a dial; the pits for the other dial and the hot shoe."""
    x, d = TIME.x, TIME.d
    round_it = [(x + 11 * math.cos(a), d + 11 * math.sin(a)) for a in np.linspace(math.radians(-45.6), math.radians(45.6), 25)]
    for outline in ([(-14.9, 1), (-10.7, 1), (-10.7, 0), (-14.3, -3.5), (-14.9, -3.5)],
                    [(-14.9, round_it[0][1]), *round_it, (-14.9, round_it[-1][1])],
                    [(-14.9, -25.3), (-14.3, -25.3), (-11.5, -27.3), (-11.5, -34), (-14.9, -34)]):
        cut(top, prism("step", outline, LOW, 80, "silver"))
    ex, ed = EXPOSURE.x, EXPOSURE.d
    cut(top, lathe("recess", [(9.05, RECESS), (9.05, 80)], "silver", (ex, -ed, 0), segments=72, cap_start=True, cap_end=True))
    p = [lathe("dial_gap", [(9.0, RECESS + 0.02), (7.0, RECESS + 0.02)], "hollow", (ex, -ed, 0), segments=48),
         lathe("dial_gap", [(10.0, LOW + 0.02), (9.0, LOW + 0.02)], "hollow", (x, -d, 0), segments=48)]
    p += shoe(top)
    return p


def shoe(top):
    """[B] the hot shoe: the steel plate, its rails and the black block with the contacts, whose front is round on one side."""
    x, wide, front, back, floor = 8.25, 22.4, -8.9, -27.9, 69.2
    middle, long = (front + back) / 2, front - back
    cut(top, slab("hole", wide, long + 6, 0.5, [(0, 68.4), (0, 80)], "silver", (x, -middle + 3, 0)))
    p = [slab("floor", wide - 0.9, long - 0.9, 0.3, [(0, 68.3), (0, floor - 0.1), (0.1, floor)], "silver_bright", (x, -middle, 0), steps=2)]
    for side in (-1, 1):
        edge = x + side * (wide / 2 - 0.45)
        p += [slab("rail_side", 1.2, long - 0.9, 0.2, [(0, floor), (0, 72.7)], "silver", (edge - side * 0.6, -middle, 0), steps=1),
              slab("rail", 4.0, long - 0.9, 0.45, [(0, 71.3), (0, 72.6), (0.25, 72.84)], "silver", (edge - side * 2.0, -middle, 0), steps=3)]
    block = [(4.45, -27.2), (12.2, -27.2), (12.2, -13.6), (11.5, -12.95), (9.2, -12.95), (6.3, -14.4), (4.9, -16.3), (4.45, -18.2)]
    p.append(soften(prism("contacts", block, floor - 0.1, floor + 0.75, "black"), 0.2, 2))
    up = floor + 0.76
    p += [lathe("hole", [(1.25, 0), (1.05, 0.1), (0.8, 0.0)], "silver", (8.3, 11.4, floor + 0.02), segments=20), lathe("hole", [(0.85, 0), (0.05, 0)], "hollow", (8.3, 11.4, floor + 0.04), segments=16)]
    p.append(lathe("contact", [(1.95, 0), (1.85, 0.15), (0.05, 0.22)], "silver_bright", (8.6, 18.0, up), segments=28))
    p += [lathe("pin", [(0.75, 0), (0.55, 0.2), (0.05, 0.28)], "silver_bright", (a, -b, up), segments=12) for a, b in ((10.8, -21.5), (10.8, -25.0), (6.3, -21.5), (6.3, -25.0), (10.8, -14.8))]
    return p


def front_dial(top):
    """[B] the dial in its slot in the front of the top plate."""
    x = -39.35
    slot = [(x - 6.9, 57.15), (x + 6.9, 57.15), (x + 6.9, 59.7), (x + 6.6, 60.0), (x - 6.6, 60.0), (x - 6.9, 59.7)]
    cut(top, prism("slot", slot, -11.5, 3, "hollow", "front"))
    at = (x, 4.95, 58.5)
    p = [toothed("dial", 6.1, -1.35, 1.35, at, "up", 0.95, 0.45, "silver_bright")]
    p += [lathe("dial_end", [(5.4, 1.35), (0.05, 1.35)], "silver", at, segments=40), lathe("dial_end", [(0.05, -1.35), (5.4, -1.35)], "silver", at, segments=40)]
    # The walls of the slot next to the dial are of metal.
    p += [slab("wall", 1.6, 2.75, 0.2, [(0, -4), (0, -0.6), (0.2, -0.4)], "silver", (x + s * 6.05, 0, 58.57), "front", 1) for s in (-1, 1)]
    return p


def collar():
    """[B] the switch for the power, whose lever is in front, and what points at the words behind it."""
    x, y, z = at = (RELEASE[0], -RELEASE[1], LOW)
    p = [lathe("collar", [(6.2, -0.1), (6.2, 0.5), (6.55, 0.65), (6.55, 3.3), (6.25, 3.6), (5.35, 3.62), (5.1, 3.4), (4.4, 3.0), (4.3, 1.6)], "silver", at, segments=72),
         lathe("floor", [(5.0, 1.7), (2.0, 1.7)], "hollow", at, segments=32)]
    lever = [(-43.3, -2.3), (-42.2, 0.1), (-41.7, 0.35), (-37.1, 0.35), (-36.6, 0.1), (-35.5, -2.3), (-37.5, -4.5), (-41.3, -4.5)]
    p.append(soften(prism("lever", lever, 67.9, 70.0, "silver"), 0.25, 2))
    p += [slab("rib", 0.62, 1.9, 0.2, [(0, 0.2), (0.22, 0.85)], "silver", (x + (k - 2.5) * 0.8, 0, 68.95), "front", 1) for k in range(6)]
    p.append(slab("pointer", 1.35, 1.3, 0.2, [(0, 6.0), (0, 7.45), (0.15, 7.65)], "silver", (x, y, 68.25), "back", 2))
    return p


def signs():
    """[B] what is printed on the deck, its two buttons and the microphones."""
    low, high = LOW + 0.02, HIGH + 0.02
    p = [text(word, 1.75, (x, -d, low), turn=180, width=wide) for word, x, d, wide in (("ON", -35.1, -15.9, 3.2), ("OFF", -39.4, -16.35, 4.0))]
    p += [slab("index", w, 0.9, r, [(0, 0), (0, 0.01)], "black", (x, -d, z), steps=3) for w, r, x, d, z in ((1.9, 0.4, -10.05, TIME.d, high), (1.75, 0.4, -40.45, EXPOSURE.d, low))]
    for x, d, letter in ((-34.3, -24.6, "Q"), (-52.5, -6.0, "")):
        at = (x, -d, LOW)
        p += [lathe("key_gap", [(2.32, 0.02), (2.1, 0.02)], "hollow", at, segments=40),
              lathe("key", [(2.18, 0), (2.18, 0.35), (1.95, 0.55), (0.05, 0.6)], "silver", at, segments=40)]
        if letter:
            p.append(text(letter, 1.9, (x, -d, LOW + 0.64), turn=180))
    p += [lathe("microphone", [(0.6, 0), (0.05, 0)], "hollow", (x, 4.7, high), segments=20) for x in (16.7, 0.1)]
    p += [ilc.groove([(0.95 * math.cos(a), 0.95 * math.sin(a)) for a in np.linspace(0, 2 * math.pi, 28, endpoint=False)], 0.32, (22.9, 13.2, high), "up", "black"),
          slab("bar", 4.0, 0.3, 0.05, [(0, 0), (0, 0.001)], "black", (22.9, 13.2, high), steps=1)]
    return p


# --- The front -----------------------------------------------------------------------------------

def name(at):
    """[B] the model's name, whose letters are of straight strokes. From the left end of the scale of x, at their foot."""
    bold, thin = 0.62, 0.32
    strokes = [([(34.7, 2.35), (35.25, 2.35), (38.55, 0.18), (39.3, 0.18)], 0.36), ([(34.6, 0.18), (35.35, 0.18), (38.5, 2.35), (39.3, 2.35)], 0.5), ([(39.62, 1.12), (40.92, 1.12)], thin),
               ([(42.05, 0.0), (42.05, 2.52)], bold), ([(42.2, 2.36), (44.9, 2.36)], thin), ([(42.2, 1.26), (44.55, 1.26)], thin), ([(42.2, 0.16), (45.05, 0.16)], thin),
               ([(48.72, 0.0), (48.72, 2.52)], bold), ([(45.7, 0.6), (49.65, 0.6)], thin), ([(45.9, 0.68), (48.4, 2.4), (48.8, 2.4)], 0.4)]
    return [ilc.groove(line, wide, at, "front", "black", closed=False) for line, wide in strokes]


def socket():
    """[B] the black base of the mount, the steel ring on it, and the button that lets go of the lens on its tongue."""
    ax, az = AXIS
    at = (ax, 0, az)
    p = [lathe("base", [(29.0, -0.3), (28.95, 1.2), (28.8, 2.4), (28.0, 3.05), (27.4, 3.07)], "black", at, "front", 112),
         lathe("flange", [(27.5, 2.9), (27.5, FLANGE - 0.15), (27.35, FLANGE), (21.6, FLANGE), (21.6, 1.4)], "silver_bright", at, "front", 112),
         lathe("mount_inside", [(21.8, 1.4), (0.05, 1.4)], "hollow", at, "front", 40),
         lathe("mount_dot", [(0.95, 0.02), (0.05, 0.02)], "ink_red", (-12.35, -FLANGE, 45.75), "front", 20)]
    for x, z in ((-3.99, 53.74), (20.62, 53.74), (-3.99, 10.97), (20.62, 10.97), (-16.42, 32.55), (33.05, 32.55)):
        where = (x, -FLANGE, z)
        p += [lathe("screw_well", [(1.75, 0.01), (1.3, 0.01)], "hollow", where, "front", 24), lathe("screw", [(1.55, 0.01), (1.45, 0.06), (0.05, 0.06)], "silver_bright", where, "front", 24)]
    p.append(lathe("lock_pin", [(0.85, 0), (0.85, 0.75), (0.7, 0.9), (0.05, 0.9)], "silver_bright", (-9.14, -FLANGE, 15.1), "front", 20))
    x, z = -15.2, 8.9
    ring = lambda a, r=28.8: (ax + r * math.cos(math.radians(a)), az + r * math.sin(math.radians(a)))
    arc = [(x + 4.75 * math.cos(math.radians(a)), z + 4.75 * math.sin(math.radians(a))) for a in range(165, 316, 15)]
    p.append(soften(prism("tongue", [ring(207), *arc, ring(238), ring(222, 25)], -0.3, 2.95, "black", "front"), 0.25, 2))
    where = (x, 0, z)
    p += [lathe("boss", [(4.75, -0.3), (4.75, 2.5), (4.5, 3.2), (3.75, 3.35), (3.6, 2.9)], "black", where, "front", 48),
          lathe("release_gap", [(3.7, 2.95), (2.5, 2.95)], "hollow", where, "front", 32)]
    knob = prism("release", [*[(x + 3.45 * math.cos(math.radians(a)), z + 3.45 * math.sin(math.radians(a))) for a in range(72, 379, 9)]], 2.8, 6.2, "black_metal", "front")
    p.append(soften(knob, 0.3, 2, 40))
    return p


# --- The back and the sides ----------------------------------------------------------------------

def rear(root, top, f):
    """[B] the back."""
    leather = bpy.data.objects["leather"]
    whole = bmesh.new()  # closed, to take the bed of the monitor out of it
    whole.from_mesh(leather.data)
    bmesh.ops.holes_fill(whole, edges=[e for e in whole.edges if e.is_boundary], sides=0)
    whole.to_mesh(leather.data)
    whole.free()
    cut(leather, slab("bed", 82.5, 52.5, 0.8, [(0, 27.6), (0, 40)], "black", (15.15, 0, 29.2), "back"))
    p = []
    # What is black round it: a band next to the covering, the corner at +x and the edge up to the top plate.
    p.append(strip(f, (-26.2, -REAR), (-27.4, -REAR), SEAM_LOW + 0.05, 56.3, "black"))
    p += [strip(f, side_point(side, d), (0, -REAR), 56.2, 56.98, "black", 0.06) for side, d in ((-1, -16.2), (1, -11.6))]
    p.append(strip(f, (57, -31), (-26.2, -REAR), 55.4, 56.3, "black"))
    p.append(strip(f, side_point(1, -27.7), (56.4, -31), 48.9, 56.3, "black"))
    p.append(strip(f, side_point(1, -26.1), (56.4, -31), SEAM_LOW + 0.05, 48.9, "black"))

    keys = ((8.95, "DRIVE\nDELETE", 12.3), (-5.99, "PLAY", -2.55), (-20.98, "AEL\nAFL", -17.7))
    for x, label, end in keys:
        at, way = f.back(x, 61.75)
        p += button(at, way, Button(x, 61.75, 2.45, 2.0, 0.9, ring_mat="hollow"))
        lines = label.split("\n")
        for k, line in enumerate(lines):
            at, way = f.back(end, 61.8 + ((len(lines) - 1) / 2 - k) * 1.72, 0.02)
            p.append(place(text(line, 1.25, (0, 0, 0), align="RIGHT", stretch=1.13, bold=0.03), at, way))
    lamp_node("lamp", tuple(f.back(-51.2, 61.6)[0]), f.back(-51.2, 61.6)[1], 0.75, root)

    p += ilc.focus_stick((-33.4, REAR, 32.5), "back", 4.0, 2.1)
    for z, label in ((21.0, "MENU\nOK"), (10.9, "DISP\nBACK")):
        p += button((-33.45, REAR, z), "back", Button(-33.45, z, 3.6, 2.85, 0.55, "black", "black_metal", label, 1.3, stretch=0.95))

    # The monitor, closed, with the lip to pull it out by.
    notch = prism("notch", [(54.4, 0), (54.4, 17.6), (55.0, 18.6), (58, 18.6), (58, 0)], -40, -27, "black", "front")
    screen_node(root, 15.3, 29.25, 80.6, 50.7, -32.6, 4.5, glass=(15.2, 29.2, 74.6, 49.8), picture=(17.85, 29.25, 62.1, 41.4), edge=(0.3, 0.3), corner=1.0, without=notch)
    p.append(slab("lip", 2.4, 11.4, 0.5, [(0, 28.0), (0, 31.9), (0.35, 32.2)], "black", (55.9, 0, 12.3), "back", 3))
    return p


def eyelet(side):
    """[B] what the strap goes through: a flat bow with a long slot."""
    out = [(59.0, -7.5), (61.2, -7.5), (62.0, -7.7), (63.9, -9.0), (64.35, -9.6), (64.6, -10.6), (64.6, -19.5), (64.35, -20.6), (63.9, -21.2), (62.0, -22.4), (61.2, -22.55), (59.0, -22.55)]
    bow = prism("eyelet", [(side * x, d) for x, d in out], 57.15, 60.05, "silver_bright")
    cut(bow, slab("hole", 6.0, 10.8, 0.8, [(0, 50), (0, 70)], "silver_bright", (side * 59.55, 14.9, 0)))
    for v in bow.data.vertices:  # flatter towards its end
        v.co.z += (58.55 - v.co.z) * 0.24 * max(0.0, abs(v.co.x) - 60.6) / 4
    return soften(bow, 0.35, 2, 40)


def sides(f):
    """[B] the eyelets, the lines in the covering and the door over the sockets."""
    p = [eyelet(-1), eyelet(1)]
    p += [trace(f, [(-15.9, SEAM_LOW + 0.1), (-15.9, 56.9)], -1, 0.6), trace(f, [(-11.1, SEAM_LOW + 0.1), (-11.1, 56.9)], 1, 0.6)]
    door = [(-11.8, 10.6), (-25.1, 10.6), (-25.1, 17.6), (-27.1, 20.0), (-27.1, 48.5), (-11.8, 48.5)]
    out = [(-11.6, 10.1), (-25.7, 10.1), (-25.7, 17.3), (-27.6, 19.7), (-27.6, 49.0), (-11.6, 49.0)]
    p += [trace(f, out, 1, 0.8, "black"), trace(f, door, 1, 0.3, lift=0.08)]
    p.append(slab("door_grip", 12.0, 1.9, 0.6, [(0, -0.6), (0, 0.5), (0.35, 0.85)], "black", (60.0, 25.9, 29.5), Matrix.Rotation(math.radians(24), 4, "Z") @ TURN["right"], 3))
    p.append(text("HDMI", 1.7, (SIDE + 0.05, 19.1, 29.4), "right", "black", width=9.0, turn=180))
    return p


def finder(top):
    """[B] the housing of the eyepiece on the leaning back, with the wheel for the dioptre and the window of the eye sensor."""
    x, z = 38.5, 63.95
    front = [(21.4, 55.6), (55.1, 55.6), (55.1, 69.4), (54.4, 71.0), (52.8, 71.6), (23.6, 71.6), (22.0, 71.0), (21.4, 69.4)]
    side = [(-20, 55.6), (-32.9, 55.6), (-33.8, 56.6), (-33.9, 58), (-33.9, 71.2), (-33.4, 71.6), (-20, 71.6)]
    plan = [(21.4, -20), (21.4, -32.4), (22.0, -33.0), (26.9, -33.2), (28.2, -33.9), (47.6, -33.9), (50.0, -31.6), (54.4, -31.6), (55.1, -31.0), (55.1, -20)]
    block = prism("finder", front, -40, -20, "black", "front")
    for solid in (prism("side", side, 20, 60, "black", "side"), prism("plan", plan, 50, 80, "black")):
        common(block, solid)
    # Next to the wheel it leans like the back of the top plate.
    cut(block, prism("lean", [(-31.7, 55), (-27.6, 72), (-40, 72), (-40, 55)], 49.7, 60, "black", "side"))
    soften(block, 0.45)
    cut(top, slab("hole", 32.4, 14.2, 1.0, [(0, 21), (0, 40)], "hollow", (38.25, 0, 64.0), "back", 3))
    cut(block, slab("hole", 2.5, 10.2, 0.4, [(0, 28.5), (0, 40)], "hollow", (52.1, 0, 64.9), "back", 2))
    cut(block, slab("hole", 4.0, 9.6, 0.5, [(0, 31.3), (0, 40)], "window", (24.8, 0, 63.4), "back", 2))
    cut(block, lathe("hole", [(6.0, 30), (6.0, 40)], "hollow", (x, 0, z), "back", 48, True, True))
    wheel = (52.1, 26.6, 64.9)
    p = [block, toothed("dioptre", 5.0, -1.0, 1.0, wheel, "right", 0.75, 0.3, "black")]
    p += [lathe("dioptre_side", [(4.8, 1.0), (0.05, 1.0)], "black", wheel, way, 32) for way in ("right", "left")]
    p += [lathe("eye_ring", [(7.85, 33.5), (7.85, 35.0), (7.6, 35.45), (7.1, 35.6), (6.6, 35.5), (6.2, 35.1), (5.95, 34.4), (5.8, 31.6), (5.5, 31.4)], "black", (x, 0, z), "back", 56),
          lathe("eye_floor", [(5.6, 31.45), (0.05, 31.45)], "black", (x, 0, z), "back", 40),
          slab("eye_glass", 10.4, 7.4, 1.0, [(0, 31.4), (0, 31.6)], "window", (x, 0, z - 0.1), "back", 3)]
    return p


def bottom():
    """[C] the door, the thread, the screws, the feet and the holes of the loudspeaker."""
    thin = lambda name, w, h, r, x, d, mat="hollow", lift=0.02: slab(name, w, h, r, [(0, 0), (0, lift)], mat, (x, -d, 0.0), "down", 4)
    square = lambda x0, x1, d0, d1, r: [(a + (x0 + x1) / 2, b + (d0 + d1) / 2) for a, b in ilc.rounded_rect(x1 - x0, d1 - d0, r, 3)]
    p = [ilc.groove(square(-53.6, -14.95, -24.6, -2.5, 1.2), 0.28, (0, 0, -0.03), "down"), ilc.groove(square(-53.5, -48.0, -14.2, -7.4, 0.5), 0.16, (0, 0, -0.03), "down")]
    p += [thin("hinge_gap", 13.5, 5.0, 0.4, -35.85, -26.95), thin("hinge", 13.0, 3.7, 0.3, -35.85, -26.55, "silver", 0.05),
          thin("latch_gap", 10.7, 6.9, 0.9, -34.45, -10.45, "hollow", 0.03), thin("latch_bed", 10.2, 6.4, 0.8, -34.45, -10.45, "silver", 0.05),
          thin("latch", 9.8, 3.8, 0.5, -34.45, -9.3, "silver_bright", 0.3), ilc.groove([(-35.3, -11.7), (-33.6, -11.7), (-34.45, -13.1)], 0.12, (0, 0, -0.07), "down")]
    p += [thin("latch_groove", 9.6, 0.22, 0.1, -34.45, d, "hollow", 0.32) for d in (-8.6, -9.9)]
    p += [lathe("tripod", [(3.8, 0.0), (3.7, 0.12), (3.3, 0.12), (3.1, -0.3)], "silver_bright", (-7.85, 16.25, 0), "down", 40), lathe("thread", [(3.15, 0.03), (0.05, 0.03)], "hollow", (-7.85, 16.25, 0), "down", 24)]
    p += [thin("speaker", 3.5, 0.9, 0.44, 53.8, d, "hollow", 0.03) for d in (-9.87, -11.84, -13.88)]
    for x, d in ((-55.6, -5.3), (-55.95, -24.55), (-5.25, -4.9), (-5.25, -10.35), (-5.3, -22.3), (9.3, -22.3), (49.3, -4.9), (49.45, -22.3)):
        p += [lathe("screw_well", [(1.6, 0.02), (1.2, 0.02)], "hollow", (x, -d, 0), "down", 24), lathe("screw", [(1.42, 0.02), (1.3, 0.12), (0.05, 0.16)], "silver_bright", (x, -d, 0), "down", 24)]
        p += [thin("cross", w, h, 0.05, x, d, "hollow", 0.18) for w, h in ((1.5, 0.38), (0.38, 1.5))]
    for x, d in ((-53.9, -2.8), (53.86, -2.8), (-53.8, -29.8), (53.86, -29.8)):
        p.append(lathe("foot", [(1.05, -1.5), (1.05, 0.3), (0.85, 0.5), (0.05, 0.5)], "silver", (x, -d, 0), "down", 20))
    return p


def release():
    """The shutter button. It is threaded for a cable."""
    at = (RELEASE[0], -RELEASE[1], LOW)
    return at, [lathe("release", [(4.1, 1.7), (4.1, 4.7), (3.8, 5.02), (2.6, 5.02), (1.5, 4.75), (1.35, 4.6), (1.3, 3.6)], "silver", at, segments=56),
                lathe("thread", [(1.35, 3.8), (0.05, 3.8)], "hollow", at, segments=16)]


CAMERA = Camera(
    name="xe4", title="Fujifilm X-E4", size=(121.3, 72.9, 32.7), depth=REAR,
    shell=SHELL, lens=LENS, dials=[TIME, EXPOSURE], build=build, release=release,
    footprint=(129.2, 33.7, -35.6), own_shadow=True,
)
