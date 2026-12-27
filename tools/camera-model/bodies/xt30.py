"""Fujifilm X-T30, in silver, with the XC15-45mm F3.5-5.6 OIS PZ.

Where the numbers come from:

[A] Published: 118.4 x 82.8 x 46.8 mm, 31.9 mm without what stands out (fujifilm-x.com, Specifications). Width and height set the scale of
    everything below; the depth came out by itself and is a check.
[B] Fujifilm's own square-on pictures of the silver X-T30 from the front, back, above and the side, from its press room.
[C] Square-on pictures of the X-T30 II, which has the same body, from all six sides. Their six cameras were solved together from some 45 points that
    are seen from two sides or more, and those of [B] then from the same points: they fit to 0.1 mm. This gives the depths, the grip and the bottom.
    Only the monitor of the II is thicker, by 0.6 mm; here it is the one of [B].

Nothing of these pictures is in the repository. See README.md.
"""

import math

import bmesh
import bpy
import numpy as np
from mathutils import Matrix, Vector

from kit import ilc, lenses
from kit.parts import button, command_dial, lamp_node, screen_node, window
from kit.shapes import TURN, common, curve, cut, flat, lathe, loft, merge, place, prism, ribbon, slab, soften, text, toothed
from kit.spec import Button, Camera, Dial, Shell

DECK = 71.0
SIDE = 59.1  # of the metal; the leather stands proud of it
LEATHER_SIDE = 59.3
REAR = 31.95  # how far behind the front the covering of the back is
SEAM, SEAM_BACK = 53.4, 55.5
AXIS = (7.88, 32.5)  # x, z of the lens
FLANGE = 4.1
FRONT_LEAN = 1.2 / 17.7  # the top plate gets narrower to the top on all sides
SIDE_LEAN = 0.8 / 17.7
BACK_LEAN = 0.23

FRONT_CORNER = [(49, 0), (50.8, -0.25), (52, -0.65), (53, -1.05), (54, -1.6), (55, -2.25), (56, -3.0), (57, -4.1), (58, -5.7), (58.75, -8.2), (59.0, -11)]  # both in front

# [B], [C] the body from above, and the grip further down. [C] how the grip grows.
SHELL = Shell(
    front_right=[(SIDE, -15), *FRONT_CORNER[::-1]],
    front_left=[(-32, 0), (-40, 0), *[(-x, d) for x, d in FRONT_CORNER], (-SIDE, -15)],
    grip=([(-32, 0), (-35, 0.1), (-36.8, 0.5), (-38.2, 1.35), (-39.3, 2.55), (-40.3, 3.7), (-41.3, 4.75), (-42.4, 5.7), (-43.6, 6.45), (-45.0, 6.75), (-46.4, 6.65), (-47.6, 6.2),
           (-49.2, 5.4), (-51, 4.3), (-53, 2.8), (-54.6, 1.25), (-56, -0.5), (-57.1, -2.4), (-58.1, -5), (-58.7, -8.3), (-59.05, -11.5), (-SIDE, -15)],
          [(51.8, 0), (49.8, 0.06), (47.7, 0.245), (45.6, 0.435), (43.5, 0.585), (42.0, 0.675), (40.0, 0.765), (38.0, 0.86), (36.0, 0.93), (34.0, 0.965), (32.0, 0.99), (29.0, 1.0), (4.7, 1.0), (1.4, 0.86), (0, 0.78)]),
    corner_left=30,
    flare=[(SEAM + 0.1, 0), (SEAM - 0.1, 0.2), (4.7, 0.2), (4.6, 0)],
    back_right=[(SIDE, -15), (SIDE, -19.5), (58.7, -23), (58, -25.7), (57, -27.5), (55.8, -28.8), (54, -30.0), (52, -30.8), (49.5, -31.2), (46, -31.3)],
    back_left=[(-28, -31.3), (-42, -31.3), (-46, -31.2), (-50, -30.8), (-53, -29.7), (-55.5, -27.8), (-57.3, -25.2), (-58.5, -21.8), (-SIDE, -18.5), (-SIDE, -15)],
    stations=[40, 20, 0, -14, -24],
    back_depth=-31.3,
    lean=BACK_LEAN, lean_from=SEAM,
    deck=[(SIDE, DECK), (-SIDE, DECK)],
    seam_low=4.65, seam=SEAM, seam_back=SEAM_BACK, seam_step=(-24.6, -24.0),
    bevel=0.6,
    foot=[(1.6, 0.0), (0.9, 0.15), (0.4, 0.55), (0.12, 1.4), (0.0, 2.6)],
)

