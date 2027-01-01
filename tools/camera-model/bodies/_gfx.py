"""What the Fujifilm GFX100S and the GFX50S II share, which is everything but the name on the side. There are both in black only. Each states in its own
file how it differs.

Where the numbers come from:

[A] Published: 150.0 x 104.2 x 87.2 mm for both (fujifilm-x.com, Specifications). The width sets the scale of everything below; height and depth are met to 0.2 mm.
[B] Fujifilm's own square-on pictures of the GFX100S from the front, back, above and both sides, and with the lens on from the front, above and the side. Their cameras
    were solved together from points that are seen from two sides or more, and from the published lengths of the two lenses, which they show in front of
    the same body: they fit to 0.2 mm. This gives the depths, and the outline of the grip at every height.
[C] Fujifilm's square-on pictures of the GFX50S II from the front, back, above, below and the side with the doors; the bottom of both is from here. Laid over those of the GFX100S they are
    the same but for the lens, the name on the door and the sample picture on the upper display, which has an L below RAW.

Nothing of these pictures is in the repository. See README.md.
"""

import math
from dataclasses import dataclass

import bmesh
import bpy
import numpy as np
from mathutils import Matrix, Vector

from kit import ilc
from kit.parts import button, command_dial, lamp_node, screen_node
from kit.shapes import TURN, curve, cut, flat, lathe, loft, place, prism, ribbon, slab, soften, text, toothed
from kit.spec import Button, Camera, Dial, Shell

SIDE, GRIP_SIDE = 75.0, 74.66
DECK = 87.7
SEAM_LOW, SEAM = 5.45, 72.95
AXIS = (20.15, 46.0)  # x, z of the lens
FLANGE = 9.26
MIDDLE = 20.25  # x of the viewfinder's housing
REAR = 47.7  # how far behind the front the monitor is
PLATE = 45.55  # and the plate with the controls next to it
BACK_SEAM, BACK_DECK = 43.5, 38.0  # and the top plate's back where it begins and where it ends
SLOPE = (BACK_SEAM - BACK_DECK) / (DECK - SEAM)
CROWN = [(-70, DECK), (-1.6, DECK), (-0.6, 88.05), (1.1, 88.95), (2.2, 89.2), (3.1, 89.0), (18.9, 79.25), (21.4, 78.2), (22.2, 77.7), (40, 70)]  # (d, z) of the top of the grip
CROWN_WAY = Matrix.Rotation(math.atan2(89.0 - 79.25, 18.9 - 3.1), 4, "X")  # how a part on its long slope is turned


@dataclass
class Version:
    """One of the two: what it has that the other does not."""
    name: str
    title: str
    lens: tuple  # as the functions in lenses.py return it
    front: float  # d of the furthest point of the lens
    badge: float  # z of the middle of the letters GFX on the door
    model: str = ""  # what is below them, in grey
    raw: tuple = ("RAW",)  # the lines of the sign for the kind of file on the upper display
    lift: float = 0.0


# --- The shell -----------------------------------------------------------------------------------

def between(a, b, share):
    """The outline that is [share] of the way from [a] to [b]."""
    return [tuple(p + (q - p) * share for p, q in zip(m, n)) for m, n in zip(curve(a, 70), curve(b, 70))]


# [B] the grip, from its foot round to the side: over the bottom plate, where the fingers go round it, and above them.
LOW = [(-26, 0), (-36.5, 0), (-39.2, 0.5), (-41.6, 1.9), (-43.4, 4), (-44.9, 7.2), (-46, 10.5), (-47.1, 14.3), (-48.2, 17.6), (-49.7, 20.3), (-51.7, 21.9), (-54.2, 22.65), (-57, 22.76), (-60.4, 22.35), (-64.3, 20.9), (-68.2, 18.1), (-70.6, 15.2),
       (-72.3, 12.1), (-73.6, 8.0), (-74.3, 3.8), (-74.6, 0), (-GRIP_SIDE, -6), (-GRIP_SIDE, -15)]
NECK = [(-26, 0), (-35.2, 0), (-37.4, 0.5), (-39.2, 1.9), (-40.6, 4.2), (-41.9, 7.3), (-43.4, 10.7), (-45.4, 13.4), (-48, 15.3), (-51, 16.2), (-54.5, 16.35), (-58, 15.8), (-61.5, 14.6), (-65, 12.4), (-68.3, 9.3), (-71, 5.6), (-73, 1.4), (-74.0, -3), (-74.4, -8), (-74.5, -15)]
UPPER = [(-26, 0), (-32.0, 0), (-33.9, 0.5), (-34.9, 3.9), (-35.9, 7.9), (-36.9, 11.8), (-37.9, 15.4), (-39.9, 20.0), (-41.9, 22.1), (-43.9, 23.0), (-48, 24.0), (-52, 24.4), (-55, 24.0), (-58, 22.9), (-60, 21.4), (-62, 19.7), (-64, 17.8), (-66, 15.7), (-68, 12.9),
         (-70, 9.3), (-72, 4.7), (-73, 1.8), (-74, -4.4), (-74.4, -9), (-74.5, -15)]
# The top plate where it begins, and as it ends in the curve of [CROWN], point for point. The leather below stands proud of it at the side.
BAND, RIM = zip(*[
    ((-26, 0), (-26, -1.05)), ((-31.9, 0), (-31.6, -1.05)), ((-33.7, 0.5), (-33.8, -0.6)), ((-34.9, 3.9), (-35.4, 3.7)), ((-35.9, 7.9), (-37.0, 7.7)), ((-36.9, 11.8), (-38.3, 11.5)), ((-37.9, 15.4), (-39.2, 15.0)),
    ((-39.5, 19.9), (-40.7, 19.4)), ((-41.6, 22.0), (-42.7, 21.25)), ((-44.1, 22.9), (-45.4, 22.0)), ((-49, 22.95), (-50, 21.95)), ((-54, 22.95), (-54.5, 21.85)), ((-57, 22.1), (-57, 20.9)), ((-60, 20.1), (-59.2, 18.9)),
    ((-63.3, 16.8), (-60.6, 16.2)), ((-66, 13.4), (-61.7, 12.8)), ((-68, 9), (-62.8, 8.2)), ((-69.5, 4.6), (-63.9, 3.9)), ((-70.7, 0), (-65.1, 0)), ((-71.3, -3), (-65.6, -3)), ((-71.6, -8), (-65.8, -8)), ((-71.6, -15), (-65.8, -15))])
