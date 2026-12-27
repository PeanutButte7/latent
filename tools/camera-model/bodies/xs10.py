"""Fujifilm X-S10, which there is in black only, with the XF18-55mm F2.8-4 R LM OIS.

Where the numbers come from:

[A] Published: 126.0 x 85.1 x 65.4 mm (Fujifilm's table of specifications, as Newsshooter shows it). The width sets the scale of everything below; height and depth came out by
    themselves, to 0.1 mm, and are a check.
[B] Fujifilm's own square-on pictures of the X-S10 without a lens, from all six sides. Their six cameras were solved together from points that are seen
    from two sides or more, which fit to 0.1 mm, and 0.25 mm at worst. This gives the depths, and the outline of the grip at every height.

Nothing of these pictures is in the repository. See README.md.
"""

import math

import bmesh
import bpy
import numpy as np
from mathutils import Matrix, Vector

from kit import ilc, lenses, shapes
from kit.parts import button, command_dial, lamp_node, screen_node
from kit.shapes import TURN, curve, cut, flat, knurled, lathe, loft, merge, place, prism, ribbon, slab, soften, text, toothed
from kit.spec import Button, Camera, Dial, Shell

DECK = 65.6  # round the two dials next to the viewfinder; the grip's top is higher, and falls to both ends
SIDE, TOP_SIDE = 62.85, 62.0
GRIP_SIDE = 62.55  # of the other side, where the front half of the body goes over into the back
REAR = 32.5  # how far behind the front the plate on the back is
SEAM_LOW, SEAM = 3.84, 56.38
AXIS = (14.88, 33.24)  # x, z of the lens
FLANGE = 5.87
LEAN, LEAN_FROM = 0.49, 52.6  # the back of the top plate
CROWN = [(-60, 66.0), (-25.8, 66.0), (-20.5, 66.6), (-13.6, 67.7), (-6.8, 68.65), (0, 68.8), (6.8, 68.1), (13.7, 67.0), (19.8, 65.6), (22.2, 65.0), (24.0, 64.3), (40, 58)]  # (d, z) of the top of the grip


# --- The shell -----------------------------------------------------------------------------------

def between(a, b, share):
    """The outline that is [share] of the way from [a] to [b]."""
    return [tuple(p + (q - p) * share for p, q in zip(m, n)) for m, n in zip(curve(a, 60), curve(b, 60))]


# [B] the grip, from its foot round to the side: at the bottom, where the fingers go round it, above them, and at its top.
LOW = [(-26, 0), (-32.2, 0), (-33.4, 0.25), (-34.2, 0.85), (-34.7, 2.35), (-35.1, 5), (-35.6, 8.1), (-36.1, 11.2), (-36.6, 15), (-37.2, 18.1), (-37.95, 20.8), (-38.8, 22.4), (-40, 23.85), (-41.5, 24.9), (-43.3, 25.4),
       (-46.4, 25.6), (-49.4, 25.6), (-52.5, 25.1), (-54.8, 24.2), (-56.9, 22.5), (-58.7, 20.2), (-60.2, 17.1), (-61.35, 13.5), (-62.0, 8.1), (-62.3, 0.4), (-GRIP_SIDE, -15)]
MIDDLE = [*LOW[:16], (-49.4, 25.65), (-52.6, 25.25), (-55.1, 24.4), (-57.7, 22.9), (-59.8, 20.6), (-61.3, 17.4), (-62.3, 13.5), (-62.65, 8.1), (-62.75, 0.4), (-GRIP_SIDE, -15)]  # the leather is wider there than the bottom plate
NECK = [(-26, 0), (-30.3, 0), (-31.5, 0.3), (-32.2, 1.3), (-32.6, 3), (-33, 6.5), (-33.4, 10), (-33.8, 13), (-34.4, 15.5), (-35.3, 17.9), (-36.7, 19.9), (-38.5, 21.0), (-41, 21.5), (-44.5, 21.6), (-48, 21.3),
        (-51.7, 20.5), (-54.9, 19.1), (-57.6, 16.7), (-59.9, 13.1), (-61.5, 9), (-62.5, 4), (-62.9, -2), (-GRIP_SIDE, -15)]
UPPER = [(-26, 0), (-28.4, 0), (-29.1, 0.9), (-29.4, 3), (-29.8, 8.5), (-30.1, 13.3), (-30.3, 16.5), (-30.85, 18.9), (-31.75, 20.9), (-33.1, 22.5), (-34.7, 23.4), (-36.7, 23.8), (-39.8, 23.9), (-46, 23.8),
         (-50, 23.1), (-53.5, 21.8), (-56.5, 19.5), (-58.8, 16.2), (-60.4, 12), (-61.3, 7.5), (-61.8, 2), (-61.4, -15)]
RIM = [(-26, 0), (-28.0, -0.1), (-29.0, 0.1), (-29.6, 0.6), (-30.0, 2.7), (-30.4, 8.8), (-30.7, 13.3), (-30.9, 17), (-31.7, 19.2), (-33.1, 20.9), (-34.8, 21.8), (-37, 22.2), (-43.9, 22.3), (-47, 22.1), (-49.3, 21.5),
       (-51.5, 20.4), (-53.5, 18.8), (-54.8, 17.2), (-56.1, 14.3), (-57.0, 11.8), (-57.6, 8), (-57.8, -2), (-57.4, -15)]
