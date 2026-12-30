"""The casing every full-block device shares: frame beams, recessed textured panels, five-tone ramps, screws, the
cable plate and the emblem helper.

Everything is painted in *face coordinates*: a 16x16 picture per face as somebody looking at that face sees it
(u to the right, v down; for `up` v runs towards south, for `down` towards north), and a depth d counted from the
face into the block. The boxes cut their textures out of those pictures, so a face is painted as one drawing.

    m = Model(atlas, name)
    case = Casing(m, ramp(c(92, 108, 140)), name)     # frame ramp; panel= another ramp if wanted
    case.pics["north"] ...                            # paint features into the face pictures
    case.frame()                                      # the twelve 1 px beams, 0..16
    case.panel("north", holes=[(u, v, w, h), ...])    # the 14x14 panel set back 1 px, with openings
    case.core()                                       # the floor seen through openings (depth 3 by default)
    case.plate("south")                               # the flush 6x6 cable plate
    case.decal("up", pix, u, v, d=0, tint="all")      # a flat cut-out picture (needs the cutout layer)
    lamp(*case.rect("north", u, v, w, h, d), colour)  # where a lamp of devkit lies
"""
import colorsys

from devkit import Pix, c

FACES = ("north", "south", "west", "east", "up", "down")
GOLD_RAMP = [c(88, 62, 22), c(150, 106, 34), c(214, 164, 56), c(244, 204, 88), c(255, 236, 150)]
SOCKET = c(12, 13, 19)


# ---- colours ----

def _toward(hue, target, amount):
    delta = ((target - hue + 0.5) % 1.0) - 0.5
    return (hue + max(-0.05, min(0.05, delta)) * amount) % 1.0


def ramp(base):
    """Five tones, darkest to lightest, of `base` (which is the middle one): a little warmer in light, a little
    cooler in shade. Neighbouring tones are close: it reads as painted metal."""
    h, s, v = colorsys.rgb_to_hsv(*(x / 255 for x in base[:3]))
    out = []
    for value, sat, target, amount in ((0.66, 1.08, 0.66, 0.5), (0.85, 1.04, 0.66, 0.25), (1.0, 1.0, h, 0.0),
                                       (1.09, 0.95, 0.13, 0.2), (1.19, 0.88, 0.13, 0.4)):
        rgb = colorsys.hsv_to_rgb(_toward(h, target, amount), min(1, s * sat), min(1, v * value))
        out.append(c(*(round(x * 255) for x in rgb)))
    return out