# [B] Nothing of them turns in the app: the marks are not the X100V's.
DRIVE = Dial(
    node="dial_drive", x=41.7, d=-14.1, z=DECK,
    neck=(8.8, 1.4), grip=(9.45, 1.6, 6.2), face=(9.1, 6.5),
    marks=[(0, "S", "black"), (1, "CL", "black"), (2, "CH", "black"), (3, "BKT1", "black"), (4, "BKT2", "black"), (-1, "Adv.1", "black"), (-2, "Adv.2", "black")],
    ticks=[], steps=12, clockwise=True, index=180, text_radius=8.65, text_size=1.85, text_stretch=0.76, outward=True, pitch=1.5,
)
TIME = Dial(
    node="dial_time", x=-22.1, d=-14.05, z=DECK,
    neck=(8.8, 1.4), grip=(9.45, 1.6, 6.2), face=(9.1, 6.5),
    marks=[(0, "A", "ink_red")] + [(degrees, mark, "black") for degrees, mark in (
        (25.5, "4000"), (43, "2000"), (61, "1000"), (79.5, "500"), (97.5, "250"), (115.5, "180x"), (134, "125"), (152.5, "60"), (171, "30"),
        (189, "15"), (207, "8"), (225.5, "4"), (244, "2"), (262, "1"), (280.5, "T"), (299, "B"))],
    ticks=[], steps=360, clockwise=False, index=0, text_radius=8.6, text_size=1.7, text_stretch=0.76, pitch=1.5,
)
RECESS = 68.45  # what the dial for the exposure compensation stands on
THIRD = 16.3  # degrees from one of its ticks to the next
EXPOSURE = Dial(
    node="dial_exposure", x=-49.35, d=-17.85, z=RECESS,
    neck=(8.0, 0.25), grip=(8.5, 0.3, 4.6), face=(8.15, 4.85),
    marks=[(0, "0", "black"), (3 * THIRD, "+1", "black"), (6 * THIRD, "+2", "black"), (9 * THIRD, "+3", "black"), (180, "C", "black"),
           (-3 * THIRD, "-1", "black"), (-6 * THIRD, "-2", "black"), (-9 * THIRD, "-3", "black")],
    ticks=[180, *(k * THIRD for k in range(-9, 10))], steps=360, clockwise=True, index=0, text_radius=6.75, text_size=1.7, text_stretch=0.95,
    tick_radius=7.3, tick_size=(0.55, 0.42), pitch=1.5,
)
RELEASE = (-37.35, -7.8)  # x, d of the shutter button

# [B] the housing of the viewfinder, with the flash in it, from the front and [C] from the side.
LEFT, RIGHT = ((-13.35, 70.5), (-4.5, 82.8)), ((29.05, 70.5), (20.2, 82.8))  # its flanks
HUMP_FRONT = [(-16.85, 53.5), (32.55, 53.5), (31.75, 63.3), *RIGHT, *LEFT[::-1], (-16.05, 63.3)]
HUMP_SIDE = [(1.1, 53.5), (1.1, 59.2), (4.3, 63.2), (4.3, 70.8), (-2.35, 82.8), (-29.0, 82.8), (-29.55, 79.0), (-30.3, 71.0), (-32.0, 55.55), (-30.5, 55.5), (-30.5, 53.5)]
HUMP_PLAN = [(-22, 5), (-22, -32), (38, -32), (38, 5)]

LENS, barrel = lenses.xc15_45(*AXIS, FLANGE)


def ahead(x, z, lift=0.0):
    """A place on the front of the top plate, and how a part on it has to be turned."""
    tilt = math.atan(FRONT_LEAN)
    way = Matrix.Rotation(-tilt, 4, "X") @ TURN["front"]
    return Vector((x, (z - SEAM) * FRONT_LEAN, z)) + Vector((0, -math.cos(tilt), math.sin(tilt))) * lift, way


def build(c, root, top, f):
    """The parts of this body. Returns what belongs to it, and what belongs to the barrel of the lens."""
    p = []
    narrow(top)

    # --- Top [B]
    cut(top, slab("hole", 11.9, 3.8, 0.5, [(0, -9), (0, 5)], "hollow", (-34.65, 0, 60.8), "front"))
    cut(top, slab("hole", 11.7, 3.5, 0.5, [(0, -9), (0, 5)], "hollow", (-34.55, 29.2, 62.55), "back"))
    p += window(*ahead(-34.65, 60.8), 13.4, 4.8, 0.9, frame=0.85, depth=0.5)
    p += window(*f.back(-34.55, 62.55), 13.8, 4.75, 0.9, frame=1.0, depth=0.5)
    p += command_dial((-34.6, 7.0, 60.8), "front", 7.65, 2.9, None, pitch=1.05)
    p += command_dial((-34.5, 23.2, 62.55), "back", 7.4, 2.9, None, pitch=1.05)
    round_it = [(EXPOSURE.x + 9.05 * math.cos(a), EXPOSURE.d + 9.05 * math.sin(a)) for a in np.radians(np.linspace(-50, 145, 40))]
    cut(top, prism("recess", [(-44.75, -40), (-44.75, -26.7), *round_it, (-57.4, -13.7), (-70, -13.7), (-70, -40)], RECESS, 80, "silver"))
    p.append(lathe("dial_gap", [(9.0, RECESS + 0.02), (7.0, RECESS + 0.02)], "hollow", (EXPOSURE.x, -EXPOSURE.d, 0), segments=48))

    house = ilc.hump(HUMP_FRONT, HUMP_SIDE, HUMP_PLAN)
    p += [house, *ilc.hot_shoe(house, 7.85, -10.85, -29.05, 83.75, 21.1, 80.4, rail=(4.2, 1.2), block=(7.6, -16.2, -28.6))]
    p += apron()
    p += seams()
    for dial, angle, tip in ((DRIVE, 24.4, 14.1), (TIME, 136.0, 14.8)):
        at = (dial.x, -dial.d, DECK)
        p.append(lathe("ring", [(9.65, -0.1), (9.65, 0.75), (9.15, 1.45), (8.4, 1.5)], "silver", at, segments=72))
        p.append(lever(at, angle, 8.6, tip))
    p += collar()
    p += signs()

    # --- Front [B]
    p += ilc.mount((AXIS[0], 0, AXIS[1]), (27.7, 1.5), 27.55, FLANGE, profile=[(27.95, -0.3), (27.95, 0.9), (27.55, 1.35)])
    p.append(lathe("mount_inside", [(21.8, 1.4), (0.05, 1.4)], "hollow", (AXIS[0], 0, AXIS[1]), "front", 40))
    p += unlock()
    at, way = ahead(-20.7, 60.85)
    p.append(lathe("lamp_ring", [(2.75, -0.4), (2.7, 0.08), (2.45, 0.12), (2.3, -0.1), (1.75, -0.35), (1.5, -0.5)], "black_metal", at, way, 36))
    lamp_node("lamp_front", tuple(at), way, 1.55, root)
    p += ilc.focus_switch((43.5, 0, 15.7), 6.8, 2.5, size=1.5, ring=0.67)
    at, way = ahead(33.7, 61.8, 0.02)
    p += name(at, way)

    p += sides(f)
    p += rear(root, f)
    p += bottom()
    return p, barrel