# [B] the corner behind the grip: of the bottom plate, of the leather, with the rest for the thumb, and of the top plate.
HEEL = [(-26, -42.4), (-50, -42.4), (-60.4, -41.75), (-65.5, -41.1), (-69, -39.6), (-71.6, -37), (-73.4, -33.8), (-74.3, -30.5), (-GRIP_SIDE, -26), (-GRIP_SIDE, -15)]
HIDE = [(-26, -44.4), (-54, -44.4), (-59, -44.3), (-63, -43.8), (-66.8, -42.4), (-69.8, -40.2), (-72.3, -36.9), (-73.7, -33), (-74.4, -29), (-GRIP_SIDE, -25), (-GRIP_SIDE, -15)]
THUMB = [(-26, -44.9), (-56.2, -44.9), (-58.6, -45.4), (-60.3, -46.9), (-61.6, -49.3), (-63.0, -50.9), (-65, -51.5), (-68, -51.2), (-70.6, -50.3), (-72.0, -48.6), (-72.5, -45), (-72.9, -40), (-73.3, -35.5), (-73.9, -31), (-74.4, -26), (-74.5, -15)]
THUMB_END = [(-26, -44.5), (-62.5, -44.5), (-65.2, -44.9), (-67.2, -46.0), (-68.8, -47.4), (-70.2, -48.1), (-71.4, -47.7), (-72.3, -45.6), (-72.9, -41), (-73.5, -36), (-74.0, -31), (-74.4, -26), (-74.6, -15)]  # and its lower end
TOP_HIDE = [(-26, -45.0), (-52, -45.0), (-57, -44.7), (-62, -43.2), (-66.6, -40), (-69.8, -35.6), (-71.6, -30), (-72.3, -24), (-72.3, -15)]
BACK_BAND = [(-26, -BACK_SEAM), (-49.5, -BACK_SEAM), (-55.8, -43.1), (-61.9, -41.2), (-66.9, -37.7), (-69.9, -33.6), (-71.3, -26.6), (-71.6, -15)]
BACK_RIM = [(-26, -BACK_DECK), (-51.5, -BACK_DECK), (-56.1, -37.6), (-60.1, -36.0), (-63.1, -33.1), (-65.1, -29.1), (-65.8, -24.2), (-65.8, -15)]
# [B] the other side.
FRONT_CORNER = [(SIDE, -15), (74.95, -11.5), (74.5, -7.6), (73.0, -4.3), (70.6, -1.7), (67.7, -0.35), (64.5, 0), (60, 0)]
FRONT_RIM = [(72.3, -15), (72.05, -11.3), (70.3, -6.9), (66.8, -2.9), (62.3, -1.15), (60, -1.05)]
BACK_CORNER = [(SIDE, -15), (SIDE, -28.3), (74.8, -32.3), (73.8, -36.3), (72.4, -39.0), (70.8, -41.0), (68.6, -42.2), (65.6, -42.4), (46, -42.4)]
BACK_CORNER_BAND = [(SIDE, -15), (74.9, -28.6), (73.6, -35), (71.2, -39.3), (67.8, -42.1), (63.7, -43.3), (59, -BACK_SEAM), (46, -BACK_SEAM)]
BACK_CORNER_RIM = [(72.3, -15), (72.25, -27.3), (70.8, -32.3), (67.3, -36.2), (63.3, -37.8), (58, -BACK_DECK), (46, -BACK_DECK)]
HIGH = 91.0  # the top plate is made up to here and then cut


def crown(d):
    return float(np.interp(d, [a for a, _ in CROWN], [b for _, b in CROWN]))


def beyond(low, high, z=DECK):
    """The outline at [HIGH] of walls that go from [low] straight on through [high], which are those at the seam and at [z]."""
    return [tuple(p + (q - p) * (HIGH - SEAM) / ((z(b[1]) if callable(z) else z) - SEAM) for p, q in zip(a, b)) for a, b in zip(low, high)]


def level(z, grip, back, right=(FRONT_CORNER, BACK_CORNER), depth=-42.4):
    return z, {"front_left": grip, "back_left": back, "front_right": right[0], "back_right": right[1], "back_depth": depth}


def resampled(a, count=70):
    return curve(a, count)


TOP_RIGHT = (beyond(resampled(FRONT_CORNER), resampled(FRONT_RIM)), beyond(resampled(BACK_CORNER_BAND), resampled(BACK_CORNER_RIM)))
TOP_LEFT = (beyond(BAND, RIM, crown), beyond(resampled(BACK_BAND), resampled(BACK_RIM)))
bulged = lambda a, b: between(a, b, 0.24)  # that side is round a little
SHELL = Shell(
    front_right=FRONT_CORNER, front_left=LOW, back_right=BACK_CORNER, back_left=HIDE,
    sections=[level(0, LOW, HEEL), level(5.4, LOW, HEEL), level(5.5, LOW, HIDE), level(38, LOW, HIDE)]
    + [level(z, between(LOW, NECK, front), between(HIDE, THUMB_END, back) if z < 46.5 else between(THUMB_END, THUMB, back)) for z, front, back in (
        (40, 0.03, 0.0), (42, 0.09, 0.05), (43.5, 0.17, 0.25), (45, 0.27, 0.68), (46.5, 0.37, 0.0), (48, 0.5, 0.3), (50, 0.69, 0.75), (52, 0.85, 0.97), (54, 0.96, 1.0), (56, 1.0, 1.0))]
    + [level(z, between(NECK, UPPER, front), between(HIDE, THUMB, back)) for z, front, back in (
        (58, 0.05, 1.0), (60, 0.22, 1.0), (62, 0.51, 1.0), (64, 0.77, 1.0), (66, 0.95, 0.96), (68, 1.0, 0.84), (69.5, 1.0, 0.62))]
    + [level(71.2, UPPER, between(THUMB, TOP_HIDE, 0.85)), level(72.96, UPPER, TOP_HIDE)]
    + [level(73.02, list(BAND), BACK_BAND, (FRONT_CORNER, BACK_CORNER_BAND), -BACK_SEAM),
       level(79.0, between(BAND, TOP_LEFT[0], 0.335), between(BACK_BAND, TOP_LEFT[1], 0.335), (bulged(FRONT_CORNER, TOP_RIGHT[0]), between(BACK_CORNER_BAND, TOP_RIGHT[1], 0.335)), -(BACK_SEAM - SLOPE * 6.05)),
       level(HIGH, TOP_LEFT[0], TOP_LEFT[1], TOP_RIGHT, -(BACK_SEAM - SLOPE * (HIGH - SEAM)))],
    corner_left=64,
    stations=[45, 30, 10, -10, -23],
    back_depth=-42.4,
    deck=[(80, HIGH), (-80, HIGH)],
    seam_low=SEAM_LOW, seam=SEAM, seam_back=SEAM,
    bevel=0.3,
    foot=[(4.6, 0.0), (2.9, 0.45), (1.75, 1.2), (0.85, 2.2), (0.25, 3.2), (0.0, 4.2)],
)
GRIP_FOOT = (2.3, 1.55, 1.0, 0.45, 0.1, 0.0)  # how far in the same edge is under the grip

# [B] Nothing of it turns in the app: the marks are not the X100V's.
MODE = Dial(
    node="dial_mode", x=58.75, d=-24.4, z=DECK,
    neck=(11.55, 0.75), grip=(11.5, 0.95, 6.0), face=(10.75, 6.6),
    marks=[(k, name, "ink_white") for k, name in enumerate(("M", "A", "S", "P", "C6", "C5", "C4", "C3", "C2", "C1"))],
    ticks=[], steps=10, clockwise=True, index=180, text_radius=9.45, text_size=2.3, text_stretch=0.82, outward=True, lock=(3.15, 0.3), pitch=1.3,
)
RELEASE = Vector((-47.8, -11.9, crown(11.9)))


def solid(name, rings, mat):
    """Skins [rings], whichever way they run."""
    o = loft(name, rings, mat)
    b = bmesh.new()
    b.from_mesh(o.data)
    bmesh.ops.recalc_face_normals(b, faces=b.faces)
    b.to_mesh(o.data)
    b.free()
    return o


def disc(x, y, r, mat, at=(0, 0, 0), way="up", steps=24):
    return lathe("disc", [(r, 0), (0.02, 0)], mat, Vector(at) + (TURN[way] if isinstance(way, str) else way).to_3x3() @ Vector((x, y, 0)), way, steps)


def box(x, y, w, h, mat, at=(0, 0, 0), way="up"):
    return flat("box", [(x - w / 2, y - h / 2), (x + w / 2, y - h / 2), (x + w / 2, y + h / 2), (x - w / 2, y + h / 2)], mat, at, way)


