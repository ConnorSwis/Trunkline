"""Helpers for the telephone, fax machine and locker art (gen_phone_art.py, gen_fax_art.py, gen_locker_art.py).

Models are lists of boxes in pixels, facing north. A box's faces take their texture pixels from their own place
(Minecraft's default uv), so one texel is one model pixel. Lit faces go into models/block/lights, without shade.
"""
import json
import pathlib

from gen_icons import png

ASSETS = pathlib.Path(__file__).resolve().parents[1] / "common/src/main/resources/assets/trunkline"
FACINGS = {"north": 0, "east": 90, "south": 180, "west": 270}
STATES = ("off", "setup", "idle", "busy", "fault")
FACES = ("down", "up", "north", "south", "west", "east")

DARK = (26, 30, 34, 255)
GREEN = (90, 220, 110, 255)
BLUE = (80, 150, 255, 255)
AMBER = (255, 188, 48, 255)
RED = (240, 60, 48, 255)
RED_DIM = (132, 30, 28, 255)    # a fault's dark phase, as in devkit.py
FAULT = "1111011110000000"


def rgb(value):
    return (value >> 16 & 255, value >> 8 & 255, value & 255, 255)


# ---- textures ----

def solid(colour):
    return [[colour] * 16 for _ in range(16)]


def paint(picture, x, y, width, height, colour):
    for v in range(y, y + height):
        for u in range(x, x + width):
            picture[v][u] = colour
    return picture


def art(rows, palette):
    if len(rows) != 16 or any(len(row) != 16 for row in rows):
        raise SystemExit("not 16x16: " + str([len(row) for row in rows]))
    return [[palette[c] for c in row] for row in rows]


def save(name, frames, frametime=None, interpolate=False):
    """textures/<name>.png from one picture or a list of animation frames."""
    if isinstance(frames[0][0], tuple):
        frames = [frames]
    path = ASSETS / f"textures/{name}.png"
    path.parent.mkdir(parents=True, exist_ok=True)
    data = bytearray(c for frame in frames for row in frame for pixel in row for c in pixel)
    path.write_bytes(png(16, 16 * len(frames), data))
    meta = path.parent / (path.name + ".mcmeta")
    if len(frames) > 1:
        animation = {"frametime": frametime or 1, **({"interpolate": True} if interpolate else {})}
        meta.write_text(json.dumps({"animation": animation}) + "\n")
    elif meta.exists():
        meta.unlink()


# ---- models ----

def num(x):
    x = round(x, 4)
    return int(x) if x == int(x) else x


def box(start, end, texture, faces=FACES, per=None, rot=None, tint=None, shade=True, uv=None):
    """per: {face: texture} or {face: (texture, uv)}. rot: (axis, angle, origin). tint: index for every face."""
    element = {"from": [num(v) for v in start], "to": [num(v) for v in end]}
    if rot:
        element["rotation"] = {"axis": rot[0], "angle": rot[1], "origin": [num(v) for v in rot[2]]}
    if not shade:
        element["shade"] = False
    element["faces"] = {}
    for face in faces:
        value = (per or {}).get(face, texture)
        face_uv = (uv or {}).get(face)
        if isinstance(value, tuple):
            value, face_uv = value
        out = {"texture": "#" + value}
        if face_uv:
            out["uv"] = [num(v) for v in face_uv]
        if tint is not None:
            out["tintindex"] = tint
        axis = {"west": 0, "east": 0, "down": 1, "up": 1, "north": 2, "south": 2}[face]
        low = face in ("west", "down", "north")
        if not rot and (start[axis] == 0 if low else end[axis] == 16):
            out["cullface"] = face
        element["faces"][face] = out
    return element


def write_model(path, textures, elements, display=None, parent="minecraft:block/block"):
    used = {f["texture"][1:] for e in elements for f in e["faces"].values()}
    model = {"parent": parent,
             "textures": {k: "trunkline:" + v for k, v in textures.items() if k in used or k in ("particle", "lamp")},
             "elements": elements}
    if display:
        model["display"] = display
    if len(elements) > 45:
        raise SystemExit(f"{path}: {len(elements)} elements")
    target = ASSETS / f"models/{path}.json"
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(json.dumps(model, indent=1) + "\n")


def lamp_model(name, texture, elements):
    """A lit overlay: models/block/lights/<name>.json showing textures/block/lights/<texture>.png."""
    path = f"block/lights/{texture}"
    write_model(f"block/lights/{name}", {"particle": path, "lamp": path}, elements)


def on_face(face, start, end, uv, rot=None):
    """One lit face of a flat box; culled with the block's face only when it lies on it."""
    element = box(start, end, "lamp", faces=(face,), rot=rot, shade=False, uv={face: uv})
    axis = {"west": 0, "east": 0, "down": 1, "up": 1, "north": 2, "south": 2}[face]
    outer = 0 if face in ("west", "down", "north") else 16
    if not rot and abs(start[axis] - outer) < 0.5:
        element["faces"][face]["cullface"] = face
    else:
        element["faces"][face].pop("cullface", None)
    return element


def status_textures(block, pixels, status):
    """The five faces of `lights` on the given texture pixels; setup and fault only move the `status` ones."""
    def frames(count, colour_of):
        out = []
        for frame in range(count):
            picture = solid((0, 0, 0, 0))
            for u, v in pixels:
                picture[v][u] = colour_of((u, v), frame)
            out.append(picture)
        return out

    def blink(pattern, on, p, frame, off=DARK):
        return on if pattern[frame % len(pattern)] == "1" else off

    save(f"block/lights/{block}_off", frames(1, lambda p, f: DARK))
    save(f"block/lights/{block}_setup", frames(2, lambda p, f: blink("10", BLUE, p, f) if p in status else DARK), 20)
    save(f"block/lights/{block}_idle", frames(1, lambda p, f: GREEN if p in status else DARK))
    save(f"block/lights/{block}_busy", frames(4, lambda p, f: blink("1101", AMBER, p, f) if p in status else DARK), 4)
    save(f"block/lights/{block}_fault",
         frames(16, lambda p, f: blink(FAULT, RED, p, f, RED_DIM) if p in status else DARK), 3)


def part(model, when=None, turn=0):
    apply = {"model": f"trunkline:block/{model}"}
    if turn:
        apply["y"] = turn
    return {"when": when, "apply": apply} if when else {"apply": apply}


def facing_states(block, choices):
    """choices: (model, extra condition) pairs, each written for all four facings."""
    parts = [part(model, {"facing": facing, **extra}, turn)
             for facing, turn in FACINGS.items() for model, extra in choices]
    (ASSETS / f"blockstates/{block}.json").write_text(json.dumps({"multipart": parts}, indent=2) + "\n")