def narrow(top):
    """[B], [C] the front and the sides of the top plate lean inwards; the back does so already."""
    for v in top.data.vertices:
        up, d = max(0.0, v.co.z - SEAM), -v.co.y
        v.co.x -= math.copysign(SIDE_LEAN * up, v.co.x) * min(1.0, abs(v.co.x) / 50)
        v.co.y += FRONT_LEAN * up * max(0.0, min(1.0, (d + 14) / 12))


def solid(name, rings, mat):
    """Skins [rings], whichever way they run."""
    o = loft(name, rings, mat)
    b = bmesh.new()
    b.from_mesh(o.data)
    bmesh.ops.recalc_face_normals(b, faces=b.faces)
    b.to_mesh(o.data)
    b.free()
    return o


def name(at, way):
    """[B] the model's name, whose letters are of straight strokes. [at]: its left end, half way up."""
    strokes = [[(0, 1.95), (0.8, 1.95), (3.2, 0.25), (4.0, 0.25)], [(0, 0.25), (0.8, 0.25), (3.2, 1.95), (4.0, 1.95)], [(4.35, 1.05), (5.5, 1.05)],
               [(5.7, 1.95), (8.9, 1.95)], [(7.3, 1.95), (7.3, 0)],
               [(9.4, 1.95), (11.85, 1.95), (12.1, 1.75), (12.1, 1.3), (11.85, 1.1), (9.7, 1.1)], [(11.85, 1.1), (12.1, 0.9), (12.1, 0.45), (11.85, 0.25), (9.4, 0.25)]]
    nought = [(13.3, 0.25), (15.3, 0.25), (15.65, 0.55), (15.65, 1.65), (15.3, 1.95), (13.3, 1.95), (12.95, 1.65), (12.95, 0.55)]
    put = lambda points: [(x, y - 1.1) for x, y in points]
    return [ilc.groove(put(line), 0.5, at, way, "black", closed=False) for line in strokes] + [ilc.groove(put(nought), 0.5, at, way, "black")]


# --- On the top plate ----------------------------------------------------------------------------

def lever(at, angle, near, tip):
    """[B] the levers below two of the dials, for the flash and the automatic mode: they get narrower outwards and are hollow on top."""
    turn = Matrix.Rotation(math.radians(angle), 4, "Z")
    outline = [(near, -2.4), (tip - 0.7, -1.6), (tip, -0.95), (tip, 0.95), (tip - 0.7, 1.6), (near, 2.4)]
    arm = prism("lever", [(x, -y) for x, y in outline], 0.35, 3.5, "silver")
    cut(arm, prism("hollow", [(near + 1.4, 1.3), (tip - 1.3, 0.85), (tip - 1.3, -0.85), (near + 1.4, -1.3)], 3.0, 4.5, "silver"))
    return place(soften(arm, 0.3, 2), at, turn)


def collar():
    """[B] the switch for the power, and its lever."""
    x, y, z = at = (RELEASE[0], -RELEASE[1], DECK)
    p = [lathe("collar", [(5.85, -0.1), (5.85, 0.4), (5.7, 0.65), (5.3, 1.9), (5.25, 3.35), (5.0, 3.65), (4.2, 3.7), (3.85, 3.4), (3.8, 1.6)], "silver", at, segments=72),
         lathe("floor", [(3.9, 1.7), (2.0, 1.7)], "hollow", at, segments=32),
         slab("tab", 4.0, 2.5, 0.5, [(0, 4.0), (0, 6.1), (0.3, 6.4)], "silver", (x, y, z + 2.0), "front", 3)]
    p += [slab("rib", 0.55, 2.2, 0.2, [(0, 6.3), (0.12, 6.85)], "silver", (x + (k - 1.5) * 1.0, y, z + 2.0), "front", 2) for k in range(4)]
    p.append(slab("pointer", 0.95, 2.4, 0.25, [(0, 4.5), (0, 5.8), (0.2, 6.0)], "silver", (x - 0.1, y, z + 1.7), "back", 2))
    return p


