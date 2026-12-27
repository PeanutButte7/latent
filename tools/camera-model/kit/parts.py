"""How the parts of a camera are made, from the numbers in a spec. Nothing here belongs to one body only."""

import math

import bpy
import numpy as np
from mathutils import Matrix, Vector

from .materials import M
from .shapes import (LEATHER, TURN, bend, curve, cut, facing, finish, knurled, lathe, loft, merge, mesh, node, place, ribbed,
                     rounded_rect, slab, text, toothed, weld)

# The leaves that close the lens. The app turns each around its pivot by IRIS_TURN in HeroRenderer.kt: at rest they
# meet in the middle, and turned they are hidden behind the bezel all the way. That works for any size as long as
# reach, pivot and the opening of the bezel keep their proportions, which are about 1.07 : 1.93 : 1.
LEAVES = 9


# --- The body ------------------------------------------------------------------------------------

class Surface:
    """The outline of a body at any height, as a list of points that keep their number."""
    CORNER = 11

    def __init__(self, s):
        self.s = s
        between = lambda table, x: float(np.interp(-x, [-a for a, _ in table], [b for _, b in table])) if table else 0.0
        front = curve(s.front_right, self.CORNER) + [(x, between(s.front, x)) for x in s.stations] + curve(s.front_left, s.corner_left)
        back = curve(s.back_right, self.CORNER) + [(x, s.back_depth) for x in s.stations] + curve(s.back_left, s.corner_left)
        self.half = len(front)
        self.points = front + back[::-1]  # once round, clockwise from above
        low = curve(s.grip[0], s.corner_left) if s.grip else []
        self.low = {self.half - len(low) + i: p for i, p in enumerate(low)}  # what the points of the grip become further down
        self.sections = []  # (z, all the points there)
        for z, other in s.sections:
            of = lambda name, count: curve(other.get(name, getattr(s, name)), count)
            there = of("front_right", self.CORNER) + front[self.CORNER:self.CORNER + len(s.stations)] + of("front_left", s.corner_left)
            flat = [(x, other.get("back_depth", d)) for x, d in back[self.CORNER:self.CORNER + len(s.stations)]]
            there += (of("back_right", self.CORNER) + flat + of("back_left", s.corner_left))[::-1]
            self.sections.append((z, there))
        self.x = [p[0] for p in self.points]
        self.bulge = [between(s.bulge, x) if i >= self.half else 0.0 for i, (x, _) in enumerate(self.points)]
        # The further back, the more a point takes part in the lean of the back: all of it at the flat back.
        side = max(back[0][1], back[-1][1])
        self.lean = [min(max((side - d) / (side - s.back_depth), 0), 1) if i >= self.half else 0.0
                     for i, (_, d) in enumerate(self.points)]

    def deck(self, x):
        t = self.s.deck
        return float(np.interp(-x, [-a for a, _ in t], [b for _, b in t]))

    def outline(self, i, z):
        """(x, d) of point [i] at height [z], before the back leans."""
        i %= len(self.points)
        point = self.points[i]
        if self.sections:
            k = max(1, min(sum(height < z for height, _ in self.sections), len(self.sections) - 1))
            (low, a), (high, b) = self.sections[k - 1:k + 1]
            share = min(max((z - low) / (high - low), 0.0), 1.0)
            point = tuple(p + (q - p) * share for p, q in zip(a[i], b[i]))
        if i in self.low:
            table = self.s.grip[1]
            share = float(np.interp(-z, [-a for a, _ in table], [b for _, b in table]))
            point = tuple(a + (b - a) * share for a, b in zip(point, self.low[i]))
        if self.s.flare:
            table, start = self.s.flare, self.s.flare_from
            share = max(0.0, (abs(point[0]) - start) / (max(self.x) - start)) ** 2
            point = (point[0] + math.copysign(share * float(np.interp(-z, [-a for a, _ in table], [b for _, b in table])), point[0]), point[1])
        return point

    def at(self, i, z, inset=0.0):
        """Point [i] at height [z], in the coordinates of shapes.py."""
        s, n = self.s, len(self.points)
        i %= n
        x, d = self.outline(i, z)
        above = max(0.0, z - s.lean_from)
        d += self.lean[i] * s.lean * above - self.bulge[i] * max(0.0, 1 - above / 14)
        if inset:
            (ax, ad), (bx, bd) = self.outline(i - 1, z), self.outline(i + 1, z)
            size = math.hypot(bx - ax, bd - ad)
            x, d = x - (bd - ad) / size * inset, d + (bx - ax) / size * inset
        return (x, -d, z)

    def seam(self, i):
        s = self.s
        x, d = self.points[i % len(self.points)]
        if x > 0:
            return s.seam
        low, high = s.seam_step
        return s.seam_back + (s.seam - s.seam_back) * float(np.interp(d, np.linspace(low, high, 5), [0, 0.15, 0.5, 0.85, 1]))

    def back(self, x, z, lift=0.0):
        """Where a part goes on the back, and how it has to be turned."""
        s = self.s
        above = max(0.0, z - s.lean_from)
        tilt = math.atan(s.lean) if above > 0 else 0.0
        way = Matrix.Rotation(tilt, 4, "X") @ TURN["back"]
        out = Vector((0, math.cos(tilt), math.sin(tilt)))
        return Vector((x, -s.back_depth - s.lean * above, z)) + out * lift, way

    def side(self, x, d, z):
        """The same on the curved outline, at the point of it closest to (x, d)."""
        near = min(range(len(self.points)), key=lambda i: math.dist(self.outline(i, z), (x, d)))
        a, b = Vector(self.at(near - 1, z)), Vector(self.at(near + 1, z))
        along = b - a
        way = Matrix.Rotation(math.atan2(along.x, -along.y), 4, "Z") @ TURN["right"] @ Matrix.Rotation(math.pi / 2, 4, "Z")
        return Vector(self.at(near, z)), way

    def line(self, d_or_x, z_from, z_to, right=True, lift=0.0):
        """Points for an upright line on the side at depth [d_or_x]."""
        k = [i for i in range(len(self.points)) if (self.points[i][0] > 0) == right]
        k = min(k, key=lambda i: abs(self.points[i][1] - d_or_x) + (abs(abs(self.x[i]) - max(self.x)) * 0.2))
        return [self.at(k, z) for z in (z_from, z_to)], k


