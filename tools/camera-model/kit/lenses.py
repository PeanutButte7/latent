"""Lenses that come off, for any body that takes them. Depths are from the flange, where the lens meets the body."""

import math

import numpy as np

from .ilc import groove
from .parts import on_barrel
from .shapes import bend, lathe, loft, merge, mesh, place, text, weld
from .spec import Lens


def pad(name, levels, spread, mat, at, steps=14):
    """A raised patch on a barrel. [levels]: radius, from and to which depth, and how much less to each side in degrees; [spread]: degrees from +x."""
    rings = []
    for r, low, high, less in levels:
        angles = np.radians(np.linspace(spread[0] + less, spread[1] - less, steps + 1))
        rings.append([(r * math.cos(a), r * math.sin(a), low) for a in angles] + [(r * math.cos(a), r * math.sin(a), high) for a in angles[::-1]])
    wall = loft(name, [ring[::-1] for ring in rings][::-1], mat, False, False)
    n = len(rings[-1])
    lid = mesh("lid", rings[-1], [(i, i + 1, n - 2 - i, n - 1 - i)[::-1] for i in range(steps)], mat)
    for o in (wall, lid):  # outwards, whichever way the ring ran
        middle = math.radians(sum(spread) / 2)
        face = max(o.data.polygons, key=lambda f: abs(f.normal.x * math.cos(middle) + f.normal.y * math.sin(middle))) if o is lid else None
        if face and face.normal.x * math.cos(middle) + face.normal.y * math.sin(middle) < 0:
            o.data.flip_normals()
    return place(weld(merge([wall, lid])), at, "front")


# XF18-55mm F2.8-4 R LM OIS, at 18 mm.
# [A] Published: 65.0 x 70.4 mm, 58 mm filter (fujifilm-x.com, Specifications).
# [B] Its outline from Fujifilm's square-on photographs of the X-T5 with it, from above and from the side, corrected for the distance. The published
#     diameter is not that of the rings, which are 64 mm, but reaches from them over the panel with the switches.
# [C] What is inside the front ring from a front view at Photography Blog and Fujifilm's angled photographs of the X-T5: radii to 0.5 mm, depths by eye.
XF18_55_OUTSIDE = [
    ("silver_bright", [(27.21, -1.0), (27.21, 0.35)]),
    ("black", [(27.21, 0.35), (28.49, 0.4), (28.68, 0.75), (31.15, 7.0), (31.30, 7.4), (31.30, 16.2), (31.15, 16.4)]),
    ("hollow", [(31.15, 16.4), (30.75, 16.4), (30.75, 16.65)]),
    ("black", [(30.75, 16.65), (31.49, 16.7), (31.74, 16.95)]),
    ("ribs", 31.74, 16.95, 23.3, 1.75, "ribs_black"),
    ("black", [(31.74, 23.3), (31.49, 23.55), (30.75, 23.55)]),
    ("hollow", [(30.75, 23.55), (30.75, 23.75)]),
    ("black", [(30.75, 23.75), (31.25, 23.8), (31.30, 23.95), (31.30, 25.9), (31.15, 26.0)]),
    ("hollow", [(31.15, 26.0), (30.85, 26.0), (30.85, 26.25)]),
    ("black", [(30.85, 26.25), (31.25, 26.3), (31.30, 30.2), (31.94, 32.2)]),
    ("ribs", 31.96, 32.2, 47.9, 0.76, "ribs_black"),
    ("black", [(31.96, 47.9), (31.74, 48.25), (31.30, 48.35), (31.25, 48.85)]),
    ("silver_bright", [(31.25, 48.85), (31.49, 48.95), (31.49, 49.5), (31.25, 49.6)]),
    ("black", [(31.25, 49.6), (31.30, 49.95), (31.74, 50.05), (31.96, 50.3)]),
    ("ribs", 31.96, 50.3, 57.3, 0.76, "ribs_black"),
    ("black", [(31.96, 57.3), (30.06, 59.5), (29.77, 59.75), (27.21, 59.8)]),
    ("hollow", [(27.21, 59.8), (27.21, 60.5)]),
    ("black", [(27.21, 60.5), (27.90, 60.6), (30.90, 63.4), (31.00, 63.7), (31.00, 67.0), (30.16, 67.1), (30.06, 68.6), (30.21, 68.7), (30.11, 70.1), (29.82, 70.4), (28.98, 70.4), (28.73, 70.2)]),
]
XF18_55_INSIDE = [
    ("black", [(28.73, 70.2), (28.7, 69.2), (28.45, 69.1), (28.6, 68.8), (28.35, 68.6), (28.5, 68.3), (28.25, 68.1), (28.2, 67.6)]),
    ("black", [(28.2, 67.6), (24.0, 66.9), (23.95, 66.4), (23.1, 66.35), (23.05, 65.8), (22.2, 65.7), (22.15, 65.1), (21.4, 65.0), (21.35, 64.4), (20.7, 64.3)]),
    ("black_metal", [(20.7, 64.3), (20.5, 64.5), (20.2, 64.4), (20.0, 63.6)]),
    ("black", [(20.0, 63.6), (19.2, 62.0), (18.6, 61.9), (18.4, 60.6), (17.8, 60.5), (17.6, 59.2), (17.0, 59.1), (16.8, 57.8), (16.2, 57.7)]),
    ("black_metal", [(16.2, 57.7), (15.8, 57.9), (15.5, 57.7), (15.3, 56.5)]),
    ("hollow", [(18.5, 52.0), (0.05, 51.9)]),
]


