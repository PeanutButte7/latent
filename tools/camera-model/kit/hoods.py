"""Lens hoods. Each is made around the lens, whose axis is Z here; heights are depths as in a spec, measured from the
flat front of the body. [back] is where the hood's own ring begins, in place of the lens's front ring."""

import math

import bpy  # before bmesh, which only exists then
import bmesh
import numpy as np
from mathutils import Matrix, Vector

from .materials import M
from .shapes import cut, knurled, lathe, loft, mesh, place, rounded_rect, slab


def cut_circle(r, y, z, corner=3.0, flat=8, bend=6, arc=20):
    """A circle of radius [r] whose top and bottom are cut off at height [y], with rounded corners. Each
    point is at the same part of the outline whatever the sizes, so that rings of them can be skinned."""
    y = min(y, r - 1e-3)
    x = math.sqrt((r - corner) ** 2 - (y - corner) ** 2)  # of the middle of the corner
    lean = math.atan2(y - corner, x)
    # From the middle of the right side to the middle of the top.
    quarter = [(r * math.cos(a), r * math.sin(a)) for a in np.linspace(0, lean, arc, endpoint=False)]
    quarter += [(x + corner * math.cos(a), y - corner + corner * math.sin(a))
                for a in np.linspace(lean, math.pi / 2, bend, endpoint=False)]
    quarter += [(x * k, y) for k in (1, *np.linspace(0.94, 0, flat))]
    half = quarter + [(-px, py) for px, py in reversed(quarter[:-1])]
    return [(px, py, z) for px, py in half + [(-px, -py) for px, py in half[1:-1]]]


def faceted(back, radius=28.4, length=27.2):
    """SmallRig 5848/5849: a barrel on a milled ring that narrows at its very front, where a plane that leans back cuts
    off its top, and another its bottom. Diameter and length are the maker's; all the rest is measured from his
    pictures against them, in a hood of 27.3 x 25.18 mm that is then scaled."""
    k, s = length / 25.18, radius / 27.25
    parts = [lathe("ring", [(26.4, 0), (27.0, 0.3), (27.0, 0.5)], "silver", segments=96),
             lathe("ring", [(27.0, 5.6), (27.0, 6.0)], "silver", segments=96),
             # Dark where the hood is screwed on.
             lathe("gap", [(27.0, 6.0), (25.8, 6.05), (25.8, 7.2)], "hollow", segments=96)]
    reach, front, low, lean = 26.3, 25.0, 18.95, 1.33  # the facets: from the barrel to the edge, by how much for each mm
    start = front - (reach - low) / lean
    parts.append(lathe("barrel", [(25.8, 6.9), (26.75, 6.95), (27.0, 7.2), (27.25, 17.1), (26.45, 17.9), (26.0, 17.95)], "silver", segments=128))

    def around(z, narrow=22.6, end=24.25):
        return reach - max(0, z - narrow) / (front - narrow) * (reach - end)

    def cut_at(z):
        return low + (front - z) * lean

    heights = [start + (front - start) * t for t in (0, 0.01, 0.04, 0.09, 0.16, 0.25, 0.36, 0.48, 0.5645, 0.7, 0.85, 1)]
    parts.append(loft("cut", [cut_circle(around(z), cut_at(z), z) for z in [17.8] + heights], "silver", False, False))
    # The edge: level, as wide as the wall is thick, its outer corner catching the light.
    rim = [cut_circle(24.25, low, front), cut_circle(24.1, low - 0.15, front + 0.18), cut_circle(23.3, low - 0.95, front + 0.18)]
    parts.append(loft("edge", rim, "silver", False, False))
    parts.append(loft("edge_in", [rim[-1], cut_circle(23.15, low - 1.1, front)], "silver", False, False))
    # The inside follows the outside, and gets ribs further in.
    wall = 1.15
    heights = [front - (front - start) * t for t in (0, 0.2, 0.4355, 0.6, 0.75, 0.88, 0.96, 0.995, 2.1)]
    parts.append(loft("inside", [cut_circle(around(z) - wall, cut_at(z) - wall, z) for z in heights], "hollow", False, False))
    ribs = [(reach - wall + 0.1, 13.6)]
    for i in range(4):
        z = 13.4 - 2.1 * i
        ribs += [(24.7 - 0.12 * i, z - 0.1), (24.7 - 0.12 * i, z - 0.5), (25.1, z - 0.9), (25.1, z - 2.0)]
    parts.append(lathe("ribs", ribs + [(25.0, 4.6), (24.2, 4.4), (24.1, 4.2)], "black_metal", segments=96))
    for o in parts:
        o.data.transform(Matrix.Translation((0, 0, back)) @ Matrix.Diagonal((s, s, k, 1)))
    parts.append(knurled("grip", 27.0 * s, back + 0.5 * k, back + 5.6 * k, (0, 0, 0), segments=96))
    return parts