def body_shell(s):
    """Bottom plate, leatherette and top plate. Returns the three and the Surface to put things on."""
    f = Surface(s)
    n = len(f.points)
    ring = lambda inset, height: [f.at(i, height(i) if callable(height) else height, inset) for i in range(n)][::-1]
    bottom = loft("bottom", [ring(i, z) for i, z in s.foot] + [ring(0, s.seam_low - 0.05), ring(0.25, s.seam_low)], "silver", True, True)

    levels = [(0.3, lambda i: s.seam_low - 0.1), (0.12, lambda i: s.seam_low + 0.1), (0.12, lambda i: f.seam(i) - 0.15), (0.35, f.seam)]
    if s.grip:
        levels[2:2] = [(0.12, z) for z, _ in reversed(s.grip[1]) if s.seam_low + 1 < z < s.seam - 0.5]
    if s.flare:
        kept = {z for _, z in levels if not callable(z)}
        levels[2:-2] = sorted([*levels[2:-2], *[(0.12, z) for z, _ in s.flare if s.seam_low + 0.2 < z < s.seam - 0.3 and z not in kept]], key=lambda level: level[1])
    if s.sections:
        levels[2:-2] = [(0.12, z) for z, _ in s.sections if s.seam_low + 0.2 < z < s.seam - 0.3]
    rings = [ring(*level) for level in levels]
    along = [0.0]
    for a, b in zip(rings[1], rings[1][1:] + rings[1][:1]):
        along.append(along[-1] + math.dist(a[:2], b[:2]))
    leather = loft("leather", rings, "leather", False, False, uv=lambda k, i: (along[i] / LEATHER, rings[k][i % n][2] / LEATHER))

    top = [(0.3, f.seam), (0.0, lambda i: f.seam(i) + 0.15)]
    top += [(0.0, lambda i, z=z: min(z, f.deck(f.x[i]) - s.bevel - 0.05)) for z, _ in s.sections if s.seam + 0.3 < z < min(h for _, h in s.deck) - s.bevel - 0.1]
    top += [(s.bevel * (1 - math.cos(a)), lambda i, a=a: f.deck(f.x[i]) - s.bevel * (1 - math.sin(a))) for a in np.linspace(0, math.pi / 2, 4)]
    rings = [ring(*level) for level in top]
    half = f.half
    walls = loft("top", rings, "silver", False, False)
    # The deck in strips from front to back, so that its step stays clean; the same below, which closes it for cutting.
    strips = [(i, i + 1, n - 2 - i, n - 1 - i) for i in range(half - 1)]
    lids = [mesh("deck", rings[-1], [q[::-1] if _down(rings[-1], q) else q for q in strips], "silver"),
            mesh("under", rings[0], [q if _down(rings[0], q) else q[::-1] for q in strips], "silver")]
    plate = weld(merge([walls, *lids]))
    finish(plate)
    return bottom, leather, plate, f