# [B] the corner at the back, and with the rest for the thumb.
ROUND = [(-26, -REAR), (-47.9, -REAR), (-52.5, -32.2), (-55.6, -31.4), (-58.6, -29.9), (-60.5, -27.6), (-61.7, -24.1), (-62.35, -19.5), (-GRIP_SIDE, -15)]
HIDE = [(-26, -REAR), (-42, -REAR), (-44, -32.7), (-49, -32.8), (-52.7, -32.5), (-55.9, -31.6), (-58.8, -30.1), (-60.7, -27.7), (-61.9, -24.1), (-62.45, -19.5), (-GRIP_SIDE, -15)]  # the leather stands proud
THUMB = [(-26, -REAR), (-42, -REAR), (-45, -32.75), (-50.65, -32.85), (-54.5, -33.1), (-56.8, -33.6), (-58.4, -34.4), (-59.8, -35.2), (-61.1, -34.6), (-61.6, -33.2), (-61.95, -29), (-62.3, -23.5), (-GRIP_SIDE, -15)]
ROUND_TOP = [(-26, -REAR), (-46.5, -REAR), (-50.5, -32.2), (-53.3, -31.2), (-55.4, -29.3), (-56.6, -26.6), (-57.3, -22.5), (-57.4, -15)]
ROUND_SEAM = between(ROUND, [(-26, -REAR), (-47.5, -REAR), (-52.5, -32.45), (-56.0, -32.2), (-58.8, -31.4), (-60.5, -29.5), (-61.0, -26), (-61.3, -21), (-61.4, -15)], 1.0)
# [B] the other side.
FRONT_CORNER = [(55.3, 0), (57.7, -0.45), (59.7, -1.4), (61.2, -2.8), (62.25, -4.8), (62.75, -7.6)]
FRONT_CORNER_TOP = [(54.8, -0.2), (58.4, -1.1), (60.6, -2.8), (61.6, -5.1), (62, -8)]
BACK_CORNER = [(SIDE, -15), (62.75, -22), (62.4, -26.6), (61.5, -29.7), (60, -31.5), (57.8, -32.4), (55, -REAR), (46, -REAR)]
BACK_CORNER_TOP = [(TOP_SIDE, -15), (61.95, -22.5), (61.6, -27.5), (60.9, -30.2), (59.5, -31.9), (57.5, -32.5), (54, -REAR), (46, -REAR)]
UNDER_HINGE = [(SIDE, -15), (SIDE, -20), (62.85, -25.4), (61.5, -27.5), (58, -29), (54, -30), (50, -30.5), (46, -30.6)]


def level(z, grip, back, right=0):
    """The outline at the height [z]. [right]: 0 for the lower part of the side at +x, 1 behind the hinge, 2 for the top plate."""
    return z, {"front_left": grip, "back_left": back, "front_right": [(TOP_SIDE, -15), *FRONT_CORNER_TOP[::-1]] if right == 2 else [(SIDE, -15), *FRONT_CORNER[::-1]],
               "back_right": (BACK_CORNER, UNDER_HINGE, BACK_CORNER_TOP)[right]}


SHELL = Shell(
    front_right=[(SIDE, -15), *FRONT_CORNER[::-1]], front_left=LOW, back_right=BACK_CORNER, back_left=ROUND,
    sections=[level(0, LOW, ROUND), level(3.86, LOW, ROUND), level(3.94, MIDDLE, HIDE, 1), level(24, MIDDLE, HIDE, 1),
              level(32, between(MIDDLE, NECK, 0.06), HIDE, 1), level(36, between(MIDDLE, NECK, 0.13), HIDE, 1), level(38.3, between(MIDDLE, NECK, 0.2), between(HIDE, THUMB, 0.05), 1),
              level(39.5, between(MIDDLE, NECK, 0.29), between(HIDE, THUMB, 0.33), 1), level(41, between(MIDDLE, NECK, 0.42), between(HIDE, THUMB, 0.7), 1), level(43, between(MIDDLE, NECK, 0.63), between(HIDE, THUMB, 0.95), 1),
              level(45, between(MIDDLE, NECK, 0.84), THUMB, 1), level(48, NECK, THUMB, 1), level(50, between(NECK, UPPER, 0.1), between(HIDE, THUMB, 0.9), 1), level(51.8, between(NECK, UPPER, 0.33), between(HIDE, THUMB, 0.62), 1),
              level(53.2, between(NECK, UPPER, 0.75), between(HIDE, THUMB, 0.2), 1), level(54.3, between(NECK, UPPER, 0.95), between(HIDE, ROUND_SEAM, 0.55), 1), level(55.2, between(NECK, UPPER, 1.0), between(HIDE, ROUND_SEAM, 0.8), 2),
              level(57.4, between(UPPER, RIM, 0.03), between(ROUND_SEAM, ROUND_TOP, 0.05), 2), level(72, between(UPPER, RIM, 1.45), between(ROUND_SEAM, ROUND_TOP, 1.45), 2)],
    corner_left=54,
    stations=[40, 20, 0, -14, -23],
    back_depth=-REAR,
    lean=LEAN, lean_from=LEAN_FROM,
    deck=[(SIDE, DECK), (-27.0, DECK), (-27.2, 72), (-SIDE, 72)],
    seam_low=SEAM_LOW, seam=SEAM, seam_back=SEAM,
    bevel=0.7,
    foot=[(2.2, 0.0), (1.3, 0.2), (0.65, 0.7), (0.2, 1.5), (0.0, 2.6)],
)

# [B] Nothing of them turns in the app: the marks are not the X100V's.
MODE = Dial(
    node="dial_mode", x=-18.5, d=-13.15, z=DECK,
    neck=(9.55, 1.45), grip=(10.1, 1.75, 6.05), face=(9.05, 6.7),
    marks=[(1, "P", "ink_white"), (2, "S", "ink_white"), (3, "A", "ink_white"), (4, "M", "ink_white"), (5, "C1", "ink_white"), (6, "C2", "ink_white"), (7, "C3", "ink_white"),
           (8, "C4", "ink_white"), (10, "FILTER", "ink_white"), (11, "SP", "ink_white")],
    ticks=[], steps=12, clockwise=True, index=0, text_radius=8.35, text_size=2.25, text_stretch=0.8, pitch=1.5,
)
FUNCTION = Dial(
    node="dial_function", x=46.65, d=-13.15, z=DECK,
    neck=(8.6, 1.45), grip=(9.25, 1.75, 6.05), face=(8.15, 6.7),
    marks=[], ticks=[], steps=1, clockwise=True, index=0, text_radius=1, text_size=1, pitch=1.5,
)
REAR_DIAL = (-45.4, -19.8)  # x, d of its middle; the thumb turns it
RELEASE = (-39.4, 13.0)  # x, d of the shutter button

