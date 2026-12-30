#!/usr/bin/env python3
"""Draws the greyscale jacket layers of the cables, from the cable textures. Run after gen_cable_art.py, which calls it."""
import struct
import zlib
from pathlib import Path

from gen_icons import png

ASSETS = Path(__file__).resolve().parent.parent / "common/src/main/resources/assets/trunkline"
BLOCK = ASSETS / "textures/block"
def read(path):
    """The pixels of a 16x16 RGBA PNG."""
    data = path.read_bytes()
    at, packed = 8, b""
    while at < len(data):
        size = struct.unpack(">I", data[at:at + 4])[0]
        if data[at + 4:at + 8] == b"IDAT":
            packed += data[at + 8:at + 8 + size]
        at += 12 + size
    raw, rows, before = zlib.decompress(packed), [], [0] * 64
    for y in range(16):
        kind, line = raw[y * 65], list(raw[y * 65 + 1:y * 65 + 65])
        for i in range(64):
            a = line[i - 4] if i >= 4 else 0
            b, c = before[i], before[i - 4] if i >= 4 else 0
            p = a + b - c
            paeth = a if abs(p - a) <= min(abs(p - b), abs(p - c)) else b if abs(p - b) <= abs(p - c) else c
            line[i] = (line[i] + (0, a, b, (a + b) // 2, paeth)[kind]) & 255
        rows.append(line)
        before = line
    return [[tuple(row[x * 4:x * 4 + 4]) for x in range(16)] for row in rows]


def jacket(name, is_jacket):
    """Writes <name>_jacket.png: the jacket's pixels in grey, the rest clear."""
    pixels = read(BLOCK / f"{name}.png")
    lum = {(x, y): 0.3 * r + 0.59 * g + 0.11 * b for y, row in enumerate(pixels)
           for x, (r, g, b, _) in enumerate(row) if is_jacket(x, y, (r, g, b))}
    mean = sum(lum.values()) / len(lum)
    out = []
    for y in range(16):
        for x in range(16):
            if (x, y) in lum:
                grey = max(0, min(255, round(205 + (lum[x, y] - mean) * 1.6)))
                out += [grey, grey, grey, 255]
            else:
                out += [0, 0, 0, 0]
    (BLOCK / f"{name}_jacket.png").write_bytes(png(16, 16, out))


def textures():
    jacket("copper_cable", lambda x, y, c: c[0] < 0xB0)
    jacket("fiber_cable", lambda x, y, c: c[1] < 0x90)
    for name in ("copper", "fiber"):
        jacket(f"{name}_cable_collar", lambda x, y, c: True)
        jacket(f"{name}_cable_end", lambda x, y, c: not (6 <= x <= 9 and 6 <= y <= 9))
        jacket(f"{name}_cable_joint", lambda x, y, c: not (7 <= x <= 8 and 7 <= y <= 8))
    jacket("patch_cable", lambda x, y, c: True)
    # A plug stays metal but for a ring in the cable's colour.
    jacket("cable_plug", lambda x, y, c: y == 0)


def main():
    textures()


if __name__ == "__main__":
    main()
