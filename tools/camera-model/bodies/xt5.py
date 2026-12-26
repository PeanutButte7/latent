"""Fujifilm X-T5, in silver, with the XF18-55mm F2.8-4 R LM OIS.

Where the numbers come from:

[A] Published: 129.5 x 91.0 x 63.8 mm, 37.9 mm at the thinnest (fujifilm-x.com, Specifications). The width is that of the body without
    the strap eyelets, the height ends at the rails of the hot shoe, and the depth goes from the front of the grip to the eyecup.
[B] Fujifilm's square-on photographs of the black X-T5 without a lens: front, back and top, at Imaging Resource. Taken from two metres
    or so, which is put right for each depth.
[C] Fujifilm's square-on photographs of the silver X-T5 with the lens, from above and from the side at +x, at Tom's Guide.
[D] Judged by eye from three-quarter photographs: what lies inside the outline, bevels, curves.
[E] The drawings on pages 2 and 3 of the owner's manual, for the side at -x and the bottom. To two millimetres or so.

Nothing of these pictures is in the repository. See README.md.
"""

import math

from mathutils import Matrix, Vector

from kit import ilc, lenses
from kit.parts import button, command_dial, lamp_node, lug, screen_node
from kit.shapes import TURN, cut, lathe, place, prism, ribbon, slab, soften, text
from kit.spec import Button, Camera, Dial, Shell

DECK = 72.6
REAR = 37.5  # how far behind the front the black part of the back is
AXIS = (12.05, 34.75)  # x, z of the lens
FLANGE = 4.3

# [B] the outline from the top view, the grip further down and all heights from the front and back views.
SHELL = Shell(
    front_right=[(64.75, -14), (64.75, -9), (64.4, -6.5), (63.6, -4), (62, -2), (60, -0.8), (57.5, -0.2), (55, 0)],
    front_left=[(-30.6, 0), (-31.3, 1.6), (-32.6, 3.6), (-34.5, 5.5), (-37, 7.0), (-40.3, 7.75), (-43.5, 7.35), (-46, 6.3), (-52, 3.2), (-57.5, 0.35),
                (-60.5, -1.3), (-62.9, -3.5), (-64.2, -6), (-64.75, -9), (-64.75, -17)],
    grip=([(-36.4, 0), (-36.9, 3), (-37.7, 6.4), (-39.2, 9.8), (-41.3, 12.05), (-44, 13.25), (-46.5, 13.3), (-49.5, 12.4), (-55, 9.65), (-58, 7.9),
           (-60.2, 5.0), (-61.8, 1.0), (-63.2, -3.2), (-64.3, -7.5), (-64.75, -11.5), (-64.75, -17)],
          [(62.6, 0), (60, 0.04), (58, 0.1), (56, 0.26), (54, 0.46), (52, 0.6), (50, 0.74), (48, 0.86), (45, 0.96), (42, 1.0)]),
    corner_left=26,
    back_right=[(64.75, -18), (64.7, -25), (64.2, -28.5), (63, -31.5), (61, -33.8), (58.5, -35), (55, -35.2)],
    back_left=[(-30.6, -35.2), (-45, -35.2), (-56, -35.2), (-59.5, -34.8), (-61.8, -33.6), (-63.2, -31.2), (-64.1, -28), (-64.6, -24), (-64.75, -18)],
    stations=[45, 30, 15, 0, -15, -26],
    back_depth=-35.2, lean=0.42, lean_from=62.6,
    deck=[(64.75, DECK), (-64.75, DECK)],
    seam_low=3.4, seam=62.6, seam_back=62.6,
    bevel=0.6,
    foot=[(1.9, 0.0), (0.9, 0.18), (0.35, 0.55), (0.08, 1.1), (0.0, 1.5)],
)