# [B] the housing of the viewfinder, with the flash folded into it, from the front and the side.
LEFT, RIGHT = ((-6.1, 72.4), (2.1, 83.95)), ((35.86, 72.4), (27.66, 83.95))  # its flanks
HUMP_FRONT = [(37.7, 55.6), (37.4, 63.2), (37.0, 67.5), (36.85, 70.6), *RIGHT, *LEFT[::-1], (-7.09, 70.6), (-7.24, 67.5), (-7.64, 63.2), (-7.94, 55.6)]
HUMP_SIDE = [(1.75, 55.6), (1.85, 57.0), (3.55, 62.4), (5.81, 63.5), (5.81, 71.9), (5.5, 72.5), (-1.3, 83.95), (-27.4, 83.95), (-28.65, 81.0), (-28.95, 80.2), (-30.4, 55.6)]
HUMP_PLAN = [(-9, 8), (-9, -26.5), (-6.4, -29.6), (-6.4, -33), (36.2, -33), (36.2, -29.6), (39, -26.5), (39, 8)]

LENS, barrel = lenses.xf18_55(*AXIS, FLANGE)


def crown(d):
    """How high the top of the grip is at the depth [d], and how a part on it has to be turned."""
    line = curve(CROWN[1:-1], 200)
    z = lambda e: float(np.interp(e, [a for a, _ in line], [b for _, b in line]))
    return z(d), Matrix.Rotation(math.atan2(z(d - 1) - z(d + 1), 2), 4, "X")


def on_crown(x, d, lift=0.0):
    z, way = crown(d)
    return Vector((x, -d, z)) + way.to_3x3() @ Vector((0, 0, lift)), way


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


def even(top, f):
    """Makes the top of the grip look as round as it is, in spite of the many edges of other things that end in its faces."""
    m = top.data
    ring = [f.at(i, 62.0) for i in range(len(f.points))]
    ring = np.array([p[:2] for p in ring])
    along = np.cumsum(np.linalg.norm(ring - np.roll(ring, 1, 0), axis=1))
    apart = (along[:, None] - along + along[-1] / 2) % along[-1] - along[-1] / 2
    way = np.exp(-(apart / 1.6) ** 2) * apart @ -ring  # its direction, over a few millimetres
    out = np.stack([way[:, 1], -way[:, 0]], 1) / np.maximum(np.linalg.norm(way, axis=1), 1e-9)[:, None]
    out *= np.sign((out * (ring - ring.mean(0))).sum())

    def around(co):
        """Which way the side looks at [co]."""
        far = np.linalg.norm(ring - np.array(co[:2]), axis=1)
        near = np.argsort(far)[:2]
        share = 1 / (far[near] + 1e-3)
        n = (out[near] * share[:, None]).sum(0)
        return Vector((n[0], n[1], 0)).normalized()

    above, beside, kinds = {}, {}, []
    for face in m.polygons:
        kinds.append(None)
        if face.center.x > -28 or face.center.z < 56.3:
            continue
        if face.normal.z > 0.8 and abs(face.center.z - crown(-face.center.y)[0]) < 0.08:
            kinds[-1] = above
            for i in face.vertices:
                above[i] = crown(-m.vertices[i].co.y)[1].to_3x3() @ Vector((0, 0, 1))
        elif abs(face.normal.z) < 0.65 and Vector((*face.normal[:2], 0)).normalized().dot(around(face.center)) > 0.9:
            kinds[-1] = beside
            for i in face.vertices:
                beside.setdefault(i, []).append((face.area, face.normal.z))
    for i, faces in beside.items():  # it leans in as the larger faces do
        z = sum(size * z for size, z in faces) / max(sum(size for size, _ in faces), 1e-9)
        beside[i] = (around(m.vertices[i].co) * math.sqrt(1 - z * z) + Vector((0, 0, z))).normalized()
    normals = [n.vector.copy() for n in m.corner_normals]
    for face, kind in zip(m.polygons, kinds):
        for i in face.loop_indices:
            k = m.loops[i].vertex_index
            choice = [kind[k]] if kind else [n for n in (above.get(k), beside.get(k)) if n and n.dot(face.normal) > 0.75]
            if choice:
                normals[i] = max(choice, key=lambda n: n.dot(face.normal))
    shapes.look(top, normals)


def area(points):
    return sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(points, points[1:] + points[:1]))


def sign(points, mat, at, way="up"):
    return flat("sign", points if area(points) > 0 else points[::-1], mat, at, way)


def build(c, root, top, f):
    """The parts of this body. Returns what belongs to it, and what belongs to the barrel of the lens."""
    p = []
    # --- Top [B]: the grip's top falls to both ends, and the mode dial stands in a bay next to it.
    cut(top, prism("above", [*[(d, z) for d, z in curve(CROWN[1:-1], 34)], CROWN[-1], (40, 90), (-60, 90), CROWN[0]], -80, -26.0, "silver", "side"))
    bay = [(-20, 4), (-28.6, 4), (-28.9, 0.3), (-30.2, -0.35), (-31.6, -1.65), (-32.5, -3.0), (-33.0, -4.9), (-33.15, -9.5), (-32.9, -17.1), (-32.3, -22.0), (-31.4, -25.0), (-30.3, -40), (-20, -40)]
    cut(top, prism("bay", bay, DECK, 90, "silver"))
    soften(top, 0.55, 2, 42)
    cut(top, slab("hole", 16.4, 4.75, 1.0, [(0, -12), (0, 8)], "hollow", (-40.83, -23.5, 59.35), "front"))
    p += command_dial((-40.83, -15.35, 59.5), "front", 9.7, 3.1, None, pitch=1.35)
    p += rear_dial(top)
    even(top, f)

    house = ilc.hump(HUMP_FRONT, HUMP_SIDE, HUMP_PLAN)
    cut(house, slab("hole", 20.9, 10, 0.4, [(0, 81.4), (0, 90)], "silver", (14.9, 30.0, 0)))
    p += [house, *ilc.hot_shoe(house, 14.9, -9.2, -26.6, 84.65, 20.9, 81.4, rail=(3.95, 0.95), block=(7.9, -13.8, -28.4))]
    p.append(slab("shoe_floor", 15.4, 17.2, 0.3, [(0, 0), (0, 0.03)], "black", (14.9, 17.9, 81.92), steps=2))
    p += seams()
    p += collar()
    p += keys()
    p += signs(root)

    # --- Front [B]
    p += ilc.mount((AXIS[0], 0, AXIS[1]), (28.2, 3.3), 27.2, FLANGE, profile=[(29.9, -0.3), (29.85, 1.3), (28.2, 3.25), (27.25, 3.3)])
    p.append(lathe("mount_inside", [(21.8, 1.4), (0.05, 1.4)], "hollow", (AXIS[0], 0, AXIS[1]), "front", 40))
    p += unlock()
    at = (-14.86, -0.02, 60.88)
    p.append(lathe("lamp_ring", [(2.85, -0.4), (2.8, 0.08), (2.5, 0.12), (2.3, -0.1), (1.8, -0.35), (1.5, -0.5)], "black_metal", at, "front", 36))
    lamp_node("lamp_front", at, "front", 1.55, root)
    p += name((40.1, -0.03, 60.92), "front")
    p += [lathe("microphone", [(0.75, 0.0), (0.05, 0)], "hollow", (x, -2.72, 59.7), Matrix.Rotation(math.radians(-17), 4, "X") @ TURN["front"], 20) for x in (-4.75, 34.4)]

    p += sides(f)
    p += rear(root, f)
    p += bottom()
    return p, barrel