def xf18_55(x, z, flange):
    """The [Lens] on the axis (x, z) of a body whose flange is at d = [flange], and what makes the marks and switches on its barrel."""
    move = lambda parts: [(p[0], [(r, d + flange) for r, d in p[1]]) if len(p) == 2 else ("ribs", p[1], p[2] + flange, p[3] + flange, *p[4:]) for p in parts]
    far = flange
    lens = Lens(
        x=x, z=z, outside=move(XF18_55_OUTSIDE), inside=move(XF18_55_INSIDE),
        leaf_reach=16.6, leaf_pivot=30.0, leaf_d=55.75 + far,
        glass=(17.0, 50.6 + far, 3.2), front_glass=(20.2, 63.6 + far, 2.6),
        # The upper line starts with the lens maker's name on the lens; it is left out, and the rest moved to the middle.
        lettering=[("ASPHERICAL LENS", 26.4, 67.6 + far, 1.75, 90, True, 43.0),
                   ("SUPER EBC", 26.4, 67.6 + far, 1.75, 323.6, True, 14.2), ("XF", 26.4, 67.6 + far, 1.75, 300.2, True, 3.0, "ink_red"),
                   ("18-55mm", 26.4, 67.6 + far, 1.75, 280.5, True, 10.7), ("1:2.8-4", 26.4, 67.6 + far, 1.75, 254.8, True, 8.5),
                   ("R LM OIS \u00d858", 26.4, 67.6 + far, 1.75, 220.9, True, 18.3)],
    )

    def barrel(at):
        mark = lambda body, size, r, d, angle, mat="ink_white", stretch=0.85: on_barrel(body, size, r + 0.03, d + far, angle, at, mat, stretch)

        def bar(w, h, r, d, angle, mat="ink_white"):  # [w] round the lens, [h] along it
            half = math.degrees(w / 2 / r)
            return pad("mark", [(r - 0.1, d + far - h / 2, d + far + h / 2, 0), (r + 0.04, d + far - h / 2, d + far + h / 2, 0)], (angle - half, angle + half), mat, at, 2)
        p = [mark(focal, 2.4, 31.3, 27.7, angle) for focal, angle in (("18", 90), ("23", 77), ("35", 54.5), ("55", 30))]
        p += [bar(0.5, 1.8, 31.3, 24.9, 90), bar(0.5, 1.6, 30.12, 69.4, 90), bar(1.9, 1.0, 28.75, 0.95, 90, "ink_red")]
        r = lambda d: 28.75 + (d - 0.75) * 0.393  # the cone next to the mount
        p += [bend(text("18-55", 2.5, (0, 0, 0), mat="ink_white", stretch=0.95), lambda x, y: ((r(3.9 + y) + 0.05) * math.sin(-x / r(3.9)), (r(3.9 + y) + 0.05) * math.cos(x / r(3.9)), 3.9 + y + far), at, "front")]
        # The panel with the switches, from the badge down past the one for the stabiliser: angles and depths [B] from the side.
        p.append(pad("panel", [(29.5, 2.4 + far, 14.3 + far, 0), (32.2, 2.7 + far, 14.0 + far, 0.4), (32.45, 3.3 + far, 13.4 + far, 1.3)], (-17.5, 67), "black", at, 24))
        p.append(pad("badge", [(32.3, 5.4 + far, 12.2 + far, 0), (32.55, 5.5 + far, 12.1 + far, 0.4)], (46.5, 62), "black", at, 6))
        p += [mark("XF", 3.2, 32.55, 10.2, 54.2, stretch=0.8), mark("ZOOM", 1.75, 32.55, 6.85, 54.2, stretch=0.8), bar(6.0, 0.2, 32.52, 8.1, 54.2)]
        # Of each switch: its slot, the knob, the mark on it and the middle of its two ribs, in degrees.
        for slot, knob, line, ribs in (((20.5, 40.0), (25.3, 39.5), 33.3, 30.0), ((-9.7, 10.3), (-6.0, 9.6), 5.2, -1.5)):
            p.append(pad("slot", [(32.4, 5.2 + far, 10.0 + far, 0), (32.5, 5.2 + far, 10.0 + far, 0)], slot, "hollow", at, 6))
            p.append(pad("knob", [(32.4, 5.4 + far, 9.8 + far, 0), (32.9, 5.5 + far, 9.7 + far, 0.3), (33.1, 5.8 + far, 9.4 + far, 0.9)], knob, "black_metal", at, 6))
            p.append(bar(0.55, 2.1, 33.12, 8.6, line))
            p += [pad("rib", [(33.0, 5.7 + far, 9.5 + far, 0), (33.4, 5.9 + far, 9.3 + far, 0.2)], (ribs + k - 0.4, ribs + k + 0.4), "black_metal", at, 1) for k in (-0.8, 0.8)]
        p += [mark("A", 2.1, 32.45, 11.5, 36.3, "ink_red"), mark("O", 2.3, 32.45, 11.5, 24.8), bar(0.8, 1.15, 32.45, 10.9, 32.5), bar(0.8, 1.15, 32.45, 10.9, 29.0)]
        p += [mark("ON", 1.5, 32.45, 11.4, 10.5), mark("OIS", 1.5, 32.45, 12.7, 3.6), mark("OFF", 1.5, 32.45, 11.4, -5.0), bar(0.7, 0.9, 32.45, 10.8, 5.4), bar(0.7, 0.9, 32.45, 10.8, 1.9)]
        return p
    return lens, barrel


