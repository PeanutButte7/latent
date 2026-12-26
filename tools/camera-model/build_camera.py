"""Builds the 3D model of the camera that Home shows: app/src/main/assets/hero/camera.glb.

Everything is modelled here from published dimensions (128.0 x 74.8 x 53.3 mm) and from looking at the
camera; nothing is taken from another model, and no logo is reproduced. See README.md for how to run
it and for the node names the app relies on.

Millimetres throughout, scaled to metres at the end. X points to the viewer's right when looking at
the lens, -Y towards that viewer, Z up. In the glTF that becomes X, +Z and Y.
"""

import io
import json
import math
import os
import struct
import sys

import bpy
import bmesh  # only there once bpy is
import numpy as np
from mathutils import Matrix, Vector

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "../../app/src/main/assets/hero")
WORK = os.environ.get("HERO_WORK", "/tmp/hero-model")

W, D, H = 128.0, 33.0, 67.0  # the body without what sticks out
FRONT, BACK = -D / 2, D / 2
LENS_X, LENS_Z = 4.0, 33.0
SEAM_LOW, SEAM_HIGH = 6.0, 49.0  # the leatherette is between these

# The leaves that close the lens. The app turns each around its pivot by IRIS_TURN in HeroRenderer.kt:
# at rest they meet in the middle, and turned they are hidden behind the bezel all the way.
LEAVES = 9
LEAF_REACH = 12.2
LEAF_PIVOT = (0.0, -22.0)  # of the first one, from the middle of the lens
LEAF_HEIGHT = 8.7

SPREAD = 1.9  # how large the picture of the ground shadow is, in footprints
SHADOW_REACH = 18.0  # past the footprint the shadow has faded to nothing; HeroFraming.kt keeps this much room for it

# The app turns the dials to these; keep in step with DialMarks.kt.
SHUTTER_MARKS = ["A", "4000", "2000", "1000", "500", "250", "180x", "125", "60", "30", "15", "8", "4", "2", "1", "T", "B"]
EV_MARKS = ["0", "·", "·", "1", "·", "·", "2", "·", "·", "+3", "C", "-3", "·", "·", "2", "·", "·", "1", "·", "·"]


# --- Materials -----------------------------------------------------------------------------------

def material(name, color, metallic=0.0, roughness=0.5, alpha=1.0, coat=0.0, emission=None):
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    s = m.node_tree.nodes["Principled BSDF"]
    s.inputs["Base Color"].default_value = (*color, 1)
    s.inputs["Metallic"].default_value = metallic
    s.inputs["Roughness"].default_value = roughness
    s.inputs["Alpha"].default_value = alpha
    s.inputs["Coat Weight"].default_value = coat
    s.inputs["Coat Roughness"].default_value = 0.05
    if emission:
        s.inputs["Emission Color"].default_value = (*emission, 1)
        s.inputs["Emission Strength"].default_value = 1.0
    if alpha < 1:
        m.surface_render_method = "BLENDED"
    m.use_backface_culling = True
    return m


def image(name, pixels, colorspace="Non-Color"):
    """[pixels]: height x width x 3, 0..1, top row first."""
    h, w, _ = pixels.shape
    img = bpy.data.images.new(name, w, h, alpha=False)
    img.colorspace_settings.name = colorspace
    rgba = np.ones((h, w, 4), dtype=np.float32)
    rgba[..., :3] = pixels[::-1]
    img.pixels.foreach_set(rgba.ravel())
    os.makedirs(WORK, exist_ok=True)
    img.filepath_raw = os.path.join(WORK, name + ".png")
    img.file_format = "PNG"
    img.save()
    return img


def leather_normals(size=512, cells=30, seed=7):
    """A pebbled grain that repeats without a seam: cells of random size with soft valleys between."""
    rng = np.random.default_rng(seed)
    grid = (np.stack(np.meshgrid(np.arange(cells), np.arange(cells)), -1) + 0.5
            + rng.uniform(-0.42, 0.42, (cells, cells, 2))) / cells
    points = grid.reshape(-1, 2)
    points = np.concatenate([points + (dx, dy) for dx in (-1, 0, 1) for dy in (-1, 0, 1)])
    points = points[np.all((points > -0.12) & (points < 1.12), axis=1)]
    yy, xx = np.mgrid[0:size, 0:size] / size
    nearest = np.full((size, size), 9.0)
    second = nearest.copy()
    for px, py in points:
        d = np.hypot(xx - px, yy - py)
        second = np.where(d < nearest, nearest, np.minimum(second, d))
        nearest = np.minimum(nearest, d)
    edge = np.clip((second - nearest) * cells / 0.55, 0, 1)
    height = edge * edge * (3 - 2 * edge)
    for _ in range(2):
        height = sum(np.roll(height, s, a) for a in (0, 1) for s in (-1, 0, 1)) / 6
    height = height * 5.5
    dx = (np.roll(height, -1, 1) - np.roll(height, 1, 1)) / 2
    dy = (np.roll(height, -1, 0) - np.roll(height, 1, 0)) / 2
    n = np.stack([-dx, dy, np.ones_like(dx)], -1)
    n /= np.linalg.norm(n, axis=-1, keepdims=True)
    return n * 0.5 + 0.5


def make_materials():
    m = {
        # Satin chrome: bright, slightly warm, never a mirror.
        "silver": material("silver", (0.74, 0.735, 0.72), 1.0, 0.34),
        "silver_bright": material("silver_bright", (0.82, 0.815, 0.80), 1.0, 0.2),
        "silver_dark": material("silver_dark", (0.27, 0.27, 0.275), 1.0, 0.42),
        "leather": material("leather", (0.018, 0.018, 0.019), 0.0, 0.5),
        "black": material("black", (0.014, 0.014, 0.015), 0.0, 0.42),
        "black_metal": material("black_metal", (0.045, 0.045, 0.048), 0.8, 0.38),
        "hollow": material("hollow", (0.003, 0.003, 0.0035), 0.0, 0.75),
        "ink": material("ink", (0.02, 0.02, 0.022), 0.0, 0.6),
        "ink_white": material("ink_white", (0.8, 0.8, 0.78), 0.0, 0.5),
        "ink_red": material("ink_red", (0.62, 0.045, 0.02), 0.0, 0.5),
        "flash": material("flash", (0.78, 0.79, 0.80), 0.0, 0.16, coat=1.0),
        "window": material("window", (0.012, 0.010, 0.022), 0.0, 0.05, coat=1.0),
        # The coating: what little it reflects is violet and green.
        "lens_front": material("lens_front", (0.05, 0.04, 0.09), 0.0, 0.03, alpha=0.12),
        "leaf": material("leaf", (0.46, 0.46, 0.47), 0.9, 0.38),
        "lens_glass": material("lens_glass", (0.032, 0.016, 0.062), 0.6, 0.03),
        "lens_glass_edge": material("lens_glass_edge", (0.010, 0.011, 0.016), 0.3, 0.03),
        "lens_glass_inner": material("lens_glass_inner", (0.010, 0.034, 0.036), 0.6, 0.03),
        "lamp": material("lamp", (0.10, 0.11, 0.10), 0.0, 0.2, emission=(0.02, 0.02, 0.02)),
    }
    for name in ("screen", "iso"):  # the app puts its own picture in place of this dark one
        glow = m[name] = material(name, (0.006, 0.006, 0.008), 0.0, 0.08 if name == "screen" else 0.5, emission=(1, 1, 1))
        dark = glow.node_tree.nodes.new("ShaderNodeTexImage")
        dark.image = image(name + "_dark", np.full((8, 8, 3), 0.0), "sRGB")
        glow.node_tree.links.new(dark.outputs["Color"], glow.node_tree.nodes["Principled BSDF"].inputs["Emission Color"])

    tree = m["leather"].node_tree
    grain = tree.nodes.new("ShaderNodeTexImage")
    grain.image = image("leather_normal", leather_normals())
    bump = tree.nodes.new("ShaderNodeNormalMap")
    bump.inputs["Strength"].default_value = 1.0
    tree.links.new(grain.outputs["Color"], bump.inputs["Color"])
    tree.links.new(bump.outputs["Normal"], tree.nodes["Principled BSDF"].inputs["Normal"])
    return m


