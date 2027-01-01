"""Fujifilm GFX50S II, with the GF35-70mm F4.5-5.6 WR it was sold with. All of it is in _gfx.py, with where the numbers come from."""

from bodies._gfx import AXIS, FLANGE, Version, camera
from kit import lenses

CAMERA = camera(Version(name="gfx50s2", title="Fujifilm GFX50S II", lens=lenses.gf35_70(*AXIS, FLANGE), front=FLANGE + 73.8, badge=64.05, model="50SII", raw=("RAW", "L")))
