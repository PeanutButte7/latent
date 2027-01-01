"""Shapes that every part is made of, in millimetres.

X points to the viewer's right when looking at the lens and Z up, from the ground. Y points away from that viewer: it
is minus the depth that the specs use, which counts from the flat front of the body towards the lens.
"""

import math

import bpy
import bmesh  # only there once bpy is
import numpy as np
from mathutils import Matrix, Vector

from .materials import M

KNURL = 1.05  # mm that one repeat of the grip's picture covers
LEATHER = 24.0


def mesh(name, verts, faces, mat, uvs=None, smooth=38.0):
    data = bpy.data.meshes.new(name)
    data.from_pydata([tuple(v) for v in verts], [], faces)
    data.materials.append(M[mat])
    if uvs is not None:
        layer = data.uv_layers.new(name="UVMap")
        for loop, uv in zip(layer.data, uvs):
            loop.uv = uv
    data.validate()
    obj = bpy.data.objects.new(name, data)
    bpy.context.collection.objects.link(obj)
    finish(obj, smooth)
    return obj


def finish(obj, smooth=38.0):
    obj.data.shade_smooth()
    obj.data.set_sharp_from_angle(angle=math.radians(smooth))


def loft(name, rings, mat, cap_start=True, cap_end=True, closed=True, uv=None, skip=None):
    """Skins equally long rings of points; the outside is on the right of ring direction x next ring."""
    n = len(rings[0])
    verts = [p for ring in rings for p in ring]
    faces, uvs = [], []
    for k in range(len(rings) - 1):
        for i in range(n if closed else n - 1):
            if skip and skip(k, i):
                continue
            j = (i + 1) % n
            faces.append((k * n + i, k * n + j, (k + 1) * n + j, (k + 1) * n + i))
            if uv:
                uvs += [uv(k, i), uv(k, i + 1), uv(k + 1, i + 1), uv(k + 1, i)]
    if cap_start:
        faces.append(tuple(reversed(range(n))))
        uvs += [(0, 0)] * n
    if cap_end:
        faces.append(tuple(range((len(rings) - 1) * n, len(rings) * n)))
        uvs += [(0, 0)] * n
    return mesh(name, verts, faces, mat, uvs if uv else None)


def rounded_rect(w, h, r, steps=6):
    """Counter-clockwise outline around the origin."""
    r = min(r, w / 2 - 1e-3, h / 2 - 1e-3)
    points = []
    for cx, cy, start in ((w / 2 - r, h / 2 - r, 0), (-w / 2 + r, h / 2 - r, 90),
                          (-w / 2 + r, -h / 2 + r, 180), (w / 2 - r, -h / 2 + r, 270)):
        for s in range(steps + 1):
            a = math.radians(start + 90 * s / steps)
            points.append((cx + r * math.cos(a), cy + r * math.sin(a)))
    return points


TURN = {
    "up": Matrix.Identity(4),
    "front": Matrix.Rotation(math.radians(90), 4, "X"),  # +Z of the shape goes to -Y
    "back": Matrix.Rotation(math.radians(180), 4, "Z") @ Matrix.Rotation(math.radians(90), 4, "X"),
    "down": Matrix.Rotation(math.radians(180), 4, "X"),
    "left": Matrix.Rotation(math.radians(-90), 4, "Y"),
    "right": Matrix.Rotation(math.radians(90), 4, "Y"),
}


def facing(way):
    """[way]: a name from TURN or a matrix."""
    return TURN[way] if isinstance(way, str) else way


def place(obj, at, way="up"):
    obj.data.transform(Matrix.Translation(Vector(at)) @ facing(way))
    return obj


def slab(name, w, h, r, profile, mat, at=(0, 0, 0), way="up", steps=4, uv=None):
    """A rounded rectangle that follows [profile], pairs of (inset, height)."""
    rings = [[(x, y, z) for x, y in rounded_rect(w - 2 * i, h - 2 * i, max(r - i, 0.03), steps)] for i, z in profile]
    grip = (lambda k, i: tuple(v / KNURL for v in rings[k][i % len(rings[k])][:2])) if uv else None
    obj = loft(name, rings, mat, uv=grip)
    if uv:  # the lid as well
        layer = obj.data.uv_layers["UVMap"].data
        for loop in obj.data.loops:
            layer[loop.index].uv = Vector(obj.data.vertices[loop.vertex_index].co[:2]) / KNURL
    return place(obj, at, way)