# --- Shapes --------------------------------------------------------------------------------------

M = {}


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


def finish(obj, smooth):
    obj.data.shade_smooth()
    obj.data.set_sharp_from_angle(angle=math.radians(smooth))


def loft(name, rings, mat, cap_start=True, cap_end=True, closed=True, uv=None):
    """Skins equally long rings of points; the outside is on the right of ring direction x next ring."""
    n = len(rings[0])
    verts = [p for ring in rings for p in ring]
    faces, uvs = [], []
    for k in range(len(rings) - 1):
        for i in range(n if closed else n - 1):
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


def edge(top, r, steps=3):
    """The profile of a rounded edge that ends at height [top]: (inset, height) pairs."""
    return [(r - r * math.cos(math.radians(90 * s / steps)), top - r + r * math.sin(math.radians(90 * s / steps)))
            for s in range(steps + 1)]


def slab(name, w, h, r, profile, mat, at=(0, 0, 0), facing="up", steps=6):
    """A rounded rectangle that follows [profile], pairs of (inset, height)."""
    rings = [[(x, y, z) for x, y in rounded_rect(w - 2 * i, h - 2 * i, max(r - i, 0.05), steps)] for i, z in profile]
    obj = loft(name, rings, mat)
    return place(obj, at, facing)


TURN = {
    "up": Matrix.Identity(4),
    "front": Matrix.Rotation(math.radians(90), 4, "X"),  # +Z of the shape goes to -Y
    "back": Matrix.Rotation(math.radians(180), 4, "Z") @ Matrix.Rotation(math.radians(90), 4, "X"),
    "down": Matrix.Rotation(math.radians(180), 4, "X"),
    "left": Matrix.Rotation(math.radians(-90), 4, "Y"),
    "right": Matrix.Rotation(math.radians(90), 4, "Y"),
}


def place(obj, at, facing="up"):
    obj.data.transform(Matrix.Translation(Vector(at)) @ TURN[facing])
    return obj


def lathe(name, profile, mat, at=(0, 0, 0), facing="up", segments=64, ripple=None, cap_start=False, cap_end=True):
    """Turns [profile], pairs of (radius, height), around Z. [ripple] (angle index, ring) -> radius change."""
    rings = []
    for k, (r, z) in enumerate(profile):
        ring = []
        for i in range(segments):
            a = 2 * math.pi * i / segments
            rr = r + (ripple(i, k) if ripple else 0)
            ring.append((rr * math.cos(a), rr * math.sin(a), z))
        rings.append(ring)
    return place(loft(name, rings, mat, cap_start, cap_end), at, facing)


def knurled(name, r, low, high, teeth, depth, mat, at, facing="up", bevel=0.5, cap_end=True):
    """A cylinder with a milled grip: three points to a tooth."""
    profile = [(r - bevel, low), (r, low + bevel), (r, high - bevel), (r - bevel, high)]
    pattern = (0.0, 0.0, -depth)
    return lathe(name, profile, mat, at, facing, teeth * 3,
                 lambda i, k: pattern[i % 3] if k in (1, 2) else pattern[i % 3] * 0.7, cap_end=cap_end)


def text(body, size, at, facing="up", mat="ink", turn=0.0, bold=0.0, align="CENTER"):
    curve = bpy.data.curves.new("text", "FONT")
    curve.body = body
    curve.size = size
    curve.align_x = align
    curve.align_y = "CENTER"
    curve.resolution_u = 2
    curve.offset = bold
    obj = bpy.data.objects.new("text", curve)
    bpy.context.collection.objects.link(obj)
    data = bpy.data.meshes.new_from_object(obj.evaluated_get(bpy.context.evaluated_depsgraph_get()))
    bpy.data.objects.remove(obj)
    data.materials.clear()
    data.materials.append(M[mat])
    flat = bpy.data.objects.new("text", data)
    bpy.context.collection.objects.link(flat)
    data.transform(Matrix.Rotation(math.radians(turn), 4, "Z"))
    return place(flat, at, facing)


def cut(obj, cutter):
    mod = obj.modifiers.new("cut", "BOOLEAN")
    mod.object = cutter
    mod.solver = "EXACT"
    apply_modifiers(obj)
    bpy.data.objects.remove(cutter)
    finish(obj, 38)
    return obj


def apply_modifiers(obj):
    data = bpy.data.meshes.new_from_object(obj.evaluated_get(bpy.context.evaluated_depsgraph_get()))
    obj.modifiers.clear()
    obj.data = data


def join(name, objects, origin=(0, 0, 0), parent=None):
    """One node out of [objects], turning and moving around [origin]."""
    objects = [o for o in objects if o]
    bpy.ops.object.select_all(action="DESELECT")
    for o in objects:
        o.select_set(True)
    bpy.context.view_layer.objects.active = objects[0]
    if len(objects) > 1:
        bpy.ops.object.join()
    obj = bpy.context.view_layer.objects.active
    obj.name = obj.data.name = name
    # Large faces keep flat reflections right up to their rounded edges.
    mod = obj.modifiers.new("normals", "WEIGHTED_NORMAL")
    mod.keep_sharp = True
    apply_modifiers(obj)
    obj.data.name = name
    obj.data.transform(Matrix.Translation(-Vector(origin)))
    obj.location = origin
    if parent:
        obj.parent = parent
        obj.location = Vector(origin) - parent.location
    return obj


# --- The camera ----------------------------------------------------------------------------------

def body_outline(inset=0.0, steps=9):
    """The body from above. Starts at the right end, and mirrors front and back point by point."""
    r = 13.5
    w, d = W - 2 * inset, D - 2 * inset
    ri = r - inset
    half = [(w / 2 - ri + ri * math.cos(math.radians(a)), d / 2 - ri + ri * math.sin(math.radians(a)))
            for a in np.linspace(0, 90, steps + 1)]
    half += [(x, d / 2) for x in (40, 20, 0, -8, -9.5, -11, -12.5, -14, -30, -45)]
    half += [(-w / 2 + ri - ri * math.cos(math.radians(a)), d / 2 - ri + ri * math.sin(math.radians(a)))
             for a in np.linspace(90, 0, steps + 1)]
    front = [(x, -y) for x, y in reversed(half[1:-1])]
    if d / 2 - ri > 0.01:  # the short straight piece at either end
        front = [(half[-1][0], -half[-1][1])] + front + [(half[0][0], -half[0][1])]
    return half + front


