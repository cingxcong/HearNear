#!/usr/bin/env python3
"""Generate HearNear PNG icons with only the Python standard library.

The mark matches icons/icon.svg: a cream sound dot and two right-hand arcs on
a deep teal rounded square.
"""
import math
import struct
import sys
import zlib
from pathlib import Path

OUT = Path(__file__).resolve().parent.parent / "web" / "icons"


def clamp01(v):
    return 0.0 if v < 0.0 else (1.0 if v > 1.0 else v)


def smooth_cover(distance):
    return clamp01(0.5 - distance)


def blend(dst, src, alpha):
    if alpha <= 0.0:
        return dst
    return tuple(dst[i] * (1.0 - alpha) + src[i] * alpha for i in range(3))


def render(size, maskable=False):
    """Returns RGBA bytes, top row first."""
    scale = size / 512.0
    ss = 2  # 2x2 supersampling for clean edges
    W = size * ss
    # normalized design coordinates
    mark_scale = 0.76 if maskable else 1.0
    cx_mark = 256.0
    cy_mark = 256.0

    def mx(x):
        return cx_mark + (x - 256.0) * mark_scale

    def my(y):
        return cy_mark + (y - 256.0) * mark_scale

    dot_c = (mx(214.0) * scale * ss, my(256.0) * scale * ss)
    dot_r = 36.0 * mark_scale * scale * ss
    arcs = []
    for radius in (90.0, 146.0, 204.0):
        arcs.append((mx(214.0) * scale * ss, my(256.0) * scale * ss,
                     radius * mark_scale * scale * ss,
                     13.0 * mark_scale * scale * ss,
                     math.radians(48.0)))
    corner = (128.0 * scale * ss if not maskable else 0.0)
    half = W / 2.0
    cream = (1.0, 0.969, 0.910)
    bg_top = (0x12 / 255.0, 0x83 / 255.0, 0x88 / 255.0)
    bg_bot = (0x07 / 255.0, 0x56 / 255.0, 0x5B / 255.0)

    # Accumulate supersampled pixels.
    acc = [[0.0, 0.0, 0.0, 0.0] for _ in range(size * size)]

    for sy in range(W):
        py = sy + 0.5
        for sx in range(W):
            px = sx + 0.5

            # rounded-square background coverage (SDF, supersampled)
            if maskable:
                bg_cov = 1.0
            else:
                qx = max(abs(px - half) - (half - corner), 0.0)
                qy = max(abs(py - half) - (half - corner), 0.0)
                d = math.hypot(qx, qy) - corner
                bg_cov = smooth_cover(d)

            color = (0.0, 0.0, 0.0)
            alpha = 0.0
            if bg_cov > 0.0:
                t = clamp01(py / W)
                color = tuple(bg_top[i] * (1.0 - t) + bg_bot[i] * t for i in range(3))
                alpha = bg_cov

            # mark
            cov_mark = smooth_cover(math.hypot(px - dot_c[0], py - dot_c[1]) - dot_r)
            for ax, ay, radius, halfw, max_ang in arcs:
                dx = px - ax
                dy = py - ay
                ang = math.atan2(dy, dx)
                if ang < -max_ang:
                    ang = -max_ang
                elif ang > max_ang:
                    ang = max_ang
                nx = ax + radius * math.cos(ang)
                ny = ay + radius * math.sin(ang)
                d_arc = math.hypot(px - nx, py - ny) - halfw
                c = smooth_cover(d_arc)
                if c > cov_mark:
                    cov_mark = c
            if cov_mark > 0.0:
                color = tuple(color[i] * (1.0 - cov_mark) + cream[i] * cov_mark for i in range(3))
                alpha = max(alpha, cov_mark * (bg_cov if not maskable else 1.0))

            # box-downsample into output accumulator
            ox, oy = sx // ss, sy // ss
            cell = acc[oy * size + ox]
            cell[0] += color[0]
            cell[1] += color[1]
            cell[2] += color[2]
            cell[3] += alpha

    n = float(ss * ss)
    rows = bytearray()
    for y in range(size):
        rows.append(0)  # PNG filter: None
        for x in range(size):
            r, g, b, a = acc[y * size + x]
            r, g, b, a = r / n, g / n, b / n, a / n
            if a > 1e-6:
                # un-premultiply: accumulation already blends against black, so recover straight RGB
                r, g, b = r / a, g / a, b / a
            rows.extend((
                int(round(clamp01(r) * 255)),
                int(round(clamp01(g) * 255)),
                int(round(clamp01(b) * 255)),
                int(round(clamp01(a) * 255)),
            ))
    return bytes(rows)


def write_png(path, size, pixels):
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    raw = pixels
    png = b"\x89PNG\r\n\x1a\n"
    png += chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(raw, 9))
    png += chunk(b"IEND", b"")
    path.write_bytes(png)


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    jobs = [
        ("icon-192.png", 192, False),
        ("icon-512.png", 512, False),
        ("icon-512-maskable.png", 512, True),
        ("apple-touch-icon.png", 180, True),
    ]
    only = sys.argv[1:] or [j[0] for j in jobs]
    for name, size, maskable in jobs:
        if name not in only:
            continue
        path = OUT / name
        write_png(path, size, render(size, maskable))
        print(f"wrote {path} ({path.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