def name(at, way):
    """[B] the model's name, whose letters are of straight strokes. [at]: its left end, half way up."""
    strokes = [[(0, 1.95), (0.8, 1.95), (3.2, 0.2), (4.0, 0.2)], [(0, 0.2), (0.8, 0.2), (3.2, 1.95), (4.0, 1.95)], [(4.4, 1.05), (5.55, 1.05)],
               [(9.35, 1.95), (6.45, 1.95), (6.15, 1.75), (6.15, 1.3), (6.45, 1.08), (9.15, 1.08), (9.45, 0.86), (9.45, 0.42), (9.15, 0.2), (6.1, 0.2)],
               [(9.85, 1.95), (10.75, 1.95), (10.75, 0.0)]]
    nought = [(12.2, 0.2), (14.4, 0.2), (14.8, 0.5), (14.8, 1.65), (14.4, 1.95), (12.2, 1.95), (11.8, 1.65), (11.8, 0.5)]
    put = lambda points: [(x, y - 1.07) for x, y in points]
    return [ilc.groove(put(line), 0.42, at, way, "ink_white", closed=False) for line in strokes] + [ilc.groove(put(nought), 0.42, at, way, "ink_white")]


# --- On the top plate ----------------------------------------------------------------------------

def rear_dial(top):
    """[B] the dial for the thumb: it lies in the slope of the grip's top, and looks out of the back."""
    x, d = REAR_DIAL
    z = 67.45
    way = Matrix.Rotation(math.radians(-8.3), 4, "X")
    at = (x, -d, z)
    cut(top, lathe("well", [(9.75, -4.6), (9.75, 12)], "hollow", at, way, 64, True, True))
    p = [knurled("grip", 9.25, -4.0, 0.0, at, way, 72, 1.5), lathe("face", [(9.25, 0.0), (8.15, 0.75), (8.05, 0.82), (3.05, 0.82), (2.95, 0.7), (2.55, 0.7), (2.45, 0.82), (0.05, 0.82)], "silver", at, way, 72),
         lathe("below", [(9.25, -4.0), (0.05, -4.0)][::-1], "hollow", at, way, 48)]
    return p


def switch():
    """Where that switch stands: it leans forward a little more than what it stands on."""
    x, d = RELEASE
    return Vector((x, -d, crown(d)[0])), Matrix.Rotation(math.radians(11.8), 4, "X")


def collar():
    """[B] the switch for the power, and its lever."""
    at, way = switch()
    p = [lathe("collar", [(7.95, -0.6), (7.95, 0.35), (7.75, 0.6), (7.2, 0.95), (6.6, 1.35), (5.85, 2.3), (5.6, 2.5), (5.0, 2.6), (4.45, 2.4), (4.35, 0.8)], "silver", at, way, 72),
         lathe("rim", [(5.72, 2.46), (5.55, 2.57), (5.15, 2.63)], "black_metal", at, way, 72),
         lathe("floor", [(4.4, 0.9), (2.0, 0.9)], "hollow", at, way, 32)]
    parts = [prism("tab", [(-3.6, 5.0), (3.6, 5.0), (3.2, 8.9), (2.7, 9.3), (-2.7, 9.3), (-3.2, 8.9)], 0.25, 2.35, "silver")]
    for x in (-1.35, 1.35):
        cut(parts[0], slab("flute", 1.5, 4, 0.5, [(0, 0.8), (0, 4)], "silver", (x, -9.2, 0), steps=3))
    for v in parts[0].data.vertices:  # it falls towards its tip
        if v.co.z > 0.5:
            v.co.z += 0.24 * (v.co.y + 5.7)
    soften(parts[0], 0.25, 2)
    p += [place(o, at, way) for o in parts]
    turn = way @ Matrix.Rotation(math.radians(194), 4, "Z")  # the mark, at OFF
    p.append(place(slab("pointer", 2.0, 0.85, 0.4, [(0, 0), (0.05, 0.12)], "ink_white", (5.9, 0, 2.2), Matrix.Rotation(math.radians(36), 4, "Y"), 3), at, turn))
    return p


def keys():
    """[B] the three buttons on the grip and the words for the switch."""
    at, way = on_crown(-51.85, 4.55)
    p = [lathe("ring", [(2.8, 0.03), (2.3, 0.03)], "hollow", at, way, 40), lathe("record", [(2.35, 0), (2.35, 0.35), (2.15, 0.55), (0.05, 0.55)], "silver", at, way, 40),
         disc(0, 0, 0.95, "ink_red", at + way.to_3x3() @ Vector((0, 0, 0.58)), way)]
    for x, label in ((-39.95, "ISO"), (-50.75, "Q")):
        at, way = on_crown(x, -4.6)
        p += [slab("gap", 7.6, 4.0, 1.4, [(0, 0), (0, 0.05)], "hollow", at, way), slab("key", 7.0, 3.4, 1.15, [(0, 0), (0, 0.25), (0.35, 0.45)], "silver", at, way),
              place(text(label, 1.75, (0, 0, 0.48), mat="ink_white", turn=180, stretch=0.95), at, way)]
    for word, x, d, wide, dot in (("OFF", -51.6, 15.05, 4.05, -48.75), ("ON", -51.95, 10.95, 3.3, -49.3)):
        at, way = on_crown(x, d, 0.03)
        p += [place(text(word, 1.75, (0, 0, 0), mat="ink_white", turn=180, width=wide), at, way), disc(0, 0, 0.42, "ink_white", *on_crown(dot, d, 0.03))]
    return p