def signs():
    """[B] what is printed on the deck and on the dial at +x, the button Fn and the marks for the dials."""
    top = DECK + 0.02
    dot = lambda x, d, r=0.5: lathe("dot", [(r, 0), (0.05, 0)], "black", (x, -d, top), segments=16)
    p = [dot(-34.75, -14.25), dot(-37.1, -14.65), dot(-36.1, -20.85), dot(-33.95, -24.3)]
    p += [text(word, 1.75, (x, -d, top), turn=180, width=wide) for word, x, d, wide in (("ON", -33.85, -15.6, 2.75), ("OFF", -37.75, -16.15, 3.4), ("AUTO", -37.6, -24.4, 5.5))]
    fn = (-48.7, 5.4, DECK)
    p += [lathe("fn_ring", [(2.75, 0), (2.7, 0.1), (2.55, 0.1), (2.5, 0.02), (2.3, 0.02)], "hollow", fn, segments=40),
          lathe("fn", [(2.4, 0), (2.4, 0.25), (2.2, 0.4), (0.05, 0.4)], "silver", fn, segments=40),
          text("Fn", 1.75, (fn[0], fn[1], DECK + 0.43), turn=180, stretch=0.9)]
    # The marks: a little post, a bar on the flank of the housing and one on the deck.
    p += [slab("post", 3.2, 1.9, 0.75, [(0, -0.1), (0, 1.4), (0.18, 1.6)], "silver", (29.95, 14.1, DECK), steps=5), slab("index", 2.75, 1.4, 0.55, [(0, 1.6), (0, 1.63)], "black", (29.95, 14.1, DECK), steps=5)]
    at, way = ilc.slope(*LEFT, (0.32, TIME.d))
    p.append(place(slab("index", 1.3, 4.6, 0.3, [(0, 0), (0, 0.03)], "black", steps=2), at, way))
    p.append(slab("index", 2.4, 0.85, 0.3, [(0, 0), (0, 0.02)], "black", (-39.0, -EXPOSURE.d, DECK), steps=2))
    # Where the sensor is, the flash, and which way its lever goes.
    x, y = 53.7, 13.7
    p += [ilc.groove([(0.95 * math.cos(a), 0.95 * math.sin(a)) for a in np.linspace(0, 2 * math.pi, 24, endpoint=False)], 0.3, (x, y, top), "up", "black"),
          slab("bar", 3.2, 0.3, 0.05, [(0, 0), (0, 0.001)], "black", (x, y, top), steps=1)]
    bolt = [(0.35, -1.5), (-0.55, -1.5), (-0.75, 0.2), (-0.05, 0.05), (-0.3, 0.75), (-0.85, 0.6), (0.05, 1.75), (1.0, 0.95), (0.4, 0.85), (0.75, -0.65), (0.0, -0.45)]
    p.append(flat("flash", bolt[::-1] if area(bolt) < 0 else bolt, "black", (56.0, 19.7, top), Matrix.Rotation(math.radians(8), 4, "Z")))
    way = np.array([(55.0, 21.7), (54.4, 22.7), (53.5, 23.6), (52.7, 24.2)])
    p.append(ilc.groove([tuple(q) for q in way], 0.35, (0, 0, top), "up", "black", closed=False))
    head = [(53.55, 23.0), (52.65, 23.9), (51.85, 25.0)]
    head = [(51.8, 25.1), (52.6, 23.35), (53.5, 24.4)]
    p.append(flat("arrow", head if area(head) > 0 else head[::-1], "black", (0, 0, top), "up"))
    # The pictures on the dial, which stand like its words.
    square = lambda x, y, w, h: [(x - w / 2, y - h / 2), (x + w / 2, y - h / 2), (x + w / 2, y + h / 2), (x - w / 2, y + h / 2)]
    box = lambda *a: flat("icon", square(*a), "black", (0, 0, 0), "up")
    disc = lambda x, y, r: lathe("icon", [(r, 0), (0.05, 0)], "black", (x, y, 0), segments=16)
    film = merge([box(0.1, -0.5, 1.75, 1.15), flat("icon", [(-0.7, -0.5), (-1.35, -1.05), (-1.35, 0.05)], "black", (0, 0, 0), "up"), disc(-0.35, 0.72, 0.62), disc(0.85, 0.72, 0.62)])
    frames = merge([ilc.groove(square(0.35, 0.4, 1.7, 1.7), 0.25, (0, 0, 0), "up", "black"), box(-0.1, -0.05, 1.1, 1.1), ilc.groove(square(-0.4, -0.4, 1.7, 1.7), 0.25, (0, 0, 0), "up", "black")])
    wide = ilc.groove([(-1.6, -0.85), (-0.55, -0.6), (0.55, -0.6), (1.6, -0.85), (1.6, 0.85), (0.55, 0.6), (-0.55, 0.6), (-1.6, 0.85)], 0.25, (0, 0, 0), "up", "black")
    for sign, step, r in ((film, 5, 7.3), (frames, -3, 7.0), (wide, -4, 7.0)):
        a = math.radians(180 - step * 30)
        p.append(place(sign, (DRIVE.x + r * math.cos(a), -DRIVE.d + r * math.sin(a), DECK + DRIVE.face[1] + 0.02), Matrix.Rotation(a, 4, "Z")))
    return p


