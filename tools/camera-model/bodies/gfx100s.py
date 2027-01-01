"""Fujifilm GFX100S, with the GF80mm F1.7 R WR, the lens Fujifilm's pictures of it have. All of it is in _gfx.py, with where the numbers come from."""

from bodies._gfx import AXIS, FLANGE, Version, camera
from kit import lenses

CAMERA = camera(Version(name="gfx100s", title="Fujifilm GFX100S", lens=lenses.gf80(*AXIS, FLANGE), front=FLANGE + 99.0, badge=63.6, lift=1.0))