def vented(back, radius=32.5, length=18.0, neck=28.6, slots=6):
    """Fujifilm LH-X100 on its adapter ring AR-X100: a round hood in two steps. The slots are in the step."""
    step, front = back + 0.47 * length, back + length
    wide = radius - 0.7  # it opens a little towards the front
    segments = 120
    parts = [lathe("adapter", [(26.6, 0.0), (27.6, 0.25), (27.6, 2.2), (27.3, 2.5), (26.8, 2.5), (26.8, 3.1)], "silver", (0, 0, back), segments=96),
             lathe("neck", [(neck - 1.6, back + 2.9), (neck - 0.25, back + 2.9), (neck, back + 3.2), (neck, step)], "silver", segments=segments),
             lathe("outside", [(wide - 0.2, step), (wide, step + 0.25), (radius, front - 0.25), (radius - 0.25, front), (radius - 0.95, front)], "silver", segments=segments)]
    # Fine threads against reflections, inside.
    inside = [(radius - 0.95, front), (radius - 1.15, front - 0.2)]
    for i in range(5):
        z = front - 0.9 - i * 1.3
        inside += [(radius - 1.15 - 0.03 * i, z), (radius - 0.95 - 0.03 * i, z - 0.3)]
    inside += [(wide - 0.9, step + 1.2)]
    parts.append(lathe("inside", inside, "black", segments=segments))
    parts.append(lathe("inside_neck", [(neck - 1.0, step + 1.2), (neck - 1.2, step), (neck - 1.6, back + 5.2), (24.6, back + 5.0), (24.4, back + 4.6)], "black", segments=segments))
    # The step: silver behind and black in front, with slots right through it.
    share = segments // slots
    open_ = lambda i: share * 0.2 <= i % share < share * 0.8
    r_in, r_out = neck + 0.25, wide - 0.95
    for name, z, mat, down in (("step", step, "silver", True), ("step_in", step + 1.2, "black", False)):
        lines = [neck - (0 if down else 1.0), r_in, r_out, wide - (0.2 if down else 0.9)]
        profile = [(r, z) for r in (lines if down else lines[::-1])]
        parts.append(lathe(name, profile, mat, segments=segments, skip=lambda k, i: k == 1 and open_(i)))
    walls_v, walls_f = [], []
    ring = lambda r, i, z: (r * math.cos(2 * math.pi * i / segments), r * math.sin(2 * math.pi * i / segments), z)

    def wall(a, b):  # an upright strip from one point of the step to another, seen from its left
        n = len(walls_v)
        walls_v.extend([ring(*a, step), ring(*b, step), ring(*b, step + 1.2), ring(*a, step + 1.2)])
        walls_f.append((n, n + 1, n + 2, n + 3))
    for i in range(segments):
        if not open_(i):
            continue
        wall((r_in, i), (r_in, i + 1))
        wall((r_out, i + 1), (r_out, i))
        if not open_(i - 1):
            wall((r_out, i), (r_in, i))
        if not open_((i + 1) % segments):
            wall((r_in, i + 1), (r_out, i + 1))
    parts.append(mesh("slot_walls", walls_v, walls_f, "black"))
    return parts


def square(back):
    """A rectangular frame of metal, open at its sides, and the ring that holds it. The type is that of Haoge's
    "hollow out" hoods. No picture or drawing of a real one was at hand: only the ring is measured, from the lens."""
    ring = [lathe("ring", [(26.6, 0), (27.6, 0.3), (27.6, 0.5)], "silver", (0, 0, back), segments=96),
            knurled("grip", 27.6, 0.5, 3.7, (0, 0, back), segments=96),
            lathe("ring", [(27.6, 3.7), (27.6, 4.0)], "silver", (0, 0, back), segments=96),
            lathe("gap", [(27.6, 4.0), (26.4, 4.05), (26.4, 5.0)], "hollow", (0, 0, back), segments=96)]
    # Once round the wall: up its outside, over the lip and back down its inside.
    wall = [(54.6, 54.6, 27.3, 4.3), (54.8, 48.6, 12.0, 5.3), (56.0, 45.2, 7.0, 5.7), (56.6, 45.8, 7.0, 6.3),
            (61.2, 48.4, 6.0, 19.5), (60.9, 48.1, 5.8, 20.0), (60.2, 47.4, 5.5, 20.2),
            (58.4, 45.6, 4.6, 20.2), (57.9, 45.1, 4.4, 19.7), (53.6, 43.0, 5.4, 7.1), (47.4, 42.6, 14.0, 6.5),
            (47.2, 47.2, 23.6, 4.3)]
    rings = [[(x, y, z) for x, y in rounded_rect(w, h, r, 8)] for w, h, r, z in wall]
    frame = loft("frame", rings + rings[:1], "silver", False, False)
    # The ends of the ring are the same points twice.
    clean = bmesh.new()
    clean.from_mesh(frame.data)
    bmesh.ops.remove_doubles(clean, verts=clean.verts, dist=1e-4)
    clean.to_mesh(frame.data)
    clean.free()
    frame.data.materials.append(M["black"])
    for f in frame.data.polygons:
        f.material_index = 1 if f.center.z > 4.4 and f.normal.dot(Vector((f.center.x, f.center.y, 0))) < -1 else 0
    for way, offsets, length in (("up", (-16.5, 0, 16.5), 13.0), ("down", (-16.5, 0, 16.5), 13.0),
                                 ("left", (-9, 9), 13.0), ("right", (-9, 9), 13.0)):
        for offset in offsets:
            slot = slab("slot", length, 3.6, 1.8, [(0, 16), (0, 40)], "silver", steps=6)
            if way in ("up", "down"):
                slot.data.transform(Matrix.Rotation(math.radians(-90 if way == "up" else 90), 4, "X"))
                slot.data.transform(Matrix.Translation((offset, 0, 13.3)))
            else:
                slot.data.transform(Matrix.Rotation(math.radians(90), 4, "Z"))
                slot.data.transform(Matrix.Rotation(math.radians(90 if way == "right" else -90), 4, "Y"))
                slot.data.transform(Matrix.Translation((0, offset, 13.3)))
            cut(frame, slot)
    frame.data.transform(Matrix.Translation((0, 0, back)))
    return [*ring, frame]


def on(make, *sizes, **more):
    """For a spec: the hood that [make] builds, put on the lens."""
    return lambda at: [place(o, at, "front") for o in make(*sizes, **more)]
