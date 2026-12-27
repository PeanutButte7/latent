"""Parts of cameras with the viewfinder in a hump over the lens, and with lenses that come off. The numbers are in the bodies."""

import math

import numpy as np
from mathutils import Matrix, Vector

from .shapes import (LEATHER, TURN, bend, common, curve, cut, facing, flat, knurled, lathe, loft, merge, mesh, place, prism,
                     ribbed, rounded_rect, slab, soften, text)


# --- The top plate -------------------------------------------------------------------------------

def hump(front, side, plan, mat="silver", bevel=0.35):
    """The housing of the viewfinder: what its outlines from the [front] (x, z), the [side] (d, z) and above (x, d) have in common."""
    xs, zs, ds = [x for x, _ in front], [z for _, z in front], [d for d, _ in side]
    block = prism("hump", front, min(ds) - 1, max(ds) + 1, mat, "front")
    for other in (prism("side", side, min(xs) - 1, max(xs) + 1, mat, "side"), prism("plan", plan, min(zs) - 1, max(zs) + 1, mat, "up")):
        common(block, other)
    return soften(block, bevel)


def slope(a, b, along):
    """A place on a flank that rises from [a] to [b], points (x, z), at the depth [along] of (share from a to b, d), and how
    a part on it has to be turned: its top towards the higher end."""
    share, d = along
    x, z = (p + (q - p) * share for p, q in zip(a, b))
    up = Vector((b[0] - a[0], 0, b[1] - a[1])).normalized()
    out = Vector((-up.z, 0, up.x))
    if out.z < 0:
        out = -out
    way = Matrix((up.cross(out), up, out)).transposed().to_4x4()
    return Vector((x, -d, z)), way


def hot_shoe(plate, x, front, back, z, w, floor, rail=(4.0, 1.4), block=None):
    """Cuts the shoe into [plate] and returns what is in it. Open at the [back]; [z]: of the rails' top, [floor]: of the plate below.
    [rail]: how far a rail reaches in, and how thick it is. [block]: width, d from and to of the black one with the contacts."""
    middle, long = (front + back) / 2, front - back
    cut(plate, slab("hole", w, long + 2, 0.4, [(0, floor), (0, z + 5)], "silver", (x, -middle + 1, 0)))
    parts = [slab("floor", w - 2 * rail[0] + 2.4, long - 0.4, 0.3, [(0, -0.4), (0, 0.5)], "silver_bright", (x, -middle, floor), steps=2)]
    for side in (-1, 1):
        edge = x + side * w / 2
        parts.append(slab("rail_side", 1.1, long - 0.5, 0.2, [(0, 0), (0, z - floor)], "silver", (edge - side * 0.65, -middle, floor), steps=1))
        parts.append(slab("rail", rail[0], long - 0.6, 0.35, [(0, -rail[1]), (0, -0.25), (0.2, 0)], "silver", (edge - side * (rail[0] / 2 + 0.1), -middle, z), steps=2))
        parts.append(slab("foot", rail[0], long - 0.5, 0.2, [(0, 0), (0, 0.9), (0.15, 1.05)], "black", (edge - side * (rail[0] / 2 + 0.5), -middle, floor), steps=1))
    if block:
        wide, start, end = block
        parts.append(slab("contacts", wide, start - end, 1.0, [(0, 0), (0, 0.85), (0.15, 1.0)], "black", (x, -(start + end) / 2, floor), steps=3))
        top = floor + 1.0
        parts.append(lathe("contact", [(wide * 0.25, 0.02), (wide * 0.22, 0.12), (0.05, 0.2)], "silver_bright", (x, -(start * 0.65 + end * 0.35), top), segments=20))
        for sx in (-1, 1):
            for d in (0.38, 0.13):
                parts.append(lathe("pin", [(0.72, 0.02), (0.55, 0.2), (0.05, 0.28)], "silver_bright", (x + sx * wide * 0.29, -(start * d + end * (1 - d)), top), segments=10))
        parts.append(lathe("pin", [(0.72, 0.02), (0.55, 0.2), (0.05, 0.28)], "silver_bright", (x + wide * 0.29, -(start * 0.88 + end * 0.12), top), segments=10))
    return parts