def lathe(name, profile, mat, at=(0, 0, 0), way="up", segments=64, cap_start=False, cap_end=False, skip=None):
    """Turns [profile], pairs of (radius, height), around Z."""
    rings = [[(r * math.cos(a), r * math.sin(a), z) for a in np.linspace(0, 2 * math.pi, segments, endpoint=False)]
             for r, z in profile]
    return place(loft(name, rings, mat, cap_start, cap_end, skip=skip), at, way)


def knurled(name, r, low, high, at, way="up", segments=64, pitch=KNURL):
    """A band with a grip milled both ways. The pyramids are in the material's normal map."""
    around = round(2 * math.pi * r / pitch)
    rings = [[(r * math.cos(a), r * math.sin(a), z) for a in np.linspace(0, 2 * math.pi, segments, endpoint=False)] for z in (low, high)]
    uv = lambda k, i: (around * i / segments, (high - low) / pitch * k)
    return place(loft(name, rings, "knurl", False, False, uv=uv), at, way)


def ribbed(name, r, low, high, at, way="up", segments=64, pitch=0.75, mat="ribs"):
    """A band with ribs along its axis, [pitch] mm from one to the next. They are in the material's normal map."""
    around = round(2 * math.pi * r / pitch)
    rings = [[(r * math.cos(a), r * math.sin(a), z) for a in np.linspace(0, 2 * math.pi, segments, endpoint=False)] for z in (low, high)]
    return place(loft(name, rings, mat, False, False, uv=lambda k, i: (around * i / segments, k)), at, way)


def toothed(name, r, low, high, at, way="up", pitch=1.5, deep=0.6, mat="silver"):
    """A wheel with real teeth [pitch] mm apart and [deep] mm deep, for one that is seen against the light. Open in the middle."""
    count = round(2 * math.pi * r / pitch)
    step = 2 * math.pi / count
    points = [((r - deep if k < 2 else r) * math.cos(i * step + step * share), (r - deep if k < 2 else r) * math.sin(i * step + step * share))
              for i in range(count) for k, share in enumerate((0.0, 0.32, 0.46, 0.86))]
    rings = [[(x * k, y * k, z) for x, y in points] for k, z in ((1 - 2.5 * deep / r, low), (1, low), (1, high), (1 - 2.5 * deep / r, high))]
    return place(loft(name, rings, mat, False, False), at, way)


def prism(name, outline, low, high, mat, axis="up"):
    """[outline], points (x, d), (x, z) or (d, z), drawn out from [low] to [high] along the axis that is left: "up", "front" or "side"."""
    put = {"up": lambda a, b, t: (a, -b, t), "front": lambda a, b, t: (a, -t, b), "side": lambda a, b, t: (t, -a, b)}[axis]
    rings = [[Vector(put(a, b, t)) for a, b in outline] for t in (low, high)]
    obj = loft(name, rings, mat)
    b = bmesh.new()
    b.from_mesh(obj.data)
    bmesh.ops.recalc_face_normals(b, faces=b.faces)
    b.to_mesh(obj.data)
    b.free()
    return obj


def common(obj, other):
    """What [obj] and [other] have in common."""
    mod = obj.modifiers.new("common", "BOOLEAN")
    mod.object, mod.operation, mod.solver = other, "INTERSECT", "EXACT"
    apply_modifiers(obj)
    bpy.data.objects.remove(other)
    return obj


def soften(obj, width, segments=2, angle=20.0):
    """Rounds the edges of [obj] that are sharper than [angle]."""
    mod = obj.modifiers.new("bevel", "BEVEL")
    mod.width, mod.segments, mod.limit_method, mod.angle_limit = width, segments, "ANGLE", math.radians(angle)
    apply_modifiers(obj)
    finish(obj)
    return obj


def flat(name, points, mat, at, way):
    """A polygon of any shape, points (x, y) counter-clockwise."""
    return place(mesh(name, [(x, y, 0) for x, y in points], [tuple(range(len(points)))], mat), at, way)