# [B] the top view, heights from the front and back views. Nothing of them turns in the app: the steps are not the X100V's.
ISO = Dial(
    node="dial_sensitivity", x=47.5, d=-16.6, z=DECK,
    neck=(11.2, 4.1), grip=(12.0, 4.4, 9.0), face=(11.6, 9.25),
    marks=[(0, "A", "ink_red"), (1, "125", "black"), (3, "200", "black"), (6, "400", "black"), (9, "800", "black"), (12, "1600", "black"),
           (15, "3200", "black"), (18, "6400", "black"), (21, "12800", "black"), (22, "C", "black")],
    ticks=[*range(23)], steps=23, clockwise=False, index=180, text_radius=10.0, text_size=1.95, text_stretch=0.8, tick_radius=10.6,
    tick_size=(0.8, 0.32), outward=True, lock=(2.95, 0.7), pitch=2.0,
)
SHUTTER = Dial(
    node="dial_time", x=-21.5, d=-16.6, z=DECK,
    neck=(11.2, 4.1), grip=(12.0, 4.4, 9.0), face=(11.6, 9.25),
    marks=[(0, "A", "ink_red")] + [(1 + i, mark, "black") for i, mark in enumerate(
        ("8000", "4000", "2000", "1000", "500", "250x", "125", "60", "30", "15", "8", "4", "2", "1", "T", "B"))],
    ticks=[], steps=17, clockwise=False, index=0, text_radius=10.6, text_size=2.05, text_stretch=0.73, lock=(2.95, 0.7), pitch=2.0,
)
EXPOSURE = Dial(
    node="dial_exposure", x=-51.7, d=-19.5, z=DECK,
    neck=(10.0, 0.3), grip=(10.75, 0.55, 4.3), face=(10.35, 4.6),
    marks=[(0, "0", "black"), (3, "+1", "black"), (6, "+2", "black"), (9, "+3", "black"), (12, "C", "black"),
           (-3, "-1", "black"), (-6, "-2", "black"), (-9, "-3", "black")],
    ticks=[*range(-9, 10), 12], steps=24, clockwise=True, index=0, text_radius=8.5, text_size=2.05, text_stretch=0.85, tick_radius=9.3, tick_size=(0.9, 0.3), pitch=2.0,
)
RELEASE = (-40.4, -1.5)  # x, d of the shutter button

# [B] the housing of the viewfinder from the front, from the side and from above.
HUMP_FRONT = [(-11.2, 62.7), (35.3, 62.7), (35.3, 76.9), (24.9, 90.15), (-0.75, 90.15), (-11.2, 76.9)]
HUMP_SIDE = [(0.02, 62.7), (0.02, 66), (1.6, 69.2), (1.6, 81.4), (-16.2, 90.15), (-35.2, 90.15), (-38.4, 87.4), (-38.9, 62.7)]
HUMP_PLAN = [(-13.7, 5), (-13.7, -34.4), (-8.7, -39.2), (32.8, -39.2), (37.8, -34.4), (37.8, 5)]

LENS, barrel = lenses.xf18_55(*AXIS, FLANGE)


def build(c, root, top, f):
    """The parts of this body. Returns what belongs to it, and what belongs to the barrel of the lens."""
    back = f.back
    p = []

    # --- Top [B]
    cut(top, slab("hole", 20.0, 4.8, 0.7, [(0, -12), (0, 12)], "hollow", (-40, 0, 65.8), "front"))
    at, way = back(-36.7, 67.5)
    cut(top, slab("hole", 16.6, 4.2, 1.0, [(0, -9), (0, 5)], "hollow", at, way))
    p += command_dial((-40.3, 1.2, 65.85), "front", 10.2, 3.3, None, pitch=1.5)
    at, way = back(-36.8, 67.5, -8.2)
    p += command_dial(at, way, 11.0, 3.0, None, pitch=1.1)
    house = ilc.hump(HUMP_FRONT, HUMP_SIDE, HUMP_PLAN)
    p += [house, *ilc.hot_shoe(house, 12.1, -18.4, -38.2, 91.0, 21.2, 86.7, rail=(3.8, 1.3), block=(7.7, -23, -37))]
    p += [slab("seam", 0.3, 5.6, 0.2, [(0, -0.05), (0, 0.02)], "hollow", (x, 0, 65.4), "front", 1) for x in (-11.6, 35.7)]
    p += ilc.ring_dial((ISO.x, -ISO.d, DECK), 12.0, 0.15, 3.95, [
        (0, (2.8, 2.0), "black"), (19, "ADV.", "black"), (41, "BKT", "black"), (59.5, "CH", "black"), (77, "CL", "black"), (91, "S", "black"), (108, "HDR", "black"),
    ], 2.2, 0.66, lever=(-90, 5.8, 2.1, 0.7, 4.6))
    p += ilc.ring_dial((SHUTTER.x, -SHUTTER.d, DECK), 12.0, 0.15, 3.95, [
        (71, "STILL", "black"), (88.5, None, "ink_white"), (109, None, "ink_red"), (128.5, "MOVIE", "black"),
    ], 2.2, 0.67, lever=(-69.5, 5.8, 2.1, 0.7, 4.6))
    p += ilc.collar((RELEASE[0], -RELEASE[1], DECK), 4.1)
    line = lambda x, d, w, h, z=DECK, mat="black": slab("index", w, h, 0.1, [(0, 0), (0, 0.02)], mat, (x, -d, z), steps=1)
    p += [line(47.8, -29.6, 0.45, 1.5), line(-40.0, -19.5, 1.3, 0.45)]
    for (x, d), mark, (tx, td) in (((-37.4, -9.3), "ON", (-36.6, -11.2)), ((-40.2, -9.8), "OFF", (-41.5, -11.7))):
        p.append(lathe("dot", [(0.42, 0.02), (0.05, 0.02)], "black", (x, -d, DECK), segments=14))
        p.append(text(mark, 1.55, (tx, -td, DECK + 0.02), turn=180, stretch=0.85))
    fn = (-53, 3.4, DECK)
    p += [lathe("fn_gap", [(3.1, 0.02), (2.2, 0.02)], "hollow", fn, segments=32),
          lathe("fn", [(2.35, 0), (2.35, 0.1), (2.1, 0.25), (0.05, 0.25)], "silver", fn, segments=32)]
    p += slopes()

    # --- Front [B], depths [D]
    p += ilc.mount((AXIS[0], 0, AXIS[1]), (31.2, 3.0), 27.5, FLANGE, boss=(-14.8, 11.7, 5.9))
    lamp = (-20.9, 0.0, 67.4)
    p += [lathe("lamp_ring", [(3.0, -0.4), (2.95, 0.12), (2.75, 0.2), (2.6, 0.05)], "silver_bright", lamp, "front", 32),
          lathe("lamp_well", [(2.6, 0.05), (2.3, 0.1), (1.3, -0.4)], "black", lamp, "front", 32)]
    lamp_node("lamp_front", (lamp[0], 0.25, lamp[2]), "front", 1.35, root)
    p += ilc.round_button((-22.4, 0, 55.1), "front", 4.1, 2.6, 1.0)
    p += ilc.screw_cap((52.7, 0, 54.2), "front", 4.6, 1.9)
    p += ilc.focus_switch((50.6, 0, 13.7), 6.7, 2.6)
    for part, x, wide in (("X-", 42.8, 6.4), ("T5", 49.2, 8.1)):
        p.append(text(part, 2.4, (x, -0.02, 67.1), "front", align="LEFT", width=wide))

    p += sides(f)
    p += rear(root, back)
    p += bottom()
    return p, barrel