def ring_dial(at, r, low, high, marks=(), size=2.0, stretch=0.75, lever=None, mat="silver"):
    """The ring below a dial, for another setting. [marks]: (degrees from +x, text, None for a dot, the width
    and height of a frame or a function that makes a flat sign, material), upright on it.
    [lever]: degrees, width, how far it stands out, from and to which height above the deck."""
    x, y, z = at
    parts = [lathe("ring_gap", [(r - 0.45, -0.1), (r - 0.45, low + 0.1)], "hollow", at, segments=64),
             lathe("ring", [(r - 0.6, low - 0.02), (r - 0.15, low), (r, low + 0.15), (r, high - 0.12), (r - 0.12, high), (r - 1, high)], mat, at, segments=72)]
    middle = (low + high) / 2
    for angle, body, ink in marks:
        m = math.radians(angle)
        around = lambda u, v, m=m: ((r + 0.03) * math.cos(m + u / r), (r + 0.03) * math.sin(m + u / r), v + middle)
        if callable(body):
            mark = body(ink)
        elif isinstance(body, tuple):
            mark = groove([(a * body[0] / 2, b * body[1] / 2) for a, b in ((-1, -1), (-0.33, -0.7), (0.33, -0.7), (1, -1), (1, 1), (0.33, 0.7), (-0.33, 0.7), (-1, 1))], 0.22, (0, 0, 0), "up", ink)
        else:
            mark = text(body, size, (0, 0, 0), mat=ink, stretch=stretch) if body else slab("dot", 1.5, 1.5, 0.75, [(0, -0.01), (0, 0)], ink, steps=4)
        parts.append(bend(mark, around, at, "up"))
    if lever:
        angle, wide, out, bottom, top = lever
        way = Matrix.Rotation(math.radians(angle + 90), 4, "Z") @ TURN["front"]
        where = Vector((x + (r - 0.6) * math.cos(math.radians(angle)), y + (r - 0.6) * math.sin(math.radians(angle)), z + (bottom + top) / 2))
        parts.append(slab("lever", wide, top - bottom, 0.5, [(0, 0), (0, out + 0.1), (0.35, out + 0.6)], mat, where, way, 2))
        count = 5
        for k in range(count):
            off = (k - (count - 1) / 2) * wide / count * 0.95
            parts.append(place(slab("rib", 0.55, top - bottom - 0.7, 0.2, [(0, out + 0.3), (0.12, out + 1.0)], mat, (off, 0, 0), steps=1), where, way))
    return parts


def collar(at, height, lever=True, scale=1.0, index="black"):
    """The switch for the power round the shutter button; [index] is the colour of its mark, at the back."""
    s = scale
    parts = [lathe("neck", [(6.95 * s, -0.2), (7.1 * s, 0.1), (7.1 * s, 0.9), (6.7 * s, 1.25)], "silver", at, segments=64),
             lathe("collar", [(6.7 * s, 1.25), (6.5 * s, 1.3), (6.45 * s, height - 0.5), (6.1 * s, height), (5.3 * s, height + 0.05), (4.85 * s, height - 0.3), (4.75 * s, 1.5)], "silver", at, segments=64),
             lathe("floor", [(4.8 * s, 1.6), (3.0 * s, 1.6)], "hollow", at, segments=32)]
    if lever:
        x, y, z = at
        parts.append(slab("tab", 6.2, height - 1.0, 0.6, [(0, 4.5 * s), (0, 7.1 * s), (0.4, 7.5 * s)], "silver", (x, y, z + (height + 0.6) / 2), "front", 3))
        for k in range(7):
            parts.append(slab("rib", 0.45, height - 1.8, 0.15, [(0, 7.2 * s), (0.1, 7.9 * s)], "silver", (x + (k - 3) * 0.78, y, z + (height + 0.5) / 2), "front", 1))
        parts.append(slab("pointer", 0.9, 1.5, 0.4, [(0, 0), (0, 0.03)], index, (x, y + 5.75 * s, z + height + 0.02), steps=3))
    return parts


# --- The front -----------------------------------------------------------------------------------