# XC15-45mm F3.5-5.6 OIS PZ, drawn in as it is when the camera is off, in black or in silver.
# [A] Published: 62.6 x 44.2 mm drawn in, 52 mm filter (fujifilm-x.com, Specifications).
# [B] Its outline from a square-on picture of the X-T30 II with it, from the side: the widest part and the length are the published ones.
# [C] What is inside the front ring from Fujifilm's square-on front view of the X-T30 with it: radii to 0.3 mm, depths by eye.
XC15_45_OUTSIDE = [
    ("black", [(27.4, 0.0), (28.45, 0.05), (28.67, 0.4), (29.9, 7.0), (30.47, 8.05), (30.47, 14.3), (30.63, 15.8), (30.97, 17.1), (30.97, 18.6), (30.8, 18.75)]),
    ("hollow", [(30.8, 18.75), (30.35, 18.8), (30.35, 19.05)]),
    ("black", [(30.35, 19.05), (30.9, 19.15), (30.94, 19.45), (31.28, 19.75)]),
    ("ribs", 31.28, 19.75, 30.6, 0.93, "ribs_black"),
    ("black", [(31.28, 30.6), (30.94, 30.95), (30.94, 32.1), (30.8, 32.25)]),
    ("hollow", [(30.8, 32.25), (30.35, 32.3), (30.35, 32.5)]),
    ("black", [(30.35, 32.5), (30.9, 32.55), (30.94, 32.8), (31.28, 33.15)]),
    ("ribs", 31.28, 33.15, 39.5, 0.93, "ribs_black"),
    ("black", [(31.28, 39.5), (31.1, 39.75), (28.94, 41.0), (28.2, 41.1)]),
    ("hollow", [(28.2, 41.1), (27.9, 41.1), (27.9, 41.3)]),
]
XC15_45_INSIDE = [
    ("black", [(27.9, 41.2), (27.97, 41.35), (27.97, 42.4), (27.05, 44.05), (26.8, 44.2), (26.1, 44.2), (25.85, 44.0)]),
    ("black", [(25.85, 44.0), (25.8, 43.4), (25.6, 43.3), (25.7, 43.0), (25.5, 42.8), (25.55, 42.4), (25.3, 42.2), (25.2, 41.5)]),
    ("black", [(25.2, 41.5), (24.2, 41.3), (23.6, 41.2), (23.4, 40.7), (16.6, 40.5)]),
    ("black", [(16.6, 40.5), (16.4, 40.2), (16.0, 40.2), (15.9, 39.6), (15.5, 39.6), (15.4, 39.0), (15.05, 39.0), (14.95, 38.4), (14.6, 38.4), (14.5, 37.8), (14.2, 37.8)]),
    ("black_metal", [(14.2, 37.8), (14.0, 37.8), (13.85, 37.3), (13.8, 36.2)]),
    ("hollow", [(27.9, 37.0), (27.9, 31.0), (0.05, 30.9)]),  # out to the wall, so that nothing shows past the open leaves
]