def text(body, size, at, way="up", mat="black", turn=0.0, bold=0.015, align="CENTER", stretch=1.0,
         length=None, width=None):
    """Blender's own font, whose upright strokes are 0.14 of [size], the height of a capital, and wider on both sides by
    [bold] of it. [length] is reached by more space between the letters, [width] by wider letters: those much wider than
    the font's keep strokes of its weight, which would become as much wider as the letters."""
    curve = bpy.data.curves.new("text", "FONT")
    curve.body = body
    curve.size = size / 0.7
    curve.align_x = align
    curve.align_y = "CENTER"
    curve.resolution_u = 2
    curve.offset = bold * size
    obj = bpy.data.objects.new("text", curve)
    bpy.context.collection.objects.link(obj)
    if length:
        first = _wide(obj)
        curve.space_character = 2
        curve.space_character = 1 + (length / stretch - first) / (_wide(obj) - first)
    if width:
        stretch = width / _wide(obj)
    if stretch > 1.3:
        curve.offset = -0.05 * size
        thin = bpy.data.meshes.new_from_object(obj.evaluated_get(bpy.context.evaluated_depsgraph_get()))
        bpy.data.objects.remove(obj)
        obj = _thicker(thin, stretch, (0.05 + bold) * size)
        stretch = 1.0
    data = bpy.data.meshes.new_from_object(obj.evaluated_get(bpy.context.evaluated_depsgraph_get()))
    bpy.data.objects.remove(obj)
    data.materials.clear()
    data.materials.append(M[mat])
    flat = bpy.data.objects.new("text", data)
    bpy.context.collection.objects.link(flat)
    data.transform(Matrix.Rotation(math.radians(turn), 4, "Z") @ Matrix.Scale(stretch, 4, (1, 0, 0)))
    return place(flat, at, way)


def _thicker(flat, stretch, by):
    """The outlines of the [flat] letters, [stretch]ed along x and then moved outwards [by] the same everywhere."""
    b = bmesh.new()
    b.from_mesh(flat)
    bmesh.ops.remove_doubles(b, verts=b.verts, dist=1e-5)
    after = {}  # along the outline, with the letter on the left
    for f in b.faces:
        f.normal_update()
        for l in f.loops:
            if len(l.edge.link_faces) == 1:
                a, z = l.vert, l.link_loop_next.vert
                after[a] = z
    curve = bpy.data.curves.new("text", "CURVE")
    curve.dimensions, curve.fill_mode, curve.offset = "2D", "BOTH", by
    while after:
        first, p = after.popitem()
        ring = [first]
        while p in after:
            ring.append(p)
            p = after.pop(p)
        spline = curve.splines.new("POLY")
        spline.points.add(len(ring) - 1)
        for point, v in zip(spline.points, ring):
            point.co = (v.co.x * stretch, v.co.y, 0, 1)
        spline.use_cyclic_u = True
    b.free()
    obj = bpy.data.objects.new("text", curve)
    bpy.context.collection.objects.link(obj)
    return obj


def _wide(obj):
    bpy.context.view_layer.update()
    return obj.evaluated_get(bpy.context.evaluated_depsgraph_get()).dimensions.x


def bend(obj, change, at, way):
    """Moves every point (x, y) of a flat shape to [change] of it."""
    for v in obj.data.vertices:
        v.co = change(v.co.x, v.co.y)
    return place(obj, at, way)


def ribbon(name, path, width, mat, normal, lift=0.02):
    """A thin line along [path], points on a surface, whose [normal] is a function of the point's number."""
    verts, n = [], len(path)
    for i, p in enumerate(path):
        p = Vector(p)
        along = (Vector(path[min(i + 1, n - 1)]) - Vector(path[max(i - 1, 0)])).normalized()
        out = Vector(normal(i)).normalized()
        side = along.cross(out).normalized() * width / 2
        verts += [p + out * lift - side, p + out * lift + side]
    return mesh(name, verts, [(2 * i, 2 * i + 1, 2 * i + 3, 2 * i + 2) for i in range(n - 1)], mat)