def slopes():
    """[B] what is on the flanks of the housing: the button for the view mode, the wheel for the dioptre, the marks of the dials."""
    p = []
    left, right = ((-11.2, 76.9), (-0.75, 90.15)), ((35.3, 76.9), (24.9, 90.15))
    at, way = ilc.slope(*left, (0.48, -32))
    p += ilc.round_button(at, way, 3.2, 2.6, 0.9, rim="silver", mat="silver")
    at, way = ilc.slope(*left, (0.71, -32.2))
    label = text("VIEW MODE", 1.25, (0, 0, 0.02), stretch=0.85)
    p.append(place(label, at, way))
    at, way = ilc.slope(*right, (0.37, -29.7))
    p += ilc.screw_cap(at, way, 4.6, 2.2, 30)
    p[-31:] = [recolour(o, "silver") for o in p[-31:]]
    for sign, d in (("+", -28.0), ("-", -32.0)):
        at, way = ilc.slope(*right, (0.72, d))
        p.append(place(text(sign, 1.6, (0, 0, 0.02)), at, way))
    for side, share in ((right, 0.33), (left, 0.33)):
        at, way = ilc.slope(*side, (share, -16.7))
        p.append(place(slab("index", 0.5, 2.0, 0.1, [(0, 0), (0, 0.03)], "black", steps=1), at, way))
    at, way = ilc.slope(*right, (0.5, -13.8))
    p += [place(lathe("plane", [(0.92, 0.02), (0.72, 0.02)], "black", segments=24), at, way), place(slab("plane_line", 0.2, 2.9, 0.05, [(0, 0), (0, 0.025)], "black", steps=1), at, way)]
    for x in (32.8, -8.5):
        at, way = ilc.slope(*(right if x > 0 else left), (0.24, -5.7))
        p.append(lathe("microphone", [(0.6, 0.03), (0.05, 0.03)], "hollow", at, way, 14))
    return p


def recolour(o, mat):
    from kit.materials import M
    o.data.materials[0] = M[mat]
    return o