def sign(points, mat, at, way="up"):
    area = sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(points, points[1:] + points[:1]))
    return flat("sign", points if area > 0 else points[::-1], mat, at, way)


def on_slope(x, z, lift=0.0):
    """A place on the back of the top plate, and how a part on it is turned."""
    tilt = math.atan(SLOPE)
    return Vector((x, BACK_SEAM - SLOPE * (z - SEAM), z)) + Vector((0, math.cos(tilt), math.sin(tilt))) * lift, Matrix.Rotation(tilt, 4, "X") @ TURN["back"]


def builder(v):
    def build(c, root, top, f):
        """The parts of this body. Returns what belongs to it, and what belongs to the barrel of the lens."""
        p = []
        plate = bpy.data.objects["bottom"]
        n = len(f.points)
        for k, ((inset, z), under) in enumerate(zip(SHELL.foot, GRIP_FOOT)):  # the grip's edge is less round than the body's
            for j in range(n):
                i = n - 1 - j
                x, d = f.points[i]
                share = float(np.interp(-x, [30, 44], [0, 1])) * float(np.interp(d, [-22, 6], [0, 1]))
                share = max(share, float(np.interp(-x, [62, 73], [0, 1])))
                share = max(share, float(np.interp(-x, [30, 40], [0, 1])) if d < -30 else 0.0)
                plate.data.vertices[k * n + j].co = f.at(i, z, inset + (under - inset) * share)
        cut(top, prism("above", [*curve(CROWN[1:-1], 40), CROWN[-1], (40, 99), (-70, 99), CROWN[0]], -90, 90, "silver", "side"))
        cut(top, slab("above", 130, 90, 0.5, [(0, DECK), (0, 99)], "silver", (32.6, 20, 0)))  # the ridge before the display is only as wide as the grip
        soften(top, 0.45, 2, 28)
        leather = bpy.data.objects["leather"]
        for uv in leather.data.uv_layers.active.data:  # a finer grain than that of the smaller cameras
            uv.uv *= 1.5
        p += dials(top)
        p += housing()
        p += on_top(v)
        p += front(root)
        p += sides(v, f)
        p += rear(root, f, top)
        p += bottom()
        return p, v.lens[1]
    return build


# --- On the top plate ----------------------------------------------------------------------------

def dials(top):
    """[B] the two dials of the grip, each in its slot."""
    leather = bpy.data.objects["leather"]
    b = bmesh.new()
    b.from_mesh(leather.data)
    uv = b.loops.layers.uv.active
    for face in bmesh.ops.holes_fill(b, edges=[e for e in b.edges if e.is_boundary], sides=0)["faces"]:
        for loop in face.loops:
            loop[uv].uv = loop.vert.co.xy / 16
    bmesh.ops.recalc_face_normals(b, faces=b.faces)
    b.to_mesh(leather.data)
    b.free()
    cut(leather, slab("slot", 16.2, 6.0, 0.3, [(0, 4), (0, 40)], "hollow", (-51.0, 0, 73.0), "front", 1))
    p = command_dial((-52.6, -14.6, 71.45), "front", 10.45, 2.75, None, pitch=1.95)
    p += [lathe("dial_end", [(9.6, 0), (0.05, 0)], "black", (-52.6, -14.6, 71.45 + 1.36), segments=40)]
    p.append(ribbon("lip", [(-59.2, -22.3, 69.85), (-56, -23.75, 69.85), (-52, -24.35, 69.85), (-48, -23.95, 69.85), (-43.0, -22.65, 69.85)], 0.7, "silver", lambda i: (0, -1, 0), 0.12))
    at, way = on_slope(-48.0, 79.95)
    cut(top, slab("dish", 20.6, 6.0, 1.6, [(0.9, -1.0), (0, 0.4), (0, 6)], "silver", at, way))
    at, way = on_slope(-48.0, 79.9)
    cut(top, slab("slot", 18.7, 3.75, 0.7, [(0, -9), (0, 3)], "hollow", at, way))
    p += command_dial((-48.0, 31.35, 79.75), "back", 12.1, 3.1, None, pitch=1.95)
    return p


def housing():
    """[B] the housing of the viewfinder, which has no flash, with the cover in its shoe. Outlines from front to back."""
    def ring(d, high, wide, shoulder, base, foot, lean=(0, 0, 0, 0)):
        half = [(foot[0], d + lean[0], foot[1]), (base, d + lean[1], 88.0), (shoulder[0], d + lean[2], shoulder[1]), (wide, d + lean[3], high)]
        return [(MIDDLE - x, -e, z) for x, e, z in half] + [(MIDDLE + x, -e, z) for x, e, z in half[::-1]]
    rings = [ring(0.6, 96.4, 19.95, (25.4, 90.95), 26.0, (27.9, 79.0), (-1.0, 0.25, 0.1, -0.1)),
             ring(-9, 98.8, 17.85, (25.4, 91.1), 25.95, (27.9, 79.0)), ring(-14.0, 100.1, 16.8, (25.3, 91.3), 25.7, (27, 79.0)), ring(-17.2, 100.95, 16.1, (23.9, 93.2), 24.3, (24.5, 77)),
             ring(-20.4, 101.75, 15.4, (22.35, 94.9), 22.6, (22.7, 75)), ring(-27.5, 103.6, 13.85, (22.05, 95.4), 22.2, (22.4, 71.8)), ring(-43.6, 103.6, 13.85, (22.45, 95.4), 22.5, (22.7, 71.8)),
             ring(-49.2, 101.5, 15.7, (22.45, 95.5), 22.5, (22.7, 71.8)), ring(-50.9, 100.9, 15.6, (22.45, 95.4), 22.5, (22.7, 71.8), (-0.9, 0, 0, 0)), ring(-53.0, 99.4, 14.6, (20.5, 95.0), 20.6, (21.0, 72.5), (-1.2, -0.4, 0, 0))]
    house = solid("hump", rings, "silver")
    cut(house, slab("hole", 21.0, 26, 0.6, [(0, 99.9), (0, 110)], "hollow", (MIDDLE, 44.6, 0)))
    p = [soften(house, 0.4, 2, 24)]
    p.append(slab("cover", 20.4, 18.6, 1.0, [(0, 100.0), (0, 103.55), (0.35, 103.9)], "black", (MIDDLE, 41.0, 0), steps=3))
    p += [slab("rail", 3.6, 17.2, 1.0, [(0, 0), (0, 0.03)], "hollow", (MIDDLE + s * 8.35, 40.4, 103.9), steps=3) for s in (-1, 1)]
    p += [lathe("dot", [(0.62, -0.1), (0.62, 0.25), (0.45, 0.38), (0.05, 0.38)], "black", (MIDDLE + x, 47.4, 103.9), segments=16) for x in (-3.05, 0, 3.05)]
    # On its flanks: the index of the mode dial, two microphones, the light of the upper display, and the button and the words for the finder.
    flank = lambda side, a, b: ilc.slope((MIDDLE + side * 21.95, 95.4), (MIDDLE + side * 13.85, 103.6), (a, b))
    at, way = flank(1, 0.13, -24.5)
    p.append(place(slab("index", 1.05, 2.1, 0.45, [(0, -0.3), (0, 0.04)], "ink_white", steps=4), at, way))
    for side in (-1, 1):
        at, way = ilc.slope((MIDDLE + side * 25.4, 91.1), (MIDDLE + side * 17.95, 98.6), (0.46, -8.7))
        p.append(place(slab("microphone", 2.4, 0.75, 0.35, [(0, 0.0), (0, 0.06)], "hollow", steps=4), at, way))
    at, way = ilc.slope((MIDDLE - 22.45, 95.4), (MIDDLE - 13.85, 103.6), (0.17, -44.8))
    words = text("VIEW MODE", 1.35, (0, 0, 0), mat="ink_white", width=12.4)
    p.append(place(words, at + way.to_3x3() @ Vector((0, 0, 0.05)), way))
    left = MIDDLE - 22.3
    for d, z, r, out, mat in ((-45.0, 90.8, 2.65, 0.75, "black"), (-27.7, 92.6, 1.35, 0.9, "black_metal")):
        p += [lathe("well", [(r + 0.45, 0.04), (r - 0.1, 0.04)], "hollow", (left, -d, z), "left", 32), lathe("key", [(r, 0), (r, out - 0.25), (r - 0.25, out), (0.05, out + 0.05)], mat, (left, -d, z), "left", 32)]
    wheel = (MIDDLE + 23.4, 44.0, 91.2)
    p += [toothed("dioptre", 5.45, -1.35, 1.35, wheel, "right", 1.42, 0.45, "black"), lathe("dioptre_side", [(5.05, 1.35), (3.5, 1.35), (3.45, 1.25), (3.3, 1.25), (3.25, 1.35), (0.05, 1.35)], "black", wheel, "right", 40)]
    p += [lathe("dioptre_side", [(5.05, 1.35), (0.05, 1.35)], "black", wheel, "left", 40), lathe("dioptre_seat", [(6.1, -1.6), (6.1, -0.9), (5.7, -0.7)], "silver", wheel, "right", 40)]
    face, way = Vector((wheel[0] + 1.38, wheel[1], wheel[2])), TURN["right"] @ Matrix.Rotation(math.pi / 2, 4, "Z")
    p += [box(0, 1.9, 1.3, 0.35, "ink_white", face, way), box(0, 1.9, 0.35, 1.3, "ink_white", face, way), box(0, -1.9, 1.3, 0.35, "ink_white", face, way),
          ilc.groove([(2.4 * math.cos(a), 2.4 * math.sin(a)) for a in np.radians(np.linspace(-48, 48, 9))], 0.32, face, way, "ink_white", closed=False)]
    return p


