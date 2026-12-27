"""Puts renders of a model beside and over photographs of the real camera, at the same scale.

python compare.py x100v PHOTOS OUT [view ...]

PHOTOS is a folder with the photographs, which are not in the repository; README.md says where they come from. For
each view it writes OUT/<view>.png: the photograph, the render, both blended half and half, and the photograph with
the edges of the render drawn over it in red. A photograph is only scaled and moved as VIEWS says, never warped.
"""

import math
import os
import sys

import bpy
import numpy as np
from mathutils import Matrix, Vector
from PIL import Image, ImageDraw, ImageFilter

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_camera  # noqa: E402
import preview  # noqa: E402

# File, pixels per mm in the plane that is [plane] mm in front of the origin of the spec, the pixel of that origin,
# which way is right and which is towards the viewer (spec: x, d, z), then how far away the camera stood and before
# which point of the picture, in mm right of and above the origin: found from how much smaller far parts are.
VIEWS = {
    "x100v": {
        "front": ("ir/ZPR-fuji-x100v-front.jpg", 7.415, (512.0, 560.0), (1, 0, 0), (0, 1, 0), -12, 2000, (0, 37)),
        "back": ("ir/ZPR-fuji-x100v-back.jpg", 7.39, (510.5, 557.5), (-1, 0, 0), (0, -1, 0), 20, 2000, (0, 90)),
        "top": ("ir/ZPR-fuji-x100v-top.jpg", 7.49, (510.9, 215.0), (-1, 0, 0), (0, 0, 1), 66, 2000, (0, -9)),
        "side": ("ir/ZPR-fuji-x100v-side_ports.jpg", 12.89, (528.0, 994.0), (0, 1, 0), (-1, 0, 0), 60, 1800, (-7, 70)),
    },
    "x100vi": {  # its far parts are not smaller at all: these are pictures drawn from its design, without perspective
        "front": ("ns/front-large.jpg", 7.258, (499.3, 605.5), (1, 0, 0), (0, 1, 0), -12, 50000, (0, 37)),
        "back": ("ns/back.png", 6.328, (521.5, 573.0), (-1, 0, 0), (0, -1, 0), 20, 50000, (0, 90)),
        "top": ("ns/top.png", 6.246, (608.0, 276.5), (-1, 0, 0), (0, 0, 1), 66, 50000, (0, -9)),
        "bottom": ("ns/bottom.png", 6.258, (504.5, 373.5), (-1, 0, 0), (0, 0, -1), 0, 50000, (0, 9)),
    },
    "xt5": {  # the first three show the black one without a lens, the others the silver one with it
        "front": ("ir/Front.jpg", 7.305, (511.0, 667.4), (1, 0, 0), (0, 1, 0), -18, 2000, (0, 45)),
        "back": ("ir/back.jpg", 7.36, (513.0, 673.3), (-1, 0, 0), (0, -1, 0), 18, 2000, (0, 45)),
        "top-body": ("ir/Top.jpg", 7.305, (513.0, 96.5), (-1, 0, 0), (0, 0, 1), 66, 2000, (0, -15)),
        "top": ("tg/3ubWrp6paeCVGuXAFwvkqJ.jpg", 5.996, (752.0, 479.0), (-1, 0, 0), (0, 0, 1), 66, 2000, (0, 10)),
        "side": ("tg/uRZwPPwaayh8vbHEih2eQF.jpg", 7.80, (832.9, 765.6), (0, -1, 0), (1, 0, 0), 0, 1800, (-10.5, 12)),
    },
    "xt4": {  # the silver one without a lens; the six cameras were solved together
        "front": ("pr/36.jpg", 12.269, (1000.5, 1551.4), (1, 0, 0), (0, 1, 0), 0, 1466, (18.1, 53.4)),
        "back": ("pr/5.jpg", 12.111, (1001.1, 1544.5), (-1, 0, 0), (0, -1, 0), 0, 1460, (-11.1, 74.1)),
        "top": ("pr/11.jpg", 11.537, (993.8, 774.5), (-1, 0, 0), (0, 0, 1), 0, 1216, (-10.8, 9.7)),
        "bottom": ("pr/6.jpg", 12.777, (993.6, 793.4), (1, 0, 0), (0, 0, -1), 0, 1452, (11.9, -24.2)),
        "side-grip": ("pr/8.jpg", 11.391, (818.8, 1147.7), (0, 1, 0), (-1, 0, 0), 0, 1704, (-1.5, 57.1)),
        "side": ("pr/10.jpg", 11.534, (426.9, 1164.4), (0, -1, 0), (1, 0, 0), 0, 1660, (-2.5, 15.3)),
        # The same two again with the lens on: of the same scale, and moved by a few whole pixels.
        "front-lens": ("pr/31.jpg", 12.269, (1000.5, 1545.4), (1, 0, 0), (0, 1, 0), 0, 1466, (18.1, 53.4)),
        "top-lens": ("pr/30.jpg", 11.537, (995.8, 1140.5), (-1, 0, 0), (0, 0, 1), 0, 1216, (-10.8, 9.7)),
    },
    "xt3": {  # the silver one, at half its size. The first three, without a lens, were solved together with five of the photographs from an angle
        "front": ("half/front.jpg", 13.380, (1137.6, 1406.1), (1, 0, 0), (0, 1, 0), 0, 1138, (8.4, 112.2)),
        "back": ("half/back.jpg", 12.996, (1140.7, 1373.5), (-1, 0, 0), (0, -1, 0), 0, 1147, (-6.7, 100.1)),
        "top": ("half/top.jpg", 12.630, (1023.0, 329.8), (-1, 0, 0), (0, 0, 1), 0, 1152, (9.3, 20.0)),
        # Two of them again with the lens on: of the same scale, and moved by some whole pixels.
        "front-lens": ("half/front-lens.jpg", 13.380, (1137.6, 1405.6), (1, 0, 0), (0, 1, 0), 0, 1138, (8.4, 112.2)),
        "top-lens": ("half/top-lens.jpg", 12.630, (1023.0, 1096.8), (-1, 0, 0), (0, 0, 1), 0, 1152, (9.3, 20.0)),
        "side-grip": ("half/side-grip.jpg", 14.681, (728.4, 1492.1), (0, 1, 0), (-1, 0, 0), 0, 732, (-40.4, 108.2)),  # a black one, three times enlarged
    },
    "xt30": {  # the first four are of the X-T30, turned straight by 0.05 to 0.2 degrees, the others of the X-T30 II, whose body is the same
        "front": ("views/front.jpg", 17.535, (1297.9, 1637.8), (1, 0, 0), (0, 1, 0), -0.2, 2136, (36.7, 108.6)),
        "back": ("views/back.jpg", 17.376, (1298.7, 1628.6), (-1, 0, 0), (0, -1, 0), 0.2, 1887, (7.6, 67.3)),
        "top-without-lens": ("views/top.jpg", 17.186, (1327.9, 287.2), (-1, 0, 0), (0, 0, 1), 0, 2015, (36.8, 13.3)),
        "side": ("views/side.jpg", 17.030, (290.9, 1599.2), (0, -1, 0), (1, 0, 0), 0, 1965, (-4.7, 61.1)),
        "front-lens": ("views/front-lens.jpg", 17.535, (1297.2, 1637.0), (1, 0, 0), (0, 1, 0), -0.2, 2136, (36.7, 108.6)),
        "top": ("half/ltop.jpg", 15.174, (1196.6, 1255.2), (-1, 0, 0), (0, 0, 1), 0, 2209, (-11.6, 8.7)),
        "side-lens": ("half/lside.jpg", 22.367, (1304.4, 2097.8), (0, -1, 0), (1, 0, 0), 0, 1919, (12.4, 82.7)),
        "side-grip": ("half/grip.jpg", 23.242, (1576.9, 2140.3), (0, 1, 0), (-1, 0, 0), 0, 1920, (-10.1, 70.2)),
        "bottom": ("half/bottom.jpg", 16.156, (1194.1, 934.0), (1, 0, 0), (0, 0, -1), 0, 2113, (4.1, -29.5)),
    },
}