def deck(x):
    """The deck with the dials lies lower than the one over the viewfinder."""
    t = min(max((x + 14) / 6, 0), 1)
    return H - 2.6 * (1 - t * t * (3 - 2 * t))


def shell(name, profile, mat, top=None, uv_scale=None):
    rings = []
    for inset, z in profile:
        rings.append([(x, y, z if top is None else z - H + deck(x)) if z > SEAM_HIGH + 4 and top else (x, y, z)
                      for x, y in body_outline(inset)])
    outline = body_outline(0)
    n = len(outline)
    along = [0.0]
    for i in range(n):
        a, b = outline[i], outline[(i + 1) % n]
        along.append(along[-1] + math.dist(a, b))
    uv = (lambda k, i: (along[i] / uv_scale, profile[k][1] / uv_scale)) if uv_scale else None
    obj = loft(name, rings, mat, cap_start=True, cap_end=top is None, uv=uv)
    if top:
        # Strips from front to back, so that the step stays clean.
        ring = rings[-1]
        half = n // 2
        faces = [(i, i + 1, n - 2 - i, n - 1 - i) for i in range(half - 1)]
        cap = mesh(name + "_deck", ring, faces, mat)
        return [obj, cap]
    return [obj]


def window(x, z, w, h, r, y=FRONT, facing="front", rim="silver_bright", glass="window", lip=0.6, frame=1.1):
    """A pane of glass sunk a little into a raised frame."""
    out = lip
    parts = [slab("frame", w, h, r, [(0, -1), (0, out - 0.3), (0.3, out), (frame, out), (frame + 0.25, out - 0.5)],
                  rim, (x, y, z), facing)]
    parts.append(slab("pane", w - 2 * frame, h - 2 * frame, max(r - frame, 0.3),
                      [(0, -1), (0, out - 0.25), (0.5, out - 0.12)], glass, (x, y, z), facing))
    return parts


def build_body():
    p = []
    p += shell("bottom", [(1.6, 0), (0.5, 0.35), (0, 1.3), (0, SEAM_LOW - 0.4), (0.35, SEAM_LOW)], "silver")
    p += shell("leather", [(0.55, SEAM_LOW - 0.2), (0.35, SEAM_LOW + 0.3), (0.35, SEAM_HIGH - 0.3),
                           (0.55, SEAM_HIGH + 0.2)], "leather", uv_scale=22.0)
    p += shell("top", [(0.35, SEAM_HIGH), (0, SEAM_HIGH + 0.4), (0, SEAM_HIGH + 1.4)]
               + [(i, z) for i, z in edge(H, 1.9, 4)], "silver", top=True)

    # The grip: a low swelling under the fingers, in the same leatherette.
    grip = []
    for t, depth in ((0, 0.0), (0.35, 1.4), (1.0, 2.5), (2.0, 3.1), (3.4, 3.4)):
        grip.append([(x, y, depth) for x, y in rounded_rect(15 - 2 * t, SEAM_HIGH - SEAM_LOW - 1.2 - 2 * t, 5.5 - t, 6)])
    outline = grip[0]
    flat = lambda k, i: (grip[k][i % len(outline)][0] / 22, grip[k][i % len(outline)][1] / 22)
    g = loft("grip", grip, "leather", cap_start=False, cap_end=False, uv=flat)
    cap = mesh("grip_top", grip[-1], [tuple(range(len(outline)))], "leather",
               [(x / 22, y / 22) for x, y, _ in grip[-1]])
    p += [place(o, (-46.0, FRONT + 0.5, (SEAM_LOW + SEAM_HIGH) / 2), "front") for o in (g, cap)]

    # The thumb rest at the back.
    p.append(slab("thumb", 17, 9, 4, [(0, -1), (0.2, 1.2), (1.0, 2.2), (2.2, 2.6)], "black",
                  (-47.5, BACK, 45), "back"))

    # Front: the viewfinder window, the flash, the AF lamp and the lever.
    p += window(47.5, 57.8, 22.5, 14.0, 1.6, frame=1.3)
    p.append(slab("ovf_mask", 14.5, 7.6, 0.6, [(0, 0), (0, 0.04)], "hollow", (46.6, FRONT - 0.5, 57.6), "front"))
    p += window(25.5, 60.2, 14.0, 6.2, 1.0, glass="flash", frame=0.6, lip=0.35, rim="black")
    for i in range(5):  # the ribs of its diffuser
        p.append(slab("rib", 0.35, 4.6, 0.15, [(0, 0), (0.1, 0.12)], "silver_bright",
                      (21.5 + 2 * i, FRONT - 0.24, 60.2), "front", 1))
    p.append(lathe("af_ring", [(3.2, -1), (3.2, 0.3), (2.9, 0.5), (2.4, 0.5), (2.3, 0.1)], "black_metal",
                   (13.4, FRONT, 61.4), "front", 28))
    p.append(lathe("lever_base", [(7.0, -1), (7.0, 0.9), (6.6, 1.3), (5.2, 1.3), (5.0, 0.7)], "silver",
                   (-33.0, FRONT, 55.6), "front", 48))
    p.append(lathe("lever_button", [(4.4, 0.4), (4.4, 1.7), (4.1, 2.0), (1.0, 1.75)], "silver_bright",
                   (-33.0, FRONT, 55.6), "front", 40))
    lever = slab("lever_arm", 9.5, 4.0, 1.6, [(0, 0.3), (0, 2.2), (0.25, 2.7), (0.8, 2.9)], "silver")
    lever.data.transform(Matrix.Rotation(math.radians(38), 4, "Z") @ Matrix.Translation((-8.0, 0, 0)))
    p.append(place(lever, (-33.0, FRONT, 55.6), "front"))
    # The front command dial looks out of a slot over the grip.
    p.append(slab("dial_slot", 13.0, 5.4, 1.2, [(0, -0.8), (0, 0.06)], "hollow", (-47.6, FRONT, 59.6), "front"))
    p.append(knurled("front_dial", 6.4, -1.9, 1.9, 34, 0.45, "silver", (-47.6, FRONT + 5.0, 59.6), "up"))
    p.append(text("X100V", 4.6, (-19.0, FRONT - 0.03, 59.2), "front", bold=0.015))

    # Top: the shoe, the ring around the shutter button, the function button, marks.
    p += hot_shoe(LENS_X, 1.5)
    low = H - 2.6
    p.append(lathe("power_ring", [(8.0, -0.5), (8.0, 0.6), (7.7, 1.0)], "silver", (-36.5, -5.5, low), "up", 48))
    p.append(knurled("power_lever_ring", 7.0, 0.9, 3.2, 48, 0.25, "silver", (-36.5, -5.5, low), bevel=0.4, cap_end=False))
    p.append(lathe("power_top", [(6.75, 3.1), (6.5, 3.3), (5.4, 3.3), (5.1, 2.4), (5.1, 1.0)], "silver_bright",
                   (-36.5, -5.5, low), "up", 48))
    arm = slab("power_arm", 5.0, 3.0, 1.0, [(0, 1.1), (0, 2.9), (0.35, 3.2)], "silver")
    arm.data.transform(Matrix.Rotation(math.radians(-78), 4, "Z") @ Matrix.Translation((8.2, 0, 0)))
    p.append(place(arm, (-36.5, -5.5, low)))
    p.append(text("ON", 1.5, (-41.7, -13.6, low + 0.03), turn=180))
    p.append(text("OFF", 1.5, (-30.6, -13.4, low + 0.03), turn=180))
    p.append(lathe("fn_ring", [(2.9, -0.5), (2.9, 0.25), (2.4, 0.4), (2.3, 0.1)], "silver_bright", (-51.5, -7.2, low), "up", 28))
    p.append(lathe("fn_button", [(2.1, 0), (2.1, 0.8), (1.8, 1.0)], "silver", (-51.5, -7.2, low), "up", 28))
    for x, y, r in ((-19.0, 2.5, 11.0), (-51.5, 7.5, 8.9)):
        p.append(slab("index", 0.45, 1.7, 0.1, [(0, 0), (0, 0.03)], "ink", (x, y + r + 1.4, low), "up", 1))
        p.append(lathe("dial_foot", [(r + 0.35, -0.5), (r + 0.35, 0.35), (r, 0.6)], "black_metal", (x, y, low), "up", 64))
    p.append(text("X100V", 3.4, (40.5, 9.5, H + 0.03), turn=180, bold=0.02))
    p.append(lathe("plane_mark", [(1.25, 0), (1.25, 0.03)], "ink", (22, 4.0, H), "up", 24))
    p.append(lathe("plane_mark_in", [(0.95, 0), (0.95, 0.05)], "silver", (22, 4.0, H), "up", 24))
    p.append(slab("plane_line", 4.2, 0.3, 0.1, [(0, 0), (0, 0.06)], "ink", (22, 4.0, H), "up", 1))

    # Sides: strap lugs with their rings.
    for side, facing in ((-1, "left"), (1, "right")):
        x = side * (W / 2 - 0.35)
        p.append(lathe("lug_base", [(3.4, -1.5), (3.4, 0.6), (3.0, 1.0)], "silver_bright", (x, -1.5, 56.4), facing, 32))
        p.append(lathe("lug_post", [(1.6, 0.8), (1.6, 2.4), (2.1, 2.7), (2.1, 3.3), (1.7, 3.6)], "silver_bright",
                       (x, -1.5, 56.4), facing, 24))
        p.append(ring_of_wire(x + side * 2.1, -1.5, 52.4))
    p += build_back()

    # Below: the tripod thread and the door for the battery.
    p.append(lathe("tripod", [(5.2, 0.0), (5.2, 0.12), (3.4, 0.12), (3.2, -2.0)], "silver_bright", (LENS_X, 0, 0.1), "down", 32))
    p.append(slab("battery_door", 34, 20, 2, [(0, -0.3), (0, 0.2), (0.2, 0.3)], "silver", (-38, 1, 0.05), "down"))
    return join("body", p)