def xc15_45(x, z, flange, silver=False):
    """The [Lens] on the axis (x, z) of a body whose flange is at d = [flange], and what makes the marks on its barrel."""
    dress = {"black": "silver", "ribs_black": "ribs"} if silver else {}
    move = lambda parts, mats: [(mats.get(p[0], p[0]), [(r, d + flange) for r, d in p[1]]) if len(p) == 2
                                else ("ribs", p[1], p[2] + flange, p[3] + flange, p[4], mats.get(p[5], p[5])) for p in parts]
    ring = 40.72 + flange
    lens = Lens(
        x=x, z=z, outside=move(XC15_45_OUTSIDE, dress), inside=move(XC15_45_INSIDE, {}),
        leaf_reach=14.8, leaf_pivot=26.7, leaf_d=35.3 + flange,
        glass=(15.2, 30.6 + flange, 2.9), front_glass=(14.0, 36.3 + flange, 1.5),
        # The upper line starts with the lens maker's name on the lens; it is left out, and the rest moved to the middle.
        lettering=[("ASPHERICAL LENS", 20.6, ring, 1.75, 90, True, 28.6),
                   ("SUPER EBC", 20.6, ring, 1.75, 334.4, True, 12.6), ("XC", 20.6, ring, 1.75, 306.6, True, 3.1),
                   ("15-45mm", 20.6, ring, 1.75, 281.0, True, 10.8), ("1:3.5-5.6", 20.6, ring, 1.75, 246.2, True, 9.7),
                   ("OIS PZ \u00d852", 20.6, ring, 1.75, 204.6, True, 14.5)],
    )

    def barrel(at):
        r = lambda d: 28.67 + (d - 0.4) * 0.186  # the cone next to the mount
        focal = bend(text("15-45", 2.35, (0, 0, 0), mat="black" if silver else "ink_white", width=8.4),
                     lambda x, y: ((r(3.55 + y) + 0.04) * math.sin(-x / r(3.55)), (r(3.55 + y) + 0.04) * math.cos(x / r(3.55)), 3.55 + y + flange), at, "front")
        half = math.degrees(1.0 / 28.7)
        return [focal, pad("mark", [(28.6, 0.05 + flange, 1.4 + flange, 0), (28.92, 0.05 + flange, 1.4 + flange, 0)], (90 - half, 90 + half), "ink_red", at, 3)]
    return lens, barrel


# XF27mm F2.8 R WR.
# [A] Published: 62.0 x 23.0 mm from the flange, 39 mm filter (fujifilm-x.com, Specifications).
# [B] Its outline and what is written on it from Fujifilm's square-on pictures of the X-E4 with it, from the front, above and the side, corrected for
#     the distance. They came out at 61.9 mm across. In all of them the inner barrel, which moves to focus, is out by 6.2 mm: only drawn in is the
#     lens as short as published.
# [C] What is inside the front ring from the same front view: radii to 0.3 mm, depths by eye.
XF27_OUTSIDE = [
    ("black", [(27.3, -0.8), (27.8, -0.78), (27.8, 0.6)]),
    ("black", [(27.8, 0.6), (28.9, 0.62), (29.05, 0.75), (30.25, 2.7), (30.35, 3.0), (30.35, 7.1), (30.2, 7.25)]),
    ("hollow", [(30.2, 7.25), (29.8, 7.25), (29.8, 7.5)]),
    ("black", [(29.8, 7.5), (30.4, 7.52), (30.55, 7.7), (30.55, 14.7), (30.45, 14.85), (30.1, 15.4), (30.0, 16.0), (29.85, 16.1)]),
    ("hollow", [(29.85, 16.1), (29.2, 16.1), (29.2, 16.35)]),
    ("black", [(29.2, 16.35), (29.45, 16.4), (29.6, 16.6)]),
    ("ribs", 29.6, 16.6, 20.5, 0.8, "ribs_black"),
    ("black", [(29.6, 20.5), (28.2, 21.9), (26.3, 22.4), (25.5, 22.42), (21.35, 22.42), (21.2, 22.3)]),
    ("hollow", [(21.2, 22.3), (21.2, 14.0), (20.0, 14.0)]),
]
XF27_OUT = 6.2  # how far the inner barrel is out in these pictures
XF27_INNER = [
    ("black", [(20.3, 14.0), (20.3, 23.1), (20.6, 23.2), (20.75, 23.4)]),
    ("ribs", 20.75, 23.4, 26.4, 0.8, "ribs_black"),
    ("black", [(20.75, 26.4), (20.1, 26.75), (18.9, 26.8), (16.6, 29.1), (16.35, 29.2), (16.0, 29.1)]),
]
XF27_INSIDE = [
    ("black", [(16.0, 29.1), (15.0, 28.7), (14.95, 28.2), (14.6, 28.2), (14.5, 27.75), (14.15, 27.75), (14.05, 27.3), (13.7, 27.3), (13.6, 26.85), (13.25, 26.85), (13.15, 26.4), (12.6, 26.4)]),
    ("black", [(12.6, 26.4), (12.5, 26.0), (8.35, 24.5)]),
    ("black_metal", [(8.35, 24.5), (8.15, 24.62), (7.95, 24.5), (7.9, 24.1)]),
    ("hollow", [(20.2, 24.0), (20.2, 19.6), (0.05, 19.5)]),  # out to the wall, so that nothing shows past the open leaves
]