BARE = {
    "xt4": ("front", "back", "top", "bottom", "side", "side-grip"),
    "xt3": ("front", "back", "top", "side-grip", "three-quarter-bare", "three-quarter-back", "back-grip", "side", "bottom"),
    "xt30": ("front", "back", "top-without-lens", "side", "side-grip", "bottom", "back-grip"),
}  # photographs without a lens: the model's is hidden there


# Photographs from an angle: how wide to scale the picture, the hood on it, and points of the spec (x, d, z) with the pixel each is at.
# The camera is fitted to all of them together, so how well single parts agree still means something.
ANGLES = {
    "x100v": {
        "three-quarter": ("wm/a.jpg", 1800, "none", [
            ((-9.8, 0, 68), (673, 352)), ((-23.1, 2.4, 60), (507, 456)), ((23.2, 0, 68), (1115, 393)),
            ((31.6, 0, 71.7), (1233, 363)), ((53.5, 0, 71.7), (1541, 385)), ((31.6, 0, 56.6), (1230, 530)), ((53.5, 0, 56.6), (1533, 556)),
            ((10.6, -4.9, 74.6), (956, 259)), ((-3.7, -4.9, 74.6), (763, 246)), ((25.8, -20.9, 74.6), (1201, 163)),
            ((11, 7.75, 58.3), (929, 541)), ((-54.9, -20, 73.45), (207, 118)), ((-22.4, -14.8, 74.75), (560, 163)), ((-42.6, -4.9, 74.8), (267, 212)),
        ]),
        "three-quarter-back": ("wm/e.jpg", 1800, "none", [
            ((10, -31.4, 63.5), (768, 338)), ((-16.5, -31.4, 63.5), (1112, 327)), ((-56.7, -31, 62.3), (1631, 333)),
            ((-30.5, -33.1, 32.75), (1283, 702)), ((-30.5, -33.1, 21.6), (1279, 823)), ((-30.5, -33.1, 10.4), (1274, 946)),
            ((-30.4, -33.7, 45.5), (1286, 552)), ((-54.9, -20, 73.45), (1580, 152)), ((-22.4, -14.8, 74.75), (1165, 122)),
            ((10.6, -4.9, 74.6), (754, 100)), ((-3.7, -4.9, 74.6), (928, 97)), ((-42.6, -4.9, 74.8), (1397, 88)),
        ]),
        "hood-round": ("hood/fp/sr5849.webp", 1600, "round", [
            ((-9.8, 0, 68), (630, 530)), ((-23.1, 2.4, 60), (505, 595)), ((23.2, 0, 68), (923, 596)),
            ((31.6, 0, 71.7), (997, 575)), ((53.5, 0, 71.7), (1206, 610)), ((31.6, 0, 56.6), (990, 743)), ((53.5, 0, 56.6), (1200, 780)),
            ((10.6, -4.9, 74.6), (841, 484)), ((-3.7, -4.9, 74.6), (712, 457)), ((11, 7.75, 58.3), (761, 685)),
            ((65.3, -8.5, 57), (1365, 780)), ((-22.4, -14.8, 74.75), (610, 390)), ((-54.9, -20, 73.45), (370, 335)),
        ]),
    },
    "x100vi": {
        "side": ("dcw/side.jpg", 1600, "none", [  # where its outline is a corner, the point of it that is seen from there
            ((66.5, -8.55, 57), (925, 240)), ((64, -14.4, 2.8), (967, 757)), ((64, -14.4, 53.4), (972, 277)),
            ((56, 0, 74.2), (847, 70)), ((56, 0, 53.4), (845, 275)), ((56, 0, 2.8), (842, 750)),
            ((58.3, -33.05, 55.3), (1160, 268)), ((58.3, -33.05, 2.7), (1155, 750)),
            ((11, 12.4, 58.45), (738, 235)), ((11, 12.4, 2.55), (738, 688)),  # above and below the lens, for the distance
        ]),
        "three-quarter": ("dcw/angle.jpg", 2400, "none", [
            ((-9.8, 0, 68), (1101, 302)), ((-23.1, 2.4, 60), (985, 381)), ((23.2, 0, 68), (1396, 293)), ((4.85, 0, 68), (1231, 295)),
            ((31.6, 0, 71.7), (1478, 257)), ((53.5, 0, 71.7), (1692, 248)), ((31.6, 0, 56.6), (1481, 411)), ((53.5, 0, 56.6), (1694, 405)),
            ((65.35, -8.55, 57), (1849, 400)), ((-63.1, -5.4, 53.4), (692, 450)), ((-63.1, -5.4, 2.8), (692, 911)),
            ((62.5, -25.5, 53.4), (1878, 442)), ((62.5, -25.5, 2.8), (1877, 958)),
        ]),
        "three-quarter-back": ("wm/c.jpg", 1800, "none", [
            ((1.3, -32, 62.6), (901, 451)), ((-17.8, -32, 62.6), (1158, 451)), ((-56.7, -31.4, 62.3), (1680, 472)),
            ((-30.5, -33.6, 32.75), (1310, 763)), ((-30.5, -33.6, 21.6), (1303, 855)), ((-30.5, -33.6, 10.4), (1295, 944)),
            ((-54.9, -20, 73.45), (1649, 258)), ((-22.4, -14.8, 74.75), (1219, 192)), ((18.3, -18.8, 74.6), (677, 222)),
            ((10.6, -4.9, 74.6), (785, 110)), ((-3.7, -4.9, 74.6), (970, 110)), ((-42.6, -4.9, 74.8), (1466, 118)),
            ((-23.35, -33, 2.7), (1198, 1002)), ((-23.35, -33, 55.3), (1218, 552)),
        ]),
        "hood-lh-x100": ("ns/angle-hood.png", 1782, "lhx100", [
            ((-9.8, 0, 68), (753, 353)), ((-23.1, 2.4, 60), (628, 420)), ((23.2, 0, 68), (1062, 392)),
            ((31.6, 0, 71.7), (1146, 370)), ((53.5, 0, 71.7), (1360, 395)), ((31.6, 0, 56.6), (1143, 510)), ((53.5, 0, 56.6), (1356, 536)),
            ((10.6, -4.9, 74.6), (958, 293)), ((-3.7, -4.9, 74.6), (824, 278)), ((18.3, -18.8, 74.6), (1075, 257)), ((11, 7.8, 58.3), (918, 489)),
            ((65.35, -8.55, 57), (1505, 522)), ((-22.4, -14.8, 74.75), (685, 224)), ((-54.9, -20, 73.45), (418, 193)), ((-42.6, -4.9, 74.8), (468, 245)),
            ((-63, -5.2, 53.4), (279, 421)), ((-63, -5.2, 2.8), (288, 882)), ((62.4, -25.7, 2.8), (1523, 958)), ((-65.35, -8.55, 57), (265, 369)),
        ]),
    },
    "xt5": {
        "three-quarter": ("tg/BU3Pg6Wjo8VrLjpQSjeFa6.jpg", 1500, "none", [
            ((-20.9, 0, 67.4), (605, 224)), ((-22.4, 0, 55.1), (597, 291)), ((52.7, 1.9, 54.2), (1007, 350)), ((50.6, 2.6, 13.7), (988, 568)),
            ((-0.75, -16.2, 90.15), (741, 85)), ((24.9, -16.2, 90.15), (886, 104)), ((47.5, -16.6, 82.5), (1006, 157)), ((-21.5, -16.6, 82.5), (633, 117)),
            ((-51.7, -19.5, 77.2), (483, 118)), ((-53, -3.4, 73.3), (438, 172)), ((-40.4, -1.5, 77.3), (502, 153)), ((66.6, -10.4, 67.2), (1104, 262)),
            ((-66.6, -10.9, 67.2), (383, 177)), ((12.05, 73.7, 64.9), (632, 411)), ((50.6, 0, 3.4), (987, 620)),
            ((17.25, 71.3, 4.2), (667, 771)),  # where the front ring is lowest
        ]),
        "three-quarter-top": ("tg/hCrkiNbG958SYpaygQS6tA.jpg", 1500, "none", [
            ((-20.9, 0, 67.4), (621, 249)), ((-22.4, 0, 55.1), (613, 315)), ((52.7, 1.9, 54.2), (1040, 323)), ((50.6, 2.6, 13.7), (1025, 531)),
            ((-0.75, -16.2, 90.15), (737, 94)), ((24.9, -16.2, 90.15), (881, 94)), ((47.5, -16.6, 82.5), (1006, 138)), ((-21.5, -16.6, 82.5), (621, 137)),
            ((-51.7, -19.5, 77.2), (453, 155)), ((-53, -3.4, 73.3), (438, 216)), ((-40.4, -1.5, 77.7), (511, 194)), ((66.6, -10.4, 67.2), (1118, 224)),
            ((-66.6, -10.9, 67.2), (362, 227)), ((12.05, 73.7, 64.9), (807, 456)), ((50.6, 0, 3.4), (1025, 579)),
            ((12.05, 71.3, 3.75), (807, 797)),
        ]),
        "three-quarter-back": ("wm/f.jpg", 1800, "none", [
            ((53.1, -33.9, 67.6), (207, 380)), ((42.7, -33.9, 67.6), (335, 380)), ((-22.4, -33.9, 67.6), (1152, 370)), ((-51.2, -33.9, 67.6), (1517, 370)),
            ((-31.6, -38.2, 54.2), (1270, 552)), ((-32.7, -39.2, 42.7), (1284, 695)), ((-37.9, -38.4, 24.2), (1345, 920)), ((-31.5, -38.2, 8.9), (1265, 1098)),
            ((47.5, -16.6, 82.5), (306, 177)), ((-21.5, -16.6, 82.5), (1132, 158)),  # not the monitor, which stands a little open there
        ]),
    },
    "xt4": {  # none of these was used to measure anything
        "three-quarter": ("pr/32.jpg", 1750, "none", [
            ((-21.25, 0.1, 68.1), (584, 540)), ((-24.9, 0.3, 53.3), (547, 696)), ((55.3, 2, 53.85), (1411, 800)), ((51.95, 0.4, 15.7), (1374, 1207)),
            ((49.4, -16, 85.0), (1403, 385)), ((-20.6, -16, 85.0), (653, 306)), ((-53.4, -20.9, 79.9), (337, 304)), ((-40.25, -3.9, 80.2), (400, 376)),
            ((28.6, -11, 92.2), (1162, 299)), ((-3.65, -11, 92.2), (812, 260)), ((34.6, 1.77, 82.8), (1182, 456)), ((-9.7, 1.77, 82.8), (702, 402)),
            ((-55.1, -5.1, 73.9), (252, 423)), ((69.3, -10.5, 68.35), (1612, 612)), ((17.2, 71.1, 6.7), (700, 1606)),  # the last: where the front ring is lowest
        ]),
        "three-quarter-top": ("pr/29.jpg", 1750, "none", [
            ((-21.25, 0.1, 68.1), (648, 575)), ((-24.9, 0.3, 53.3), (609, 723)), ((55.3, 2, 53.85), (1470, 720)), ((51.95, 0.4, 15.7), (1431, 1088)),
            ((49.4, -16, 85.0), (1404, 344)), ((-20.6, -16, 85.0), (659, 344)), ((-53.4, -20.9, 79.9), (316, 371)), ((-40.25, -3.9, 80.2), (441, 438)),
            ((28.6, -11, 92.2), (1184, 285)), ((-3.65, -11, 92.2), (840, 285)), ((34.6, 1.77, 82.8), (1250, 436)), ((-9.7, 1.77, 82.8), (773, 436)),
            ((-55.1, -5.1, 73.9), (283, 496)), ((69.3, -10.5, 68.35), (1625, 523)), ((-69.3, -10.5, 68.35), (135, 523)), ((12.46, 71.1, 6.3), (1013, 1593)),
        ]),
        "three-quarter-back": ("pr/34.jpg", 1750, "none", [  # with the monitor swung out
            ((56.6, -34.9, 69.2), (842, 717)), ((45.3, -34.9, 69.2), (919, 693)), ((-51.6, -34.9, 69.2), (1536, 500)),
            ((-31.0, -39.1, 54.5), (1433, 659)), ((-32.6, -38.8, 43.1), (1443, 740)), ((-43.0, -38.8, 24.8), (1501, 855)), ((-30.4, -39.1, 9.3), (1420, 1000)),
            ((49.4, -16, 85.0), (797, 527)), ((-20.6, -16, 85.0), (1254, 394)), ((-53.4, -20.9, 79.9), (1484, 380)), ((-40.25, -3.9, 80.2), (1313, 362)),
            ((28.6, -11, 92.2), (912, 414)), ((-3.65, -11, 92.2), (1120, 354)),
        ]),
    },
    "xt3": {  # the first two were not used to measure anything, the others were
        "three-quarter": ("web/imp06.jpg", 1600, "none", [
            ((-20.6, -0.41, 63.13), (585.4, 474.6)), ((-24.74, 0.83, 51.53), (549.2, 570.8)), ((53.39, 2.16, 53.55), (1223.8, 640)), ((51.68, 1.7, 15.68), (1207, 980)),
            ((48.71, -15.76, 84.85), (1243.8, 317)), ((-19.91, -15.76, 84.77), (649.2, 249.2)), ((-51.66, -19.92, 79.02), (395.4, 255.4)), ((-38.8, -3.96, 80.38), (443.8, 293)),
            ((-68.59, -12.37, 66.98), (224.6, 362.4)), ((68.37, -11.71, 67.05), (1395.4, 500)), ((17.6, 70.6, 6.6), (641.5, 1231.5)),
        ]),
        "three-quarter-top": ("web/dcn4.jpg", 1600, "none", [
            ((-20.6, -0.41, 63.13), (594.6, 503)), ((-24.74, 0.83, 51.53), (556.2, 603)), ((53.39, 2.16, 53.55), (1301.6, 587)), ((51.68, 1.7, 15.68), (1286.2, 903)),
            ((48.71, -15.76, 84.85), (1251.6, 251.6)), ((-19.91, -15.76, 84.77), (600.8, 252.4)), ((-51.66, -19.92, 79.02), (303.8, 277)), ((-38.8, -3.96, 80.38), (414.6, 341.6)),
            ((-36.41, -25.19, 74.04), (447.6, 297)), ((-68.59, -12.37, 66.98), (143.8, 418.4)), ((68.37, -11.71, 67.05), (1441.6, 418.4)), ((-0.7, -6.33, 92.4), (783.8, 230)),
            ((25.65, -6.33, 92.4), (1032.4, 230)), ((12.85, 70.6, 6.2), (907, 1357)),
        ]),
        "three-quarter-bare": ("kr/4397-oblique-no-lens.jpg", 1200, "none", [
            ((0.35, 3.96, 58.47), (699, 392)), ((25.14, 3.96, 58.51), (900, 367)), ((-12.15, 3.95, 37.05), (597, 595)), ((37.59, 3.97, 37.06), (999, 541)),
            ((0.24, 3.97, 15.58), (701, 771)), ((25.21, 3.98, 15.56), (901, 744)), ((-20.6, -0.41, 63.13), (510, 362)), ((-24.74, 0.83, 51.53), (478, 473)),
            ((53.39, 2.16, 53.55), (1116.5, 378)), ((51.68, 1.7, 15.68), (1096, 707)), ((-15.33, 5.32, 16.87), (578, 784)), ((48.71, -15.76, 84.85), (1003, 78.4)),
            ((-19.91, -15.76, 84.77), (452, 142)), ((-51.66, -19.92, 79.02), (171, 213)), ((-38.8, -3.96, 80.38), (344, 218.5)), ((-68.59, -12.37, 66.98), (56.5, 353)),
            ((68.37, -11.71, 67.05), (1177.5, 220)), ((-6.2, -29.02, 84.84), (510, 105)),
        ]),
        "three-quarter-back": ("kr/4407-rear-oblique.jpg", 1200, "none", [
            ((48.71, -15.76, 84.85), (202, 177)), ((-19.91, -15.76, 84.77), (765.5, 62)), ((-51.66, -19.92, 79.02), (1033.5, 69)), ((-38.8, -3.96, 80.38), (874, 21)),
            ((-36.41, -25.19, 74.04), (933, 152)), ((53.91, -33.53, 67.94), (221.5, 389)), ((43.28, -33.4, 67.96), (309.5, 371)), ((-21.52, -32.84, 68.19), (841, 252)),
            ((-50.55, -32.9, 67.86), (1073, 205)), ((-30.09, -35.91, 54.06), (921, 357)), ((-31.95, -36.57, 43.28), (938, 439)), ((-37.21, -35.66, 24.34), (975, 570)),
            ((-30.0, -35.78, 10.4), (919, 688)), ((68.37, -11.71, 67.05), (31, 340)), ((33.67, -25.99, 83.37), (363, 204)),
        ]),
        "back-grip": ("kr/4408-rear-right.jpg", 1200, "none", [
            ((48.71, -15.76, 84.85), (206, 42)), ((-19.91, -15.76, 84.77), (751.5, 193.5)), ((-51.66, -19.92, 79.02), (988, 335)), ((-38.8, -3.96, 80.38), (967, 232)),
            ((-36.41, -25.19, 74.04), (837, 362)), ((53.91, -33.53, 67.94), (76.5, 243)), ((-21.52, -32.84, 68.19), (677, 406)), ((-50.55, -32.9, 67.86), (915, 480)),
            ((-30.09, -35.91, 54.06), (733, 561.5)), ((-31.95, -36.57, 43.28), (744.5, 655)), ((-37.21, -35.66, 24.34), (796, 821)), ((-30.0, -35.78, 10.4), (739, 922)),
            ((-68.59, -12.37, 66.98), (1158.8, 453.8)), ((-6.2, -29.02, 84.84), (570, 214)), ((-60.94, -39.34, 56.25), (968, 629)),
        ]),
        "side": ("kr/4400-connectors.jpg", 1200, "none", [
            ((48.71, -15.76, 84.85), (285, 146)), ((53.91, -33.53, 67.94), (400, 357)), ((43.28, -33.4, 67.96), (472, 341)), ((-50.55, -32.9, 67.86), (1073, 211)),
            ((-30.09, -35.91, 54.06), (971, 383)), ((-37.21, -35.66, 24.34), (1013, 677)), ((-30.0, -35.78, 10.4), (967, 831)), ((68.37, -11.71, 67.05), (127, 364)),
            ((33.67, -25.99, 83.37), (473, 152)),
        ]),
        "bottom": ("kr/4414-bottom.jpg", 1200, "none", [
            ((0.35, 3.96, 58.47), (603, 66)), ((25.14, 3.96, 58.51), (811, 66)), ((-12.15, 3.95, 37.05), (495, 140)), ((37.59, 3.97, 37.06), (922, 140)),
            ((0.24, 3.97, 15.58), (599, 216)), ((25.21, 3.98, 15.56), (815, 216)), ((-20.6, -0.41, 63.13), (427, 84)), ((-24.74, 0.83, 51.53), (389.5, 114.7)),
            ((53.39, 2.16, 53.55), (1052.5, 99)), ((-15.33, 5.32, 16.87), (462.6, 200.5)), ((-68.59, -12.37, 66.98), (25.4, 154.3)), ((-65.6, -17, 1.5), (10, 430)), ((65.6, -17, 1.5), (1169, 430)),
            ((68.37, -11.71, 67.05), (1175, 150.7)),
        ]),
    },
    "xt30": {
        "three-quarter": ("half/a2.jpg", 2400, "none", [
            ((41.7, -14.1, 77.5), (1858, 571)), ((-22.1, -14.05, 77.5), (863, 454)), ((-49.35, -17.85, 73.3), (476, 458)), ((-37.35, -7.8, 75.6), (594, 487)),
            ((-20.7, 0.5, 60.85), (807, 792)), ((-9.17, 1.25, 57.5), (975, 873)), ((25, 1.25, 57.5), (1511, 937)), ((-4.5, -2.35, 82.8), (1073, 463)),
            ((20.2, -2.35, 82.8), (1461, 511)), ((-13.35, 4.3, 70.5), (909, 681)), ((29.05, 4.3, 70.5), (1563, 757)), ((-61.7, -8.3, 57), (240, 733)),
            ((61.7, -8.3, 57), (2148, 958)), ((43.5, 0.3, 15.7), (1803, 1622)), ((59.4, -15.6, 49), (2132, 1049)), ((59.4, -15.6, 8.8), (2124, 1667)),
        ]),
        "three-quarter-top": ("half/a1.jpg", 2400, "none", [
            ((41.7, -14.1, 77.5), (1847, 529)), ((-22.1, -14.05, 77.5), (857, 530)), ((-49.35, -17.85, 73.3), (437, 563)), ((-37.35, -7.8, 75.6), (614, 590)),
            ((-20.7, 0.5, 60.85), (874, 856)), ((-9.17, 1.25, 57.5), (1054, 917)), ((25, 1.25, 57.5), (1589, 917)), ((-4.5, -2.35, 82.8), (1129, 524)),
            ((20.2, -2.35, 82.8), (1513, 524)), ((-13.35, 4.3, 70.5), (997, 750)), ((29.05, 4.3, 70.5), (1651, 750)), ((-61.7, -8.3, 57), (243, 857)),
            ((61.7, -8.3, 57), (2158, 858)), ((43.5, 0.3, 15.7), (1866, 1500)),
        ]),
        "three-quarter-bare": ("na/1.jpg", 2000, "none", [
            ((41.7, -14.1, 77.5), (1544, 383)), ((-22.1, -14.05, 77.5), (735, 286)), ((-49.35, -17.85, 73.3), (415, 284)), ((-37.35, -7.8, 75.6), (512, 306)),
            ((-20.7, 0.5, 60.85), (685, 556)), ((25, 1.25, 57.5), (1253, 681)), ((-4.5, -2.35, 82.8), (902, 291)), ((20.2, -2.35, 82.8), (1211, 322)),
            ((-13.35, 4.3, 70.5), (765, 461)), ((29.05, 4.3, 70.5), (1309, 528)), ((-61.7, -8.3, 57), (218, 509)), ((61.7, -8.3, 57), (1773, 700)),
            ((43.5, 0.3, 15.7), (1498, 1241)), ((59.4, -15.6, 49), (1767, 771)), ((59.4, -15.6, 8.8), (1767, 1285)),
        ]),
        "three-quarter-back": ("half/a3.jpg", 2400, "none", [
            ((41.7, -14.1, 77.5), (651, 599)), ((-22.1, -14.05, 77.5), (1544, 327)), ((-49.35, -17.85, 73.3), (1941, 300)), ((-37.35, -7.8, 75.6), (1686, 255)),
            ((61.7, -11, 57), (331, 996)), ((36.45, -29.9, 62.6), (872, 923)), ((-21.55, -29.9, 62.6), (1686, 665)), ((-47.55, -29.9, 62.6), (2033, 548)),
            ((59.4, -15.6, 49), (414, 1150)), ((59.4, -15.6, 8.8), (419, 1781)), ((-33.4, -32, 49.4), (1864, 827)), ((20.2, -2.35, 82.8), (861, 350)),
            ((-4.5, -2.35, 82.8), (1197, 252)), ((20.2, -29, 82.8), (1115, 514)), ((47, -29.9, 62.6), (712, 978)),
        ]),
        "back-grip": ("bc/05_X-T30_backNANAMEunder_silver_1__87544.1772238724.jpg", 2000, "none", [
            ((36.45, -29.9, 62.6), (563, 662)), ((-21.55, -29.9, 62.6), (1133, 463)), ((-47.55, -29.9, 62.6), (1404, 368)), ((-33.4, -32, 49.4), (1235, 556)),
            ((-36.15, -32.7, 21.6), (1260, 866)), ((-36.15, -32.7, 10.45), (1263, 993)), ((-61.7, -11, 57), (1679, 474)), ((-59.4, -15.6, 49), (1615, 556)),
            ((-59.4, -15.6, 8.8), (1622, 1021)), ((50.3, -20.3, 0), (484, 1431)), ((46.4, -3.4, 0), (644, 1489)),
            ((47, -29.9, 62.6), (465, 696)),
        ]),
    },
}


