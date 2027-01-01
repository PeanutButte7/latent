"""Paints the studio the camera stands in, as an equirectangular .hdr, for Filament's cmgen.

One large soft light above, a broad one from the left, a tall narrow one from the right for the edge
of the metal, two tall ones behind for a rim that sets the black body off from a page nearly as dark, and
a dim room. No photograph involved. See README.md.
"""

import os
import sys

import numpy as np


def studio(width=1024):
    height = width // 2
    v, u = np.mgrid[0:height, 0:width]
    lat = (0.5 - (v + 0.5) / height) * np.pi
    # Azimuth 0 is where the viewer stands, positive to the viewer's right.
    az = ((u + 0.5) / width - 0.5) * 2 * np.pi
    d = np.stack([np.sin(az) * np.cos(lat), np.sin(lat), np.cos(az) * np.cos(lat)], -1)

    up = d[..., 1]
    room = 0.10 + 0.16 * np.clip(up + 0.25, 0, 1) - 0.05 * np.clip(-up, 0, 1)
    light = room[..., None] * np.array([0.97, 0.99, 1.04])

    def softbox(azimuth, elevation, w, h, power, color=(1, 1, 1), feather=0.12):
        """A rectangle of light of [w] x [h] at distance 1, facing the middle; brighter at its centre."""
        a, e = np.radians(azimuth), np.radians(elevation)
        n = np.array([np.sin(a) * np.cos(e), np.sin(e), np.cos(a) * np.cos(e)])
        right = np.array([np.cos(a), 0, -np.sin(a)])
        top = np.cross(n, right)
        facing = d @ n
        safe = np.maximum(facing, 1e-3)
        x, y = np.abs(d @ right) / safe / (w / 2), np.abs(d @ top) / safe / (h / 2)
        inside = np.clip((1 - np.maximum(x, y)) / feather, 0, 1)
        inside = inside * inside * (3 - 2 * inside) * (facing > 0)
        glow = power * inside * (1 - 0.25 * np.clip(x * x + y * y, 0, 2) / 2)
        return glow[..., None] * np.array(color)

    light = light + softbox(-10, 72, 2.6, 1.7, 5.0, (1.0, 0.985, 0.96))
    light = light + softbox(-62, 24, 1.3, 1.5, 4.2, (1.0, 0.98, 0.95))
    light = light + softbox(68, 18, 0.45, 1.9, 5.5, (0.95, 0.98, 1.0))
    light = light + softbox(14, 26, 1.5, 0.55, 2.2)
    light = light + softbox(150, 35, 1.2, 1.2, 3.0, (0.95, 0.98, 1.0))
    light = light + softbox(-140, 25, 1.0, 1.6, 2.4)
    # The rim. From far enough behind to touch only what turns away from the viewer.
    light = light + softbox(132, 14, 0.45, 2.4, 6.5, (0.95, 0.98, 1.0))
    light = light + softbox(-132, 14, 0.45, 2.4, 6.5, (0.95, 0.98, 1.0))
    return light.astype(np.float32)


def write_hdr(path, rgb):
    """Radiance RGBE without compression, which every reader takes."""
    peak = rgb.max(-1)
    mantissa, exponent = np.frexp(peak)
    scale = np.where(peak > 1e-32, mantissa * 256 / np.maximum(peak, 1e-32), 0)
    rgbe = np.zeros((*peak.shape, 4), np.uint8)
    rgbe[..., :3] = np.clip(rgb * scale[..., None], 0, 255)
    rgbe[..., 3] = np.where(peak > 1e-32, exponent + 128, 0)
    with open(path, "wb") as f:
        f.write(b"#?RADIANCE\nFORMAT=32-bit_rle_rgbe\n\n")
        f.write(f"-Y {rgb.shape[0]} +X {rgb.shape[1]}\n".encode())
        f.write(rgbe.tobytes())


if __name__ == "__main__":
    out = sys.argv[1]
    os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
    write_hdr(out, studio())