def hot_shoe(x, y):
    p = [slab("shoe_bed", 20.5, 18.6, 0.8, [(0, -0.5), (0, 0.35), (0.2, 0.5)], "black", (x, y, H))]
    p.append(slab("shoe_plate", 18.4, 17.2, 0.4, [(0, 0.4), (0, 0.65)], "silver_bright", (x, y, H)))
    p.append(slab("shoe_insulator", 12.0, 15.0, 0.4, [(0, 0.6), (0, 0.8)], "black", (x, y, H)))
    for side in (-1, 1):
        p.append(slab("rail_wall", 1.5, 17.6, 0.3, [(0, 0.3), (0, 3.2), (0.25, 3.5)], "silver_bright", (x + side * 9.6, y, H), "up", 2))
        p.append(slab("rail_lip", 3.6, 17.6, 0.3, [(0, 2.6), (0, 3.25), (0.25, 3.5)], "silver_bright", (x + side * 8.6, y, H), "up", 2))
    p.append(slab("shoe_stop", 17.8, 1.4, 0.3, [(0, 0.3), (0, 2.6), (0.25, 2.9)], "silver_bright", (x, y - 8.2, H), "up", 2))
    for cx, cy, r in ((0, 0.6, 1.25), (-3.4, 4.6, 0.8), (3.4, 4.6, 0.8), (0, 5.2, 0.8), (-3.4, 1.4, 0.8)):
        p.append(lathe("contact", [(r, 0.7), (r, 1.0), (r * 0.7, 1.12)], "silver_bright", (x + cx, y + cy, H), "up", 16))
    return p


def ring_of_wire(x, y, z, big=4.6, thin=0.55):
    """The split ring that the strap goes through, hanging from its lug."""
    rings = []
    for i in range(28):
        a = 2 * math.pi * i / 28
        rings.append([(x + thin * math.cos(b), y + (big + thin * math.sin(b)) * math.sin(a),
                       z + (big + thin * math.sin(b)) * math.cos(a)) for b in np.linspace(0, 2 * math.pi, 8, endpoint=False)])
    rings.append(rings[0])
    return loft("wire", rings, "silver_bright", False, False)


def build_back():
    p = [slab("back_panel", 78, 45.5, 2.5, [(0, -0.6), (0, 0.5), (0.4, 0.9)], "black", (13, BACK, 28.2), "back")]
    # The eyepiece with its rubber frame.
    p.append(slab("eyepiece", 25, 17, 3.2, [(0, -1), (0, 2.0), (0.6, 2.8), (1.6, 3.1), (4.0, 3.0), (4.6, 1.4)], "black",
                  (47, BACK, 57.2), "back"))
    p.append(slab("eyepiece_glass", 15.6, 7.6, 1.5, [(0, 0.5), (0, 1.6)], "window", (47, BACK, 57.2), "back"))
    p.append(lathe("diopter", [(3.2, -1), (3.2, 1.0), (2.9, 1.3)], "black_metal", (W / 2 - 1.6, 9.5, 56.0), "right", 24))
    # The controls to the right of the screen, seen from behind.
    p.append(lathe("stick_base", [(5.4, -1), (5.4, 0.5), (5.0, 0.8), (3.2, 0.8), (3.0, 0.3)], "black_metal", (-39.5, BACK, 35.0), "back", 40))
    p.append(lathe("stick", [(1.4, 0), (1.4, 1.8), (2.4, 2.2), (2.4, 2.9), (2.0, 3.2)], "black", (-39.5, BACK, 35.0), "back", 28))
    for z in (24.4, 15.6):
        p.append(lathe("button_rim", [(3.5, -1), (3.5, 0.3), (3.2, 0.5), (2.9, 0.2)], "black_metal", (-39.5, BACK, z), "back", 32))
        p.append(lathe("button", [(2.8, 0), (2.8, 0.9), (2.4, 1.2)], "black_metal", (-39.5, BACK, z), "back", 32))
    for x in (4.0, -6.0):
        p.append(lathe("button", [(2.9, -1), (2.9, 0.9), (2.5, 1.2)], "silver_bright", (x, BACK, 58.4), "back", 32))
    p.append(slab("dial_slot", 13.0, 5.4, 1.2, [(0, -0.8), (0, 0.06)], "hollow", (-49.5, BACK - 0.5, 57.6), "back"))
    p.append(knurled("rear_dial", 6.4, -1.9, 1.9, 34, 0.45, "silver", (-49.5, BACK - 5.0, 57.6), "up"))
    p.append(slab("q_button", 5.4, 3.2, 1.2, [(0, -1), (0, 2.9), (0.4, 3.2)], "black_metal", (-44.5, BACK, 45), "back"))
    p.append(text("MENU/OK", 1.5, (-39.5, BACK + 0.03, 28.9), "back", "ink_white"))
    p.append(text("DISP/BACK", 1.5, (-39.5, BACK + 0.03, 20.1), "back", "ink_white"))
    return p