def fit(points):
    """The pinhole camera that sees [points] where they are: turn (columns right, up, back), place, focal length and the
    middle of the picture in pixels. Least squares, from a few directions to start with."""
    world = np.array([(x, -d, z) for (x, d, z), _ in points], dtype=float)
    pixels = np.array([p for _, p in points], dtype=float)
    centre, size = world.mean(0), np.ptp(pixels, 0).max()

    def turn(v):
        a = np.linalg.norm(v) + 1e-12
        k = np.array([[0, -v[2], v[1]], [v[2], 0, -v[0]], [-v[1], v[0], 0]]) / a
        return np.eye(3) + math.sin(a) * k + (1 - math.cos(a)) * k @ k

    def off(q, start):
        seen = (world - centre) @ (start @ turn(q[:3])) - q[3:6] * 100
        f = math.exp(min(q[6], 9)) * 1000
        return (np.stack([q[7] * 1000 + f * seen[:, 0] / -seen[:, 2], q[8] * 1000 - f * seen[:, 1] / -seen[:, 2]], 1) - pixels).ravel()

    best = None
    for yaw in range(0, 360, 45):
        back = np.array(Matrix.Rotation(math.radians(yaw), 3, "Z") @ Matrix.Rotation(math.radians(60), 3, "X"))
        q = np.array([0, 0, 0, 0, 0, 4.0, math.log(400 / 125 * size / 1000), *pixels.mean(0) / 1000])
        damp = 1.0
        error = off(q, back)
        for _ in range(300):
            j = np.stack([(off(q + e, back) - error) / 1e-6 for e in np.eye(9) * 1e-6], 1)
            j = np.concatenate([j, np.zeros((2, 9))])  # the middle is where the pictures' middles are, if nothing speaks against it
            j[-2, 7] = j[-1, 8] = 20
            held = np.concatenate([error, 20 * (q[7:] - pixels.mean(0) / 1000)])
            step = np.linalg.solve(j.T @ j + damp * np.diag(np.diag(j.T @ j) + 1e-9), -j.T @ held)
            new = off(q + step, back)
            if np.isfinite(new).all() and new @ new < error @ error:
                q, error, damp = q + step, new, max(damp / 3, 1e-9)
            else:
                damp *= 4
        if best is None or error @ error < best[0]:
            best = error @ error, q, back
    _, q, start = best
    t = start @ turn(q[:3])
    off_by = np.linalg.norm(off(q, start).reshape(-1, 2), axis=1)
    return t, centre + t @ (q[3:6] * 100), math.exp(q[6]) * 1000, q[7:] * 1000, off_by