def on_top(v):
    """[B] what stands on the deck and on the slope of the grip."""
    # The switch for the power round the shutter button, and its lever.
    way = CROWN_WAY
    at = RELEASE + way.to_3x3() @ Vector((0, 0, 0.65))
    p = [lathe("collar", [(9.3, -1.2), (9.3, 0.5), (9.15, 0.7), (9.1, 1.1), (8.7, 1.5), (7.1, 2.15), (6.5, 2.5), (6.0, 2.55), (5.55, 2.2), (5.4, 0.9)], "silver", at, way, 80),
         lathe("rim", [(6.62, 2.45), (6.35, 2.6), (6.0, 2.62)], "black_metal", at, way, 80), lathe("floor", [(5.5, 1.0), (3.0, 1.0)], "hollow", at, way, 32)]
    tab = prism("tab", [(-4.6, 6.6), (4.6, 6.6), (4.2, 10.7), (3.6, 11.4), (-3.6, 11.4), (-4.2, 10.7)], -0.5, 1.2, "silver")
    for x in (-2.35, 2.35):
        cut(tab, slab("flute", 1.15, 6, 0.45, [(0, 0.5), (0, 5)], "silver", (x, -11.2, 0), steps=3))
    p.append(place(soften(tab, 0.25, 2), at, way))
    turn = way @ Matrix.Rotation(math.radians(200), 4, "Z")
    p.append(place(slab("pointer", 0.95, 2.5, 0.45, [(0, -0.1), (0.05, 0.12)], "ink_white", (0, -7.75, 1.95), Matrix.Rotation(math.radians(29), 4, "X"), 3), at, turn))
    ridge = Matrix.Rotation(-math.atan2(0.9, 1.7), 4, "X")
    for word, x, wide, mark in (("OFF", -53.2, 4.6, -49.65), ("ON", -43.2, 3.6, -45.9)):
        put = Vector((0, -0.25, crown(0.25) + 0.16))
        p += [place(text(word, 1.7, (0, 0, 0), mat="ink_white", turn=180, width=wide), put + Vector((x, 0, 0)), ridge), slab("mark", 0.9, 1.9, 0.42, [(0, -0.02), (0, 0)], "ink_white", put + Vector((mark, 0, 0)), ridge)]
    where = Vector((-59.4, -6.1, crown(6.1)))
    p += [lathe("well", [(2.95, 0.06), (2.3, 0.06)], "hollow", where, way, 40), lathe("key", [(2.42, 0), (2.42, 0.75), (2.15, 1.0), (0.05, 1.05)], "silver", where, way, 40)]
    face = where + way.to_3x3() @ Vector((0, 0, 1.08))
    sign_way = way @ Matrix.Rotation(math.pi, 4, "Z")
    p += [sign([(1.3, 1.25), (-1.25, -1.3), (1.3, -1.3)], "ink_white", face, sign_way), ilc.groove([(-1.25, -1.25), (1.25, -1.25), (1.25, 1.25), (-1.25, 1.25)], 0.2, face, sign_way, "ink_white")]
    p += [box(-0.6, 0.6, 0.95, 0.26, "ink_white", face, sign_way), box(-0.6, 0.6, 0.26, 0.95, "ink_white", face, sign_way), box(0.55, -0.65, 0.95, 0.26, "hollow", face + way.to_3x3() @ Vector((0, 0, 0.03)), sign_way)]
    for d in (-11.35, -25.9):
        at = (-56.35, -d, DECK)
        p += [lathe("well", [(3.75, 0.03), (2.9, 0.03)], "hollow", at, segments=44), lathe("key", [(3.1, 0), (3.1, 0.75), (2.75, 1.05), (0.05, 1.1)], "silver", at, segments=44)]
    # The switch for films and photographs, and what is printed round the mode dial.
    up = DECK + 0.03
    p += [slab("switch_well", 7.9, 5.9, 1.0, [(0, 0), (0, 0.02)], "hollow", (58.6, 5.8, DECK)), slab("switch", 3.6, 4.6, 0.8, [(0, 0), (0, 0.8), (0.4, 1.15)], "silver", (57.4, 6.2, DECK)), slab("switch_mark", 0.95, 3.4, 0.3, [(0, 0), (0, 0.02)], "ink_white", (57.4, 6.5, DECK + 1.15))]
    p += [text("MOVIE", 1.65, (64.65, 11.1, up), mat="ink_white", turn=180, width=7.2), text("STILL", 1.65, (53.45, 11.1, up), mat="ink_white", turn=180, width=5.9), disc(0, 0, 0.75, "ink_red", (60.0, 11.1, up)), disc(0, 0, 0.75, "ink_white", (57.65, 11.1, up))]
    p += [ilc.groove([(0.95 * math.cos(a), 0.95 * math.sin(a)) for a in np.linspace(0, 2 * math.pi, 24, endpoint=False)], 0.36, (47.9, 16.7, up), "up", "ink_white"), box(0, 0, 3.2, 0.42, "ink_white", (47.9, 16.7, up))]
    p.append(slab("dial_seat", 23.6, 23.6, 11.75, [(0, -0.1), (0, 0.4), (0.3, 0.6)], "silver", (MODE.x, -MODE.d, DECK), steps=10))
    # The light of the upper display: a lamp with its rays.
    at = (-6.2, 27.1, up)
    p += [ilc.groove([(0.72 * math.cos(a), -0.1 + 0.72 * math.sin(a)) for a in np.linspace(0, 2 * math.pi, 16, endpoint=False)], 0.3, at, "up", "ink_white"), box(0, -1.15, 0.85, 0.75, "ink_white", at)]
    p += [place(box(1.35, 0, 0.6, 0.24, "ink_white"), at, Matrix.Rotation(math.radians(a), 4, "Z")) for a in (0, 30, 60, 90, 120, 150, 180)]
    return p + display(v)