def build_lens(root):
    """The parts that turn or move are apart; all of them follow the node "lens"."""
    empty = bpy.data.objects.new("lens", None)
    bpy.context.collection.objects.link(empty)
    empty.location = (LENS_X, FRONT, LENS_Z)
    empty.parent = root
    at = (LENS_X, FRONT, LENS_Z)

    barrel = [
        lathe("flange", [(29.4, -1.5), (29.4, 0.9), (29.0, 1.4), (27.6, 1.5), (27.2, 1.2), (26.9, 1.2), (26.7, 1.5),
                         (26.7, 3.0), (26.4, 3.3), (25.6, 3.3)], "silver", at, "front", 112, cap_end=False),
        lathe("neck", [(25.4, 2.0), (25.4, 16.2)], "hollow", at, "front", 80, cap_end=False),
        # In front of the focus ring: the ring that comes off for a hood or a filter.
        lathe("front_ring", [(25.3, 13.9), (25.9, 14.0), (26.1, 14.3), (26.1, 16.7), (25.7, 17.3), (24.9, 17.6), (23.7, 17.6),
                             (23.3, 17.2), (23.2, 16.4)], "silver_bright", at, "front", 112, cap_end=False),
        lathe("cone", [(23.2, 16.6), (22.9, 16.2), (22.6, 15.6), (21.8, 15.4), (21.6, 14.5), (20.8, 14.3), (20.6, 13.4),
                       (19.6, 13.2), (14.6, 12.2)], "black", at, "front", 96, cap_end=False),
        lathe("bezel", [(14.9, 12.1), (14.6, 12.7), (13.9, 12.8), (13.4, 12.2), (13.1, 10.8), (11.4, 10.0), (11.3, 9.5)],
              "black_metal", at, "front", 80, cap_end=False),
        lathe("well", [(14.0, 5.7), (0.05, 5.6)], "hollow", at, "front", 56),
    ]
    around = "ASPHERICAL   f=23mm   1:2   " * 2
    barrel += text_ring(around, 17.4, 1.75, at, 12.9)
    parts = [join("lens_barrel", barrel, at, empty)]

    ring = [
        lathe("aperture", [(25.6, 3.5), (26.9, 3.6), (27.2, 3.9), (27.2, 8.6), (26.9, 8.9), (25.6, 9.0)], "silver", at, "front", 112, cap_end=False),
    ]
    for side in (0, 180):  # the two ribbed grips
        for k in range(9):
            a = math.radians(side + (k - 4) * 4.4)
            rib = slab("rib", 1.5, 4.6, 0.45, [(0, 0), (0, 1.7), (0.3, 2.1)], "silver", steps=2)
            rib.data.transform(Matrix.Rotation(a, 4, "Z") @ Matrix.Translation((26.7, 0, 6.25)) @ Matrix.Rotation(math.radians(90), 4, "Y")
                               @ Matrix.Rotation(math.radians(90), 4, "Z"))
            ring.append(place(rib, at, "front"))
    for k, stop in enumerate(("A", "16", "11", "8", "5.6", "4", "2.8", "2")):
        ring.append(on_barrel(stop, 2.3, 27.24, 6.2, 90 + (3.5 - k) * 12.5, at, "ink_red" if stop == "A" else "ink"))
    parts.append(join("ring_aperture", ring, at, empty))

    focus = [knurled("focus", 26.6, 9.3, 13.8, 104, 0.5, "silver", at, "front", 0.45, cap_end=False)]
    parts.append(join("ring_focus", focus, at, empty))

    # What one sees through the open leaves, and the clear element in front of them.
    parts.append(join("lens_glass", [dome("inner_element", 12.6, 5.8, 2.0, "lens_glass", at)], at, empty))
    front = dome("front_element", 13.4, 11.3, 2.0, "lens_front", at)
    for f in front.data.polygons:
        f.material_index = 0
    parts.append(join("lens_front", [front], at, empty))
    for k in range(LEAVES):
        parts.append(leaf(k, at, empty))
    parts.append(join("hood_round", build_round_hood(at), at, empty))
    parts.append(join("hood_slotted", build_slotted_hood(at), at, empty))
    return parts


def leaf(k, at, parent):
    """One leaf of the shutter. Its curved edges follow those of its neighbours, and as it lies a little
    askew its leading edge covers the next one."""
    share = 360 / LEAVES
    across, along = 8, 10
    verts, faces = [(0, 0, LEAF_HEIGHT)], []
    for i in range(1, along + 1):
        r = LEAF_REACH * i / along
        for j in range(across + 1):
            a = share * 1.18 * j / across
            askew = 0.11 * r * math.sin(math.radians(a - share / 2))
            a = math.radians(a + 40 * i / along)
            verts.append((r * math.cos(a), r * math.sin(a), LEAF_HEIGHT + askew))
    at_ring = lambda i, j: 1 + (i - 1) * (across + 1) + j
    for j in range(across):
        faces.append((0, at_ring(1, j), at_ring(1, j + 1)))
        for i in range(1, along):
            faces.append((at_ring(i, j), at_ring(i + 1, j), at_ring(i + 1, j + 1), at_ring(i, j + 1)))
    obj = mesh("leaf", verts, faces, "leaf")
    turn = Matrix.Rotation(math.radians(k * share), 4, "Z")
    obj.data.transform(turn)
    pivot = turn @ Vector((*LEAF_PIVOT, LEAF_HEIGHT))
    return join(f"iris_{k}", [place(obj, at, "front")], tuple(Vector(at) + TURN["front"] @ pivot), parent)


def diamonds(name, r, low, high, teeth, rows, depth, mat):
    """A cylinder with a grip milled both ways: pyramids that stand corner to corner."""
    verts, faces, n = [], [], teeth * 2
    for k in range(rows + 1):
        for i in range(n):
            a = 2 * math.pi * i / n
            rr = r - (depth if (i + k) % 2 else 0)
            verts.append((rr * math.cos(a), rr * math.sin(a), low + (high - low) * k / rows))
    for k in range(rows):
        for i in range(n):
            a, b, c, d = k * n + i, k * n + (i + 1) % n, (k + 1) * n + (i + 1) % n, (k + 1) * n + i
            # Divided along the valley, which is what makes them pyramids.
            faces += [(a, b, d), (b, c, d)] if (i + k) % 2 == 0 else [(a, b, c), (a, c, d)]
    return mesh(name, verts, faces, mat, smooth=8)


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