def mount(at, plate, ring, d, boss=None, profile=None):
    """The base the lens sits on, [plate] in radius and depth, and the steel ring on it up to the flange at [d].
    [boss]: x, z and radius of the button that lets go of the lens, on a tongue of the base; a fourth number is the radius of
    the cap itself, which then has a slot across it. [profile]: (radius, depth) of a base that rises in steps."""
    r, front = plate
    parts = [lathe("mount", profile or [(r + 0.35, -0.3), (r + 0.3, 0.2), (r, 0.45), (r - 0.15, front - 0.4), (r - 0.55, front), (ring, front + 0.02)], "silver", at, "front", 112),
             lathe("flange", [(ring, (profile[-1][1] if profile else front) - 0.1), (ring, d - 0.15), (ring - 0.15, d), (ring - 6, d)], "silver_bright", at, "front", 112)]
    if boss:
        x, z, b, *cap = boss
        ax, ay, az = at
        dx, dz = x - ax, z - az
        far, turn = math.hypot(dx, dz), math.atan2(dz, dx)
        lean = math.acos(min(1.0, (r - b) / far)) * 0.4  # not quite the tangents of both circles: the tongue is waisted
        points = [(ax + r * math.cos(turn + k * lean * 0.9), az + r * math.sin(turn + k * lean * 0.9)) for k in (-1, 1)]
        points += [(x + b * math.cos(turn + k * 1.35), z + b * math.sin(turn + k * 1.35)) for k in (1, -1)]
        parts.append(soften(prism("tongue", points, -0.2, front * 0.6, "silver", "front"), 0.2, 1))
        where = (x, 0, z)
        parts += [lathe("boss", [(b + 0.1, -0.3), (b, 0.6), (b - 0.2, front - 0.5), (b - 0.7, front - 0.1), (b * 0.66, front - 0.1), (b * 0.63, front - 0.6)], "silver", where, "front", 48),
                  lathe("release_gap", [(b * 0.66, front - 0.7), (b * 0.5, front - 0.7)], "hollow", where, "front", 32)]
        if cap:
            c = cap[0]
            knob = lathe("release", [(c, front - 0.8), (c, front + 1.3), (c - 0.35, front + 1.65), (0.05, front + 1.65)], "black_metal", where, "front", 40)
            parts += [knob, slab("slot", c * 1.8, 1.0, 0.2, [(0, front + 1.6), (0, front + 1.67)], "hollow", where, Matrix.Rotation(math.radians(40), 4, "Y") @ TURN["front"], 1)]
        else:
            parts.append(lathe("release", [(b * 0.585, front - 0.8), (b * 0.585, front + 0.9), (b * 0.52, front + 1.25), (0.05, front + 1.1)], "black_metal", where, "front", 40))
    return parts


def round_button(at, way, ring, r, height, rim="silver_bright", mat="black"):
    """A smooth button in a deep ring."""
    return [lathe("rim", [(ring, -0.5), (ring, 0.15), (ring - 0.2, 0.3), (ring - 0.55, 0.28), (ring - 0.75, -0.3)], rim, at, way, 40),
            lathe("gap", [(ring - 0.7, -0.2), (r - 0.1, -0.2)], "hollow", at, way, 32),
            lathe("button", [(r, -0.3), (r, height - 0.2), (r - 0.2, height), (0.05, height - 0.05)], mat, at, way, 36)]


def screw_cap(at, way, r, height, teeth=34):
    """The cap of a socket, with teeth all round."""
    parts = [lathe("cap", [(r - 0.45, -0.2), (r - 0.45, height - 0.35), (r - 0.75, height), (0.05, height)], "black", at, way, 48)]
    for k in range(teeth):
        a = 2 * math.pi * k / teeth
        parts.append(place(slab("tooth", 0.6, 0.42, 0.1, [(0, 0.05), (0, height - 0.45), (0.1, height - 0.3)], "black", steps=1), Vector(at) + facing(way).to_3x3() @ Vector(((r - 0.3) * math.cos(a), (r - 0.3) * math.sin(a), 0)),
                           facing(way) @ Matrix.Rotation(a, 4, "Z")))
    return parts