def display(v):
    """[C] the display on the shoulder, with what Fujifilm shows on it."""
    at, turn = Vector((-28.05, 19.45, DECK)), Matrix.Rotation(math.pi, 4, "Z")
    p = [slab("display_gap", 37.5, 28.9, 0.8, [(0, 0), (0, 0.03)], "hollow", at), slab("display", 37.1, 28.5, 0.7, [(0, 0), (0, 0.1), (0.1, 0.14)], "window", at)]
    at = at + Vector((0, 0, 0.17))
    # From here on x and y are as one reads it from behind the camera, from the display's middle.
    def write(body, size, x, y, wide=None, mat="ink_white", lift=0.0, bold=0.015):
        o = text(body, size, (0, 0, 0), mat=mat, width=wide, bold=bold)
        o.data.transform(Matrix.Translation((x, y, lift)))
        p.append(place(o, at, turn))
    draw = lambda x, y, w, h, mat="ink_white", lift=0.0: p.append(place(box(x, y, w, h, mat, (0, 0, lift)), at, turn))
    shape = lambda points, mat="ink_white", lift=0.0: p.append(place(sign(points, mat, (0, 0, lift)), at, turn))
    write("S.S.", 2.6, -6.9, 10.3, 5.4), write("4000", 3.7, 2.7, 10.7, 11.6, bold=0.0)
    write("F", 2.7, -5.05, 4.9, 1.8), write("5.6", 3.7, 0.35, 5.3, 7.1, bold=0.0)
    write("ISO", 2.7, -6.95, -0.45, 5.1), write("100", 3.7, 1.55, -0.05, 7.9, bold=0.0)
    for k in range(-5, 6):
        y = 0.05 + 2.38 * k
        write(str(k), 1.35, -15.35 - (0.25 if k < 0 else 0), y, 1.35 if k < 0 else 0.8)
        draw(-13.6 if k else -13.75, y, 1.1 if k else 1.4, 0.36 if k else 0.5)
        if k < 5:
            draw(-13.35, y + 0.8, 0.4, 0.36), draw(-13.35, y + 1.6, 0.4, 0.36)
    shape([(-12.7, 0.05), (-12.0, 0.4), (-11.1, 0.4), (-11.1, -0.3), (-12.0, -0.3)])
    draw(-7.5, -5.2, 5.7, 3.85), write("M", 3.0, -7.5, -5.2, 2.9, "hollow", 0.01, 0.04)
    if len(v.raw) == 1:
        shape([(-4.0, -3.95), (-3.3, -3.5), (-2.3, -3.3), (-1.3, -3.5), (-0.6, -3.95), (-0.6, -6.45), (-1.3, -6.9), (-2.3, -7.1), (-3.3, -6.9), (-4.0, -6.45)]), write(v.raw[0], 1.9, -2.3, -5.2, 2.95, "hollow", 0.01, 0.04)
    else:
        write(v.raw[0], 1.55, -2.3, -4.05, 3.2, bold=0.05), draw(-2.3, -6.15, 3.3, 1.85), write(v.raw[1], 1.35, -2.3, -6.15, 1.1, "hollow", 0.01, 0.05)
    write("SF", 2.8, 1.05, -5.2, 2.2, bold=0.05)
    p.append(place(ilc.groove([(6.3, -5.9), (4.4, -5.9), (4.2, -5.0), (4.2, -4.3), (5.8, -3.8), (7.9, -4.0), (7.9, -5.2)], 0.34, (0, 0, 0), "up", "ink_white", closed=False), at, turn))
    shape([(3.6, -6.8), (3.6, -5.9), (5.5, -6.8)]), draw(8.15, -6.3, 0.42, 1.6)
    shape([(9.8, -7.1), (9.8, -3.6), (10.9, -3.6), (10.9, -3.3), (12.1, -3.3), (12.1, -3.6), (13.2, -3.6), (13.2, -3.9), (15.5, -3.9), (15.5, -5.2), (14.9, -5.8), (14.9, -6.9), (13.2, -6.9), (13.2, -7.1)])
    write("STD", 1.9, 12.4, -5.35, 4.3, "hollow", 0.01, 0.03)
    for x, label, full in ((-8.45, "1", True), (-5.45, "2", False)):
        card = [(x - 1.1, -8.45), (x + 0.6, -8.45), (x + 1.1, -9.0), (x + 1.1, -11.55), (x - 1.1, -11.55)]
        if full:
            shape(card)
        else:
            p.append(place(ilc.groove([(a * 0.93 + x * 0.07, b * 0.95 - 0.5) for a, b in card], 0.24, (0, 0, 0), "up", "ink_white"), at, turn))
        write(label, 1.95, x, -10.0, 0.95, "hollow" if full else "ink_white", 0.01, 0.05)
    shape([(-9.1, -12.95), (-8.45, -11.95), (-7.8, -12.95)])
    write("9999", 1.9, -0.65, -10.75, 6.6, bold=0.03)
    p.append(place(ilc.groove([(12.45, -10.3), (15.65, -10.3), (15.65, -11.85), (12.45, -11.85)], 0.18, (0, 0, 0), "up", "ink_white"), at, turn))
    for k in range(5):
        draw(12.95 + 0.54 * k, -11.07, 0.3, 1.0)
    draw(12.2, -11.07, 0.3, 0.7)
    return p


def release():
    """The shutter button."""
    return tuple(RELEASE), [lathe("release", [(4.95, 0.9), (4.95, 3.3), (4.65, 3.7), (3.8, 3.85), (0.05, 3.9)], "silver", RELEASE, CROWN_WAY, 56)]


# --- The front -----------------------------------------------------------------------------------

def front(root):
    """[B] the mount with what lets go of the lens, a button, and the lamp."""
    ax, az = AXIS
    p = ilc.mount((ax, 0, az), (39.4, 8.3), 38.0, FLANGE, profile=[(40.45, -0.4), (40.35, 0.4), (39.8, 7.7), (39.5, 8.2), (38.05, 8.25)])
    p.append(lathe("mount_inside", [(32.1, 3.4), (0.05, 3.4)], "hollow", (ax, 0, az), "front", 40))
    x, z = -18.0, 17.9
    ring = lambda a, r=39.0: (ax + r * math.cos(math.radians(a)), az + r * math.sin(math.radians(a)))
    arc = lambda r: [(x + r * math.cos(math.radians(a)), z + r * math.sin(math.radians(a))) for a in range(160, 286, 12)]
    p.append(soften(prism("tongue", [ring(196.5), *arc(7.2), ring(248), ring(222, 37)], -0.3, 4.3, "silver", "front"), 0.3, 2))
    p.append(soften(prism("tongue", [ring(206), (x - 4.2, z + 3.7), *arc(5.75), ring(240), ring(222, 37)], 4.0, 6.0, "silver", "front"), 0.3, 2))
    p.append(lathe("release_gap", [(4.35, 6.03), (3.0, 6.03)], "hollow", (x, 0, z), "front", 40))
    knob = lathe("release", [(3.85, 5.5), (3.85, 7.9), (3.55, 8.2), (0.05, 8.2)], "black_metal", (0, 0, 0), "up", 44)
    cut(knob, slab("groove", 20, 3.4, 0.4, [(0, 7.2), (0, 9)], "black_metal", (0, 3.1, 0), steps=2))
    p.append(place(knob, (x, 0, z), Matrix.Rotation(math.radians(37), 4, "Y") @ TURN["front"]))
    at = (-24.85, 0, 49.85)
    p.append(soften(prism("tongue", [(-23, 46.6), (-19, 46.0), (-19, 53.4), (-23, 53.0)], -0.3, 1.0, "silver", "front"), 0.3, 1))
    p += [lathe("key_ring", [(5.2, -0.3), (5.1, 0.8), (4.7, 1.1), (4.0, 0.9), (3.6, 0.2)], "silver", at, "front", 56), lathe("key_gap", [(3.9, 0.35), (3.0, 0.35)], "hollow", at, "front", 40),
          lathe("key", [(3.45, 0), (3.45, 1.2), (3.1, 1.55), (0.05, 1.7)], "silver", at, "front", 48)]
    at = (61.55, 0.5, 80.15)
    p.append(lathe("lamp_ring", [(4.2, 0.02), (3.5, 0.06), (3.4, 0.3), (2.9, 0.36), (2.6, 0.1), (2.2, -0.1), (1.7, -0.3), (1.6, -0.6)], "black_metal", at, "front", 44))
    lamp_node("lamp_front", at, "front", 1.65, root)
    return p