def build_round_hood(at):
    """The short round hood on its knurled ring. It is a barrel that narrows at its very front, where a plane
    that leans back cuts off its top, and another its bottom. Each leaves a flat facet, straight along the
    front edge and ending in an arc on the barrel. The sizes are measured from a picture, against the ring."""
    back = 13.7  # where the ring begins; all heights below count from there
    parts = [lathe("adapter", [(26.4, 0), (27.0, 0.3), (27.0, 0.5)], "silver_dark", segments=96, cap_end=False),
             diamonds("grip", 27.0, 0.5, 5.6, 116, 8, 0.32, "silver_dark"),
             lathe("adapter_edge", [(27.0, 5.6), (27.0, 6.0)], "silver_dark", segments=96, cap_end=False),
             # Dark where the hood is screwed on.
             lathe("gap", [(27.0, 6.0), (25.8, 6.05), (25.8, 7.2)], "hollow", segments=96, cap_end=False)]

    reach, front, low, lean = 26.3, 25.0, 18.95, 1.33  # the facets: from the barrel to the edge, by how much for each mm
    start = front - (reach - low) / lean
    parts.append(lathe("barrel", [(25.8, 6.9), (26.75, 6.95), (27.0, 7.2), (27.25, 17.1), (26.45, 17.9), (26.0, 17.95)], "silver", segments=128, cap_end=False))

    def radius(z, narrow=22.6, end=24.25):
        return reach - max(0, z - narrow) / (front - narrow) * (reach - end)

    def cut_at(z):
        return low + (front - z) * lean

    heights = [start + (front - start) * t for t in (0, 0.01, 0.04, 0.09, 0.16, 0.25, 0.36, 0.48, 0.5645, 0.7, 0.85, 1)]
    parts.append(loft("cut", [cut_circle(radius(z), cut_at(z), z) for z in [17.8] + heights], "silver", False, False))
    # The edge: level, as wide as the wall is thick, its outer corner catching the light.
    edge_rings = [cut_circle(24.25, low, front), cut_circle(24.1, low - 0.15, front + 0.18), cut_circle(23.3, low - 0.95, front + 0.18)]
    parts.append(loft("edge", edge_rings, "silver", False, False))
    parts.append(loft("edge_in", [edge_rings[-1], cut_circle(23.15, low - 1.1, front)], "silver", False, False))
    # The inside follows the outside, and gets ribs further in.
    wall = 1.15
    heights = [front - (front - start) * t for t in (0, 0.2, 0.4355, 0.6, 0.75, 0.88, 0.96, 0.995, 2.1)]
    parts.append(loft("inside", [cut_circle(radius(z) - wall, cut_at(z) - wall, z) for z in heights], "hollow", False, False))
    ribs = [(reach - wall + 0.1, 13.6)]
    for k in range(4):
        z = 13.4 - 2.1 * k
        ribs += [(24.7 - 0.12 * k, z - 0.1), (24.7 - 0.12 * k, z - 0.5), (25.1, z - 0.9), (25.1, z - 2.0)]
    parts.append(lathe("ribs", ribs + [(25.0, 4.6), (24.2, 4.4), (24.1, 3.9)], "black_metal", segments=96, cap_end=False))
    for o in parts:
        o.data.transform(Matrix.Translation((0, 0, back)))
    return [place(o, at, "front") for o in parts]


def build_slotted_hood(at):
    """The square hood of metal, open at its sides, and the ring that holds it on the lens."""
    ring = [lathe("adapter", [(26.4, 13.7), (27.0, 14.0), (27.0, 14.2)], "silver_dark", segments=96, cap_end=False),
            diamonds("grip", 27.0, 14.2, 17.4, 116, 5, 0.32, "silver_dark"),
            lathe("adapter_edge", [(27.0, 17.4), (27.0, 17.7)], "silver_dark", segments=96, cap_end=False),
            lathe("gap", [(27.0, 17.7), (25.8, 17.75), (25.8, 18.6)], "hollow", segments=96, cap_end=False)]
    # Once round the wall: up its outside, over the lip and back down its inside.
    wall = [(53.4, 53.4, 26.7, 18.0), (53.6, 47.4, 12.0, 19.0), (55.4, 44.6, 7.0, 19.4), (56.0, 45.2, 7.0, 20.0),
            (61.2, 48.4, 6.0, 33.2), (60.9, 48.1, 5.8, 33.7), (60.2, 47.4, 5.5, 33.9),
            (58.4, 45.6, 4.6, 33.9), (57.9, 45.1, 4.4, 33.4), (53.0, 42.4, 5.4, 20.8), (46.6, 42.0, 14.0, 20.2),
            (46.4, 46.4, 23.2, 18.0)]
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
        f.material_index = 1 if f.center.z > 18.1 and f.normal.dot(Vector((f.center.x, f.center.y, 0))) < -1 else 0
    for facing, offsets, length in (("up", (-16.5, 0, 16.5), 13.0), ("down", (-16.5, 0, 16.5), 13.0),
                                    ("left", (-9, 9), 13.0), ("right", (-9, 9), 13.0)):
        for offset in offsets:
            # Made around the lens like the frame: up and down is Y here, and the lens looks along Z.
            slot = slab("slot", length, 3.6, 1.8, [(0, 16), (0, 40)], "silver")
            if facing in ("up", "down"):
                slot.data.transform(Matrix.Rotation(math.radians(-90 if facing == "up" else 90), 4, "X"))
                slot.data.transform(Matrix.Translation((offset, 0, 27.0)))
            else:
                slot.data.transform(Matrix.Rotation(math.radians(90), 4, "Z"))
                slot.data.transform(Matrix.Rotation(math.radians(90 if facing == "right" else -90), 4, "Y"))
                slot.data.transform(Matrix.Translation((0, offset, 27.0)))
            cut(frame, slot)
    return [place(o, at, "front") for o in [*ring, frame]]


def dome(name, r, base, bulge, mat, at, segments=56, steps=7):
    """The curved face of a lens element."""
    radius = (r * r + bulge * bulge) / (2 * bulge)
    top = math.asin(r / radius)
    profile = [(radius * math.sin(top * (1 - s / steps)), base - (radius - bulge) + radius * math.cos(top * (1 - s / steps)))
               for s in range(steps)]
    profile.append((0.05, base + bulge))
    obj = lathe(name, profile, mat, at, "front", segments)
    # Rings of different tint, as the coatings of the elements behind each other look.
    obj.data.materials.append(M["lens_glass_edge"])
    obj.data.materials.append(M["lens_glass_inner"])
    for f in obj.data.polygons:
        ring = f.index // segments
        f.material_index = 1 if ring < 2 else 0 if ring < 5 else 2
    return obj


def text_ring(body, r, size, at, height):
    out = []
    step = 360 / len(body)
    for i, c in enumerate(body):
        if c == " ":
            continue
        a = 90 - i * step
        o = text(c, size, (0, 0, 0), mat="ink_white", turn=a - 90)
        o.data.transform(Matrix.Translation((r * math.cos(math.radians(a)), r * math.sin(math.radians(a)), height)))
        out.append(place(o, at, "front"))
    return out


def on_barrel(body, size, r, height, angle, at, mat="ink"):
    """Text bent around the lens, to be read from above the camera."""
    o = text(body, size, (0, 0, 0), mat=mat)
    for v in o.data.vertices:
        a = math.radians(angle) + v.co.x / r
        v.co = (r * math.cos(a), r * math.sin(a), height + v.co.y)
    o.data.flip_normals()
    # Bending mirrored it; read from behind the camera it is right again.
    return place(o, at, "front")