def signs(root):
    """[B] what else is on the two dials and printed next to them, and the lever for the flash."""
    p = []
    # The two marks on the mode dial that are no plain letters: AUTO in a box, and the film camera.
    x, y, z = MODE.x, -MODE.d, DECK + MODE.face[1] + 0.02
    p += [slab("box", 6.3, 2.45, 0.35, [(0, 0), (0, 0.005)], "ink_white", (x + 5.55, y, z), steps=2), text("AUTO", 1.8, (x + 5.55, y, z + 0.02), mat="black", turn=180, width=5.7)]
    a = math.radians(-9 * 30)
    film = merge([box(0.7, 0.35, 1.3, 1.5, "ink_white"), sign([(0.7, -0.2), (0.05, -1.35), (1.35, -1.35)], "ink_white", (0, 0, 0)), disc(-0.65, 0.62, 0.62, "ink_white"), disc(-0.65, -0.62, 0.62, "ink_white")])
    p.append(place(film, (x + 6.3 * math.cos(a), y + 6.3 * math.sin(a), z), Matrix.Rotation(math.pi, 4, "Z")))
    p.append(lathe("line", [(3.05, 0.0), (2.6, 0.0)], "hollow", (FUNCTION.x, -FUNCTION.d, z), segments=48))
    # The index on the flank of the housing.
    at, way = ilc.slope(*LEFT, (0.14, MODE.d - 0.1))
    p.append(place(slab("index", 1.0, 2.3, 0.45, [(0, 0), (0, 0.03)], "ink_white", steps=4), at, way))
    # Where the sensor is, the flash, and which way its lever goes.
    x, y, up = 58.45, 12.6, DECK + 0.03
    p += [ilc.groove([(0.95 * math.cos(a), 0.95 * math.sin(a)) for a in np.linspace(0, 2 * math.pi, 24, endpoint=False)], 0.42, (x, y, up), "up", "ink_white"), box(0, 0, 3.1, 0.4, "ink_white", (x, y, up))]
    bolt = [(0.45, 1.75), (-0.6, 1.75), (-1.0, 0.1), (-0.15, 0.1), (-0.45, -0.5), (-0.85, -0.5), (-0.2, -1.75), (0.95, -0.5), (0.45, -0.5), (0.75, 0.45), (0.2, 0.45)]
    p.append(sign([(-a, -b) for a, b in bolt], "ink_white", (59.0, 19.8, up)))
    p.append(ilc.groove([(59.2, 22.1), (58.7, 23.0), (58.1, 23.7), (57.6, 24.1)], 0.4, (0, 0, up), "up", "ink_white", closed=False))
    p.append(sign([(56.6, 24.9), (57.2, 23.4), (58.15, 24.35)], "ink_white", (0, 0, up)))
    at, way = (FUNCTION.x, -FUNCTION.d, DECK), Matrix.Rotation(math.radians(40), 4, "Z")
    arm = prism("lever", [(7, 3.1), (13.3, 2.0), (14.1, 1.2), (14.1, -1.2), (13.3, -2.0), (7, -3.1)], 0.3, 2.9, "silver")
    p += [place(soften(arm, 0.35, 2), at, way), lathe("ring", [(9.0, -0.1), (9.0, 1.1), (8.7, 1.3)], "silver", at, segments=72), lathe("ring", [(9.7, -0.1), (9.7, 1.1), (9.45, 1.3)], "silver", (MODE.x, -MODE.d, DECK), segments=72)]
    return p


def seams():
    """[B] the gaps round the flash, which is folded into the housing."""
    p = [slab("seam", 41.5, 0.22, 0.05, [(0, -0.05), (0, 0.03)], "hollow", (AXIS[0], -5.83, 71.75), "front", 1)]
    for flank, side in ((LEFT, -1), (RIGHT, 1)):
        share = lambda z: (z - flank[0][1]) / (flank[1][1] - flank[0][1])
        path = [ilc.slope(*flank, (share(z), d))[0] for d, z in ((5.4, 72.55), (-24.9, 72.55), (-25.35, 73.0), (-25.6, 79.8), (-25.9, 80.3), (-28.8, 80.6))]
        out = ilc.slope(*flank, (0.5, 0))[1].to_3x3() @ Vector((0, 0, 1))
        p.append(ribbon("seam", path, 0.18, "hollow", lambda i, out=out: out))
    return p


# --- The front -----------------------------------------------------------------------------------

def unlock():
    """[B] the button that lets go of the lens, on its tongue."""
    x, z = -12.25, 11.55
    at = (x, 0, z)
    ring = lambda a, r=28.6: (AXIS[0] + r * math.cos(math.radians(a)), AXIS[1] + r * math.sin(math.radians(a)))
    arc = [(x + 5.1 * math.cos(math.radians(a)), z + 5.1 * math.sin(math.radians(a))) for a in range(150, 331, 15)]
    tongue = prism("tongue", [ring(196), *arc, ring(241), ring(219, 24)], -0.3, 3.9, "silver", "front")
    way = Matrix.Rotation(math.radians(-45), 4, "Y") @ TURN["front"]
    knob = lathe("release", [(3.55, 4.4), (3.55, 6.9), (3.2, 7.35), (0.05, 7.35)], "black_metal", (0, 0, 0), "up", 40)
    cut(knob, slab("groove", 20, 3.4, 0.4, [(0, 6.7), (0, 9)], "black_metal", (0, 3.9, 0), steps=2))
    return [soften(tongue, 0.3, 2),
            lathe("boss", [(5.17, -0.3), (5.12, 5.2), (4.8, 5.75), (4.3, 5.8), (4.0, 5.0)], "silver", at, "front", 56),
            lathe("release_gap", [(4.1, 4.9), (2.5, 4.9)], "hollow", at, "front", 32), place(knob, at, way)]