def area(points):
    return sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(points, points[1:] + points[:1]))


def seams():
    """[B], [C] the gaps round the flash, which is folded into the housing: in front, on the flanks and at the back."""
    p = [slab("seam", 42.0, 0.22, 0.05, [(0, -0.05), (0, 0.02)], "hollow", (7.85, -4.3, 70.3), "front", 1),
         slab("seam", 47.2, 0.25, 0.05, [(0, -0.05), (0, 0.02)], "hollow", (7.85, -4.33, 63.45), "front", 1)]
    p += [slab("seam", 4.6, 0.25, 0.05, [(0, -0.05), (0, 0.02)], "hollow", (x, 29.58, 78.9), "back", 1) for x in (-5.0, 20.7)]
    for flank, side in ((LEFT, -1), (RIGHT, 1)):
        share = lambda z: (z - flank[0][1]) / (flank[1][1] - flank[0][1])
        path = [ilc.slope(*flank, (share(z), d))[0] for d, z in ((4.2, 70.3), (0.6, 70.3), (-1.35, 72.55), (-24.15, 72.55), (-27.0, 78.3), (-27.7, 78.85), (-29.5, 78.9))]
        out = ilc.slope(*flank, (0.5, 0))[1].to_3x3() @ Vector((0, 0, 1))
        p.append(ribbon("seam", path, 0.16, "hollow", lambda i, out=out: out))
    return p


# --- The front -----------------------------------------------------------------------------------

def apron():
    """[B] the plate round the mount, which goes on from the housing of the viewfinder, with the two microphones."""
    x = AXIS[0]
    left = [(-16.35, 59.0), (-16.85, 53.4), (-18.68, 42.5), (-19.65, 34.8), (-19.75, 30.5)]
    plate = prism("apron", [*left, (-10, 26), (2 * x + 10, 26), *[(2 * x - a, b) for a, b in left[::-1]]], -0.6, 1.25, "silver", "front")
    return [soften(plate, 0.3, 2)] + [lathe("microphone", [(0.72, 0.02), (0.05, 0.02)], "hollow", (at, -1.25, 57.5), "front", 20) for at in (-9.17, 25.0)]


def unlock():
    """[B], [C] the button that lets go of the lens, on its black tongue."""
    x, z = -15.75, 8.9
    at = (x, 0, z)
    ring = lambda a, r=27.0: (AXIS[0] + r * math.cos(math.radians(a)), AXIS[1] + r * math.sin(math.radians(a)))
    arc = [(x + 4.7 * math.cos(math.radians(a)), z + 4.7 * math.sin(math.radians(a))) for a in range(170, 331, 16)]
    tongue = prism("tongue", [ring(197), *arc, ring(231), ring(214, 24)], -0.3, 3.55, "black", "front")
    return [soften(tongue, 0.25, 2),
            lathe("boss", [(4.72, -0.3), (4.72, 3.4), (4.45, 3.75), (3.75, 3.75), (3.6, 3.0)], "black", at, "front", 48),
            lathe("release_gap", [(3.7, 3.1), (2.5, 3.1)], "hollow", at, "front", 32),
            lathe("release", [(3.3, 2.9), (3.3, 4.85), (2.95, 5.2), (0.05, 5.2)], "black_metal", at, "front", 40),
            slab("slot", 5.4, 1.1, 0.2, [(0, 5.15), (0, 5.23)], "hollow", at, Matrix.Rotation(math.radians(50), 4, "Y") @ TURN["front"], 1)]


# --- The sides and the back ----------------------------------------------------------------------

# The covering round the corner of the back at -x, the rest for the thumb on it, and how much of that there is at which height. [C]
EDGE = [(-43.4, -REAR), (-46.5, -31.8), (-50.0, -31.3), (-53.0, -30.2), (-55.5, -28.3), (-57.3, -25.7), (-58.05, -24.0)]
REST = [(-43.4, -REAR), (-45.0, -32.1), (-46.0, -32.6), (-47.0, -33.5), (-48.0, -34.9), (-49.1, -36.0), (-51.0, -36.55), (-53.2, -36.3), (-55.0, -35.2), (-56.6, -33.6), (-57.5, -31.0), (-58.1, -24.0)]
SHARE = [(35.5, 0), (37.4, 0.03), (39.6, 0.14), (40.6, 0.33), (41.3, 0.52), (42.1, 0.77), (43.0, 0.93), (44.2, 1), (53.4, 1), (54.4, 0.86), (55.0, 0.62)]