def door(f, front, rear, low, high, right, lift=0.03):
    """The outline of a door on the side, from the depth [front] to [rear]."""
    out = lambda k: (Vector(f.at(k - 1, 20)) - Vector(f.at(k + 1, 20))).cross(Vector((0, 0, 1)))
    p, ends = [], []
    for d in (front, rear):
        points, k = f.line(d, low, high, right=right)
        ends.append(k)
        p.append(ribbon("door", points, 0.35, "hollow", lambda i, k=k: out(k), lift))
    n = len(f.points)
    way = (ends[1] - ends[0] + n // 2) % n - n // 2  # the shorter one
    ks = [ends[0] + i for i in range(0, way + (1 if way > 0 else -1), 1 if way > 0 else -1)]
    return p + [ribbon("door", [f.at(k, z) for k in ks], 0.35, "hollow", lambda i: out(ks[i]), lift) for z in (low, high)]


def sides(f):
    """[C] the side at +x, [E] the one at -x."""
    p = []
    for side in (-1, 1):
        p.append(lug((side * 66.6, 11.9, 67.2), 3.5, 1.5, 3.8))
        p.append(slab("lug_foot", 4.4, 6.4, 1.0, [(0, -1.5), (0, 0.3), (0.4, 0.7)], "silver_bright", (side * 64.6, 11.9, 67.2), "left" if side < 0 else "right", 3))
    p += door(f, -8.0, -29.6, 37.8, 61.8, True) + door(f, -15.5, -29.6, 4.6, 36.8, True)
    for k in range(3):
        for d in (-8.7, -11.5):
            at, way = f.side(64.75, d, 21.6 + 1.2 * k)
            p.append(slab("speaker", 0.7, 1.9, 0.3, [(0, 0), (0, 0.15)], "hollow", at, way, 2))
    p.append(slab("latch", 6.6, 2.8, 0.7, [(0, -2.0), (0, 2.6), (0.3, 2.9)], "black", (59.7, 34.6, 31.7), "right", 3))
    points, k = f.line(-10.4, 4.6, 58.6, right=False)
    p.append(ribbon("door", points, 0.35, "hollow", lambda i: (-1, 0, 0), 0.03))
    return p


def rear(root, back):
    """The back: heights and widths [B], depths [B] from the top view and [C]."""
    p = []
    panel = prism("panel", [(-33.0, 0.9), (-37.0, 0.9), (-REAR, 1.5), (-REAR, 60.0), (-35.25, 62.55), (-33.0, 62.55)], -70, 70, "black", "side")
    ilc.common(panel, prism("plan", [(-63.0, -30.0), (-62.6, -32.6), (-61.2, -35.0), (-58.8, -36.8), (-55.5, -REAR), (56.6, -REAR), (59.4, -36.6), (61.6, -34.9),
                                     (63.2, -32.4), (64.15, -29.9), (60, -20), (-60, -20)], 0, 70, "black"))
    cut(panel, slab("recess", 90.0, 56.7, 1.6, [(0, -1.4), (0, 9)], "hollow", (20.2, REAR, 28.85), "back"))
    p.append(soften(panel, 0.3, 1, 30))
    # The strip of the bottom plate below the leather.
    p.append(prism("lip", [(-41.0, -33), (-41.0, -37.65), (-55.5, -37.65), (-59.0, -36.8), (-61.4, -35.0), (-63.1, -32.2), (-63.8, -29)], 0.4, 3.3, "silver", "up"))

    # The covering, with the rest for the thumb.
    leather = REAR + 0.12
    outline = [(-53.4, -leather), (-56.5, -37.5), (-58.8, -37.0), (-61.4, -35.3), (-63.0, -32.8), (-64.2, -29.0), (-64.72, -24.0)]
    bump = [(-53.4, -leather), (-55.4, -39.7), (-57.4, -41.7), (-59.6, -42.1), (-62.0, -41.5), (-63.8, -37.8), (-64.72, -24.0)]
    p.append(ilc.rear_corner(outline, bump, [(42, 0), (43.5, 0.3), (45.5, 0.75), (47.5, 1), (57.5, 1), (59.3, 0.6), (60.3, 0)], 3.4, 62.55, (60.0, 2.25)))
    ring = 10.95
    arc = [(-37.9 + ring * math.cos(a), 24.2 + ring * math.sin(a)) for a in [math.radians(v) for v in range(-108, 97, 12)][::-1]]
    edge = [(-38.0, 60.0), (-38.0, 45.2), (-39.3, 44.3), (-39.3, 35.1), *[(2 * -37.9 - x, z) for x, z in arc], (-41.0, 13.4), (-41.0, 3.4)]
    p.append(ilc.covering([(-x, z) for x, z in edge] + [(53.4, 3.4), (53.4, 60.0)], (0, leather, 0)))
    slope, at = Matrix.Rotation(math.atan2(2.25, 2.55), 4, "X") @ TURN["back"], (0, leather, 60.0)
    p.append(ilc.covering([(38.0, 0), (53.4, 0), (53.4, 3.4), (38.0, 3.4)], at, slope))
    lamp = Matrix.Rotation(math.radians(20), 4, "Z") @ TURN["back"]
    lamp_node("lamp", (-60.7, 42.0, 55.4), lamp, 0.8, root)

    # The keys on the slope of the top plate.
    for x, kind in ((53.1, "delete"), (42.7, "play")):
        at, way = back(x, 67.4)
        p += button(at, way, Button(x, 67.4, 3.5, 2.8, 0.7))
        at, way = back(x, 67.4, 0.74)
        p += ilc.icon(kind, 2.7 if kind == "delete" else 2.2, at, way)
    for x, label, size in ((-22.4, "AF\nON", 1.6), (-51.2, "Q", 1.9)):
        at, way = back(x, 67.4)
        p += button(at, way, Button(x, 67.4, 3.5, 2.8, 0.7, label=label, label_size=size, ink="black", stretch=0.9))
    # Those on the black part, and the stick.
    p += button((-31.6, REAR, 54.2), "back", Button(-31.6, 54.2, 3.4, 2.6, 0.7, "black", "black_metal", "AEL", 1.75))
    p += ilc.focus_stick((-32.7, REAR, 42.7), "back", 4.6, 2.3)
    p += ilc.selector_pad((-37.9, REAR, 24.2), "back", 10.7, (5.2, 9.2), 72, 3.75, 0.9, size=1.75)
    p += button((-31.5, REAR, 8.9), "back", Button(-31.5, 8.9, 2.9, 2.35, 0.7, "black", "black_metal"))
    for z, word in ((9.8, "DISP"), (7.4, "BACK")):
        p.append(text(word, 1.75, (-34.8, REAR + 0.02, z), "back", mat="ink_white", align="LEFT", stretch=0.86))

    screen_node(root, 18.55, 28.55, 83.5, 55.3, -38.4, 2.2, glass=(18.65, 28.9, 75.3, 50.6), picture=(16.2, 28.55, 63.6, 42.4), edge=(2.2, 0.8), corner=0.8)
    # The eyecup, on the housing of the viewfinder.
    p.append(slab("neck", 31.0, 24.0, 6.0, [(0, 0), (0, 3.2)], "black", (12.05, 38.0, 73.2), "back", 5))
    p += ilc.eyecup((12.05, 40.4, 72.1), 48.4, 28.9, 13.5, 10.0, (0.05, 0.1, 9.4), 1.4, (7.2, 12.2), (26.3, 3.9, -12.9))
    return p


def bottom():
    """[E] the door of the battery and the thread, below the lens. No photograph of it was found."""
    thin = lambda name, w, h, r, x, d, mat="hollow", lift=0.02: slab(name, w, h, r, [(0, 0), (0, lift)], mat, (x, -d, 0.0), "down", 4)
    p = [thin("door", 36.0, 30.0, 3.0, -41.5, -16.5), thin("door_in", 35.3, 29.3, 2.7, -41.5, -16.5, "silver", 0.035), thin("latch", 7.0, 5.0, 1.0, -28.6, -16.5, "silver_bright", 0.12),
         lathe("tripod", [(6.5, 0.0), (6.4, 0.1), (3.3, 0.1), (3.15, -0.3)], "silver_bright", (AXIS[0], 17.5, 0), "down", 40),
         lathe("thread", [(3.15, 0.03), (0.05, 0.03)], "hollow", (AXIS[0], 17.5, 0), "down", 24)]
    for x, d in ((58.5, -31.0), (58.5, -4.0), (-57.0, -32.0), (-51.0, 6.0)):
        p.append(lathe("foot", [(1.5, 0), (1.45, 0.4), (1.2, 0.5), (0.05, 0.5)], "black", (x, -d, 0), "down", 16))
    return p


def release():
    """The shutter button. It is threaded for a cable."""
    at = (RELEASE[0], -RELEASE[1], DECK)
    return at, [lathe("release", [(3.75, 1.6), (3.75, 4.6), (3.6, 5.0), (3.3, 5.2), (2.2, 5.1), (1.6, 4.95), (1.25, 4.6), (1.15, 3.2)], "silver_bright", at, segments=48),
                lathe("thread", [(1.2, 3.5), (0.05, 3.5)], "hollow", at, segments=16)]


CAMERA = Camera(
    name="xt5", title="Fujifilm X-T5", size=(129.5, 91.0, 63.8), depth=37.9,
    shell=SHELL, lens=LENS, dials=[ISO, SHUTTER, EXPOSURE], build=build, release=release,
    footprint=(140.2, 74.7, -50.6), own_shadow=True,
)