# --- The sides and the back ----------------------------------------------------------------------

def trace(f, points, side, width=0.3, mat="hollow", lift=0.08):
    """A line on the side of the body along [points] (d, z)."""
    fine = [points[0]]
    for (a, b), (c, e) in zip(points, points[1:]):
        n = max(1, math.ceil(math.hypot(c - a, e - b) / 2.0))
        fine += [(a + (c - a) * i / n, b + (e - b) * i / n) for i in range(1, n + 1)]
    path, normals = [], []
    for d, z in fine:
        half = sorted({round(-y, 3): abs(x) for x, y, _ in (f.at(i, z) for i in range(len(f.points))) if x * side > 48}.items())
        look = lambda e: float(np.interp(e, [a for a, _ in half], [b for _, b in half]))
        path.append(Vector((side * look(d), -d, z)))
        normals.append(Vector((side, (look(d + 0.4) - look(d - 0.4)) / 0.8, 0)).normalized())
    return ribbon("line", path, width, mat, lambda i: normals[i], lift)


def eyelet(side):
    """[B] what the strap goes through: a tongue with a hole, bent out of a plate."""
    x, d, z = (64.82, -5.95, 60.15) if side > 0 else (-63.1, -13.45, 60.15)
    r = 2.8
    root_x = side * (59.5 if side > 0 else 57.6)
    out = [(root_x, z - 4.0), (x - side * 2.6, z - 4.0), (x - side * 0.9, z - 3.55)] + [(x + side * r * math.cos(a), z + r * math.sin(a)) for a in np.radians(np.linspace(-62, 62, 13))] + [(x - side * 0.9, z + 3.55), (x - side * 2.6, z + 4.05), (root_x, z + 4.0)]
    tongue = prism("eyelet", out, d - 1.55, d + 1.55, "silver_bright", "front")
    cut(tongue, lathe("hole", [(1.35, -9), (1.35, 9)], "silver_bright", (x, -d, z), "front", 28, True, True))
    foot = prism("eyelet_foot", [(root_x, z - 3.9), (x - side * 2.9, z - 3.85), (x - side * 3.0, z + 3.85), (root_x, z + 3.9)], d - 2.0, d + 2.0, "silver_bright", "front")
    return [soften(tongue, 0.35, 2, 40), soften(foot, 0.3, 2, 40)]


def sides(f):
    """[B] the doors, the caps and the eyelets."""
    p = [*eyelet(-1), *eyelet(1)]
    p += [trace(f, points, 1) for points in ([(-10.2, 0.6), (-10.2, 56.2)], [(-10.3, 21.4), (-24.9, 21.4), (-24.9, 49.1), (-10.3, 49.1)])]
    p += [trace(f, [(-9.05, 4.0), (-9.05, 56.3)], -1, 0.95, "silver", 0.05), trace(f, [(-9.53, 4.0), (-9.53, 56.3)], -1, 0.2, lift=0.1)]
    p.append(text("HDMI", 1.75, (SIDE + 0.08, 17.6, 51.6), TURN["right"] @ Matrix.Rotation(math.pi / 2, 4, "Z"), "silver", width=8.8))
    p += [slab("speaker", 1.0, 3.5, 0.5, [(0, -0.02), (0, 0.04)], "hollow", (SIDE + 0.1, d, 12.9), TURN["right"] @ Matrix.Rotation(math.pi / 2, 4, "Z")) for d in (14.0, 16.4, 18.5)]
    # The flap over the microphone's socket.
    flap = [*[(-15.96 + 4.12 * math.cos(a), 57.95 + 4.12 * math.sin(a)) for a in np.radians(np.linspace(-90, 142, 32))], (-20.2, 59.0), (-21.4, 58.35), (-23.7, 58.25), (-24.4, 57.9), (-24.6, 57.2), (-24.6, 54.3), (-24.2, 53.85)]
    body = prism("flap", flap, 61.0, 63.95, "black", "side")
    p += [soften(body, 0.35, 2), text("MIC", 1.75, (63.98, 15.5, 57.6), TURN["right"] @ Matrix.Rotation(math.pi / 2, 4, "Z"), "silver", width=4.2)]
    return p