def half(a, b):
    return c(*((x + y) // 2 for x, y in zip(a[:3], b[:3])))


# ---- painting ----

def _mix(seed, n):
    """A fixed pseudo random number: the same picture on every run."""
    value = 2166136261
    for ch in f"{seed}:{n}":
        value = ((value ^ ord(ch)) * 16777619) & 0xFFFFFFFF
    return value >> 7


def metal(pix, x, y, w, h, tones, seed, base=2, edges=True):
    """A plate of material: the tone `base`, soft 2-3 px clusters of the neighbour tones, and a shadow along the top
    and left with light along the bottom (the plate sits in a recess)."""
    lo, mid, hi = tones[max(0, base - 1)], tones[base], tones[min(4, base + 1)]
    pix.rect(x, y, w, h, mid)
    shapes = ((2, 1), (3, 1), (2, 2), (1, 2), (2, 1), (3, 2))
    n = 0
    for cy in range(y, y + h, 3):
        for cx in range(x, x + w, 4):
            r = _mix(seed, n)
            n += 1
            sw, sh = shapes[r % len(shapes)]
            px, py = cx + (r >> 4) % 3, cy + (r >> 8) % 2
            if px >= x + w or py >= y + h:
                continue
            colour = hi if (r >> 12) % 2 else lo
            pix.rect(px, py, min(sw, x + w - px), min(sh, y + h - py), colour)
    if edges and w > 3 and h > 3:
        pix.rect(x, y, w, 1, lo)
        pix.rect(x, y, 1, h, lo)
        pix.rect(x + 1, y + h - 1, w - 1, 1, hi)


def screw(pix, x, y, tones):
    """A 2x2 screw head: lit from the upper left."""
    pix.set(x, y, tones[4])
    pix.set(x + 1, y, tones[2])
    pix.set(x, y + 1, tones[2])
    pix.set(x + 1, y + 1, tones[0])


def vent(pix, x, y, w, tones):
    """A slot 1 px high with a lit lower lip."""
    pix.rect(x, y, w, 1, SOCKET)
    pix.rect(x, y + 1, w, 1, tones[3])


def seam(pix, x, y, w, h, tones):
    """A panel seam: a dark line with a light one beside it. w or h is 1."""
    pix.rect(x, y, w, h, tones[1])
    if h == 1:
        pix.rect(x, y + 1, w, 1, tones[3])
    else:
        pix.rect(x + 1, y, 1, h, tones[3])


def emblem(rows, colours):
    """A cut-out picture from rows of characters: colours maps a character to rgba; others are transparent."""
    pix = Pix(max(len(r) for r in rows), len(rows), (0, 0, 0, 0))
    for y, row in enumerate(rows):
        for x, key in enumerate(row):
            if key in colours:
                pix.set(x, y, colours[key])
    return pix


def shadow(target, rows, u, v, colour, dx=1, dy=1):
    """Paints into a face picture the shadow an emblem (rows, as for emblem(); '.' and ' ' are empty) throws."""
    for y, row in enumerate(rows):
        for x, key in enumerate(row):
            if key not in ". ":
                target.set(u + x + dx, v + y + dy, colour)


def crop(pix, u, v):
    """A material for Model.box which cuts w x h out of `pix` at (u, v), read when the model is written."""
    def paint(w, h):
        out = Pix(w, h, (0, 0, 0, 0))
        for y in range(h):
            for x in range(w):
                out.p[y][x] = pix.p[min(pix.h - 1, v + y)][min(pix.w - 1, u + x)]
        return out
    return paint


def flat(tones, base=1):
    """The material of the walls of a recess."""
    def paint(w, h):
        p = Pix(w, h, tones[base])
        if w > 2:
            p.rect(1, 0, max(1, w // 3), 1, tones[min(4, base + 1)])
        return p
    return paint


# ---- geometry ----

def box_of(face, u, v, w, h, d0, d1):
    """(x0, y0, z0, x1, y1, z1) of the face rectangle from depth d0 to d1."""
    if face == "north":
        return 16 - u - w, 16 - v - h, d0, 16 - u, 16 - v, d1
    if face == "south":
        return u, 16 - v - h, 16 - d1, u + w, 16 - v, 16 - d0
    if face == "west":
        return d0, 16 - v - h, u, d1, 16 - v, u + w
    if face == "east":
        return 16 - d1, 16 - v - h, 16 - u - w, 16 - d0, 16 - v, 16 - u
    if face == "up":
        return u, 16 - d1, v, u + w, 16 - d0, v + h
    return u, d0, 16 - v - h, u + w, d1, 16 - v


def corner_of(face, box):
    """(u, v) of a box's face in that face's picture."""
    x0, y0, z0, x1, y1, z1 = box
    u, v = {"north": (16 - x1, 16 - y1), "south": (x0, 16 - y1), "west": (z0, 16 - y1),
            "east": (16 - z1, 16 - y1), "up": (x0, z0), "down": (x0, 16 - z1)}[face]
    return int(u), int(v)


def rectangles(cells):
    """Splits a set of (u, v) cells into as few rectangles as a greedy walk finds."""
    cells, out = set(cells), []
    while cells:
        v, u = min((v, u) for u, v in cells)
        w = 1
        while (u + w, v) in cells:
            w += 1
        h = 1
        while all((u + i, v + h) in cells for i in range(w)):
            h += 1
        for j in range(h):
            for i in range(w):
                cells.discard((u + i, v + j))
        out.append((u, v, w, h))
    return out


# ---- the casing ----

class Casing:
    def __init__(self, model, frame, seed, panel=None):
        """frame, panel: ramps (ramp()). Every face picture starts with frame and panel painted."""
        self.m, self.frame_tones, self.panel_tones, self.seed = model, frame, panel or frame, seed
        self.pics = {face: self._blank(face) for face in FACES}

    def _blank(self, face):
        f = self.frame_tones
        p = Pix(16, 16, self.panel_tones[2])
        mid = half(self.panel_tones[2], self.panel_tones[3]), half(self.panel_tones[2], self.panel_tones[1])
        for n, (x, y, w, h) in enumerate(((3, 4, 5, 1), (8, 7, 4, 2), (2, 10, 3, 2), (9, 12, 5, 1))):
            shift = _mix(f"{self.seed}/{face}/p", n) % 3 - 1
            p.rect(x + shift, y, w, h, mid[n % 2])
        p.rect(1, 1, 14, 1, self.panel_tones[1])          # the shadow of the upper beam
        p.rect(1, 2, 1, 12, half(self.panel_tones[1], self.panel_tones[2]))
        p.rect(1, 14, 14, 1, half(self.panel_tones[2], self.panel_tones[3]))
        # the beams, one pixel: lighter above than below, in long runs of nearly the same tone
        top, side, bottom = {"up": (3, 3, 3), "down": (1, 1, 1)}.get(face, (3, 2, 2))
        light = half(f[top], f[min(4, top + 1)])
        p.rect(0, 0, 16, 1, f[top])
        p.rect(0, 15, 16, 1, half(f[bottom], f[bottom - 1]))
        p.rect(0, 1, 1, 14, f[side])
        p.rect(15, 1, 1, 14, f[side])
        a = _mix(f"{self.seed}/{face}", 0) % 4
        p.rect(3 + a, 0, 6, 1, light)
        p.rect(8 - a, 15, 5, 1, f[bottom - 1])
        p.rect(0, 4 + a, 1, 5, half(f[side], f[side - 1]))
        p.rect(15, 7 - a, 1, 6, half(f[side], f[side + 1]))
        for x in (0, 15):
            p.set(x, 0, f[min(4, top + 1)])
            p.set(x, 15, f[max(0, bottom - 1)])
        return p

    def slab(self, face, u, v, w, h, d0, d1, paint=None, tint=None, wall=None, skip=""):
        """A box under the face rectangle; its outer face is cut from the face picture (or `paint`), faces on the
        block's surface from their own pictures, the others are `wall`."""
        box = box_of(face, u, v, w, h, d0, d1)
        x0, y0, z0, x1, y1, z1 = box
        outer = {"north": z0 <= 1, "south": z1 >= 15, "west": x0 <= 1, "east": x1 >= 15, "up": y1 >= 15,
                 "down": y0 <= 1}
        faces = {}
        for side in FACES:
            if side == face and paint is not None:
                faces[side] = paint
            elif side == face or outer[side]:
                faces[side] = crop(self.pics[side], *corner_of(side, box))
        self.m.box(*box, wall or flat(self.panel_tones), tint=tint, skip=skip, **faces)
        return self

    def frame(self, omit=()):
        """The twelve beams, 1 x 1 px, flush with the block on all sides. omit: beams of the front to leave out
        ("front_top", "front_bottom", "front_left", "front_right") where a device builds its own door."""
        wall = flat(self.frame_tones)

        def beam(x0, y0, z0, x1, y1, z1):
            if z0 == 0 and z1 == 1:
                # seen from the front the viewer's left is the high x
                side = ("front_left" if x0 == 15 else "front_right") if y1 - y0 == 16 else (
                    "front_top" if y0 == 15 else "front_bottom")
                if side in omit:
                    return
            box = (x0, y0, z0, x1, y1, z1)
            outer = {"north": z0 == 0, "south": z1 == 16, "west": x0 == 0, "east": x1 == 16, "up": y1 == 16,
                     "down": y0 == 0}
            faces = {side: crop(self.pics[side], *corner_of(side, box)) for side, on in outer.items() if on}
            self.m.box(*box, wall, **faces)

        for x in (0, 15):
            for z in (0, 15):
                beam(x, 0, z, x + 1, 16, z + 1)
        for y in (0, 15):
            for z in (0, 15):
                beam(1, y, z, 15, y + 1, z + 1)
            for x in (0, 15):
                beam(x, y, 1, x + 1, y + 1, 15)
        return self

    def panel(self, face, holes=(), d0=1, d1=None, wall=None):
        """The 14x14 plate inside the beams, set back d0, open where `holes` (u, v, w, h in the picture) are.
        d1: how deep the openings go (default: one pixel, two more with holes). wall: the material of their sides.
        The plates of the six sides are mitred (front and back take the whole side, then left and right, then top
        and bottom), so that they never overlap."""
        d1 = d1 or (d0 + 2 if holes else d0 + 1)
        open_ = {(u + i, v + j) for u, v, w, h in holes for i in range(w) for j in range(h)}
        front, side = face in ("north", "south"), face in ("west", "east")
        across, down = (range(1, 15), range(1, 15)) if front else (
            (range(2, 14), range(1, 15)) if side else (range(2, 14), range(2, 14)))
        layers = [(across, down, d0, d0 + 1)]
        if d1 > d0 + 1:
            layers.append((range(2, 14) if front else range(3, 13), range(2, 14) if front or side else range(3, 13),
                           d0 + 1, d1))
        for us, vs, near, far in layers:
            for rect in rectangles({(u, v) for u in us for v in vs} - open_):
                self.slab(face, *rect, near, far, wall=wall)
        return self

    def solid(self, box, wall):
        """A box of the body given by its corners: its faces in the plane of the panels (1 px in) or on the block's
        surface are cut from the face pictures, the others are `wall`. For bodies with shafts cut into them."""
        x0, y0, z0, x1, y1, z1 = box
        shown = {"north": z0 <= 1, "south": z1 >= 15, "west": x0 <= 1, "east": x1 >= 15, "up": y1 >= 15,
                 "down": y0 <= 1}
        faces = {side: crop(self.pics[side], *corner_of(side, box)) for side, on in shown.items() if on}
        self.m.box(*box, wall, **faces)
        return self

    def core(self, floors=None, inset=3):
        """The box behind the panels, seen through their openings. floors: {face: 16x16 picture of the floor}."""
        box = (inset, inset, inset, 16 - inset, 16 - inset, 16 - inset)
        faces = {side: crop(pix, *corner_of(side, box)) for side, pix in (floors or {}).items()}
        self.m.box(*box, flat(self.panel_tones, 0), **faces)
        return self

    def plate_picture(self, face, u=5, v=5):
        """Paints the cable plate into the face picture: the casing's metal a tone darker, one dark socket."""
        p, t = self.pics[face], self.panel_tones
        p.rect(u, v, 6, 6, t[1])
        p.rect(u, v, 6, 1, t[2])
        p.rect(u, v + 5, 6, 1, half(t[1], t[0]))
        p.rect(u + 2, v + 2, 2, 2, SOCKET)
        return t

    def plate(self, face, d1=1):
        """The flush 6x6 cable plate in the middle of a side."""
        t = self.plate_picture(face)
        self.slab(face, 5, 5, 6, 6, 0, d1, wall=flat(t))
        return self

    def decal(self, face, pix, u, v, d=1, tint=None, lift=0.02):
        """A flat cut-out picture just above depth d, one face only."""
        box = list(box_of(face, u, v, pix.w, pix.h, d, d))
        axis = {"west": 0, "east": 0, "down": 1, "up": 1, "north": 2, "south": 2}[face]
        sign = 1 if face in ("east", "up", "south") else -1
        box[axis] = box[axis + 3] = round(box[axis] + sign * lift, 3)
        skip = " ".join(f for f in ("down", "up", "north", "south", "west", "east") if f != face)
        self.m.box(*box, lambda w, h: pix, tint=tint, skip=skip)
        return self

    def rect(self, face, u, v, w, h, d=1):
        """(face, x0, y0, z0, x1, y1, z1) flat at depth d, as devkit.lamp takes it."""
        return (face, *box_of(face, u, v, w, h, d, d))
