"""Tools for scripts/gen_devices.py: pixel painting, boxes with one texel a pixel, atlases, lamps, block states.

Every face of every box gets its own rectangle, painted at exactly its size with a bevel, and packed into the
16x16 sheets of its device (textures/block/device/<device>_<n>.png). So nothing is ever stretched.
"""
import json
import pathlib
import random
import shutil

from gen_icons import png

ASSETS = pathlib.Path(__file__).resolve().parent.parent / "common/src/main/resources/assets/trunkline"
FACES = ("down", "up", "north", "south", "west", "east")


# ---- colours and pictures ----

def c(r, g, b, a=255):
    return (r, g, b, a)


def add(colour, d):
    return tuple(max(0, min(255, v + d)) for v in colour[:3]) + (colour[3],)


def mix(a, b, t):
    return tuple(round(a[i] + (b[i] - a[i]) * t) for i in range(4))


class Pix:
    """A small picture, painted in the coordinates of the face as someone looking at it sees it."""

    def __init__(self, w, h, colour):
        self.w, self.h = w, h
        self.p = [[colour] * w for _ in range(h)]

    def set(self, x, y, colour):
        if 0 <= x < self.w and 0 <= y < self.h:
            self.p[y][x] = colour

    def rect(self, x, y, w, h, colour):
        for j in range(y, y + h):
            for i in range(x, x + w):
                self.set(i, j, colour)

    def bevel(self, light=14, dark=-16):
        """Light from the upper left: what makes a flat face read as a machined part."""
        w, h = self.w, self.h
        if h > 2:
            for x in range(w):
                self.p[0][x] = add(self.p[0][x], light)
                self.p[h - 1][x] = add(self.p[h - 1][x], dark)
        if w > 2:
            for y in range(h):
                self.p[y][0] = add(self.p[y][0], light // 2)
                self.p[y][w - 1] = add(self.p[y][w - 1], dark // 2)
        return self

    def grain(self, seed, d=2):
        rnd = random.Random(seed)
        for y in range(self.h):
            for x in range(self.w):
                self.p[y][x] = add(self.p[y][x], rnd.choice((-d, 0, 0, d)))
        return self


# the family's materials
SLATE = c(60, 66, 80)
SLATE_D = c(42, 47, 58)
BLACK = c(17, 19, 25)
STEEL = c(142, 151, 166)
STEEL_D = c(100, 108, 122)
RADIO = c(212, 218, 228)
RADIO_D = c(168, 176, 190)
GOLD = c(232, 190, 72)
TRIM = c(232, 232, 232)      # greyscale: tinted with the device's accent
GLASS = c(28, 52, 60)
CAPTION = c(196, 202, 212)


def plain(colour, light=14, dark=-16, grain=2):
    def paint(w, h):
        return Pix(w, h, colour).grain(w * 31 + h + sum(colour), grain).bevel(light, dark)
    return paint


slate = plain(SLATE)
slate_d = plain(SLATE_D, 10, -10)
black = plain(BLACK, 12, -6, 1)
steel = plain(STEEL, 26, -30)
steel_d = plain(STEEL_D, 22, -24)
radio = plain(RADIO, 22, -24, 1)
radio_d = plain(RADIO_D, 20, -22, 1)
gold = plain(GOLD, 22, -44)
trim = plain(TRIM, 22, -48, 1)


def vents(base=SLATE, gap=2, across=True, margin=1):
    """Slots cut into a plate."""
    def paint(w, h):
        p = plain(base)(w, h)
        if across:
            for y in range(margin, h - margin, gap):
                p.rect(margin, y, w - 2 * margin, 1, add(base, -34))
        else:
            for x in range(margin, w - margin, gap):
                p.rect(x, margin, 1, h - 2 * margin, add(base, -34))
        return p
    return paint


def painted(base, *ops, light=14, dark=-16):
    """base material, then rectangles (x, y, w, h, colour); negative x or y count from the far edge."""
    def paint(w, h):
        p = plain(base, light, dark)(w, h)
        for x, y, rw, rh, colour in ops:
            p.rect(x if x >= 0 else w + x, y if y >= 0 else h + y, rw, rh, colour)
        return p
    return paint


def custom(fn):
    def paint(w, h):
        p = Pix(w, h, SLATE)
        fn(p)
        return p
    return paint


# ---- atlases ----

class Atlas:
    """The sheets of one device. Equal rectangles are shared."""

    def __init__(self, name):
        self.name, self.sheets, self.known = name, [], {}

    def put(self, pix):
        key = (pix.w, pix.h, tuple(tuple(r) for r in pix.p))
        if key not in self.known:
            self.known[key] = self.place(pix)
        return self.known[key]

    def place(self, pix):
        for index, sheet in enumerate(self.sheets):
            spot = fit(sheet["used"], pix.w, pix.h)
            if spot:
                break
        else:
            index, sheet = len(self.sheets), {"used": set(), "pix": Pix(16, 16, (0, 0, 0, 0))}
            self.sheets.append(sheet)
            spot = (0, 0)
        x, y = spot
        for j in range(pix.h):
            for i in range(pix.w):
                sheet["pix"].set(x + i, y + j, pix.p[j][i])
                sheet["used"].add((x + i, y + j))
        return index, x, y

    def ref(self, index):
        return f"trunkline:block/device/{self.name}_{index}"

    def save(self):
        for index, sheet in enumerate(self.sheets):
            write_png(ASSETS / f"textures/block/device/{self.name}_{index}.png", sheet["pix"].p)


def fit(used, w, h):
    for y in range(0, 17 - h):
        for x in range(0, 17 - w):
            if not any((x + i, y + j) in used for j in range(h) for i in range(w)):
                return x, y
    return None


def write_png(path, rows):
    path.parent.mkdir(parents=True, exist_ok=True)
    data = bytearray(v for row in rows for pixel in row for v in pixel)
    path.write_bytes(png(len(rows[0]), len(rows), data))


# ---- models ----

def size_of(face, f, t):
    dx, dy, dz = (t[i] - f[i] for i in range(3))
    return {"north": (dx, dy), "south": (dx, dy), "west": (dz, dy), "east": (dz, dy),
            "up": (dx, dz), "down": (dx, dz)}[face]


def on_edge(face, f, t):
    axis = {"west": 0, "east": 0, "down": 1, "up": 1, "north": 2, "south": 2}[face]
    if face in ("west", "down", "north"):
        return f[axis] == 0
    return t[axis] == 16


class Model:
    """A block model of boxes. `name` is under models/block/."""

    def __init__(self, atlas, name):
        self.atlas, self.name, self.boxes = atlas, name, []

    def box(self, x0, y0, z0, x1, y1, z1, mat, tint=None, skip="", rot=None, **faces):
        """mat paints every face; a face's name overrides it (north=..., up=...). tint: "all" or face names
        tinted with tint index 1 (their material should be greyscale)."""
        self.boxes.append(dict(f=(x0, y0, z0), t=(x1, y1, z1), mat=mat, faces=faces, tint=tint,
                               skip=skip.split(), rot=rot))
        return self

    def hidden(self, box, face):
        """Whether another box covers this whole face, so that nobody can ever see it."""
        if box["rot"]:
            return False
        axis = {"west": 0, "east": 0, "down": 1, "up": 1, "north": 2, "south": 2}[face]
        low = face in ("west", "down", "north")
        plane = box["f"][axis] if low else box["t"][axis]
        others = [i for i in range(3) if i != axis]
        for other in self.boxes:
            if other is box or other["rot"]:
                continue
            touches = (other["f"][axis] < plane <= other["t"][axis]) if low else (
                other["f"][axis] <= plane < other["t"][axis])
            if touches and all(other["f"][i] <= box["f"][i] and other["t"][i] >= box["t"][i] for i in others):
                return True
        return False

    def json(self):
        elements, used = [], {}
        for box in self.boxes:
            faces = {}
            for face in FACES:
                if face in box["skip"] or self.hidden(box, face):
                    continue
                w, h = size_of(face, box["f"], box["t"])
                if w <= 0 or h <= 0:
                    continue
                paint = box["faces"].get(face, box["mat"])
                pix = paint(max(1, round(w + 0.499)), max(1, round(h + 0.499)))
                index, u, v = self.atlas.put(pix)
                used[f"t{index}"] = self.atlas.ref(index)
                entry = {"uv": [u, v, u + w, v + h], "texture": f"#t{index}"}
                if not box["rot"] and on_edge(face, box["f"], box["t"]):
                    entry["cullface"] = face
                if box["tint"] and (box["tint"] == "all" or face in box["tint"].split()):
                    entry["tintindex"] = 1
                faces[face] = entry
            if not faces:
                continue
            element = {"from": list(box["f"]), "to": list(box["t"]), "faces": faces}
            if box["rot"]:
                axis, angle, origin = box["rot"]
                element["rotation"] = {"axis": axis, "angle": angle, "origin": list(origin)}
            elements.append(element)
        assert len(elements) <= 45, (self.name, len(elements))
        textures = dict(sorted(used.items()))
        textures["particle"] = next(iter(textures.values()))
        return {"parent": "minecraft:block/block", "textures": textures, "elements": elements}

    def save(self):
        dump(ASSETS / f"models/block/{self.name}.json", self.json())


def dump(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=1) + "\n")


# ---- lamps ----

DARK = c(24, 28, 34)
GREEN = c(90, 230, 110)
BLUE = c(80, 150, 255)
AMBER = c(255, 188, 48)
RED = c(245, 62, 50)
RED_DIM = c(132, 30, 28)    # a fault's dark phase: never plain dark, so it shows at any glance
# A long double flash, lit half of the time.
FAULT = "1111011110000000"
FACT = c(130, 236, 255)     # a fact of the device, never one of the four status colours
FACT_D = c(60, 150, 190)
WHITE = c(238, 244, 255)
VIOLET = c(206, 130, 255)
PINK = c(255, 86, 176)


def steady(colour):
    return lambda frame: colour


def blink(pattern, on=AMBER, off=DARK):
    return lambda frame: on if pattern[frame % len(pattern)] == "1" else off


# Far enough in front of the face not to fight with it in the depth buffer.
LIFT = 0.05
AXIS = {"west": 0, "east": 0, "down": 1, "up": 1, "north": 2, "south": 2}


def lamp(face, x0, y0, z0, x1, y1, z1, colour, rot=None, gloss=False):
    """A lit rectangle lying on a surface: give the box flat on its own axis. colour: frame -> rgba, or a list
    of rows of such functions (for a picture like the padlock)."""
    return dict(face=face, f=(x0, y0, z0), t=(x1, y1, z1), colour=colour, rot=rot, gloss=gloss)


def lamp_model(name, lamps, frames=1, frametime=1, interpolate=False, tint=None):
    """Writes models/block/lights/<name>.json and its texture. A lamp with f != t on all axes is a whole box
    (the signal lamp's dome); tint sets its tint index."""
    used, spots, elements = set(), [], []
    sheet = [Pix(16, 16, (0, 0, 0, 0)) for _ in range(frames)]
    for spec in lamps:
        face, f, t = spec["face"], list(spec["f"]), list(spec["t"])
        boxed = face == "box"
        faces = {}
        for side in (FACES if boxed else (face,)):
            w, h = size_of(side, f, t)
            pw, ph = max(1, round(w + 0.499)), max(1, round(h + 0.499))
            colour = spec["colour"]
            spot = fit(used, pw, ph)
            if spot is None:
                # share: lamps with the same colours and size read the same texels
                spot = next((s for s, key in spots if key == (pw, ph, id(colour))), None)
                assert spot, (name, "lamp sheet full")
            x, y = spot
            spots.append((spot, (pw, ph, id(colour))))
            for j in range(ph):
                for i in range(pw):
                    used.add((x + i, y + j))
                    fn = colour[j][i] if isinstance(colour, list) else colour
                    # glass: a highlight down one column, the rim a little darker
                    k = 1.0 if not spec["gloss"] else 1.0 if i == 1 else 0.74 if i in (0, pw - 1) or j == ph - 1 else 0.9
                    for frame in range(frames):
                        rgb = fn(frame)
                        sheet[frame].set(x + i, y + j, tuple(round(v * k) for v in rgb[:3]) + (rgb[3],))
            entry = {"uv": [x, y, x + pw, y + ph], "texture": "#lamp"}
            if tint is not None:
                entry["tintindex"] = tint
            faces[side] = entry
        if not boxed:
            axis, high = AXIS[face], face in ("east", "up", "south")
            plane = f[axis]
            if not spec["rot"] and abs(plane - (16 if high else 0)) < 0.001:
                faces[face]["cullface"] = face
            f[axis] = t[axis] = round(plane + (LIFT if high else -LIFT), 3)
        element = {"from": f, "to": t, "shade": False, "faces": faces}
        if spec["rot"]:
            axis, angle, origin = spec["rot"]
            element["rotation"] = {"axis": axis, "angle": angle, "origin": list(origin)}
        elements.append(element)
    path = ASSETS / f"textures/block/lights/{name}.png"
    write_png(path, [row for frame in sheet for row in frame.p])
    meta = path.parent / (path.name + ".mcmeta")
    if frames > 1:
        animation = {"frametime": frametime}
        if interpolate:
            animation["interpolate"] = True
        meta.write_text(json.dumps({"animation": animation}) + "\n")
    elif meta.exists():
        meta.unlink()
    ref = f"trunkline:block/lights/{name}"
    dump(ASSETS / f"models/block/lights/{name}.json",
         {"textures": {"particle": ref, "lamp": ref}, "elements": elements})


STATES = ("off", "setup", "idle", "busy", "fault")
ON = "setup|idle|busy|fault"


def status(name, main, other):
    """The one language of light. main: rectangles (face, x0..z1) of the power lamp; other: of the activity lamp."""
    def at(rects, colour):
        return [lamp(*r, colour) for r in rects]
    dark = steady(DARK)
    lamp_model(f"{name}_off", at(main, dark) + at(other, dark))
    lamp_model(f"{name}_setup", at(main, blink("10", BLUE)) + at(other, dark), 2, 20)
    lamp_model(f"{name}_idle", at(main, steady(GREEN)) + at(other, dark))
    lamp_model(f"{name}_busy", at(main, steady(GREEN)) + at(other, blink("1100111000110000")), 16, 3)
    lamp_model(f"{name}_fault", at(main, blink(FAULT, RED, RED_DIM)) + at(other, dark), 16, 3)


def status_parts(name):
    return [(f"lights/{name}_{s}", {"lights": s}) for s in STATES]


# ---- block states ----

TURN = {"north": 0, "east": 90, "south": 180, "west": 270}
# how a model standing on the floor is turned onto the side it sits on
ONTO = {"down": {}, "up": {"x": 180}, "south": {"x": 90}, "west": {"x": 90, "y": 90},
        "north": {"x": 90, "y": 180}, "east": {"x": 90, "y": 270}}


def apply(model, turn=None):
    out = {"model": f"trunkline:block/{model}"}
    out.update({k: v for k, v in (turn or {}).items() if v})
    return out


def part(model, when=None, turn=None):
    out = {"apply": apply(model, turn)}
    if when:
        out = {"when": when, **out}
    return out


def faced(parts):
    """parts: [(model, when or None)], once for each way the device faces."""
    return [part(model, {"facing": facing, **(when or {})}, {"y": turn})
            for facing, turn in TURN.items() for model, when in parts]


def blockstate(name, parts):
    dump(ASSETS / f"blockstates/{name}.json", {"multipart": parts})


# ---- items ----

def item(name, parent, gui_scale=0.625, gui_lift=0, rotation=(30, 225, 0)):
    """The block item: the block's model, turned so that the front shows in the inventory."""
    value = {"parent": f"trunkline:block/{parent}", "display": {
        "gui": {"rotation": list(rotation), "translation": [0, gui_lift, 0], "scale": [gui_scale] * 3}}}
    dump(ASSETS / f"models/item/{name}.json", value)


def clear(folder):
    shutil.rmtree(ASSETS / folder, ignore_errors=True)