def rear(root, f):
    """[B] the back."""
    p = []
    # The plate the controls are on. It goes on behind the monitor, and at the top it leans forward with the top plate.
    ahead = lambda z: REAR + 0.04 - LEAN * max(0.0, z - LEAN_FROM)
    steps = [(-x, z) for x, z in ((42.15, 56.5), (42.15, 28.0), (42.25, 26.6), (42.8, 25.2), (43.8, 23.9), (44.4, 22.9), (44.75, 21.6), (44.8, SEAM_LOW + 0.05))]
    outline = [*steps, (55.0, SEAM_LOW + 0.05), (55.0, 56.5)]
    panel = prism("panel", outline, -REAR - 0.04, -27.5, "silver", "front")
    cut(panel, prism("slope", [(-ahead(LEAN_FROM), LEAN_FROM), (-ahead(60), 60), (-50, 60), (-50, LEAN_FROM)], -70, 70, "silver", "side"))
    leather = bpy.data.objects["leather"]  # hidden there, but for what the recess would show
    b = bmesh.new()
    b.from_mesh(leather.data)
    bmesh.ops.delete(b, geom=[face for face in b.faces if all(-42.1 < v.co.x < 46.1 and v.co.y > REAR - 0.2 and v.co.z < 24.1 for v in face.verts)], context="FACES")
    b.to_mesh(leather.data)
    b.free()
    cut(panel, prism("recess", [(-20, 20.9), (-29.9, 20.9), (-34.0, 20.0), (-35.3, 19.1), (-35.7, 17.8), (-35.7, 11.0), (-35.3, 9.6), (-34.0, 8.7), (-29.9, 7.7), (-20, 7.7)], -40, -30.0, "silver", "front"))
    p.append(soften(panel, 0.3, 2))
    p.append(ribbon("seam", [(x - 0.12, REAR + 0.01 + (0.06 if z < LEAN_FROM else -LEAN * (z - LEAN_FROM)), z) for x, z in [(-42.15, 56.4), (-42.15, LEAN_FROM), *steps[1:]]], 0.22, "hollow", lambda i: (0, 1, 0), 0.03))
    p.append(box(0, 0, 13.0, 0.25, "hollow", (-35.8, REAR - LEAN * (56.35 - LEAN_FROM) + 0.09, 56.35), Matrix.Rotation(math.atan(LEAN), 4, "X") @ TURN["back"]))
    plate = bpy.data.objects["bottom"]
    for v in plate.data.vertices:  # where the outlines of front and back meet, narrowed they overlap by a hair
        if 14.8 < v.co.y < 15.1:
            v.co.y = 15
    cut(shapes.weld(plate), prism("hole", [(-29.3, -25.6), (54.0, -25.6), (54.0, -40), (-29.3, -40)], -1, 4.4, "hollow"))
    p.append(slab("gap", 83.8, 51.2, 1.4, [(0, 0), (0, 0.05)], "hollow", (12.4, REAR + 0.02, 28.8), "back", 3))

    lamp_node("lamp", (-33.03, REAR, 50.36), "back", 0.75, root)
    p.append(lathe("lamp_rim", [(1.0, 0.0), (1.0, 0.06), (0.7, 0.06)], "hollow", (-33.03, REAR + 0.04, 50.36), "back", 24))

    # The keys on the top plate.
    for x, kind in ((54.0, "drive"), (43.35, "play")):
        at, way = f.back(x, 60.76)
        p += button(at, way, Button(x, 60.76, 2.75, 2.45, 0.65, ring_mat="hollow"))
        put = at + way.to_3x3() @ Vector((0, 0, 0.7))
        if kind == "play":
            p += ilc.icon("play", 2.1, put, way, "ink_white")
        else:
            p += [box(-0.35, 0.2, 2.5, 1.6, "ink_white", put, way), box(-0.35, 1.05, 1.0, 0.5, "ink_white", put, way), disc(-0.35, 0.2, 0.5, "black", put + way.to_3x3() @ Vector((0, 0, 0.02)), way),
                  *[ilc.groove([(-1.2 + k, -0.95 - k), (1.3 + k, -0.95 - k), (1.3 + k, 0.55 - k)], 0.2, put, way, "ink_white", closed=False) for k in (0.0, 0.42)]]
    at, way = f.back(49.3, 60.76, 0.04)
    p += ilc.icon("delete", 2.5, at, way, "ink_white")
    for x, label, r in ((-15.3, "AEL", 2.45), (-27.2, "AF\nON", 3.05)):
        at, way = f.back(x, 60.76)
        p += button(at, way, Button(x, 60.76, r + 0.3, r, 0.65, ring_mat="hollow", label=label, label_size=1.7, stretch=0.95))
    # Those on the plate, and the stick.
    p.append(lathe("stick_rise", [(5.2, 0.0), (4.6, 0.12), (4.1, 0.4), (3.8, 0.45)], "silver", (-35.95, REAR, 39.72), "back", 48))
    p += ilc.focus_stick((-35.95, REAR + 0.7, 39.72), "back", 3.95, 2.2)
    for z, label in ((19.44, "MENU\nOK"), (10.57, "DISP\nBACK")):
        p += button((-40.35, REAR, z), "back", Button(-40.35, z, 2.95, 2.6, 0.7, "silver", "hollow", label, 1.35, stretch=0.95))

    # The monitor, closed with its picture outwards, and its hinge.
    corner = [(-34, 3.0), (-32.6, 3.0), (-32.4, 2.0), (-31.7, 1.2), (-30.4, 0.7), (-30.4, 0), (-34, 0)]  # round at the bottom like the body
    screen_node(root, 12.17, 26.88, 81.9, 52.1, -REAR - 0.15, 6.4, glass=(11.36, 26.95, 69.6, 44.2), picture=(13.17, 26.92, 64.2, 42.8), edge=(0.7, 0.6), corner=1.6, without=prism("corner", corner, -40, 60, "black", "side"))
    p += hinge()
    p += finder()
    return p


def hinge():
    """[B] the hinge at the side, in three parts, with its screws and the stop of the monitor."""
    p = []
    for low, high, less in ((38.25, 52.5, 0.0), (16.2, 37.85, 0.35), (5.25, 15.75, 0.0)):
        a, b = SIDE - 0.4 - less, -REAR - 0.4 + less
        plan = [(54.0, -25.8), (a, -25.8), (a, b + 4.4), (a - 0.5, b + 2.4), (a - 1.6, b + 1.0), (a - 3.2, b + 0.2), (a - 4.6, b), (54.0, b)]
        p.append(soften(prism("hinge", plan, low, high, "silver"), 0.3, 2, 30))
    core = [(54.6, -26), (62.2, -26), (62.2, -30), (60.5, -32), (54.6, -32)]
    p.append(prism("hinge_core", core, SEAM_LOW, 53.6, "hollow"))
    # What is over it: a lip of the top plate, and under that the body.
    p.append(soften(prism("lip", [(54.0, -25.5), (62.88, -25.5), (62.85, -26.4), (62.0, -28.6), (60.6, -30.3), (58.5, -31.1), (54.0, -31.25)], 55.25, 56.36, "silver"), 0.2, 2, 50))
    p.append(prism("neck", [(54.0, -25.5), (62.76, -25.5), (62.5, -26.4), (61.7, -28.4), (60.3, -29.9), (58.3, -30.75), (54.0, -30.85)], 53.4, 55.3, "black"))
    for z in (43.37, 10.6):
        at = (SIDE - 0.4, 27.9, z)
        p += [lathe("screw_well", [(1.5, 0.02), (1.0, 0.02)], "hollow", at, "right", 24), lathe("screw", [(1.2, 0.02), (1.15, 0.1), (0.05, 0.1)], "silver", at, "right", 24)]
        p += [slab("cross", 1.3, 0.3, 0.05, [(0, 0.1), (0, 0.12)], "hollow", at, TURN["right"] @ Matrix.Rotation(a, 4, "Z"), 1) for a in (0, math.pi / 2)]
    p += [lathe("stop", [(1.95, 0), (1.85, 0.35), (1.4, 0.6), (0.05, 0.7)], "silver", (55.1, REAR + 0.02, 26.75), "back", 28), slab("stop", 5.6, 3.8, 0.4, [(0, 0), (0.1, 0.45), (0.6, 0.65)], "silver", (52.0, REAR, 26.75), "back", 3)]
    return p


