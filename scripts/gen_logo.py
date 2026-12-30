#!/usr/bin/env python3
"""Writes the logo: art/logo/ and the mod icon.

The mark is the crossing on the router's top, as arrows: pale, with one teal outline, on the router's slate tile.
It is drawn on a grid of 32 and only ever enlarged by whole numbers; 16 pixels has its own drawing without the
outline. Stdlib only; the PNGs carry no metadata.
Usage: gen_logo.py [--sheet FILE]    --sheet also writes a picture of it at its sizes, on dark and light
"""
import pathlib
import struct
import sys
import zlib

from gen_icons import png

ROOT = pathlib.Path(__file__).resolve().parent.parent
OUT = ROOT / "art/logo"
MOD_ICON = ROOT / "common/src/main/resources/trunkline_icon.png"
NAME, TAGLINE = "Trunkline", "The internet, in Minecraft"


def rgb(r, g, b, a=255):
    return (r, g, b, a)


PALE, TEAL = rgb(228, 255, 255), rgb(46, 196, 208)
TILE, RIM = rgb(36, 47, 76), rgb(94, 112, 148)
NIGHT, PAPER = rgb(19, 24, 37), rgb(244, 246, 250)
INK_ON_DARK, INK_ON_LIGHT = rgb(232, 250, 252), rgb(38, 50, 80)


class Image:
    def __init__(self, w, h, colour=(0, 0, 0, 0)):
        self.w, self.h = w, h
        self.px = [[colour] * w for _ in range(h)]

    def set(self, x, y, colour):
        if 0 <= x < self.w and 0 <= y < self.h and colour[3]:
            self.px[y][x] = colour

    def rect(self, x, y, w, h, colour):
        for j in range(y, y + h):
            for i in range(x, x + w):
                self.set(i, j, colour)

    def paste(self, other, x, y, scale=1):
        for j, row in enumerate(other.px):
            for i, colour in enumerate(row):
                if colour[3]:
                    self.rect(x + i * scale, y + j * scale, scale, scale, colour)

    def bytes(self):
        return png(self.w, self.h, bytearray(v for row in self.px for p in row for v in p))

    def save(self, path):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(self.bytes())


def hexcolour(c):
    return "#%02x%02x%02x" % c[:3]


def svg(w, h, shapes):
    # A hair of stroke in the fill's colour closes the seams between neighbouring shapes.
    body = "".join('<path fill="{0}" stroke="{0}" d="M{1}z"/>'.format(
        hexcolour(colour), " ".join(f"{x} {y}" for x, y in points)) for points, colour in shapes)
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w} {h}" width="{w * 8}" height="{h * 8}" '
            f'stroke-width="0.08" shape-rendering="geometricPrecision">{body}</svg>\n')


def pixel_svg(image):
    shapes = []
    for y, row in enumerate(image.px):
        x = 0
        while x < image.w:
            end = x + 1
            while end < image.w and row[end] == row[x]:
                end += 1
            if row[x][3]:
                shapes.append(([(x, y), (end, y), (end, y + 1), (x, y + 1)], row[x]))
            x = end
    return svg(image.w, image.h, shapes)


# ---- the mark ----

def tile(size, rim, cut):
    """The slate tile, its corners cut back in steps."""
    image = Image(size, size)
    for y in range(size):
        for x in range(size):
            dx, dy = min(x, size - 1 - x), min(y, size - 1 - y)
            if dx + dy >= cut:
                image.set(x, y, RIM if min(dx, dy) < rim or dx + dy < cut + rim else TILE)
    return image