# --- The sides and the back ----------------------------------------------------------------------

def trace(f, points, side, width=0.3, mat="hollow", lift=0.08):
    """A line on the side of the body along [points] (d, z)."""
    fine = [points[0]]
    for (a, b), (c, e) in zip(points, points[1:]):
        n = max(1, math.ceil(math.hypot(c - a, e - b) / 2.0))
        fine += [(a + (c - a) * i / n, b + (e - b) * i / n) for i in range(1, n + 1)]
    path, normals = [], []
    for d, z in fine:
        half = sorted({round(-y, 3): abs(x) for x, y, _ in (f.at(i, z) for i in range(len(f.points))) if x * side > 63}.items())
        look = lambda e: float(np.interp(e, [a for a, _ in half], [b for _, b in half]))
        path.append(Vector((side * look(d), -d, z)))
        normals.append(Vector((side, (look(d + 0.4) - look(d - 0.4)) / 0.8, 0)).normalized())
    return ribbon("line", path, width, mat, lambda i: normals[i], lift)


def rounded(points, r, steps=4):
    """[points] with round corners, closed."""
    out = []
    for i, b in enumerate(points):
        a, c = Vector(points[i - 1]), Vector(points[(i + 1) % len(points)])
        b = Vector(b)
        s, e = b + (a - b).normalized() * r, b + (c - b).normalized() * r
        out += [tuple(s * (1 - t) ** 2 + b * 2 * t * (1 - t) + e * t ** 2) for t in np.linspace(0, 1, steps)]
    return out + out[:1]


def eyelet(side):
    """[B] what the strap goes through: a tongue with a hole."""
    x, d, z = (76.6, -12.2, 82.35) if side > 0 else (-70.75, -24.4, 82.4)
    r, start = 3.5, side * (70.0 if side > 0 else 64.0)
    out = [(start, z - 4.05), (x - side * 1.6, z - 4.0)] + [(x + side * r * math.cos(a), z + (r + 0.3) * math.sin(a)) for a in np.radians(np.linspace(-72, 72, 15))] + [(x - side * 1.6, z + 4.0), (start, z + 4.05)]
    tongue = prism("eyelet", out, d - 1.75, d + 1.75, "silver_bright", "front")
    cut(tongue, lathe("hole", [(1.85, -9), (1.85, 9)], "silver_bright", (x, -d, z), "front", 28, True, True))
    foot = prism("eyelet_foot", [(start, z - 4.0), (x - side * 2.9, z - 3.95), (x - side * 3.1, z + 3.95), (start, z + 4.0)], d - 2.15, d + 2.15, "silver_bright", "front")
    return [soften(tongue, 0.4, 2, 40), soften(foot, 0.3, 2, 40)]


def badge(v, x):
    """[C] GFX on the door, in wide letters of straight strokes, and below it what else the name of the camera says."""
    way = TURN["right"] @ Matrix.Rotation(math.pi / 2, 4, "Z")
    at = lambda z: (x, 27.2, z)
    put = lambda lines, s=1.0, dx=0.0: [[((a - 6.65) * s + dx, (b - 1.2) * s) for a, b in line] for line in lines]
    letters = put([[(4.05, 2.15), (1.1, 2.15), (0.45, 1.85), (0.25, 1.2), (0.45, 0.55), (1.1, 0.25), (3.85, 0.25), (3.85, 1.25), (2.1, 1.25)], [(8.55, 2.15), (5.6, 2.15), (5.0, 1.75), (4.95, 0.0)], [(5.0, 1.12), (8.3, 1.12)],
                   [(8.95, 2.3), (9.8, 2.2), (12.5, 0.2), (13.3, 0.1)], [(8.95, 0.1), (9.8, 0.2), (12.5, 2.2), (13.3, 2.3)]])
    p = [ilc.groove(line, 0.5, at(v.badge), way, "ink_white", closed=False) for line in letters]
    if v.model:  # 50S II
        figures = [[(5.35, 1.75), (2.95, 1.75), (2.95, 1.05), (4.6, 1.05), (5.25, 0.85), (5.25, 0.4), (4.6, 0.2), (2.75, 0.2)], [(9.9, 1.5), (9.9, 1.35)], [(9.75, 1.25), (10.0, 1.25)]]
        nought = [(6.6, 0.2), (8.0, 0.2), (8.6, 0.5), (8.6, 1.45), (8.0, 1.75), (6.6, 1.75), (6.0, 1.45), (6.0, 0.5)]
        small = [(11.05, 1.25), (9.6, 1.25), (9.4, 1.0), (9.6, 0.75), (10.85, 0.7), (11.05, 0.45), (10.85, 0.2), (9.35, 0.2)]
        numeral = [[(11.6, 1.8), (13.3, 1.8)], [(11.6, 0.15), (13.3, 0.15)], [(12.1, 1.8), (12.1, 0.15)], [(12.8, 1.8), (12.8, 0.15)]]
        low = lambda line: [(a - 6.65, b - 0.98) for a, b in line]
        z = v.badge - 3.2
        p += [ilc.groove(low(line), wide, at(z), way, "badge", closed=False) for line, wide in ((figures[0], 0.36), (small, 0.32), *[(line, 0.28) for line in numeral])]
        p.append(ilc.groove(low(nought), 0.36, at(z), way, "badge"))
    return p