def teeth(r, low, high, spread, at, pitch=1.45, deep=0.45, mat="black"):
    """Coarse ribs on a part of a barrel, [spread] degrees from +x, that one sees against the light; from 0 to 360 they go all round. [r]: of their tops."""
    a, b = (math.radians(v) for v in spread)
    count = max(1, round((b - a) * r / pitch))
    line = [(r - deep if k in (0, 3) else r, a + (b - a) * (i + share) / count) for i in range(count) for k, share in enumerate((0.0, 0.2, 0.68, 0.88))]
    rings = [[((q - less) * math.cos(t), (q - less) * math.sin(t), d) for q, t in line] for less, d in ((deep, low), (0, low + 0.3), (0, high - 0.3), (deep, high))]
    return place(loft("teeth", rings, mat, False, False, b - a > 6.283), at, "front")


def xf27(x, z, flange, out=XF27_OUT):
    """The [Lens] on the axis (x, z) of a body whose flange is at d = [flange], and what makes the marks and the lock on its barrel.
    [out]: how far the inner barrel is out, from 0 to 6.2 mm."""
    far, front = flange, flange + out - XF27_OUT
    move = lambda parts, by: [(p[0], [(r, d + by) for r, d in p[1]]) if len(p) == 2 else ("ribs", p[1], p[2] + by, p[3] + by, *p[4:]) for p in parts]
    ring = 22.45 + far
    lens = Lens(
        x=x, z=z, outside=move(XF27_OUTSIDE, far) + move(XF27_INNER, front), inside=move(XF27_INSIDE, front),
        leaf_reach=8.45, leaf_pivot=15.25, leaf_d=23.3 + front,
        glass=(8.6, 20.4 + front, 1.9), front_glass=(7.95, 24.2 + front, 0.8),
        # The upper line starts with the lens maker's name on the lens; it is left out, and the rest moved to the middle.
        lettering=[("ASPHERICAL LENS", 23.6, ring, 1.8, 90, True, 33.0),
                   ("SUPER EBC", 23.6, ring, 1.8, 319, True, 15.3), ("XF", 23.6, ring, 1.8, 293, True, 3.0, "ink_red"),
                   ("27mm", 23.6, ring, 1.8, 273.7, True, 7.2), ("1:2.8", 23.6, ring, 1.8, 250.5, True, 5.6), ("R", 23.6, ring, 1.8, 236, True, None),
                   ("WR", 23.6, ring, 1.8, 222.5, True, 3.5), ("\u00d839", 23.6, ring, 1.8, 206.3, True, 5.4)],
    )

    def barrel(at):
        def patch(wide, low, high, r_low, r_high, angle, mat):  # flat on the barrel, also where that is a cone
            sheet = mesh("mark", [(wide * (k / 3 - 0.5), d, 0) for d in (0, 1) for k in range(4)], [(k, k + 1, k + 5, k + 4) for k in range(3)], mat)
            m, r = math.radians(angle), lambda y: r_low + (r_high - r_low) * y + 0.03
            return bend(sheet, lambda x, y: (r(y) * math.cos(m - x / r_low), r(y) * math.sin(m - x / r_low), low + (high - low) * y + far), at, "front")
        p = [on_barrel(stop, 2.0, 30.58, 10.0 + far, angle, at, "ink_red" if stop == "A" else "ink_white", 0.9)
             for stop, angle in (("A", 41.3), ("16", 53.5), ("11", 65.7), ("8", 78.3), ("5.6", 90), ("4", 102), ("2.8", 114))]
        p += [patch(0.5, 4.4, 7.0, 30.35, 30.35, 90, "ink_white"), patch(2.1, 0.8, 2.1, 29.08, 29.88, 90, "ink_red")]
        p += [teeth(31.0, 7.6 + far, 14.75 + far, spread, at) for spread in ((3, 28), (129, 338))]
        # What locks the ring at A.
        p.append(pad("lock_seat", [(30.4, 7.7 + far, 14.7 + far, 0), (30.95, 7.9 + far, 14.5 + far, 0.8)], (-21.5, 3), "black", at, 6))
        p.append(pad("lock", [(30.8, 8.6 + far, 13.0 + far, 0), (31.75, 8.7 + far, 12.9 + far, 0.2), (32.0, 9.0 + far, 12.6 + far, 0.8)], (-14.0, -3.6), "black_metal", at, 6))
        p.append(patch(2.2, 10.3, 11.3, 32.02, 32.02, -8.8, "ink_red"))
        return p
    return lens, barrel