def skin(x=None, d=None, z=30.0):
    """The point of that covering at [x], or on the side at [d], at the height [z]."""
    base, rest = np.array(curve(EDGE, 60)), np.array(curve(REST, 60))
    line = base + (rest - base) * float(np.interp(z, [a for a, _ in SHARE], [b for _, b in SHARE]))
    i = np.argmin(abs(line[:, 0] - x) if x is not None else abs(line[:, 1] - d) + (line[:, 0] > -56) * 50)
    a, b = line[max(i - 1, 0)], line[min(i + 1, len(line) - 1)]
    out = Vector((b[1] - a[1], b[0] - a[0], 0)).normalized()
    return Vector((line[i][0], -line[i][1], z)), -out if out.x > 0 else out


def trace(f, points, side, width=0.35, mat="hollow"):
    """A line on the side of the body along [points] (d, z), round its corners."""
    shell = [f.outline(i, 30.0) for i in range(len(f.points))]
    half = sorted({round(d, 3): abs(x) for x, d in shell if x * side > 48}.items())
    fine = [points[0]]
    for (a, b), (c, e) in zip(points, points[1:]):
        n = max(1, math.ceil(math.hypot(c - a, e - b) / 1.5))
        fine += [(a + (c - a) * i / n, b + (e - b) * i / n) for i in range(1, n + 1)]
    path, normals = [], []
    for d, z in fine:
        if side < 0 and d < -24:
            at, out = skin(d=d, z=z)
        else:
            look = lambda e: float(np.interp(e, [a for a, _ in half], [b for _, b in half]))
            at, out = Vector((side * look(d), -d, z)), Vector((side, (look(d + 0.2) - look(d - 0.2)) / 0.4, 0)).normalized()
        path.append(at)
        normals.append(out)
    return ribbon("line", path, width, mat, lambda i: normals[i], 0.08)


def eyelet(side):
    """[B] what the strap goes through: a tongue with a hole, in a plate."""
    x, d, z = side * 61.7, -9.65, 57.0
    half = [(1.9, 3.4), (0.5, 3.25), (-0.5, 3.0), (-1.3, 2.6), (-1.9, 2.05), (-2.35, 1.4), (-2.6, 0.7)]  # from the plate round to the tip
    out = [(x - side * a, z - b) for a, b in half] + [(x + side * 2.68, z)] + [(x - side * a, z + b) for a, b in half[::-1]]
    tongue = prism("eyelet", [(side * 58.0, z - 3.5), *out, (side * 58.0, z + 3.5)], d - 1.35, d + 1.35, "silver_bright", "front")
    cut(tongue, lathe("hole", [(1.4, -9), (1.4, 9)], "silver_bright", (x, -d, z), "front", 28, True, True))
    foot = slab("eyelet_foot", 8.0, 4.2, 0.7, [(0, -1.5), (0, 0.35), (0.35, 0.7)], "silver", (side * (SIDE - 0.15), -d, z + 0.1), "left" if side < 0 else "right", 3)
    return [soften(tongue, 0.3, 2, 40), foot]


def sides(f):
    """[B], [C] the doors, the screws and the eyelets."""
    p = [*eyelet(-1), *eyelet(1)]
    for side in (-1, 1):
        way = "left" if side < 0 else "right"
        for z in (49.0, 8.8):
            at = (side * LEATHER_SIDE, 15.6, z)
            p += [lathe("screw_well", [(1.95, 0.03), (1.4, 0.03)], "hollow", at, way, 28), lathe("screw", [(1.6, 0.03), (1.5, 0.12), (0.05, 0.12)], "silver_bright", at, way, 28)]
            p += [slab("cross", 1.7, 0.42, 0.05, [(0, 0.12), (0, 0.14)], "hollow", at, TURN[way] @ Matrix.Rotation(a, 4, "Z"), 1) for a in (0, math.pi / 2)]
    p += [trace(f, points, 1, 0.3) for points in ([(-11.4, 4.8), (-11.4, 53.2)], [(-12.4, 45.4), (-27.4, 45.4)], [(-12.4, 14.0), (-27.4, 14.0)], [(-12.4, 14.0), (-12.4, 45.4)])]
    p += [trace(f, points, -1, 0.3) for points in ([(-11.7, 4.8), (-11.7, 53.2)], [(-24.0, 4.8), (-24.0, 55.0)], [(-24.0, 35.7), (-30.0, 35.7)])]
    p.append(text("HDMI", 1.9, (LEATHER_SIDE + 0.06, 17.8, 28.8), "right", "black", width=9.3))
    # The hinges of the monitor, next to the door.
    p += [slab("holder", 1.6, h, 0.35, [(0, -4), (0, 0), (0.25, 0.25)], "black", (54.9, 31.0, z), "back", 2) for z, h in ((45.8, 6.8), (10.5, 6.8))]
    return p