def focus_switch(at, r, height, letters=(("S", 0), ("C", 25), ("M", 50)), size=1.75, ring=0.7):
    """The switch for the focus mode: a turning ring with a lever at its foot. [letters]: degrees from the top, against the clock."""
    x, y, z = at
    parts = [lathe("plate", [(r, -0.1), (r, 0.25), (r - 0.2, 0.35), (r * ring, 0.35)], "black", at, "front", 56),
             lathe("knob", [(r * ring + 0.05, 0.3), (r * ring, height * 0.55), (r * ring - 0.9, height * 0.95), (r * ring - 1.35, height)], "black_metal", at, "front", 56),
             lathe("knob_top", [(r * ring - 1.35, height), (r * ring - 1.5, height - 0.25), (0.05, height - 0.25)], "black", at, "front", 48)]
    parts.append(slab("lever", 4.4, 3.0, 0.7, [(0, 0.3), (0.1, height - 0.5), (0.5, height + 0.1)], "black_metal", (x, y, z - r * ring + 0.3), "front", 3))
    parts += [slab("rib", 0.4, 2.1, 0.15, [(0, height), (0.1, height + 0.45)], "black_metal", (x + k * 0.75, y, z - r * ring + 0.3), "front", 1) for k in (-1.5, -0.5, 0.5, 1.5)]
    parts.append(slab("mark", 0.95, 2.6, 0.2, [(0, 0), (0, 0.03)], "ink_white", (x, y - height - 0.02, z + r * ring - 1.45), "front", 2))
    for letter, turn in letters:
        a = math.radians(90 + turn)
        flat_text = text(letter, size, (0, 0, 0), mat="ink_white", stretch=0.92)
        flat_text.data.transform(Matrix.Rotation(math.radians(turn), 4, "Z"))
        parts.append(place(flat_text, (x + (r * (1 + ring) / 2) * math.cos(a), y - 0.38, z + (r * (1 + ring) / 2) * math.sin(a)), "front"))
    return parts


# --- The back ------------------------------------------------------------------------------------