# GF80mm F1.7 R WR.
# [A] Published: 94.7 x 99.2 mm, 77 mm filter (fujifilm-x.com, Specifications).
# [B] Its outline and what is written on it from Fujifilm's square-on pictures of the GFX100S with it, from the front, above and the side, corrected
#     for the distance. They came out at 94.0 x 98.9 mm.
# [C] What is inside the front ring from the same front view: radii to 0.4 mm, depths by eye.
GF80_OUTSIDE = [
    ("black", [(40.4, -1.0), (40.7, 0.35), (40.9, 0.6), (42.9, 6.9), (42.9, 18.7), (42.8, 18.9)]),
    ("hollow", [(42.8, 18.9), (42.2, 18.95), (42.2, 19.25)]),
    ("black", [(42.2, 19.25), (42.85, 19.35), (43.5, 20.1)]),
    ("ribs", 43.5, 20.1, 29.9, 1.75, "ribs_black"),
    ("black", [(43.5, 29.9), (42.95, 30.4), (42.9, 34.55)]),
    ("hollow", [(42.9, 34.55), (42.5, 34.6), (42.5, 34.85)]),
    ("black", [(42.5, 34.85), (42.9, 34.9), (42.9, 38.1), (43.9, 38.15), (44.2, 38.4), (45.85, 43.1), (45.85, 44.15), (45.75, 44.3)]),
    ("hollow", [(45.75, 44.3), (45.4, 44.3), (45.4, 44.55)]),
    ("black", [(45.4, 44.55), (46.0, 44.6), (46.04, 44.75), (46.04, 46.8), (46.3, 47.2), (46.3, 80.4), (44.6, 82.8), (43.9, 83.3), (41.4, 83.9)]),
    ("hollow", [(41.4, 83.9), (40.2, 84.0), (40.2, 84.6)]),
    ("black", [(40.2, 84.6), (41.5, 85.35), (41.8, 85.8), (41.8, 92.2), (41.6, 92.5)]),
    ("hollow", [(41.6, 92.5), (40.4, 92.9), (40.4, 93.6)]),
    ("black", [(40.4, 93.6), (41.6, 93.7), (41.8, 93.9), (41.8, 95.0), (41.6, 95.2), (40.3, 95.6), (40.28, 98.0), (39.85, 98.65), (39.5, 98.85), (39.0, 98.9)]),
]
GF80_INSIDE = [
    ("black", [(39.0, 98.9), (38.6, 98.6), (38.6, 98.2), (38.3, 98.0), (38.6, 97.7), (38.3, 97.4), (38.6, 97.1), (38.3, 96.8), (38.6, 96.5), (38.3, 96.2), (38.5, 95.9), (38.3, 94.5)]),
    ("black", [(38.3, 94.5), (37.4, 94.2), (37.2, 93.9), (32.6, 90.1)]),
    ("black", [(32.6, 90.1), (32.4, 90.1), (32.1, 89.4), (31.6, 89.4), (31.3, 88.8), (30.8, 88.8), (30.5, 88.2), (29.7, 88.2)]),
    ("black_metal", [(29.7, 88.2), (29.4, 88.45), (28.3, 88.3), (27.9, 87.6), (27.8, 86.4)]),
    ("black", [(27.8, 86.4), (27.0, 84.9), (26.5, 84.8), (26.2, 83.2), (25.6, 83.1), (25.3, 81.4), (24.7, 81.3), (24.2, 79.6), (22.7, 79.5)]),
    ("black_metal", [(22.7, 79.5), (22.3, 79.7), (21.9, 79.5), (21.7, 78.3)]),
    ("hollow", [(26.8, 71.0), (0.05, 70.9)]),
]


def around(sheet, r, d, angle, at, lift=0.04):
    """[sheet], flat at the origin, on a barrel. [r]: a radius, or a function of the depth where the barrel is a cone; [angle]: degrees from +x."""
    m = math.radians(angle)
    q = r if callable(r) else lambda y: r
    return bend(sheet, lambda x, y: ((q(d + y) + lift) * math.cos(m + x / q(d)), (q(d + y) + lift) * math.sin(m + x / q(d)), d + y), at, "front")


def letters_gf(wide, high, stroke):
    """The two letters in the wide straight strokes that Fujifilm writes them with."""
    u, v = wide / 2, high / 2 - stroke / 2
    lines = ([(-0.08 * wide, v), (-0.42 * wide, v), (-u + stroke / 2, 0.45 * v), (-u + stroke / 2, -0.45 * v), (-0.42 * wide, -v), (-0.09 * wide, -v), (-0.09 * wide, 0.05 * v), (-0.27 * wide, 0.05 * v)],
             [(u, v), (0.16 * wide, v), (0.09 * wide, 0.5 * v), (0.09 * wide, -high / 2)], [(0.1 * wide, 0.0), (0.46 * wide, 0.0)])
    return [groove(line, stroke, (0, 0, 0), "up", "ink_white", closed=False) for line in lines]


def shifted(parts, by):
    return [(p[0], [(r, d + by) for r, d in p[1]]) if len(p) == 2 else ("ribs", p[1], p[2] + by, p[3] + by, *p[4:]) for p in parts]