def _down(points, face):
    a, b, c = (Vector(points[i]) for i in face[:3])
    return (b - a).cross(c - a).z < 0


# --- Controls ------------------------------------------------------------------------------------

def button(at, way, b):
    """A round button in a ring, with its label on it."""
    out = [lathe("ring", [(b.ring, -1.5), (b.ring, 0.12), (b.ring - 0.25, 0.22), (b.radius + 0.22, 0.12), (b.radius + 0.12, -0.4)], b.ring_mat, at, way, 28),
           lathe("gap", [(b.radius + 0.3, -0.3), (b.radius - 0.2, -0.3)], "hollow", at, way, 24),
           lathe("button", [(b.radius, -0.4), (b.radius, b.height - 0.25), (b.radius - 0.3, b.height - 0.04), (b.radius * 0.5, b.height)],
                 b.mat, at, way, 28, cap_end=True)]
    lines = b.label.split("\n") if b.label else []
    for k, line in enumerate(lines):
        up = ((len(lines) - 1) / 2 - k) * b.label_size * 1.45
        flat = text(line, b.label_size, (0, 0, 0), mat=b.ink, stretch=b.stretch)
        flat.data.transform(Matrix.Translation((0, up, b.height + 0.03)))
        out.append(place(flat, at, way))
    return out


def window(at, way, w, h, r, frame=0.9, depth=0.6, glass=None, rim="silver"):
    """The rim of a window: a narrow raised frame whose slope leads inwards; [glass] is the material of its pane."""
    ring = lambda inset, z: [(x, y, z) for x, y in rounded_rect(w - 2 * inset, h - 2 * inset, max(r - inset, 0.1), 4)]
    out = [place(loft("rim", [ring(0, -0.02), ring(frame * 0.3, 0.13), ring(frame * 0.55, 0.13), ring(frame, -depth)], rim, False, False), at, way)]
    if glass:
        out.append(slab("pane", w - 2 * frame + 0.02, h - 2 * frame + 0.02, max(r - frame, 0.1), [(0, -depth - 0.2), (0, -depth)], glass, at, way))
    return out


def tunnel(at, way, w, h, r, steps, mat="black", back="window"):
    """What one sees in a deep window: a frame that narrows in [steps] of (inset, depth), and a pane at its end."""

    rings, before = [], 0.0
    for inset, z in steps:
        for level in (before, z):
            rings.append([(x, y, -level) for x, y in rounded_rect(w - 2 * inset, h - 2 * inset, max(r - inset, 0.1), 2)])
        before = z
    out = [place(loft("tunnel", rings, mat, False, False), at, way)]
    inset, z = steps[-1]
    out.append(slab("end", w - 2 * inset, h - 2 * inset, max(r - inset, 0.1), [(0, -z - 0.1), (0, -z)], back, at, way, 2))
    return out


def dial_marks(c, at, z):
    """The marks run from the rim towards the middle, and stand upright in front of the index."""
    out = []
    way = -1 if c.clockwise else 1
    angle = lambda steps: math.radians(c.index + way * steps * 360 / c.steps)
    for steps, body, mat in c.marks:
        a = angle(steps)
        flat = text(body, c.text_size, (0, 0, 0), mat=mat, align="RIGHT" if c.outward else "LEFT", stretch=c.text_stretch)
        flat.data.transform(Matrix.Translation((at[0] + c.text_radius * math.cos(a), at[1] + c.text_radius * math.sin(a), z))
                            @ Matrix.Rotation(a + (0 if c.outward else math.pi), 4, "Z"))
        out.append(flat)
    for steps in c.ticks:
        a = angle(steps)
        x, y = c.tick_size[0] / 2, c.tick_size[1] / 2
        tick = mesh("tick", [(-x, -y, 0), (x, -y, 0), (x, y, 0), (-x, y, 0)], [(0, 1, 2, 3)], "black")
        tick.data.transform(Matrix.Translation((at[0] + c.tick_radius * math.cos(a), at[1] + c.tick_radius * math.sin(a), z)) @ Matrix.Rotation(a, 4, "Z"))
        out.append(tick)
    return out