def arrows(size, heads, shaft, margin):
    """The cells of four arrows from the middle: `heads` are the widths from tip to base, `margin` the tip."""
    up = set()
    for row in range(margin, size // 2):
        width = heads[row - margin] if row - margin < len(heads) else shaft
        up.update((x, row) for x in range((size - width) // 2, (size + width) // 2))
    far = size - 1
    return {cell for x, y in up for cell in ((x, y), (x, far - y), (y, x), (far - y, x))}


def corner_marks(image, cells):
    """The same mark in all four corners, given for the top left one."""
    far = image.w - 1
    for x, y in cells:
        for spot in ((x, y), (far - x, y), (x, far - y), (far - x, far - y)):
            image.set(*spot, TEAL)


def mark_32():
    image = tile(32, 2, 2)
    cross = arrows(32, (2, 4, 6, 8), 4, 4)
    outline = {(x + dx, y + dy) for x, y in cross for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1))} - cross
    for cell in outline:
        image.set(*cell, TEAL)
    for cell in cross:
        image.set(*cell, PALE)
    corner_marks(image, [(x, y) for x in range(5, 9) for y in range(5, 9) if x >= 7 or y >= 7])
    return image


def mark_16():
    """Drawn for the size: no outline, which would only blur."""
    image = tile(16, 1, 1)
    for cell in arrows(16, (2, 4, 6), 2, 1):
        image.set(*cell, PALE)
    corner_marks(image, ((3, 2), (2, 3), (3, 3)))
    return image


def mark(size):
    """The mark at size x size pixels: 16, or a whole multiple of 32."""
    if size == 16:
        return mark_16()
    assert size % 32 == 0, size
    image = Image(size, size)
    image.paste(mark_32(), 0, 0, size // 32)
    return image


# ---- lettering ----

# 5x9 pixel letters of our own: rows 0-6 stand on the baseline, rows 7-8 hang below it.
GLYPHS = {
    "A": ".###.|#...#|#...#|#####|#...#|#...#|#...#",
    "B": "####.|#...#|#...#|####.|#...#|#...#|####.",
    "C": ".####|#....|#....|#....|#....|#....|.####",
    "M": "#...#|##.##|#.#.#|#.#.#|#...#|#...#|#...#",
    "T": "#####|..#..|..#..|..#..|..#..|..#..|..#..",
    "a": "....|....|.##.|...#|.###|#..#|.###",
    "c": "....|....|.###|#...|#...|#...|.###",
    "e": "....|....|.##.|#..#|####|#...|.###",
    "f": ".##|#..|###|#..|#..|#..|#..",
    "h": "#...|#...|###.|#..#|#..#|#..#|#..#",
    "i": "#|.|#|#|#|#|#",
    "k": "#...|#...|#..#|#.#.|##..|#.#.|#..#",
    "l": "#.|#.|#.|#.|#.|#.|.#",
    "n": "....|....|###.|#..#|#..#|#..#|#..#",
    "r": "...|...|#.#|##.|#..|#..|#..",
    "t": ".#.|.#.|###|.#.|.#.|.#.|..#",
    "u": "....|....|#..#|#..#|#..#|#..#|.###",
    ",": "..|..|..|..|..|..|.#|#.",
    " ": "..|..|..",
}


def lettering(text, colour):
    """The text in font pixels, one empty column between letters, 9 rows."""
    glyphs = [GLYPHS[ch].split("|") for ch in text]
    image = Image(sum(len(g[0]) + 1 for g in glyphs) - 1, 9)
    x = 0
    for glyph in glyphs:
        for y, row in enumerate(glyph):
            for i, ch in enumerate(row):
                if ch == "#":
                    image.set(x + i, y, colour)
        x += len(glyph[0]) + 1
    return image


def wordmark(ink, unit=16):
    """Mark and name side by side; `unit` is the size of one letter pixel."""
    icon, word = mark(unit * 8), lettering(NAME, ink)
    image = Image(icon.w + unit * 2 + word.w * unit, icon.h)
    image.paste(icon, 0, 0)
    image.paste(word, icon.w + unit * 2, (icon.h - 7 * unit) // 2, unit)
    return image


def social():
    image = Image(1200, 630, NIGHT)
    icon, word, line = mark(384), lettering(NAME, INK_ON_DARK), lettering(TAGLINE, rgb(126, 214, 228))
    left = (1200 - (384 + 56 + word.w * 13)) // 2
    image.paste(icon, left, 72)
    image.paste(word, left + 440, 72 + (384 - 7 * 13) // 2, 13)
    image.paste(line, (1200 - line.w * 7) // 2, 510, 7)
    return image


def icon_file(images):
    """A .ico holding pngs."""
    blobs = [image.bytes() for image in images]
    head = struct.pack("<HHH", 0, 1, len(blobs))
    at = 6 + 16 * len(blobs)
    for image, blob in zip(images, blobs):
        head += struct.pack("<BBBBHHII", image.w % 256, image.h % 256, 0, 0, 1, 32, len(blob), at)
        at += len(blob)
    return head + b"".join(blobs)


def tab(image, x, y, scale, dark):
    """A browser tab as it might look: the favicon, the title and a close cross."""
    bar, face, ink = ((rgb(30, 31, 34), rgb(53, 54, 58), rgb(232, 234, 237)) if dark
                      else (rgb(214, 217, 222), rgb(255, 255, 255), rgb(40, 42, 46)))
    image.rect(x, y, 240 * scale, 40 * scale, bar)
    image.rect(x + 8 * scale, y + 6 * scale, 190 * scale, 34 * scale, face)
    image.paste(mark(16 * scale), x + 18 * scale, y + 15 * scale)
    image.paste(lettering(NAME, ink), x + 42 * scale, y + 19 * scale, scale)
    for i in range(8):
        for cell in ((i, i), (i, 7 - i)):
            image.rect(x + (176 + cell[0]) * scale, y + (19 + cell[1]) * scale, scale, scale, ink)


def sheet(path):
    image = Image(1200, 900, rgb(206, 210, 220))
    for column, (ground, ink) in enumerate(((NIGHT, INK_ON_DARK), (PAPER, INK_ON_LIGHT))):
        x = 30 + column * 585
        image.rect(x, 30, 555, 660, ground)
        image.paste(mark(384), x + 85, 60)
        for size, left in ((64, 150), (32, 290), (16, 390)):
            image.paste(mark(size), x + left, 540 - size)
        word = wordmark(ink, 8)
        image.paste(word, x + (555 - word.w) // 2, 590)
        tab(image, x + 37, 720, 2, column == 0)
        tab(image, x + 157, 830, 1, column == 0)
    image.save(path)


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "trunkline.svg").write_text(pixel_svg(mark_32()))
    for size in (1024, 512, 256, 128, 64, 32, 16):
        mark(size).save(OUT / f"trunkline-{size}.png")
    (OUT / "favicon.ico").write_bytes(icon_file([mark(size) for size in (16, 32, 64)]))
    # "dark" is the word mark for dark backgrounds, "light" the one for light backgrounds.
    for name, ink in (("dark", INK_ON_DARK), ("light", INK_ON_LIGHT)):
        wordmark(ink).save(OUT / f"wordmark-{name}.png")
        (OUT / f"wordmark-{name}.svg").write_text(pixel_svg(wordmark(ink, 8)))
    social().save(OUT / "social.png")
    mark(256).save(MOD_ICON)
    if "--sheet" in sys.argv:
        sheet(pathlib.Path(sys.argv[sys.argv.index("--sheet") + 1]))


if __name__ == "__main__":
    main()
