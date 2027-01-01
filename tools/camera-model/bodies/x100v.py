"""Fujifilm X100V, in silver. All of it is in _x100.py, with where the numbers come from."""

from bodies._x100 import Version, camera

CAMERA = camera(Version(
    name="x100v", title="Fujifilm X100V", size=(128.0, 74.8, 53.3), depth=32.7,
    numeral="V", lettering=((55.8, -16.2), 14.0, 41.35, 2.7), plane=(25.8, -20.9),
))