def rear_corner(plan, bump, share, low, high, slope=None, mat="leather"):
    """The covering of the back round the corner at -x, with a rest for the thumb. [plan] and [bump]: (x, d) of as many points each,
    of the covering and of the rest, and [share]: (z, how much of the rest there is), from the bottom. [slope]: z, and how
    far above it the back leans forward up to [high]."""
    n = 26
    base, rest = curve(plan, n), curve(bump, n)
    start, lean = slope or (high, 0.0)
    levels = [low, *[z for z, _ in share if low < z < high], high]
    behind = lambda d: (d - plan[-1][1]) / (plan[0][1] - plan[-1][1])  # the side stays where it is
    rings = []
    for z in levels:
        t = float(np.interp(z, [a for a, _ in share], [b for _, b in share]))
        ahead = lean * max(0.0, (z - start) / max(high - start, 1e-6))
        rings.append([(a[0] + (b[0] - a[0]) * t, -(a[1] + (b[1] - a[1]) * t) - ahead * behind(a[1]), z) for a, b in zip(base, rest)])
    along = [0.0]
    for a, b in zip(rings[len(rings) // 2], rings[len(rings) // 2][1:]):
        along.append(along[-1] + math.dist(a[:2], b[:2]))
    up = [0.0]
    for a, b in zip(rings, rings[1:]):
        up.append(up[-1] + math.dist(a[n // 2], b[n // 2]))
    return loft("corner", rings, mat, False, False, False, uv=lambda k, i: (along[min(i, n - 1)] / LEATHER, up[k] / LEATHER))


def covering(points, at, way="back", mat="leather"):
    """A flat patch of leather, [points] (x, y) as one sees it."""
    o = mesh("covering", [(x, y, 0) for x, y in points], [tuple(range(len(points)))], mat, [(x / LEATHER, y / LEATHER) for x, y in points])
    return place(o, at, way)


def eyecup(at, w, h, r, depth, hole, hollow, notch, foot, mat="black", waist=0.0):
    """The large eyecup, from the housing at [at] backwards. [hole]: x, z of its middle from [at], and its radius. [hollow]: how much less its edge stands
    out in the middle than at its ends. [notch]: width and how far below the middle of the hole the gap for the eye sensor goes, or None.
    [foot]: width, height and z of the bar at the bottom, or None. [waist]: how much narrower it is next to the housing, on each side."""
    hx, hz, hr = hole
    n = 9
    outer = lambda inset, z: [(x, y, z) for x, y in rounded_rect(w - 2 * inset, h - 2 * inset, r - inset, n)]
    count = 4 * (n + 1)

    def inner(radius, z):  # in step with the corners of the outside
        points = []
        for x, y, _ in outer(0, 0):
            a = math.atan2(y / h, x / w)
            points.append((hx + radius * math.cos(a), hz + radius * math.sin(a), z))
        return points
    rings = [outer(1.6, 0), outer(0.5, 0.35), outer(0.0, 1.4), outer(0.0, depth - 2.2), outer(0.35, depth - 0.8), outer(1.3, depth), outer(2.4, depth + 0.02),
             inner(hr + 2.3, depth - 0.9), inner(hr + 1.7, depth - 1.5), inner(hr + 0.1, depth - 2.2), inner(hr, depth - 2.8), inner(hr - 0.2, depth - 5.5)]
    assert all(len(ring) == count for ring in rings)
    cup = loft("eyecup", rings, mat, True, False)
    for v in cup.data.vertices:
        if v.co.z > 2:
            v.co.z -= hollow * max(0.0, 1 - (v.co.x / (w / 2 - 2)) ** 2) * min(1.0, (v.co.z - 2) / (depth - 3))
    if waist:
        for v in cup.data.vertices:
            v.co.x *= 1 - 2 * waist / w * max(0.0, 1 - max(0.0, v.co.z - depth * 0.3) / (depth * 0.6))
    deep_in = depth - max(0.0, hollow - 1.4)  # what is inside goes down with a hollower edge
    parts = [place(cup, at, "back"),
             place(lathe("eye_ring", [(hr + 0.2, deep_in - 5.5), (hr - 1.2, deep_in - 5.7)], "hollow", segments=40), Vector(at) + facing("back").to_3x3() @ Vector((hx, hz, 0)), "back"),
             place(slab("eye_glass", 2 * hr - 1.5, 2 * hr - 1.5, hr, [(0, deep_in - 6.0), (0, deep_in - 5.8)], "window", (hx, hz, 0), steps=8), at, "back")]
    if notch:
        wide, deep = notch
        parts.append(place(slab("sensor", wide, deep - hr + 3.2, 1.4, [(0, deep_in - 5.6), (0, deep_in - 3.6), (0.2, deep_in - 3.4)], "window", (hx, hz - (deep + hr - 3.2) / 2, 0), steps=3), at, "back"))
    if not foot:
        return parts
    fw, fh, fz = foot
    bar = [(-fw / 2, -fh / 2), (fw / 2, -fh / 2), (fw / 2, -fh * 0.1), (fw / 2 - 2.4, fh / 2), (-fw / 2 + 2.4, fh / 2), (-fw / 2, -fh * 0.1)]
    rings = [[(x * k, y * k + fz, z) for x, y in bar] for k, z in ((1, 1.0), (1, depth - 1.4), (0.985, depth - 0.9))]
    parts.append(place(loft("foot", rings, mat), at, "back"))
    return parts


def selector_pad(at, way, r, ring, wide, button, height=1.0, label="MENU\nOK", size=1.6):
    """Four buttons round one. [r]: of the dish they lie in, [ring]: radii from and to of the four, [wide]: degrees of each."""
    parts = [lathe("dish", [(r + 0.25, -0.05), (r, 0.12), (r - 0.4, 0.02), (r - 0.9, -0.02)], "black", at, way, 56),
             lathe("dish_floor", [(r - 0.9, 0.02), (0.05, 0.02)], "black_metal", at, way, 56)]
    inner, outer = ring
    for k in range(4):
        middle, steps = math.radians(90 * k), 8

        def sector(inset, z):
            half = math.radians(wide / 2)
            arc = lambda q, sign: [(q * math.cos(middle + sign * a), q * math.sin(middle + sign * a), z) for a in np.linspace(-half + inset / q, half - inset / q, steps)]
            return arc(outer - inset, 1) + arc(inner + inset, -1)
        parts.append(place(loft("gap", [sector(-0.35, 0.03), sector(-0.3, 0.04)], "hollow"), at, way))
        rings = [sector(0, 0.0), sector(0, height * 0.8), sector(0.3, height)]
        n = len(rings[0])
        parts.append(place(loft("key", rings, "black", False, False), at, way))
        lid = rings[-1]
        parts.append(place(mesh("key_top", lid, [(i, i + 1, n - 2 - i, n - 1 - i) for i in range(steps - 1)], "black"), at, way))
    parts += [lathe("gap", [(button + 0.35, 0.03), (button - 0.1, 0.03)], "hollow", at, way, 32),
              lathe("button", [(button, 0), (button, height * 0.75), (button - 0.25, height * 0.95), (button * 0.5, height), (0.05, height)], "black", at, way, 40)]
    lines = label.split("\n")
    for k, line in enumerate(lines):
        mark = text(line, size, (0, 0, 0), mat="ink_white", stretch=0.85, bold=0.03)
        mark.data.transform(Matrix.Translation((0, ((len(lines) - 1) / 2 - k - 0.3) * size * 1.3, height + 0.03)))
        parts.append(place(mark, at, way))
    return parts


def focus_stick(at, way, ring, r):
    """The little stick that moves the focus area, in its dish."""
    parts = [lathe("stick_ring", [(ring, -0.3), (ring, 0.25), (ring - 0.3, 0.45), (ring - 0.8, 0.3), (ring - 1.0, -0.2)], "black_metal", at, way, 40),
             lathe("stick_well", [(ring - 0.9, 0.03), (0.05, 0.03)], "hollow", at, way, 32),
             lathe("stick_foot", [(r + 0.9, 0.0), (r * 0.75, 0.8), (r * 0.65, 1.1)], "black", at, way, 28)]
    star = [[((q + 0.14 * (i % 2)) * math.cos(math.pi * i / 10), (q + 0.14 * (i % 2)) * math.sin(math.pi * i / 10), z) for i in range(20)]
            for q, z in ((r * 0.8, 1.0), (r, 1.15), (r, 1.55), (r * 0.8, 1.75))]
    return parts + [place(loft("stick", star, "black_metal", False, True), at, way)]


def icon(kind, size, at, way, mat="black"):
    """The signs on buttons that are no letters: "play" and "delete". [size]: height."""
    s = size / 2
    bar = lambda x, y, w, h: flat("icon", [(x - w / 2, y - h / 2), (x + w / 2, y - h / 2), (x + w / 2, y + h / 2), (x - w / 2, y + h / 2)], mat, at, way)
    if kind == "play":
        w, line = 2.9 * s, 0.26 * s
        return [bar(0, s - line / 2, w, line), bar(0, -s + line / 2, w, line), bar(-w / 2 + line / 2, 0, line, 2 * s), bar(w / 2 - line / 2, 0, line, 2 * s),
                flat("icon", [(-0.5 * s, -0.55 * s), (0.65 * s, 0), (-0.5 * s, 0.55 * s)], mat, at, way)]
    return [bar(0, 0.62 * s, 1.9 * s, 0.2 * s), bar(0, 0.85 * s, 0.7 * s, 0.2 * s), bar(0, -0.88 * s, 1.35 * s, 0.22 * s), *[bar(x * s, -0.2 * s, 0.22 * s, 1.35 * s) for x in (-0.62, -0.21, 0.21, 0.62)]]


def groove(points, width, at, way, mat="hollow", closed=True):
    """A line along [points] (x, y) on a flat surface."""
    p = [Vector((x, y)) for x, y in points]
    n = len(p)
    sides = []
    for i in range(n):
        a = p[i - 1] if closed or i else p[i]
        b = p[(i + 1) % n] if closed or i < n - 1 else p[i]
        into = (p[i] - a).normalized() if (p[i] - a).length else (b - p[i]).normalized()
        out = (b - p[i]).normalized() if (b - p[i]).length else into
        normal = Vector((-(into + out).y, (into + out).x)).normalized()
        wide = width / 2 / max(0.4, abs(normal.dot(Vector((-out.y, out.x)))))
        sides.append((p[i] + normal * wide, p[i] - normal * wide))
    verts = [(v.x, v.y, 0) for pair in sides for v in pair]
    faces = [(2 * i, 2 * i + 1, 2 * ((i + 1) % n) + 1, 2 * ((i + 1) % n)) for i in range(n if closed else n - 1)]
    return place(mesh("groove", verts, faces, mat), at, way)