def gf80(x, z, flange):
    """The [Lens] on the axis (x, z) of a body whose flange is at d = [flange], and what makes the marks, the teeth and the lock on its barrel."""
    far = flange
    lens = Lens(
        x=x, z=z, outside=shifted(GF80_OUTSIDE, far), inside=shifted(GF80_INSIDE, far),
        leaf_reach=23.2, leaf_pivot=44.2, leaf_d=76.9 + far,
        glass=(22.4, 70.1 + far, 4.2), front_glass=(28.0, 84.6 + far, 3.4),
        lettering=[],
    )

    def barrel(at):
        mark = lambda body, size, r, d, angle, mat="ink_white", stretch=0.85: on_barrel(body, size, r + 0.03, d + far, angle, at, mat, stretch)

        def bar(w, low, high, r, angle, mat="ink_white"):  # [w] round the lens
            half = math.degrees(w / 2 / r)
            return pad("mark", [(r - 0.1, low + far, high + far, 0), (r + 0.04, low + far, high + far, 0)], (angle - half, angle + half), mat, at, 2)
        p = [teeth(47.0, 47.3 + far, 80.7 + far, (0, 360), at, 2.254, 0.72, "black")]
        p += [mark(stop, 2.45, 42.9, 32.6, angle, "ink_red" if stop == "A" else "ink_white")
              for stop, angle in (("1.7", 133.6), ("2", 127.3), ("2.8", 115), ("4", 102.6), ("5.6", 90), ("8", 77.5), ("11", 65.2), ("16", 53), ("22", 40.7), ("A", 29.5), ("C", 19))]
        p.append(bar(0.85, 35.6, 38.05, 42.9, 90))
        cone = lambda d: 40.9 + (d - far - 0.6) * 0.3175
        p.append(around(text("80", 3.1, (0, 0, 0), mat="ink_white", width=4.6), cone, 4.0 + far, 90, at))
        patch = mesh("mark", [(2.1 * (k / 3 - 0.5), 1.3 * j, 0) for j in (0, 1) for k in range(4)], [(k, k + 1, k + 5, k + 4) for k in range(3)], "ink_red")
        p.append(around(patch, cone, 0.75 + far, 90, at))
        # The badge: its lower half is the lens maker's name on the lens, which is left out.
        p.append(pad("badge", [(42.8, 11.2 + far, 16.2 + far, 0), (43.05, 11.3 + far, 16.1 + far, 0.2)], (50.7, 62.4), "black_metal", at, 6))
        p += [around(o, 43.05, 13.7 + far, 56.5, at) for o in letters_gf(6.7, 2.4, 0.5)]
        # On the front ring the name comes first in the photographs; left out, and the rest moved to the middle.
        p.append(around(text("GF LENS   80mm   1:1.7   R   WR   \u00d877", 2.1, (0, 0, 0), mat="ink_white", length=59.0), 41.8, 89.3 + far, 90, at))
        p.append(bar(0.62, 96.6, 98.0, 40.28, 90))
        # What locks the ring at A or C.
        p.append(pad("lock_seat", [(43.0, 19.6 + far, 30.4 + far, 0), (44.4, 20.6 + far, 29.7 + far, 1.4), (45.7, 22.4 + far, 28.4 + far, 3.2)], (-13.5, 13.5), "black", at, 8))
        p.append(pad("lock", [(45.6, 23.2 + far, 27.9 + far, 0), (46.4, 23.3 + far, 27.8 + far, 0.2), (46.6, 23.6 + far, 27.5 + far, 0.6)], (-5.6, 5.6), "black_metal", at, 6))
        p.append(bar(2.2, 25.1, 25.9, 46.62, 0, "ink_red"))
        return p
    return lens, barrel


