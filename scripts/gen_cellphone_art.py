#!/usr/bin/env python3
"""The cellphone item: a slim 3D handset with rounded corners, its two faces and its sides, and how it is held.
Usage: gen_cellphone_art.py

The screen is the model's south face (what the inventory and the holder see), the camera its north face. The two
faces are painted at two texels a model pixel (32x32 textures), so that the screen can carry a clock and apps.
"""
import json
import random

from gen_end_lib import ASSETS, box, rgb
from gen_icons import png

CLEAR = (0, 0, 0, 0)
W, H = 16, 28          # a face in texels; it sits at (8, 2) of its 32x32 texture


def shade(colour, by):
    """A tone of the colour: lighter ones go warm, darker ones cool."""
    r, g, b = colour[:3]
    warm = (1.06, 1.0, 0.92) if by > 0 else (0.94, 0.98, 1.08)
    return tuple(max(0, min(255, int((c + by) * k))) for c, k in zip((r, g, b), warm)) + (255,)


class Face:
    def __init__(self):
        self.p = [[CLEAR] * 32 for _ in range(32)]

    def put(self, x, y, colour, w=1, h=1):
        for v in range(y, y + h):
            for u in range(x, x + w):
                self.p[v + 2][u + 8] = colour

    def save(self, name):
        data = bytearray(c for row in self.p for pixel in row for c in pixel)
        (ASSETS / f"textures/item/{name}.png").write_bytes(png(32, 32, data))


def front():
    f = Face()
    rim, rim_hi, rim_lo, bezel = rgb(0x4A5160), rgb(0x8C95A6), rgb(0x2C313C), rgb(0x0B0E14)
    f.put(0, 0, bezel, W, H)
    f.put(0, 0, rim, 1, H)
    f.put(W - 1, 0, rim_lo, 1, H)
    f.put(0, 0, rim_hi, W, 1)
    f.put(0, H - 1, rim_lo, W, 1)
    f.put(0, 1, rim_hi, 1, 6)
    # the ear piece and the front camera in the top bezel
    f.put(6, 1, rgb(0x4A5160), 4, 1)
    f.put(11, 1, rgb(0x2E5A8C))
    # the screen: 14 x 24, a wallpaper which fades from blue to teal; what it shows is 12 wide, so that a column of
    # wallpaper is left clear at each side
    sx, sy = 1, 2
    top, bottom = (0x1C, 0x2A, 0x58), (0x14, 0x3E, 0x52)
    for v in range(24):
        t = v / 23
        f.put(sx, sy + v, tuple(int(a + (b - a) * t) for a, b in zip(top, bottom)) + (255,), 14, 1)

    def s(x, y, colour, w=1, h=1):
        f.put(sx + 1 + x, sy + y, colour, w, h)

    white, pale = rgb(0xFFFFFF), rgb(0xA9C4EC)
    # status bar: signal bars at the left, the battery at the right
    for x, y, h in ((1, 1, 1), (3, 0, 2)):
        s(x, y, pale, 1, h)
    s(8, 0, pale, 3, 2)
    s(9, 0, rgb(0x6CE070), 2, 2)
    s(11, 1, pale)
    # the clock, 9:41
    digits = {"9": ["###", "#.#", "###", "..#", "###"], "4": ["#.#", "#.#", "###", "..#", "..#"],
              "1": [".#", "##", ".#", ".#", ".#"]}
    for char, x in (("9", 0), ("4", 6), ("1", 10)):
        for v, row in enumerate(digits[char]):
            for u, c in enumerate(row):
                if c == "#":
                    s(x + u, 3 + v, white)
    s(4, 4, white)
    s(4, 6, white)
    # six apps, two across and three down: each a sign in its own colour, five texels by four
    apps = [(0x45D868, ["###..", "##...", "##.##", "..###"]),     # call: a handset
            (0xFFA62B, ["#####", "##.##", "#.#.#", "#####"]),     # mail: an envelope
            (0x4DB4FF, [".###.", "#.#.#", "#####", ".###."]),     # web: a globe
            (0xE8EEF8, ["#####", "#####", "#####", ".#..."]),     # messages: a speech bubble
            (0xFF5A4E, [".##..", "#####", "##.##", "#####"]),     # camera
            (0xC77BFF, ["..###", "..#..", "###..", "###.."])]     # music: a note
    for i, (value, sign) in enumerate(apps):
        x, y = i % 2 * 7, 9 + i // 2 * 5
        for v, row in enumerate(sign):
            for u, c in enumerate(row):
                if c == "#":
                    s(x + u, y + v, rgb(value))
    s(3, 23, pale, 6, 1)                                       # home bar
    f.save("cellphone_front")