def shoot_angle(c, view):
    file, width, hood, points = ANGLES[c.name][view]
    preview.hoods(hood)
    photo = Image.open(os.path.join(sys.argv[2], file)).convert("RGB")
    photo = photo.resize((width, round(photo.height * width / photo.width)), Image.LANCZOS)
    t, place, f, middle, off_by = fit(points)
    wide = max(photo.size)
    lens = preview.camera((Vector(place) + Vector((0, c.depth / 2, 0)) * -1) / 1000, Matrix(t).to_euler(), 2 * math.atan(wide / 2 / f)).data
    lens.shift_x, lens.shift_y = (photo.width / 2 - middle[0]) / wide, (middle[1] - photo.height / 2) / wide
    preview.light(math.atan2(t[1][2], t[0][2]) + math.pi / 2, strength=0.55)
    made, plain = pictures(view, *photo.size)
    where = np.linalg.norm(place - np.array([0, 0, 35]))
    note = (f"Camera fitted to {len(points)} points: {where:.0f} mm away; they are {off_by.mean():.1f} pixels off on average, "
            f"{off_by.max():.1f} at most; 1 mm is about {f / where:.1f} pixels")
    print(note, np.round(off_by, 1))
    return photo, made, plain, note


def pictures(view, width, height):
    """The render, and one without the relief of the leather and the grips, only for the edges."""
    path = os.path.join(sys.argv[3], f".{view}.png")
    out = []
    for relief, samples in ((1, 32), (0, 6)):
        for m in bpy.data.materials:
            for n in m.node_tree.nodes if m.node_tree else ():
                if n.type == "NORMAL_MAP":
                    n.inputs["Strength"].default_value = relief
        preview.render(path, width, height, samples)
        out.append(Image.open(path).copy())
    os.remove(path)
    return out


