"""What the cameras are made of. All bodies share these, and the two small textures, which are made here as well."""

import os

import bpy
import numpy as np

WORK = os.environ.get("HERO_WORK", "/tmp/hero-model")

M = {}  # by name; filled by make()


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


def normals(height):
    """The normal map of a [height] map that repeats without a seam, in units of one pixel."""
    dx = (np.roll(height, -1, 1) - np.roll(height, 1, 1)) / 2
    dy = (np.roll(height, -1, 0) - np.roll(height, 1, 0)) / 2
    n = np.stack([-dx, dy, np.ones_like(dx)], -1)
    n /= np.linalg.norm(n, axis=-1, keepdims=True)
    return n * 0.5 + 0.5


def cells(size, columns, rows, seed, shift_x, shift_y):
    """How far each point is from the border between irregular cells, 0 on it. Repeats."""
    rng = np.random.default_rng(seed)
    grid = np.stack(np.meshgrid(np.arange(columns), np.arange(rows)), -1) + 0.5 + rng.uniform(-0.5, 0.5, (rows, columns, 2))
    points = (grid / (columns, rows)).reshape(-1, 2)
    points = np.concatenate([points + (dx, dy) for dx in (-1, 0, 1) for dy in (-1, 0, 1)])
    points = points[np.all((points > -0.15) & (points < 1.15), axis=1)]
    yy, xx = np.mgrid[0:size, 0:size] / size
    nearest = np.full((size, size), 9.0)
    second = nearest.copy()
    for px, py in points:
        d = np.hypot((xx + shift_x - px) * columns, (yy + shift_y - py) * rows)
        second = np.where(d < nearest, nearest, np.minimum(second, d))
        nearest = np.minimum(nearest, d)
    return second - nearest


def noise(size, waves, seed):
    """Smooth and random, about [waves] to the picture. Repeats."""
    f = np.fft.fftfreq(size) * size
    k = np.hypot(*np.meshgrid(f, f))
    v = np.fft.ifft2(np.fft.fft2(np.random.default_rng(seed).standard_normal((size, size))) * np.exp(-(k / waves) ** 2) * (k > 0)).real
    return v / v.std()


def leather_normals(size=512):
    """The grain of the leatherette, LEATHER mm across: small round pebbles, half as high as wide and all of about the same
    size, that here and there run into each other."""
    ramp = lambda v: (lambda t: t * t * (3 - 2 * t))(np.clip(v, 0, 1))
    shift_x, shift_y = 0.005 * noise(size, 20, 1), 0.0028 * noise(size, 20, 2)
    pebbles = ramp(cells(size, 17, 34, 7, shift_x, shift_y) / 0.62)
    deep = np.clip(0.8 + 0.3 * noise(size, 26, 3), 0.25, 1)
    height = deep * pebbles + 0.05 * noise(size, 60, 4)
    height = sum(np.roll(height, s, a) for a in (0, 1) for s in (-1, 0, 1)) / 6
    return normals(height * 3.4)


def knurl_normals(size=64, slope=0.62):
    """A grip milled both ways: pyramids that stand corner to corner, one whole one and four quarters. Repeats."""
    y, x = np.abs((np.mgrid[0:size, 0:size] + 0.5) / size - 0.5)
    from_top = x + y
    height = 1 - 2 * np.minimum(from_top, 1 - from_top)
    return normals(np.minimum(height, 0.92) * size / 2 * slope)


def rib_normals(size=32):
    """A grip of parallel ribs, one to the picture, flat on top. Repeats."""
    x = np.abs((np.mgrid[0:size, 0:size][1] + 0.5) / size - 0.5) * 2
    return normals(np.clip((x - 0.35) / 0.4, 0, 1) * size * 0.16)


def make(dress=None):
    """All of them; the exporter leaves out those that a body does not use. [dress]: names, and of which other material they are on this body."""
    M.clear()
    M.update({
        # Satin chrome: bright, slightly warm, never a mirror.
        "silver": material("silver", (0.74, 0.735, 0.72), 1.0, 0.36),
        "silver_bright": material("silver_bright", (0.82, 0.815, 0.80), 1.0, 0.22),
        "knurl": material("knurl", (0.72, 0.715, 0.70), 1.0, 0.34),
        "ribs": material("ribs", (0.72, 0.715, 0.70), 1.0, 0.34),
        "ribs_black": material("ribs_black", (0.022, 0.022, 0.023), 0.5, 0.42),
        "leather": material("leather", (0.018, 0.018, 0.019), 0.0, 0.5),
        # The paint of a black body: grey enough to be told from the leather and the lens, and dull enough for a wide soft light on it.
        "paint": material("paint", (0.028, 0.028, 0.0295), 0.0, 0.43),
        "knurl_black": material("knurl_black", (0.05, 0.05, 0.053), 0.6, 0.4),
        "black": material("black", (0.014, 0.014, 0.015), 0.0, 0.42),
        "black_metal": material("black_metal", (0.045, 0.045, 0.048), 0.8, 0.38),
        "hollow": material("hollow", (0.003, 0.003, 0.0035), 0.0, 0.75),
        "ink_white": material("ink_white", (0.8, 0.8, 0.78), 0.0, 0.5),
        "ink_red": material("ink_red", (0.62, 0.030, 0.02), 0.0, 0.5),
        "flash": material("flash", (0.78, 0.79, 0.80), 0.0, 0.16, coat=1.0),
        "window": material("window", (0.010, 0.012, 0.014), 0.0, 0.05, coat=1.0),
        # The coatings: of the elements behind each other one reflects green, one violet, and the outer one next to nothing.
        "lens_front": material("lens_front", (0.03, 0.06, 0.06), 0.0, 0.03, alpha=0.12),
        "leaf": material("leaf", (0.46, 0.46, 0.47), 0.9, 0.38),
        "lens_glass": material("lens_glass", (0.052, 0.13, 0.10), 1.0, 0.05),
        "lens_glass_edge": material("lens_glass_edge", (0.032, 0.068, 0.057), 1.0, 0.06),
        "lens_glass_inner": material("lens_glass_inner", (0.12, 0.066, 0.088), 1.0, 0.05),
        "lamp": material("lamp", (0.10, 0.11, 0.10), 0.0, 0.2, emission=(0.02, 0.02, 0.02)),
    })
    for name in ("screen", "iso"):  # the app puts its own picture in place of this dark one
        glow = M[name] = material(name, (0.006, 0.006, 0.008), 0.0, 0.08 if name == "screen" else 0.5, emission=(1, 1, 1))
        dark = glow.node_tree.nodes.new("ShaderNodeTexImage")
        dark.image = image(name + "_dark", np.full((8, 8, 3), 0.0), "sRGB")
        glow.node_tree.links.new(dark.outputs["Color"], glow.node_tree.nodes["Principled BSDF"].inputs["Emission Color"])
    for name, pixels in (("leather", leather_normals()), ("knurl", knurl_normals()), ("ribs", rib_normals()), ("ribs_black", "ribs"), ("knurl_black", "knurl")):
        tree = M[name].node_tree
        relief = tree.nodes.new("ShaderNodeTexImage")
        relief.image = bpy.data.images[pixels + "_normal"] if isinstance(pixels, str) else image(name + "_normal", pixels)
        bump = tree.nodes.new("ShaderNodeNormalMap")
        bump.inputs["Strength"].default_value = 1.0
        tree.links.new(relief.outputs["Color"], bump.inputs["Color"])
        tree.links.new(bump.outputs["Normal"], tree.nodes["Principled BSDF"].inputs["Normal"])
    M.update({name: M[other] for name, other in (dress or {}).items()})