def dial(c):
    """Neck, flare, milled band and engraved top of a dial. Its own node, as the app turns it."""
    at = (c.x, -c.d, c.z)
    (neck, up), (r, low, high), (face, top) = c.neck, c.grip, c.face
    out = [lathe("neck", [(neck, -0.5), (neck, up), (r - 0.35, low - 0.25), (r, low)], "silver_bright", at, segments=72),
           knurled("grip", r, low, high, at, segments=72, pitch=c.pitch),
           lathe("top", [(r, high), (face, top - 0.06), (face - 0.12, top), (0.05, top)], "silver", at, segments=72)]
    if c.line_radius:
        out.append(lathe("line", [(c.line_radius + 0.07, top + 0.015), (c.line_radius - 0.07, top + 0.015)], "black", at, segments=72))
    if c.lock:
        r, up = c.lock
        out += [lathe("lock_gap", [(r + 0.55, top + 0.015), (r - 0.1, top + 0.015)], "hollow", at, segments=40),
                lathe("lock", [(r, top - 0.1), (r, top + up - 0.3), (r - 0.3, top + up), (0.05, top + up)], "silver", at, segments=40)]
    return out + dial_marks(c, at, c.z + top + 0.02)


def iso_window(c, middle, spread, inner, outer, root):
    """The window in the dial for the shutter speed, a sector. What it shows is drawn by the app on the node "iso_window",
    128:60, to be read like the marks. [middle] and [spread]: degrees from the index, the way the marks are not."""
    top = c.z + c.face[1] + 0.02
    way = 1 if c.clockwise else -1
    at = lambda r, a, z=0.0: (c.x + r * math.cos(math.radians(c.index + way * a)), -c.d + r * math.sin(math.radians(c.index + way * a)), top + z)
    arc = [at(outer, a) for a in np.linspace(middle - spread / 2, middle + spread / 2, 9)]
    back = [at(inner, a) for a in (middle + spread / 2, middle, middle - spread / 2)]
    points = arc + back
    order = tuple(range(len(points)))
    dark = mesh("window", points, [order if not _down(points, (0, 4, 9)) else order[::-1]], "hollow")
    wide = (outer - inner) * 0.92
    high = wide * 60 / 128
    a = math.radians(c.index + way * middle)
    pane = mesh("pane", [(-wide / 2, -high / 2, 0.01), (wide / 2, -high / 2, 0.01), (wide / 2, high / 2, 0.01), (-wide / 2, high / 2, 0.01)],
                [(0, 1, 2, 3)], "iso", [(0, 0), (1, 0), (1, 1), (0, 1)])
    middle_point = at((inner + outer) / 2, middle)
    pane.data.transform(Matrix.Translation(middle_point) @ Matrix.Rotation(a + math.pi, 4, "Z"))
    return [dark], lambda dial_node: node("iso_window", [pane], middle_point, dial_node)


def command_dial(at, way, r, thick, slot, rim="silver_bright", pitch=None):
    """A dial that looks out of a slot, already cut. [slot]: width and height. The dial's axis is the slot's height.
    With a [pitch] it has teeth that far apart instead of a grip milled both ways."""
    if pitch:
        return [toothed("dial", r, -thick / 2, thick / 2, Vector(at), facing(way) @ Matrix.Rotation(math.radians(-90), 4, "X"), pitch, 0.45 * pitch)]
    axis = facing(way) @ Matrix.Rotation(math.radians(-90), 4, "X")
    where = Vector(at)
    return [knurled("dial", r, -thick / 2, thick / 2, where, axis, 48),
            lathe("dial_ends", [(r - 1.2, thick / 2), (r, thick / 2)][::-1], "silver", where, axis, 48),
            lathe("dial_ends", [(r - 1.2, -thick / 2), (r, -thick / 2)], "silver", where, axis, 48)]