def curve(points, count):
    """[count] points at equal distances on a smooth line through [points]."""
    p = [np.array(q, float) for q in points]
    p = [2 * p[0] - p[1], *p, 2 * p[-1] - p[-2]]
    dense = []
    for a, b, c, d in zip(p, p[1:], p[2:], p[3:]):
        t1 = np.linalg.norm(b - a) ** 0.5
        t2 = t1 + np.linalg.norm(c - b) ** 0.5
        t3 = t2 + np.linalg.norm(d - c) ** 0.5
        for t in np.linspace(t1, t2, 24, endpoint=False):
            a1, a2, a3 = (t1 - t) / t1 * a + t / t1 * b, (t2 - t) / (t2 - t1) * b + (t - t1) / (t2 - t1) * c, (t3 - t) / (t3 - t2) * c + (t - t2) / (t3 - t2) * d
            b1, b2 = (t2 - t) / t2 * a1 + t / t2 * a2, (t3 - t) / (t3 - t1) * a2 + (t - t1) / (t3 - t1) * a3
            dense.append((t2 - t) / (t2 - t1) * b1 + (t - t1) / (t2 - t1) * b2)
    dense = np.array([*dense, p[-2]])
    way = np.concatenate([[0], np.cumsum(np.linalg.norm(np.diff(dense, axis=0), axis=1))])
    return [tuple(np.interp(s, way, dense[:, k]) for k in range(dense.shape[1])) for s in np.linspace(0, way[-1], count)]


def weld(obj, distance=1e-3):
    clean = bmesh.new()
    clean.from_mesh(obj.data)
    bmesh.ops.remove_doubles(clean, verts=clean.verts, dist=distance)
    bmesh.ops.dissolve_degenerate(clean, dist=1e-5, edges=clean.edges)
    clean.to_mesh(obj.data)
    clean.free()
    return obj


def cut(obj, cutter):
    """Takes [cutter] out of [obj]; the walls of the hole are of the cutter's material."""
    mod = obj.modifiers.new("cut", "BOOLEAN")
    mod.object = cutter
    mod.solver = "EXACT"
    mod.material_mode = "TRANSFER"
    apply_modifiers(obj)
    bpy.data.objects.remove(cutter)
    finish(obj)
    return obj


def behind(obj, y):
    """Leaves only the faces of [obj] that are further back than [y]."""
    b = bmesh.new()
    b.from_mesh(obj.data)
    bmesh.ops.delete(b, geom=[f for f in b.faces if min(v.co.y for v in f.verts) < y], context="FACES")
    b.to_mesh(obj.data)
    b.free()
    return obj


def apply_modifiers(obj):
    data = bpy.data.meshes.new_from_object(obj.evaluated_get(bpy.context.evaluated_depsgraph_get()))
    obj.modifiers.clear()
    obj.data = data


def merge(objects):
    objects = [o for o in objects if o]
    bpy.ops.object.select_all(action="DESELECT")
    for o in objects:
        o.select_set(True)
    bpy.context.view_layer.objects.active = objects[0]
    if len(objects) > 1:
        bpy.ops.object.join()
    return bpy.context.view_layer.objects.active


def look(obj, normals):
    """Which way the corners of [obj] face, if better known than Blender can tell. [settle] applies it, once [obj] is part of its node."""
    kept = obj.data.attributes.new("look", "FLOAT_VECTOR", "CORNER")
    kept.data.foreach_set("vector", [q for n in normals for q in n])


def settle(obj):
    m = obj.data
    if "look" not in m.attributes:
        return
    normals, wanted = np.empty(len(m.loops) * 3, np.float32), np.empty(len(m.loops) * 3, np.float32)
    m.corner_normals.foreach_get("vector", normals)
    m.attributes["look"].data.foreach_get("vector", wanted)
    normals, wanted = normals.reshape(-1, 3), wanted.reshape(-1, 3)
    known = np.linalg.norm(wanted, axis=1) > 0.5
    normals[known] = wanted[known]
    for name in ("look", "custom_normal"):
        if name in m.attributes:
            m.attributes.remove(m.attributes[name])
    m.attributes.new("custom_normal", "FLOAT_VECTOR", "CORNER").data.foreach_set("vector", normals.ravel())


def node(name, objects, origin=(0, 0, 0), parent=None):
    """One node of the file out of [objects], turning and moving around [origin]."""
    obj = merge(objects)
    obj.name = obj.data.name = name
    # Large faces keep flat reflections right up to their rounded edges.
    mod = obj.modifiers.new("normals", "WEIGHTED_NORMAL")
    mod.keep_sharp = True
    apply_modifiers(obj)
    obj.data.name = name
    for layer in obj.data.uv_layers[:1]:
        layer.active = layer.active_render = True  # joining forgets it, and Cycles then sees no relief
    obj.data.transform(Matrix.Translation(-Vector(origin)))
    obj.location = origin
    if parent:
        obj.parent = parent
        obj.location = Vector(origin) - parent.location
    return obj