def sides(v, f):
    """[B] the doors, the latch, the caps and the eyelets."""
    p = [*eyelet(-1), *eyelet(1)]
    p.append(trace(f, [(-41.1, 5.5), (-41.1, 72.9)], 1, 3.9, "silver", 0.05))
    for door in ([(-15.3, 72.0), (-15.3, 59.3), (-19.9, 54.0), (-19.9, 45.55), (-38.7, 45.55), (-38.7, 72.0)], [(-19.9, 44.3), (-38.7, 44.3), (-38.7, 6.65), (-19.9, 6.65)]):
        p.append(trace(f, rounded(door, 0.7), 1, 0.34))
    p.append(text("HDMI", 1.6, (SIDE + 0.05, 27.2, 41.55), TURN["right"] @ Matrix.Rotation(math.pi / 2, 4, "Z"), "silver", width=8.6))
    p += badge(v, SIDE + 0.12)
    # The other side: the door of the cards and a cap.
    p.append(trace(f, rounded([(-14.6, 69.0), (-14.6, 11.1), (-41.1, 11.1), (-41.1, 69.0)], 2.4)[5:], -1, 0.3))
    p.append(trace(f, [(-14.95, 11.0), (-14.95, 69.1)], -1, 0.75))
    p.append(trace(f, [(-13.9, 5.5), (-13.9, 60.6)], -1, 0.5, "silver", 0.04))
    flap = [(-0.3, 71.2), (-0.3, 61.7), (-1.8, 60.85), (-14.1, 60.85), (-14.1, 72.1), (-1.8, 72.1), (-0.3, 71.2)]
    p += [trace(f, flap, -1, 0.3), trace(f, [(-1.2, 71.8), (0.3, 70.4), (0.5, 66.5), (0.3, 62.6), (-1.2, 61.0)], -1, 1.0)]
    way = TURN["left"] @ Matrix.Rotation(-math.pi / 2, 4, "Z")
    at = (-GRIP_SIDE, 28.7, 39.8)
    p += [slab("latch_gap", 5.9, 9.6, 1.0, [(0, -0.2), (0, 0.06)], "hollow", at, way), slab("latch", 1.75, 8.6, 0.7, [(0, 0), (0, 0.12), (0.1, 0.18)], "silver", at, way), slab("latch", 1.9, 8.7, 0.6, [(0, 0), (0, 0.12)], "black", (at[0], at[1] + 1.85, at[2]), way)]
    return p


def rear(root, f, top):
    """[B] the back."""
    p = []
    # The plate with the controls, the edge above it and the monitor, and how the bottom plate goes on below.
    plate = prism("panel", [(-18.6, -40), (-18.6, -PLATE + 0.7), (-19.2, -PLATE), (-32.75, -PLATE), (-32.75, -40)], SEAM_LOW, 71.6, "silver")
    p.append(soften(plate, 0.15, 1, 40))
    edge = [(-39, 72.95), (-44.9, 72.95), (-45.6, 72.3), (-45.6, 71.6), (-44.7, 70.6), (-39, 70.6)]
    p.append(soften(prism("edge", edge, -32.75, 63.0, "silver", "side"), 0.2, 1, 30))
    heel = prism("heel", [(-18.6, -38), (-18.6, -45.3), (-19.3, -PLATE), (-32.0, -PLATE), (-35.2, -45.0), (-38.5, -43.6), (-42, -42.5), (-47, -42.2), (-47, -38)], 0.0, SEAM_LOW, "silver")
    cut(heel, prism("round", [(-47, -1), (-47, 4.4), (-43.9, 3.6), (-41.6, 1.8), (-39.6, 0.6), (-37, 0.1), (-34, -1)], -60, 0, "silver", "side"))
    p.append(soften(heel, 0.25, 2, 30))
    p.append(ribbon("seam", [(-32.75, PLATE, 71.5), (-32.75, PLATE, SEAM_LOW)], 0.22, "hollow", lambda i: (0, 1, 0), 0.03))
    p.append(slab("gap", 87.0, 71.2, 1.4, [(0, 0), (0, 0.05)], "hollow", (24.9, 42.42, 35.9), "back", 3))

    # The keys on the slope of the top plate.
    for x, label, z, r in ((61.3, "", 80.2, 2.95), (50.2, "delete", 80.4, 2.95), (-27.8, "AF\nON", 80.15, 3.0)):
        at, way = on_slope(x, z)
        p += button(at, way, Button(x, z, r + 0.7, r, 1.0, "silver", "hollow", label if len(label) == 5 else "", 1.85, stretch=1.0))
        if label == "delete":
            p += ilc.icon("delete", 2.7, at + way.to_3x3() @ Vector((0, 0, 1.05)), way, "ink_white")
    at, way = on_slope(61.4, 75.35, 0.05)
    p.append(place(text("DRIVE", 1.65, (0, 0, 0), mat="ink_white", width=6.3), at, way))
    p += focus_switch(*on_slope(-12.3, 80.4))
    # Those on the plate, and the stick.
    p.append(lathe("stick_rise", [(6.2, 0.0), (5.8, 0.25), (5.1, 0.45), (4.9, 0.3)], "silver", (-25.7, PLATE, 63.65), "back", 56))
    p += ilc.focus_stick((-25.7, PLATE + 0.35, 63.65), "back", 5.0, 3.3)
    star = [(-25.7 + r * math.cos(a), 63.65 + r * math.sin(a)) for r, count in ((2.65, 12), (1.15, 6), (0.0, 1)) for a in np.linspace(0, 2 * math.pi, count, endpoint=False)]
    p += [lathe("nub", [(0.42, 0), (0.25, 0.28), (0.02, 0.32)], "black_metal", (x, PLATE + 2.05, z), "back", 8) for x, z in star]
    for z, r, label in ((50.8, 3.0, "AEL"), (38.5, 3.95, "MENU\nOK"), (26.35, 3.0, ""), (14.1, 3.0, "play")):
        p += button((-25.65, PLATE, z), "back", Button(-25.65, z, r + 0.6, r, 1.0, "silver", "hollow", label if label != "play" else "", 1.55, stretch=1.0))
        if label == "play":
            p += ilc.icon("play", 2.1, (-25.65, PLATE + 1.05, z), "back", "ink_white")
    p.append(text("DISP/BACK", 1.55, (-25.65, PLATE + 0.04, 20.95), "back", "ink_white", width=11.6))
    # On the rest for the thumb.
    for x, z, kind in ((-68.4, 61.95, "Q"), (-68.6, 54.5, "")):
        near = min((f.at(i, z) for i in range(f.half, len(f.points)) if f.points[i][0] < -60), key=lambda q: abs(q[0] - x))
        at = Vector((x, near[1] - (0.9 if kind else 0.35), z))
        if kind:
            way = Matrix.Rotation(math.radians(-10), 4, "Z") @ TURN["back"]
            p += [lathe("seat", [(3.65, -0.8), (3.6, 0.35), (3.35, 0.5), (3.0, 0.4), (2.9, -0.2)], "silver", at, way, 48), *button(at, way, Button(x, z, 3.0, 2.55, 0.85, "silver", "hollow", "Q", 1.85, stretch=1.0))]
        else:
            lamp_node("lamp", at, "back", 0.7, root)

    # The monitor, closed with its picture outwards, and its hinge.
    below = prism("slope", [(-60, -5), (-41, -5), (-41, 0.4), (-44.3, 0.55), (-REAR, 5.7), (-60, 6.6)], -60, 90, "black", "side")
    screen_node(root, 24.55, 35.4, 83.9, 69.7, -REAR, REAR - 42.4, glass=(25.4, 37.5, 66.9, 51.0), picture=(25.4, 37.5, 65.4, 43.6), edge=(3.05, 3.3), corner=1.8, without=below)
    hinge = [(64.6, 49.2), (66.6, 47.6), (68.6, 46.6), (70.0, 45.2), (70.1, 43.0), (69.4, 41.6), (69.4, 34.6), (70.1, 33.2), (70.1, 25.2), (69.2, 23.8), (67.4, 22.6), (64.6, 20.4)]
    p += [soften(prism("hinge", hinge, -45.4, -41.5, "silver", "front"), 0.6, 2, 30), soften(prism("lever", [(68.8, 35.0), (70.7, 35.0), (70.9, 37.9), (70.7, 40.8), (68.8, 40.8)], -44.4, -41.6, "silver", "front"), 0.3, 2)]
    for low, high in ((58.4, 65.9), (4.3, 11.9)):
        p.append(soften(prism("hinge", [(65.4, low), (67.4, low), (68.1, low + 1.4), (68.1, high - 0.6), (67.6, high), (65.4, high)], -45.2, -41.5, "silver", "front"), 0.25, 1))
    return p + finder()