# GF35-70mm F4.5-5.6 WR, drawn in as it is when it is not in use.
# [A] Published: 84.9 x 73.9 mm drawn in, 62 mm filter (fujifilm-x.com, Specifications).
# [B] Its outline and what is written on it from Fujifilm's square-on pictures of the GFX50S II with it, from the front, above and the side, corrected
#     for the distance. They came out at 84.6 x 73.7 mm.
# [C] What is inside the front ring from the same front view: radii to 0.4 mm, depths by eye.
GF35_70_OUTSIDE = [
    ("black", [(39.9, -1.0), (40.2, 0.4), (40.7, 1.3), (40.85, 1.5), (40.85, 13.75), (40.75, 13.95)]),
    ("hollow", [(40.75, 13.95), (40.4, 14.0), (40.4, 14.25)]),
    ("black", [(40.4, 14.25), (40.8, 14.3), (40.88, 14.5), (41.35, 19.2), (41.6, 20.5)]),
    ("black", [(41.6, 20.5), (41.6, 40.3), (41.2, 41.0), (41.2, 41.7), (40.3, 42.6), (40.3, 43.85)]),
    ("hollow", [(40.3, 43.85), (40.05, 43.9), (40.05, 44.25)]),
    ("black", [(40.05, 44.25), (40.3, 44.3), (40.3, 45.1), (40.6, 45.6), (40.6, 57.5), (38.6, 59.2), (37.0, 59.6)]),
    ("hollow", [(37.0, 59.6), (35.6, 59.65), (35.6, 60.0)]),
    ("black", [(35.6, 60.0), (36.45, 60.4), (36.66, 60.75), (36.66, 67.0), (36.4, 67.5), (35.5, 67.8), (32.4, 68.1)]),
    ("hollow", [(32.4, 68.1), (32.2, 68.2), (32.2, 68.75)]),
    ("black", [(32.2, 68.75), (33.5, 68.8), (33.65, 68.95), (33.65, 69.9), (33.5, 70.05), (32.3, 70.4), (32.3, 73.2), (31.95, 73.55), (31.5, 73.7)]),
]
GF35_70_INSIDE = [
    ("black", [(31.5, 73.7), (31.0, 73.7), (30.7, 73.3), (30.4, 73.0), (30.7, 72.7), (30.4, 72.4), (30.7, 72.1), (30.4, 71.8), (30.7, 71.5), (30.4, 71.2), (30.3, 70.5)]),
    ("black", [(30.3, 70.5), (29.8, 69.9), (29.6, 69.5), (23.8, 67.5)]),
    ("black", [(23.8, 67.5), (23.5, 67.55), (23.1, 67.1), (22.7, 67.1), (22.3, 66.7), (21.9, 66.7), (21.5, 66.3), (21.1, 66.3), (20.7, 65.95), (20.3, 65.95), (19.9, 65.6), (17.8, 65.5)]),
    ("black_metal", [(17.8, 65.5), (17.6, 65.65), (17.3, 65.5), (17.2, 64.6)]),
    ("black", [(17.2, 64.6), (16.6, 63.4), (16.2, 63.3), (15.9, 61.9), (15.5, 61.8), (15.2, 60.4), (14.9, 60.3)]),
    ("black_metal", [(14.9, 60.3), (14.6, 60.45), (14.3, 60.3), (14.2, 59.3)]),
    ("hollow", [(17.0, 53.2), (0.05, 53.1)]),
]


def gf35_70(x, z, flange):
    """The [Lens] on the axis (x, z) of a body whose flange is at d = [flange], and what makes the marks and the teeth on its barrel."""
    far = flange
    lens = Lens(
        x=x, z=z, outside=shifted(GF35_70_OUTSIDE, far), inside=shifted(GF35_70_INSIDE, far),
        leaf_reach=15.3, leaf_pivot=30.0, leaf_d=58.0 + far,
        glass=(14.7, 52.8 + far, 2.9), front_glass=(17.35, 62.9 + far, 2.0),
        lettering=[],
    )

    def barrel(at):
        def bar(w, low, high, r, angle, mat="ink_white"):  # [w] round the lens
            half = math.degrees(w / 2 / r)
            return pad("mark", [(r - 0.1, low + far, high + far, 0), (r + 0.04, low + far, high + far, 0)], (angle - half, angle + half), mat, at, 2)
        p = [teeth(42.28, 20.6 + far, 40.4 + far, (0, 360), at, 1.953, 0.68, "black"), teeth(41.26, 45.4 + far, 57.0 + far, (0, 360), at, 1.949, 0.66, "black")]
        cone = lambda d: 40.88 + (d - far - 14.5) * 0.1
        p += [around(text(focal, 2.5, (0, 0, 0), mat="ink_white", stretch=0.8), cone, 17.0 + far, 90 - angle, at) for focal, angle in (("35", 27.4), ("45", 46.5), ("63", 70), ("70", 79.5))]
        dot = lathe("dot", [(0.88, 0), (0.02, 0)], "ink_white", segments=24)
        p += [around(dot, cone, 17.0 + far, 90, at), bar(0.8, 10.7, 13.75, 40.85, 90), bar(2.1, 0.45, 1.4, 40.82, 90, "ink_red")]
        p.append(around(text("35-70", 3.0, (0, 0, 0), mat="ink_white", width=10.5), 40.85, 4.4 + far, 90, at))
        p += [around(o, 40.85, 8.2 + far, 59.5, at) for o in letters_gf(8.3, 2.3, 0.48)]
        # On the front ring the lens maker's name on the lens comes first in the photographs; left out, and the rest moved to the middle.
        p.append(around(text("GF LENS   35-70mm   1:4.5-5.6   WR   \u00d862", 2.15, (0, 0, 0), mat="ink_white", length=66.0), 36.66, 64.0 + far, 90, at))
        p.append(bar(0.62, 71.5, 73.2, 32.3, 90))
        return p
    return lens, barrel