def lug(at, r, hole, thick):
    """An eyelet for the strap. Its hole looks to the front."""
    t = thick / 2
    return lathe("lug", [(hole, -t + 0.4), (hole + 0.35, -t), (r - 0.7, -t), (r, -t + 0.8), (r, t - 0.8), (r - 0.7, t), (hole + 0.35, t), (hole, t - 0.4), (hole, -t + 0.4)],
                 "silver_bright", at, "front", 32)


# --- The lens ------------------------------------------------------------------------------------

def ring_stack(at, parts, segments=112):
    out = []
    for p in parts:
        if p[0] == "knurl":
            out.append(knurled("grip", p[1], p[2], p[3], at, "front", segments))
        elif p[0] == "ribs":
            out.append(ribbed("grip", p[1], p[2], p[3], at, "front", segments, p[4], p[5]))
        else:
            out.append(lathe("ring", p[1], p[0], at, "front", segments))
    return out


def arc_text(body, r, d, size, middle, inwards, length, at, mat="ink_white", stretch=0.82):
    """Lettering on a circle around the lens. [middle]: degrees from +x. [inwards]: its feet towards the middle, as at
    the top; otherwise away from it, as at the bottom. [length]: of the whole along the circle."""
    flat = text(body, size, (0, 0, 0), mat=mat, length=length, stretch=stretch, bold=0.02)
    m = math.radians(middle)
    if inwards:
        change = lambda x, y: ((r + y) * math.cos(m - x / r), (r + y) * math.sin(m - x / r), d)
    else:
        change = lambda x, y: ((r - y) * math.cos(m + x / r), (r - y) * math.sin(m + x / r), d)
    return bend(flat, change, at, "front")


def on_barrel(body, size, r, d, angle, at, mat="black", stretch=0.8):
    """Text bent around the lens, to be read from above and behind the camera."""
    m = math.radians(angle)
    return bend(text(body, size, (0, 0, 0), mat=mat, stretch=stretch),
                lambda x, y: (r * math.cos(m + x / r), r * math.sin(m + x / r), d + y), at, "front")


def dome(name, r, base, bulge, mat, at, segments=48, steps=6):
    """The curved face of a lens element."""
    radius = (r * r + bulge * bulge) / (2 * bulge)
    top = math.asin(r / radius)
    profile = [(radius * math.sin(top * (1 - s / steps)), base - (radius - bulge) + radius * math.cos(top * (1 - s / steps)))
               for s in range(steps)]
    profile.append((0.05, base + bulge))
    return lathe(name, profile, mat, at, "front", segments)


def elements(r, d, bulge, at):
    """What one sees of the glass in a lens from the front: the rim of a large element, the ring that holds the next one,
    and that one, small and round, with a hollow one in its middle. Returns the glass, and the ring for the barrel.
    [r], [d], [bulge] are those of the large one, whose last tenth the bezel hides; the rest is as in the X100V in proportion."""
    ball = lambda r, bulge: (r * r + bulge * bulge) / (2 * bulge)
    up = lambda x, r, bulge: bulge - ball(r, bulge) + math.sqrt(ball(r, bulge) ** 2 - x * x)
    wide, small, last = 0.74 * r, 0.54 * r, 0.27 * r
    edge = d + up(wide, r, bulge)
    low = edge - 0.3 * bulge
    rim = lathe("glass", [(x, d + up(x, r, bulge)) for x in np.linspace(r, wide, 5)], "lens_glass_edge", at, "front", 56)
    ring = lathe("ring", [(wide + 0.02, edge + 0.02), (wide - 0.25, edge + 0.05), (wide - 0.4, low), (0.65 * r, low - 0.05), (0.63 * r, low - 0.25),
                          (small + 0.35, low - 0.45), (small + 0.2, low - 0.2), (small, low - 0.25), (small, low - 0.8)], "black_metal", at, "front", 56)
    # Round towards the viewer it shows the light above, and hollow in the middle the one below.
    inner, height = small + 0.02, 0.75 * bulge
    deep = low - 0.75 + up(last, inner, height)
    shown = [lathe("glass", [(x, low - 0.75 + up(x, inner, height)) for x in np.linspace(inner, last, 6)], "lens_glass", at, "front", 56),
             lathe("glass", [(x, deep - 0.35 * bulge * (1 - (x / last) ** 2)) for x in (*np.linspace(last, 0, 6, endpoint=False), 0.05)], "lens_glass_inner", at, "front", 56)]
    return merge([rim, *shown]), ring