def back():
    f = Face()
    base = rgb(0x4E5A72)
    f.put(0, 0, base, W, H)
    rnd = random.Random(7)
    for _ in range(9):                                        # soft clusters, as brushed metal has
        x, y = rnd.randrange(1, W - 3), rnd.randrange(1, H - 2)
        f.put(x, y, shade(base, rnd.choice((5, -5))), rnd.choice((2, 3)), 1)
    f.put(0, 0, shade(base, 48), W, 1)
    f.put(0, 0, shade(base, 28), 1, H)
    f.put(1, 1, shade(base, 16), W - 2, 1)
    f.put(W - 1, 0, shade(base, -24), 1, H)
    f.put(0, H - 1, shade(base, -34), W, 1)
    # the camera: a raised dark plate with a large lens and the flash beside it
    plate, edge = rgb(0x1C212C), rgb(0x8C95A6)
    f.put(2, 2, edge, 8, 8)
    f.put(3, 3, plate, 7, 7)
    f.put(4, 4, rgb(0x080A10), 5, 5)
    f.put(5, 5, rgb(0x24508C), 3, 3)
    f.put(5, 5, rgb(0x9CD8FF))
    f.put(11, 3, rgb(0xFFE9A0), 2, 2)
    # the maker's sign: a ring with a cable through it
    teal = rgb(0x5FD8D0)
    for x, y, w, h in ((6, 14, 4, 1), (5, 15, 1, 4), (10, 15, 1, 4), (6, 19, 4, 1)):
        f.put(x, y, teal, w, h)
    f.put(3, 17, shade(teal, -40), 3, 1)
    f.put(10, 17, shade(teal, -40), 3, 1)
    f.put(7, 16, teal, 2, 3)
    f.put(1, 22, shade(base, -22), W - 2, 1)                   # a seam above the lower cap
    f.put(1, 23, shade(base, 20), W - 2, 1)
    f.put(5, 25, shade(base, -34), 6, 1)
    f.save("cellphone_back")


def side():
    """The frame seen from the side: texels 0..3 across the thickness. Left column has the volume rocker, the
    next one (from texel 4) the power key."""
    p = [[rgb(0x2E333F)] * 32 for _ in range(32)]
    for v in range(32):
        for u in range(32):
            p[v][u] = [rgb(0x656E80), rgb(0x3C4350), rgb(0x2A2F3A)][u % 4] if u % 4 < 3 else rgb(0x2A2F3A)
    for v0, v1, u0 in ((8, 11, 0), (13, 16, 0), (10, 15, 4)):
        for v in range(v0, v1):
            p[v][u0 + 1] = rgb(0xB4BCCB)
    data = bytearray(c for row in p for pixel in row for c in pixel)
    (ASSETS / "textures/item/cellphone_side.png").write_bytes(png(32, 32, data))


Z0, Z1 = 7, 8.5


def elements():
    out = []
    for x0, x1, y0, y1, faces in ((4.5, 11.5, 1, 15, ("north", "south", "up", "down", "west", "east")),
                                  (4, 4.5, 1.5, 14.5, ("north", "south", "up", "down", "west")),
                                  (11.5, 12, 1.5, 14.5, ("north", "south", "up", "down", "east"))):
        per = {"north": "back", "south": "front"}
        uv = {}
        for face in ("west", "east"):                          # power on the right of whoever looks at the screen
            start = 0 if face == "west" else 2
            uv[face] = [start, 16 - y1, start + 1.5, 16 - y0]
        for face in ("up", "down"):
            uv[face] = [0.5, 0.5, 1, 1]
        element = box([x0, y0, Z0], [x1, y1, Z1], "side", faces=faces, per=per, uv=uv)
        for data in element["faces"].values():
            data.pop("cullface", None)
        out.append(element)
    return out


def held(rotation, translation, scale):
    return {"rotation": rotation, "translation": translation, "scale": [scale] * 3}


# The hand's own place is 0.56 right, 0.52 down and 0.72 out from the eye, and the hand is drawn with a 70 degree
# view, so the bottom of the screen is 0.50 below the eye at that depth. A phone 14 pixels long at this scale is
# 0.44 blocks tall; with its middle 2 pixels above the hand's place its lowest quarter is below the edge.
FIRST = held([-14, -10, 3], [0.9, 2.0, 0], 0.5)
# In the third person the item's y points forward, z up the arm, and the origin is the front lower edge of the
# fist. The phone's lower end lies inside the fist and it comes out of the upper front, the fist showing below.
THIRD = held([40, 0, 0], [0, -0.1, 2.8], 0.45)

DISPLAY = {
    "gui": held([0, 0, 0], [0, 0, 0], 1.0),
    "firstperson_righthand": FIRST,
    "thirdperson_righthand": THIRD,
    "ground": held([0, 0, 0], [0, 2, 0], 0.5),
    "fixed": held([0, 180, 0], [0, 0, 0], 0.9),
    "head": held([0, 180, 0], [0, 13, 7], 1.0),
}


def model():
    textures = {"front": "item/cellphone_front", "back": "item/cellphone_back", "side": "item/cellphone_side"}
    out = {"gui_light": "front",
           "textures": {"particle": "trunkline:item/cellphone_side",
                        **{k: "trunkline:" + v for k, v in textures.items()}},
           "elements": elements(), "display": DISPLAY}
    (ASSETS / "models/item/cellphone.json").write_text(json.dumps(out, indent=1) + "\n")


if __name__ == "__main__":
    front()
    back()
    side()
    model()
    (ASSETS / "textures/item/cellphone.png").unlink(missing_ok=True)