def finder():
    """[B] the black end of the housing with the eyecup, the wheel for the dioptre and the key next to it."""
    x = AXIS[0] + 0.02
    rim = [(-3.0, 54.9), (-4.3, 56.3), (-4.6, 62.0), (-4.45, 71.0), (2.6, 79.3), (4.2, 80.0)]
    rim = [*rim, *[(2 * x - a, b) for a, b in rim[::-1]]]
    far = [(0.8, 55.6), (0.2, 56.6), (0.0, 62.0), (0.2, 71.0), (4.4, 78.4), (5.6, 79.1)]
    far = [*far, *[(2 * x - a, b) for a, b in far[::-1]]]
    ring = lambda points, d: [(a, -d, b) for a, b in points]
    block = solid("finder", [ring(rim, -28.0), ring(rim, -33.0), ring(far, -35.1)], "black")
    wheel = (28.65, 29.3, 67.7)
    cut(block, slab("hole", 3.0, 12.6, 0.4, [(0, 0), (0, 12)], "hollow", (wheel[0], 28.9, wheel[2]), "back", 2))
    p = [soften(block, 0.5, 2)]
    p.append(toothed("dioptre", 6.95, -1.3, 1.3, wheel, "right", 0.85, 0.35, "black"))
    p += [lathe("dioptre_side", [(6.65, 1.3), (0.05, 1.3)], "black", wheel, side, 40) for side in ("right", "left")]
    way = Matrix.Rotation(math.radians(26), 4, "Z") @ TURN["back"]
    key = Vector((-0.55, 34.25, 66.55))
    p += [slab("key_gap", 5.0, 7.1, 1.2, [(0, 0.0), (0, 0.25)], "hollow", key, way, 4), slab("key", 4.3, 6.4, 0.95, [(0, 0), (0, 0.4), (0.25, 0.6)], "black_metal", key, way, 4)]
    p.append(lathe("neck", [(10.6, 0), (10.6, 3.3), (12.0, 6.0)], "black", (x, 29.0, 67.75), "back", 56))
    p += ilc.eyecup((x, 34.3, 67.75), 24.8, 24.8, 12.35, 5.1, (0.0, 0.2, 7.9), 0.25, (5.2, 9.9), None)
    return p


def bottom():
    """[B] doors, thread, screws and feet."""
    thin = lambda name, w, h, r, x, d, mat="hollow", lift=0.02: slab(name, w, h, r, [(0, 0), (0, lift)], mat, (x, -d, 0.0), "down", 4)
    door = [(-58.3, 16.6), (-57.4, 18.0), (-56.0, 18.6), (-40.6, 18.6), (-39.0, 18.0), (-38.0, 16.6), (-37.1, 11.0), (-36.1, 3.0), (-36.0, -3.4), (-35.6, -4.6), (-34.0, -5.3), (-32.9, -5.9), (-32.4, -7.0), (-32.4, -24.6), (-33.0, -25.8), (-34.2, -26.2), (-57.2, -26.2), (-58.7, -25.5), (-59.4, -24.0), (-59.4, 10.0)]
    p = [ilc.groove(door, 0.4, (0, 0, -0.03), "down"),
         ilc.groove([(-38.4, -6.5), (-38.4, -25.9)], 0.3, (0, 0, -0.03), "down", closed=False), ilc.groove([(-32.5, -15.1), (52.8, -15.1), (54.3, -14.1), (56.3, -11.4), (57.8, -10.3), (62.5, -10.3)], 0.14, (0, 0, -0.03), "down", closed=False),
         thin("latch_gap", 7.5, 10.7, 0.8, -50.3, -5.0, "hollow", 0.04), thin("latch", 4.0, 9.8, 0.4, -51.6, -5.0, "silver", 0.3), thin("latch_groove", 0.4, 9.4, 0.1, -51.6, -5.0, "hollow", 0.32),
         thin("tab_gap", 7.3, 5.6, 0.4, -49.0, -22.6), thin("tab", 6.7, 5.1, 0.3, -49.0, -22.6, "silver", 0.05),
         lathe("tripod", [(3.95, 0.0), (3.9, 0.12), (3.4, 0.12), (3.2, -0.3)], "silver_bright", (11.49, 15.29, 0), "down", 40), lathe("thread", [(3.25, 0.03), (0.05, 0.03)], "hollow", (11.49, 15.29, 0), "down", 24)]
    for x, d in ((8.47, -8.95), (8.47, -21.48), (14.51, -21.48), (-29.45, -18.27), (54.73, -8.79), (54.73, -18.27)):
        p += [lathe("screw_well", [(1.75, 0.02), (1.3, 0.02)], "hollow", (x, -d, 0), "down", 24), lathe("screw", [(1.45, 0.02), (1.35, 0.12), (0.05, 0.16)], "black_metal", (x, -d, 0), "down", 24)]
        p += [thin("cross", w, h, 0.05, x, d, "hollow", 0.18) for w, h in ((1.5, 0.4), (0.4, 1.5))]
    for x, d in ((-48.69, 21.1), (-48.65, -28.0), (54.71, -4.2), (57.23, -28.0)):
        p.append(lathe("foot", [(1.0, 0), (1.0, 0.35), (0.8, 0.5), (0.05, 0.5)], "black", (x, -d, 0), "down", 20))
    return p


def release():
    """The shutter button."""
    at, way = switch()
    return tuple(at), [lathe("release", [(4.1, 0.8), (4.1, 2.6), (3.85, 3.0), (3.0, 3.2), (0.05, 3.35)], "silver", at, way, 48)]


CAMERA = Camera(
    name="xs10", title="Fujifilm X-S10", size=(126.0, 85.1, 65.4), depth=REAR,
    shell=SHELL, lens=LENS, dials=[MODE, FUNCTION], build=build, release=release,
    footprint=(133.5, 76.3, -39.6), own_shadow=True, dress={"silver": "paint", "knurl": "knurl_black"},
)
