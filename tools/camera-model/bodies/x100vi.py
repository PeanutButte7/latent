"""Fujifilm X100VI, in silver: an X100V that is 2 mm deeper."""

from bodies._x100 import Version, camera

CAMERA = camera(Version(
    name="x100vi", title="Fujifilm X100VI", size=(128.0, 74.8, 55.3), depth=33.2,
    numeral="VI", lettering=((53.9, -16.1), 14.2, 39.6, 3.2), plane=(18.3, -18.8),
    behind=0.5, ring=(0.25, 1.5),
    keys=((1.3, 62.6), (-17.8, 62.6)), key_label=4.0, power=((-37.7, -12.9), (-42.9, -13.6)),
    housing=24.2, sensor=(27.4, 4.2), monitor=(17.55, 81.9), eyecup=(42.8, 64.5, 1.05), red_lever=False, bluetooth=True,
))