def shoot(c, view):
    """The render from where the photograph was taken, twice as large if that is not too many pixels."""
    photos = sys.argv[2]
    preview.hoods("none")
    file, per_mm, origin, right, ahead, plane, distance, eye = VIEWS[c.name][view]
    photo = Image.open(os.path.join(photos, file)).convert("RGB")
    w, h = photo.size
    scale = min(2.0, max(1.0, 2600 / max(w, h)))
    place = lambda v: Vector((v[0], -v[1], v[2]))
    right, ahead = place(right), place(ahead)
    up = ahead.cross(right)
    zero = Vector((0, -c.depth / 2, 0))
    middle = ((w / 2 - origin[0]) / per_mm, (origin[1] - h / 2) / per_mm)
    turn = Matrix((right, up, ahead)).transposed()
    wide = max(w, h) / per_mm
    lens = preview.camera((zero + right * eye[0] + up * eye[1] + ahead * (plane + distance)) / 1000, turn.to_euler(), 2 * math.atan(wide / 2 / distance)).data
    lens.shift_x, lens.shift_y = (middle[0] - eye[0]) / wide, (middle[1] - eye[1]) / wide
    # The studio stands before whichever side is looked at.
    preview.light(strength=0.42)
    nodes = bpy.context.scene.world.node_tree.nodes
    camera_to_studio = Matrix(((1, 0, 0), (0, 0, -1), (0, 1, 0)))  # right, up, towards -> right, -Y, up
    m = Matrix.Rotation(math.pi / 2, 3, "Z") @ camera_to_studio @ turn.transposed()
    nodes["Mapping"].inputs["Rotation"].default_value = m.to_euler()
    made, plain = pictures(view, round(w * scale), round(h * scale))
    return photo.resize(made.size, Image.LANCZOS), made, plain, ""


