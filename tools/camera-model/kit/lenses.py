"""Lenses that come off, for any body that takes them. Depths are from the flange, where the lens meets the body."""

import math

import numpy as np

from .parts import on_barrel
from .shapes import bend, loft, merge, mesh, place, text, weld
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