def leaf(k, lens, at, parent):
    """One leaf of the shutter. Its curved edges follow those of its neighbours, and as it lies a little
    askew its leading edge covers the next one."""
    share = 360 / LEAVES
    across, along = 6, 8
    verts, faces = [(0, 0, lens.leaf_d)], []
    for i in range(1, along + 1):
        r = lens.leaf_reach * i / along
        for j in range(across + 1):
            a = share * 1.18 * j / across
            askew = 0.11 * r * math.sin(math.radians(a - share / 2))
            a = math.radians(a + 40 * i / along)
            verts.append((r * math.cos(a), r * math.sin(a), lens.leaf_d + askew))
    at_ring = lambda i, j: 1 + (i - 1) * (across + 1) + j
    for j in range(across):
        faces.append((0, at_ring(1, j), at_ring(1, j + 1)))
        for i in range(1, along):
            faces.append((at_ring(i, j), at_ring(i + 1, j), at_ring(i + 1, j + 1), at_ring(i, j + 1)))
    turn = Matrix.Rotation(math.radians(k * share), 4, "Z")
    obj = mesh("leaf", verts, faces, "leaf")
    obj.data.transform(turn)
    pivot = turn @ Vector((0, -lens.leaf_pivot, lens.leaf_d))
    return node(f"iris_{k}", [place(obj, at, "front")], tuple(Vector(at) + TURN["front"] @ pivot), parent)


def lens_node(c, root, extra, hoods):
    """The node "lens" and all that follows it. [extra]: what else belongs to the barrel. [hoods]: functions by name."""
    l = c.lens
    at = (l.x, 0.0, l.z)
    empty = bpy.data.objects.new("lens", None)
    bpy.context.collection.objects.link(empty)
    empty.location = at
    empty.parent = root
    barrel = ring_stack(at, l.outside) + ring_stack(at, l.inside, 80) + extra(at)
    for body, r, d, size, middle, inwards, length, *ink in l.lettering:
        barrel.append(arc_text(body, r, d, size, middle, inwards, length, at, *ink))
    glass, ring = elements(*l.glass, at)
    node("lens_barrel", [*barrel, ring], at, empty)
    node("lens_glass", [glass], at, empty)
    r, d, bulge = l.front_glass
    node("lens_front", [dome("front", r, d, bulge, "lens_front", at)], at, empty)
    for k in range(LEAVES):
        leaf(k, l, at, empty)
    for name, make in hoods:
        node(name, make(at), at, empty)


# --- The screen ----------------------------------------------------------------------------------

def screen_node(root, x, z, w, h, d, thick, glass, picture, edge=(0.25, 0.25), corner=1.0, without=None):
    """The monitor as one node. Its picture is 3:2 and mapped from edge to edge, for the app to put a photo on it.
    [glass]: x, z, width and height of the pane, and [picture] the same of what lights up on it. [edge]: how wide and how
    high the slope round it is. [without]: a solid that is taken off the monitor."""
    at = (x, -d - thick, z)
    parts = [slab("monitor", w, h, corner, [(0, 0), (0, thick - edge[1]), (edge[0], thick)], "black", at, "back")]
    if without:
        cut(parts[0], without)
    gx, gz, gw, gh = glass
    parts.append(slab("glass", gw, gh, 0.9, [(0, thick - 0.1), (0, thick + 0.04), (0.08, thick + 0.08)], "window", (gx, at[1], gz), "back"))
    px, pz, pw, ph = picture
    up = thick + 0.1
    pane = mesh("pane", [(-pw / 2, -ph / 2, up), (pw / 2, -ph / 2, up), (pw / 2, ph / 2, up), (-pw / 2, ph / 2, up)],
                [(0, 1, 2, 3)], "screen", [(0, 0), (1, 0), (1, 1), (0, 1)])
    parts.append(place(pane, (px, at[1], pz), "back"))
    return node("rear_screen", parts, at, root)


def lamp_node(name, at, way, r, root):
    """An LED that the app lights."""
    return node(name, [lathe("lamp", [(r, -0.6), (r, 0.1), (r * 0.75, 0.4), (0.05, 0.55)], "lamp", at, way, 20)], tuple(at), root)