def sheet(name, photo, made, plain, crop, note=""):
    ground = Image.new("RGB", made.size, "white")
    ground.paste(made, mask=made.getchannel("A"))
    smooth = Image.new("RGB", made.size, "white")
    smooth.paste(plain, mask=plain.getchannel("A"))
    grey = np.asarray(smooth.convert("L").filter(ImageFilter.GaussianBlur(1.2)), dtype=float)
    gy, gx = np.gradient(grey)
    edge = np.clip(np.hypot(gx, gy) / 14, 0, 1)
    alpha = np.asarray(made.getchannel("A"), dtype=float)
    ay, ax = np.gradient(alpha)
    edge = np.maximum(edge, np.clip(np.hypot(ax, ay) / 60, 0, 1))[..., None]
    pale = np.asarray(photo, dtype=float) * 0.75 + 64
    lines = Image.fromarray((pale * (1 - edge) + np.array([225, 0, 0]) * edge).astype("uint8"))
    tiles = [("Photograph", photo), ("Model", ground), ("Blended half and half", Image.blend(photo, ground, 0.5)),
             ("Edges of the model over the photograph", lines)]
    tiles = [(t, i.crop(crop)) for t, i in tiles]
    w, h = tiles[0][1].size
    page = Image.new("RGB", (w * 2 + 30, (h + 40) * 2 + 40), "white")
    d = ImageDraw.Draw(page)
    for k, (t, i) in enumerate(tiles):
        x, y = 10 + (k % 2) * (w + 10), 10 + (k // 2) * (h + 40)
        d.text((x, y), t, fill="black", font_size=22)
        page.paste(i, (x, y + 30))
    d.text((10, page.height - 34), note, fill="black", font_size=20)
    page.save(os.path.join(sys.argv[3], name + ".png"))


def main():
    name = sys.argv[1]
    c = build_camera.build(name)
    for o in bpy.data.objects:  # the lens is open, as in the photographs
        if o.name.startswith("iris_"):
            o.hide_render = True
    for view in sys.argv[4:] or [*VIEWS[name], *ANGLES[name]]:
        for o in bpy.data.objects:
            if o.name.startswith("lens_"):
                o.hide_render = view in BARE.get(name, ())
        photo, made, plain, note = (shoot if view in VIEWS[name] else shoot_angle)(c, view)
        crop = (0, 0, *made.size)
        if view in VIEWS[name]:
            box = made.getchannel("A").getbbox()
            dark = np.argwhere(np.asarray(photo.convert("L")) < 235)
            crop = (max(min(box[0], dark[:, 1].min()) - 30, 0), max(min(box[1], dark[:, 0].min()) - 30, 0),
                    min(max(box[2], dark[:, 1].max()) + 30, made.width), min(max(box[3], dark[:, 0].max()) + 30, made.height))
        sheet(view, photo, made, plain, [int(v) for v in crop], note)


if __name__ == "__main__":
    main()