def dial_text(marks, r, size, at, z, mat="ink"):
    """Mark i stands i steps on from the index at the back; the app turns it back by as much."""
    out = []
    step = 360 / len(marks)
    for i, mark in enumerate(marks):
        a = 90 + i * step
        here = (at[0] + r * math.cos(math.radians(a)), at[1] + r * math.sin(math.radians(a)), z)
        if mark == "·":
            out.append(slab("tick", 0.28, 1.1, 0.1, [(0, 0), (0, 0.02)], mat, (0, 0, 0), "up", 1))
            out[-1].data.transform(Matrix.Translation(here) @ Matrix.Rotation(math.radians(a - 90), 4, "Z"))
        else:
            out.append(text(mark, size if len(mark) < 4 else size * 0.86, here, mat="ink_red" if mark == "A" else mat, turn=a + 90))
    return out


def build_dials(root):
    low = H - 2.6
    x, y = -19.0, 2.5
    at = (x, y, low)
    top = knurled("d", 11.0, 0.5, 6.6, 68, 0.42, "silver", at, bevel=0.6, cap_end=False)
    face = lathe("face", [(10.6, 6.45), (10.2, 6.9), (9.9, 7.0)], "silver", at, "up", 72)
    hole = slab("hole", 6.4, 2.9, 0.5, [(0, 5.9), (0, 8)], "hollow", (x, y - 3.4, low), "up", 3)
    cut(face, hole)
    shutter = [top, face] + dial_text(SHUTTER_MARKS, 8.3, 1.75, at, low + 7.03)
    # What shows through the window has to be framed by its own dark edge.
    shutter.append(lathe("under", [(10.0, 6.2), (0.05, 6.21)], "hollow", at, "up", 40, cap_end=False))
    dial = join("dial_shutter", shutter, at, root)
    # What the ISO window shows is drawn by the app: any value, not only those engraved on a ring.
    w, h = 6.6, 3.1
    pane = mesh("pane", [(-w / 2, -h / 2, 6.4), (w / 2, -h / 2, 6.4), (w / 2, h / 2, 6.4), (-w / 2, h / 2, 6.4)],
                [(0, 1, 2, 3)], "iso", [(0, 0), (1, 0), (1, 1), (0, 1)])
    pane.data.transform(Matrix.Translation((x, y - 3.4, low)) @ Matrix.Rotation(math.pi, 4, "Z"))
    join("iso_window", [pane], (x, y - 3.4, low), dial)

    at = (-51.5, 7.5, low)
    ev = [knurled("d", 8.9, 0.5, 5.4, 56, 0.42, "silver", at, bevel=0.6, cap_end=False),
          lathe("face", [(8.5, 5.25), (8.1, 5.7), (7.8, 5.8)], "silver", at, "up", 64)]
    ev += dial_text(EV_MARKS, 6.4, 1.9, at, low + 5.83)
    join("dial_ev", ev, at, root)

    at = (-36.5, -5.5, low)
    button = [lathe("button", [(4.9, 1.5), (4.9, 4.0), (4.7, 4.5), (4.2, 4.75), (3.0, 4.6), (1.7, 4.4), (1.55, 4.55), (1.3, 4.55),
                               (1.2, 4.3), (1.1, 2.6)], "silver_bright", at, "up", 48, cap_end=False),
              lathe("thread", [(1.15, 2.7), (0.05, 2.7)], "hollow", at, "up", 20, cap_end=False)]
    join("shutter_button", button, at, root)


def build_screen(root):
    """Its picture area is 3:2 and mapped from edge to edge, for the app to put a photo on it."""
    at = (17, BACK + 0.9, 28.2)
    frame = slab("bezel", 68.5, 43.6, 1.6, [(0, 0), (0, 0.8), (0.35, 1.15)], "black", at, "back")
    w, h = 60.0, 40.0
    glass = [(-w / 2, -h / 2, 1.2), (w / 2, -h / 2, 1.2), (w / 2, h / 2, 1.2), (-w / 2, h / 2, 1.2)]
    pane = place(mesh("pane", glass, [(0, 1, 2, 3)], "screen", [(0, 0), (1, 0), (1, 1), (0, 1)]), at, "back")
    bezel_uv = frame.data.uv_layers.new(name="UVMap")  # joined meshes share their layers
    del bezel_uv
    join("rear_screen", [frame, pane], at, root)


def build_lamps(root):
    """A little larger than on the camera, for their light to be seen from an arm's length."""
    back = lathe("lamp", [(1.7, -0.5), (1.7, 0.35), (1.2, 0.8), (0.05, 0.95)], "lamp", (27.5, BACK, 60.4), "back", 24)
    join("lamp", [back], (27.5, BACK, 60.4), root)
    front = lathe("lamp_front", [(2.35, -0.3), (2.3, 0.2), (1.5, 0.75), (0.05, 0.9)], "lamp", (13.4, FRONT, 61.4), "front", 24)
    join("lamp_front", [front], (13.4, FRONT, 61.4), root)


def build():
    bpy.ops.wm.read_factory_settings(use_empty=True)
    M.update(make_materials())
    root = bpy.data.objects.new("camera", None)
    bpy.context.collection.objects.link(root)
    body = build_body()
    body.parent = root
    build_lens(root)
    build_dials(root)
    build_screen(root)
    build_lamps(root)
    for o in bpy.data.objects:  # to metres, standing in the middle of the ground
        o.location *= 0.001
        if o.data:
            o.data.transform(Matrix.Scale(0.001, 4))
    bpy.context.view_layer.update()
    return root


def slim(path):
    """Leaves out what the exporter adds without need: empty clear coats, which would cost a heavier shader
    each, and texture coordinates of surfaces without a texture."""
    data = open(path, "rb").read()
    length = struct.unpack_from("<I", data, 12)[0]
    tree, old = json.loads(data[20:20 + length]), data[20 + length + 8:]
    for m in tree["materials"]:
        coat = m.get("extensions", {}).get("KHR_materials_clearcoat")
        if coat and not coat.get("clearcoatFactor"):
            del m["extensions"]
        m.get("normalTexture", {}).pop("texCoord", None)
    keep = {}
    for g in tree["meshes"]:
        for p in g["primitives"]:
            m = tree["materials"][p["material"]]
            if "normalTexture" not in m and "emissiveTexture" not in m:
                p["attributes"].pop("TEXCOORD_0", None)
            for holder, key in [(p["attributes"], k) for k in p["attributes"]] + [(p, "indices")]:
                holder[key] = keep.setdefault(holder[key], len(keep))
    chunks, views = b"", []

    def copy(index):
        nonlocal chunks
        view = dict(tree["bufferViews"][index])
        start = view.get("byteOffset", 0)
        view["byteOffset"] = len(chunks)
        chunks += old[start:start + view["byteLength"]]
        chunks += b"\0" * (-len(chunks) % 4)
        views.append(view)
        return len(views) - 1

    accessors = [dict(tree["accessors"][i]) for i in keep]
    for a in accessors:
        a["bufferView"] = copy(a["bufferView"])
    for i in tree["images"]:
        i["bufferView"] = copy(i["bufferView"])
    tree.update(accessors=accessors, bufferViews=views, buffers=[{"byteLength": len(chunks)}])
    write_glb(path, tree, chunks)


def write_glb(path, tree, chunks):
    text = json.dumps(tree, separators=(",", ":")).encode()
    text += b" " * (-len(text) % 4)
    with open(path, "wb") as f:
        f.write(struct.pack("<4sIIII", b"glTF", 2, 28 + len(text) + len(chunks), len(text), 0x4E4F534A) + text)
        f.write(struct.pack("<II", len(chunks), 0x004E4942) + chunks)