def focus_switch(at, way):
    """[B] the switch for the focus mode, at S, with its lever, and the letters next to it."""
    p = [lathe("focus", [(4.6, -0.6), (4.6, 0.7), (4.35, 1.0), (3.35, 2.1), (3.2, 2.2), (0.05, 2.2)], "silver", (0, 0, 0), "up", 56)]
    arm = soften(prism("lever", [(2.0, -1.9), (6.1, -1.75), (6.5, -1.2), (6.5, 1.2), (6.1, 1.75), (2.0, 1.9)], 0.35, 2.3, "silver"), 0.3, 2)
    turn = Matrix.Rotation(math.radians(-19), 4, "Z")
    p += [place(arm, (0, 0, 0), turn)] + [place(slab("rib", 2.9, 0.4, 0.15, [(0, 2.2), (0.12, 2.75)], "silver", (4.6, y, 0), steps=1), (0, 0, 0), turn) for y in (-1.0, 0, 1.0)]
    p.append(place(slab("mark", 1.9, 0.75, 0.3, [(0, -0.05), (0, 0.05)], "ink_white", (-3.85, 0, 1.62), Matrix.Rotation(math.radians(-47), 4, "Y"), 2), (0, 0, 0), Matrix.Rotation(math.radians(-22), 4, "Z")))
    p += [text(letter, 1.75, (x, y, 0.05), mat="ink_white") for letter, x, y in (("S", -5.35, 2.4), ("C", -6.15, -0.3), ("M", -5.55, -3.1))]
    return [place(o, at, way) for o in p]


def finder():
    """[B] the neck of the eyecup, the eyecup and the bar below it."""
    p = [slab("neck", 34, 24.4, 6, [(0, 0), (0, 5.0)], "hollow", (MIDDLE, 50.0, 86.6), "back", 4)]
    p += ilc.eyecup((MIDDLE - 0.3, 54.3, 85.1), 48.4, 28.7, 13.4, 10.3, (-0.85, -0.75, 9.55), 1.75, (6.8, 11.2), None)
    p += [slab("grip", 5.4, 5.8, 1.2, [(0, 0), (0.2, 0.5)], "black", (MIDDLE + side * 23.65, 57.6, 87.6), TURN["right" if side > 0 else "left"], 3) for side in (-1, 1)]
    bar = [(-13.1, -1.7), (13.1, -1.7), (13.1, 0.0), (10.9, 1.95), (3.9, 1.95), (3.2, 0.9), (-3.2, 0.9), (-3.9, 1.95), (-10.9, 1.95), (-13.1, 0.0)]
    p.append(soften(prism("foot", [(MIDDLE + a, 72.75 + b) for a, b in bar], -63.1, -54.0, "black", "front"), 0.3, 2, 30))
    return p


def bottom():
    """[B] doors, thread, screws and feet."""
    thin = lambda name, w, h, r, x, d, mat="hollow", lift=0.02: slab(name, w, h, r, [(0, 0), (0, lift)], mat, (x, -d, 0.0), "down", 4)
    line = lambda points, wide, closed=True: ilc.groove(points, wide, (0, 0, -0.03), "down", closed=closed)
    door = [(-65.6, 8.4), (-52.4, 8.4), (-50.0, 7.4), (-48.2, 5.2), (-44.2, -2.2), (-42.6, -4.0), (-41.0, -4.7), (-36.9, -4.7), (-35.9, -5.6), (-35.9, -35.5), (-36.9, -36.4), (-60.0, -36.4), (-64.0, -35.4), (-67.0, -32.8), (-68.9, -29.0), (-70.3, -22.0), (-71.7, -10.0), (-72.0, -3.0), (-71.3, 1.0), (-68.0, 7.2)]
    p = [line(door, 0.5), line([(-42.6, -5.4), (-42.6, -35.2)], 0.25, False), slab("door_step", 5.4, 30.0, 0.5, [(0, 0), (0, 0.02)], "black", (-39.6, 20.6, 0), "down", 2)]
    p += [thin("latch_gap", 6.6, 9.6, 1.0, -64.3, -14.5, "hollow", 0.04), thin("latch", 1.8, 8.4, 0.5, -64.2, -14.5, "silver", 0.35)]
    p.append(line(rounded([(-14.7, -4.8), (54.5, -4.8), (54.5, -37.3), (-14.7, -37.3)], 6.5, 6)[:-1], 0.16))
    grooves = [((-5.0, 17.1), -7.35), ((23, 45.1), -7.35), ((-5.0, 17.1), -9.85), ((23, 45.1), -9.85), *[((-11.7, 51.7), d) for d in (-12.3, -14.8, -17.3, -19.85, -22.35)], ((-11.7, 12), -24.9), ((28.1, 51.7), -24.9), ((-11.7, 12), -27.4), ((28.1, 51.7), -27.4),
               *[((a, b), d) for d in (-29.95, -32.45, -35.0) for a, b in ((-7, 12), (28.1, 47.1))]]
    p += [thin("groove", b - a, 1.05, 0.5, (a + b) / 2, d, "black", 0.025) for (a, b), d in grooves]
    p += [lathe("tripod", [(3.75, 0.0), (3.7, 0.12), (3.2, 0.12), (3.0, -0.3)], "silver_bright", (20.1, 30.1, 0), "down", 40), lathe("thread", [(3.05, 0.03), (0.05, 0.03)], "hollow", (20.1, 30.1, 0), "down", 24)]
    for x, d in ((-8, -8.5), (20.1, -8.5), (48.2, -8.5), (-10, -31.1), (50.2, -31.1), (15.1, -25.8), (25.1, -25.8), (15.1, -34.2), (25.1, -34.2), (-32.4, -6.4), (-32.4, -23.8)):
        p += [lathe("screw_well", [(1.7, 0.03), (1.3, 0.03)], "hollow", (x, -d, 0), "down", 20), lathe("screw", [(1.45, 0.03), (1.35, 0.12), (0.05, 0.14)], "black_metal", (x, -d, 0), "down", 20)]
        p += [thin("cross", w, h, 0.05, x, d, "hollow", 0.16) for w, h in ((1.5, 0.4), (0.4, 1.5))]
    p += [lathe("hole", [(1.75 if x < 0 else 2.0, 0.03), (0.05, 0.03)], "hollow", (x, -d, 0), "down", 24) for x, d in ((-55.1, 18.6), (57.3, -34.7))]
    p += [thin("vent", 3.9, 1.6, 0.75, -24.3, d) for d in (-36.4, -39.2)]
    for x, d in ((-60.2, 17.6), (65.2, -7.0), (65.2, -34.4), (-32.4, -38.1)):
        p.append(lathe("foot", [(1.0, 0), (1.0, 0.2), (0.8, 0.3), (0.05, 0.3)], "black", (x, -d, 0), "down", 20))
    return p


def camera(v):
    return Camera(
        name=v.name, title=v.title, size=(150.0, 104.2, 87.2), depth=REAR,
        shell=SHELL, lens=v.lens[0], dials=[MODE], build=builder(v), release=release,
        footprint=(160, v.front + 1, -65.5), own_shadow=True, dress={"silver": "paint", "knurl": "knurl_black", "badge": "leaf"}, lift=v.lift,
    )