def rear(root, f):
    """[B] the back."""
    p = []
    # The black part round the monitor, and where the monitor lies in the bottom plate.
    panel = prism("panel", [(-30.0, 4.3), (54.9, 4.3), (54.9, 54.0), (54.4, 55.1), (53.3, 55.5), (-30.0, 55.5)], -REAR + 0.1, -28.0, "black", "front")
    p.append(soften(panel, 0.35, 2))
    cut(bpy.data.objects["bottom"], prism("hole", [(-30.6, -26.4), (52.6, -26.4), (54.4, -27.8), (54.4, -40), (-30.6, -40)], -1, 4.4, "silver"))
    p.append(slab("hole", 82.6, 51.6, 0.8, [(0, 0), (0, 0.05)], "hollow", (12.45, REAR - 0.1, 29.0), "back", 2))

    # The covering, with the rest for the thumb and its seam.
    p.append(ilc.covering([(30.0, 4.65), (43.4, 4.65), (43.4, SEAM_BACK), (30.0, SEAM_BACK)], (0, REAR, 0)))
    p.append(ilc.rear_corner(EDGE, REST, SHARE, 4.65, SEAM_BACK))
    seam = [(-43.75, z) for z in (55.4, 50, 46)] + [(-43.85, 44.2), (-44.2, 42.4), (-44.95, 40.5), (-46.1, 38.7), (-47.5, 37.1), (-49.1, 36.1), (-50.9, 35.7), (-53, 35.7), (-55, 35.7)]
    places = [skin(x=x, z=z) for x, z in seam]
    p.append(ribbon("seam", [a for a, _ in places], 0.28, "hollow", lambda i: places[i][1], 0.14))
    lamp_node("lamp", (-33.4, REAR, 49.4), "back", 0.75, root)

    # The keys on the top plate, in deep holes.
    for x, kind, size in ((47.0, "delete", 2.5), (36.45, "play", 1.9)):
        at, way = f.back(x, 62.4)
        p += button(at, way, Button(x, 62.4, 3.0, 2.5, 0.75, ring_mat="hollow"))
        p += ilc.icon(kind, size, at + way.to_3x3() @ Vector((0, 0, 0.8)), way)
    for x, label in ((-21.55, "AE-L"), (-47.55, "AF-L")):
        at, way = f.back(x, 62.45)
        p += button(at, way, Button(x, 62.45, 3.0, 2.5, 0.75, ring_mat="hollow"))
        p.append(place(text(label, 1.7, (0, 0, 0.8), width=3.6), at, way))
    # Those on the covering, and the stick.
    p += ilc.focus_stick((-36.0, REAR, 32.6), "back", 4.75, 2.3)
    for z, label in ((21.6, "MENU\nOK"), (10.45, "DISP\nBACK")):
        p += button((-36.15, REAR, z), "back", Button(-36.15, z, 3.05, 2.5, 0.75, "black", "black_metal", label, 1.2, stretch=1.0))
    at, out = skin(x=-53.5, z=48.4)
    way = Matrix.Rotation(math.radians(9), 4, "Z") @ TURN["back"]
    at -= way.to_3x3() @ Vector((0, 0, 1.0))
    p += [slab("q_ring", 6.7, 7.7, 2.2, [(0, -1.0), (0, 0.25), (0.3, 0.45), (0.65, 0.35), (0.75, 0.0)], "black", at, way, 6), slab("q_gap", 5.3, 6.2, 1.7, [(0, 0.0), (0, 0.42)], "hollow", at, way, 5),
          slab("q", 4.8, 5.4, 1.5, [(0, 0.3), (0, 1.0), (0.35, 1.3)], "black_metal", at, way, 5), place(text("Q", 2.7, (0, 0, 1.33), mat="ink_white"), at, way)]

    # The monitor, which tilts, closed.
    screen_node(root, 12.45, 26.95, 81.9, 51.9, -33.45, 6.4, glass=(12.05, 27.5, 70.5, 44.5), picture=(12.05, 27.5, 63.0, 42.0), edge=(0.8, 0.8), corner=1.6)
    p += finder()
    return p


def finder():
    """[B], [C] the black end of the housing with the eyecup, the wheel for the dioptre and the key next to it."""
    x = 8.0
    rim = [(27.75, 55.55), (27.75, 68.05), (22.1, 74.85), (-5.75, 74.85), (-11.55, 68.05), (-11.55, 55.55)]
    far = [(24.6, 56.0), (24.6, 67.5), (19.6, 74.8), (-2.0, 74.8), (-4.6, 67.5), (-4.6, 56.0)]
    ring = lambda points, d: [(a, -d, b) for a, b in points]
    block = solid("finder", [ring(rim, -28.5), ring(rim, -32.5), ring(far, -35.6)], "black")
    wheel = (22.0, 29.6, 65.7)
    cut(block, slab("hole", 3.3, 12.8, 0.4, [(0, 0), (0, 12)], "hollow", (wheel[0], 28.9, wheel[2]), "back", 2))
    p = [soften(block, 0.5, 2)]
    p.append(toothed("dioptre", 7.0, -1.35, 1.35, wheel, "right", 0.85, 0.35, "black"))
    p.append(lathe("dioptre_side", [(6.7, 1.35), (0.05, 1.35)], "black", wheel, "right", 40))
    p.append(lathe("dioptre_side", [(6.7, 1.35), (0.05, 1.35)], "black", wheel, "left", 40))
    way = Matrix.Rotation(math.radians(23.5), 4, "Z") @ TURN["back"]
    key = Vector((-7.1, 34.15, 64.5))
    p += [slab("key_gap", 4.9, 7.0, 1.0, [(0, 0.2), (0, 0.4)], "hollow", key, way, 4), slab("key", 4.2, 6.3, 0.75, [(0, 0), (0, 0.5), (0.25, 0.75)], "black_metal", key, way, 4)]
    p += [place(text(word, 1.45, (0, up, 0.78), mat="ink_white", width=3.2), key, way) for word, up in (("VIEW", 1.05), ("MODE", -1.05))]
    p.append(lathe("neck", [(10.25, 0), (10.25, 3.3), (12.1, 6.5)], "black", (x, 28.5, 65.65), "back", 56))
    p += ilc.eyecup((x, 34.2, 65.65), 24.4, 24.4, 12.15, 5.7, (0.0, 0.2, 7.3), 0.3, (5.2, 9.6), None)
    return p