def export(path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    bpy.ops.export_scene.gltf(
        filepath=path, export_format="GLB", export_apply=False, export_tangents=False, export_yup=True,
        export_animations=False, export_cameras=False, export_lights=False, export_image_format="AUTO",
        export_materials="EXPORT", export_extras=False,
    )
    slim(path)
    triangles = sum(len(p.vertices) - 2 for o in bpy.data.objects if o.type == "MESH" for p in o.data.polygons)
    print(f"camera.glb: {triangles} triangles, {os.path.getsize(path) / 1024:.0f} KB")


def contact_shadow(path, size=128):
    """A flat picture of the shadow where the camera stands: darkest and sharpest at the bottom plate,
    soft under the lens. The app stretches it to the footprint of whatever model it finds.

    SHADOW_REACH past the footprint it has faded to nothing, all the way round and well inside the picture:
    neither the picture's edge nor, with the room the app keeps, that of the view cuts it off.
    """
    # The picture covers the footprint and as much again around it as SPREAD says.
    from PIL import Image, ImageDraw, ImageFilter
    scale = 6
    long, deep = 130.0, 54.0
    width, depth = long * SPREAD, deep * SPREAD
    total = Image.new("L", (int(width * scale), int(depth * scale)), 0)

    def at(x, y):  # millimetres, in a footprint that reaches from the front of the lens to the eyepiece
        return (x + width / 2) * scale, (y + depth / 2 - 7.0) * scale

    layers = []
    for blur, strength, grow in ((2.0, 0.60, -1), (6.0, 0.50, 0), (12.0, 0.40, 3)):
        layer = total.copy()
        draw = ImageDraw.Draw(layer)
        draw.rounded_rectangle((*at(-W / 2 - grow, -D / 2 - grow), *at(W / 2 + grow, D / 2 + grow)), 13 * scale, fill=255)
        if blur > 4:
            draw.rounded_rectangle((*at(LENS_X - 22, D / 2), *at(LENS_X + 22, D / 2 + 17)), 8 * scale, fill=150)
        layers.append(np.asarray(layer.filter(ImageFilter.GaussianBlur(blur * scale)), dtype=np.float32) / 255 * strength)
    light = np.prod([1 - layer for layer in layers], axis=0)

    # How far each point is past the footprint, a rectangle with round corners.
    corner = 13.0
    y, x = np.mgrid[0:total.height, 0:total.width].astype(np.float32) / scale
    over_x = np.abs(x - width / 2) - (long / 2 - corner)
    over_y = np.abs(y - depth / 2) - (deep / 2 - corner)
    past = np.hypot(np.maximum(over_x, 0), np.maximum(over_y, 0)) + np.minimum(np.maximum(over_x, over_y), 0) - corner
    fade = np.clip(1 - past / SHADOW_REACH, 0, 1)
    fade = fade * fade * (3 - 2 * fade)
    alpha = Image.fromarray(np.uint8(np.clip((1 - light) * fade, 0, 1) * 255)).resize((size * 2, size), Image.LANCZOS)
    picture = Image.merge("LA", (Image.new("L", alpha.size, 0), alpha)).convert("RGBA")

    half = SPREAD / 2  # one unit wide and deep before the app stretches it
    points = [(-half, 0, half), (half, 0, half), (half, 0, -half), (-half, 0, -half)]
    write_picture(path, "ground_shadow", points, (0, 1, 0), picture)


def lamp_glow(path, size=64):
    """The light around a lit lamp: a round picture, one unit across, that looks along +Z. The app puts it in
    front of the lamp, turned to the viewer, in the lamp's colour."""
    from PIL import Image
    y, x = (np.mgrid[0:size, 0:size].astype(np.float32) + 0.5) / size * 2 - 1
    r = np.hypot(x, y)
    # Falls off as light does, and is nothing at all at the edge.
    glow = (1 / (1 + (r / 0.22) ** 2) - 1 / (1 + (1 / 0.22) ** 2)).clip(0) * (1 - r).clip(0) ** 0.5
    alpha = Image.fromarray(np.uint8(glow / glow.max() * 255))
    picture = Image.merge("LA", (Image.new("L", alpha.size, 255), alpha)).convert("RGBA")
    write_picture(path, "lamp_glow", [(-0.5, -0.5, 0), (0.5, -0.5, 0), (0.5, 0.5, 0), (-0.5, 0.5, 0)], (0, 0, 1), picture)


def write_picture(path, name, points, normal, picture):
    """A glTF file with a see-through [picture] on a rectangle, which no light falls on."""
    png = io.BytesIO()
    picture.save(png, "PNG", optimize=True)
    points = np.array(points, np.float32)
    normals = np.array([normal] * 4, np.float32)
    uvs = np.array([(0, 1), (1, 1), (1, 0), (0, 0)], np.float32)
    order = np.array([0, 1, 2, 0, 2, 3], np.uint16)
    chunks, views = b"", []
    for data in (points.tobytes(), normals.tobytes(), uvs.tobytes(), order.tobytes(), png.getvalue()):
        views.append({"buffer": 0, "byteOffset": len(chunks), "byteLength": len(data)})
        chunks += data + b"\0" * (-len(data) % 4)
    low, high = points.min(0).tolist(), points.max(0).tolist()
    tree = {
        "asset": {"version": "2.0"}, "scene": 0, "scenes": [{"nodes": [0]}],
        "nodes": [{"name": name, "mesh": 0}],
        "meshes": [{"primitives": [{"attributes": {"POSITION": 0, "NORMAL": 1, "TEXCOORD_0": 2}, "indices": 3, "material": 0}]}],
        "accessors": [
            {"bufferView": 0, "componentType": 5126, "count": 4, "type": "VEC3", "min": low, "max": high},
            {"bufferView": 1, "componentType": 5126, "count": 4, "type": "VEC3"},
            {"bufferView": 2, "componentType": 5126, "count": 4, "type": "VEC2"},
            {"bufferView": 3, "componentType": 5123, "count": 6, "type": "SCALAR"},
        ],
        "materials": [{"name": name, "alphaMode": "BLEND", "extensions": {"KHR_materials_unlit": {}},
                       "pbrMetallicRoughness": {"baseColorTexture": {"index": 0}}}],
        "textures": [{"source": 0, "sampler": 0}], "images": [{"bufferView": 4, "mimeType": "image/png"}],
        "samplers": [{"magFilter": 9729, "minFilter": 9729, "wrapS": 33071, "wrapT": 33071}],
        "extensionsUsed": ["KHR_materials_unlit"], "bufferViews": views, "buffers": [{"byteLength": len(chunks)}],
    }
    write_glb(path, tree, chunks)
    print(f"{os.path.basename(path)}: {os.path.getsize(path) / 1024:.0f} KB")


if __name__ == "__main__":
    build()
    contact_shadow(os.path.abspath(os.path.join(OUT, "shadow.glb")))
    lamp_glow(os.path.abspath(os.path.join(OUT, "glow.glb")))
    export(os.path.abspath(os.path.join(OUT, "camera.glb")))
    if "--save" in sys.argv:
        bpy.ops.wm.save_as_mainfile(filepath=os.path.join(WORK, "camera.blend"))