def bottom():
    """[C] doors, thread, screws and feet."""
    thin = lambda name, w, h, r, x, d, mat="hollow", lift=0.02: slab(name, w, h, r, [(0, 0), (0, lift)], mat, (x, -d, 0.0), "down", 4)
    door = [(-54.3, -4.3), (-53.4, -3.4), (-16.1, -3.4), (-15.2, -4.3), (-15.2, -23.0), (-16.1, -23.9), (-31.0, -23.9), (-31.0, -28.1), (-51.0, -28.1), (-51.0, -23.9), (-53.4, -23.9), (-54.3, -23.0)]
    p = [ilc.groove(door, 0.45, (0, 0, -0.03), "down"), ilc.groove([(-44.8, -4.6), (-16.4, -4.6), (-16.4, -22.0), (-44.8, -22.0)], 0.14, (0, 0, -0.03), "down"),
         ilc.groove([(-38.4, -4.6), (-38.4, -16.3), (-37.0, -17.8), (-27.1, -17.8), (-25.7, -16.3), (-25.7, -4.6)], 0.14, (0, 0, -0.03), "down", closed=False),
         thin("tab_gap", 5.6, 7.4, 0.5, -51.4, -12.5), thin("tab", 5.1, 6.9, 0.4, -51.4, -12.5, "silver", 0.05),
         thin("hinge_gap", 19.0, 0.4, 0.1, -41.0, -24.1), thin("hinge", 18.4, 3.0, 0.4, -41.0, -25.9, "silver_bright", 0.12),
         thin("latch_gap", 10.6, 7.3, 0.9, -34.6, -11.55, "hollow", 0.04), thin("latch", 9.8, 3.9, 0.4, -34.6, -9.95, "silver_bright", 0.3), thin("latch_groove", 9.4, 0.3, 0.1, -34.6, -10.3, "hollow", 0.32),
         lathe("tripod", [(4.0, 0.0), (3.95, 0.12), (3.45, 0.12), (3.2, -0.3)], "silver_bright", (-8.0, 16.7, 0), "down", 40),
         lathe("thread", [(3.25, 0.03), (0.05, 0.03)], "hollow", (-8.0, 16.7, 0), "down", 24),
         lathe("hole", [(1.45, 0.03), (0.05, 0.03)], "black", (50.3, 20.3, 0), "down", 20)]
    p += [text(word, 1.5, (-34.5, -d, -0.03), "down", "hollow", turn=180, width=wide, bold=-0.02) for word, d, wide in (("CLOSE", -6.1, 6.9), ("OPEN", -16.2, 6.0))]
    p += [thin("speaker", 3.4, 0.85, 0.4, 50.3, d, "hollow", 0.03) for d in (-7.1, -9.3, -11.45)]
    for x, d in ((-10.55, -6.45), (-10.55, -10.75), (-10.55, -22.7), (-44.6, -0.25), (46.4, -3.4)):
        p += [lathe("screw_well", [(1.9, 0.02), (1.4, 0.02)], "hollow", (x, -d, 0), "down", 24), lathe("screw", [(1.65, 0.02), (1.5, 0.15), (0.05, 0.2)], "silver_bright", (x, -d, 0), "down", 24)]
        p += [thin("cross", w, h, 0.05, x, d, "hollow", 0.22) for w, h in ((1.7, 0.45), (0.45, 1.7))]
    for x, d in ((-50.5, -0.2), (-56.1, -21.1), (54.2, -5.4), (54.2, -23.1)):
        p.append(lathe("foot", [(0.95, 0), (0.95, 0.35), (0.75, 0.5), (0.05, 0.5)], "silver", (x, -d, 0), "down", 16))
    return p


def release():
    """The shutter button. It is threaded for a cable."""
    at = (RELEASE[0], -RELEASE[1], DECK)
    return at, [lathe("release", [(3.27, 1.6), (3.27, 4.5), (3.05, 4.85), (1.95, 4.85), (1.75, 4.6), (1.35, 4.45), (1.2, 3.5)], "silver", at, segments=48),
                lathe("thread", [(1.25, 3.7), (0.05, 3.7)], "hollow", at, segments=16)]


CAMERA = Camera(
    name="xt30", title="Fujifilm X-T30", size=(118.4, 82.8, 46.8), depth=REAR,
    shell=SHELL, lens=LENS, dials=[DRIVE, TIME, EXPOSURE], build=build, release=release,
    footprint=(128.6, 48.3, -39.9), own_shadow=True,
)
