#!/usr/bin/env python3
"""Draws the cable and plug textures and writes the thick cables' models and block states. The patch cable's
item picture is gen_item_art.py's."""
import json
import random
from pathlib import Path

import gen_cable_jackets
from gen_icons import png

ASSETS = Path(__file__).resolve().parent.parent / "common/src/main/resources/assets/trunkline"
BLOCK = ASSETS / "textures/block"
CLEAR = (0, 0, 0, 0)


def shade(rgb, d):
    return tuple(max(0, min(255, c + d)) for c in rgb) + (255,)


def save(path, pixel):
    path.write_bytes(png(16, 16, [c for y in range(16) for x in range(16) for c in pixel(x, y)]))


def textures():
    rnd = random.Random(16)
    noise = [[rnd.randint(-7, 7) for _ in range(16)] for _ in range(16)]
    jackets = {"copper": (150, 85, 46), "fiber": (37, 70, 92)}
    cores = {"copper": (222, 142, 86), "fiber": (76, 226, 236)}
    for name, jacket in jackets.items():
        core = cores[name]

        def end(x, y):
            if 7 <= x <= 8 and 7 <= y <= 8:
                return shade(core, 20 if (x, y) == (7, 7) else 0)
            if 6 <= x <= 9 and 6 <= y <= 9:
                return (24, 24, 28, 255)
            return shade(jacket, noise[y][x] + (18 if x in (5, 10) or y in (5, 10) else 0))

        def joint(x, y):
            if x in (4, 11) or y in (4, 11):
                return shade(jacket, -28)
            if 7 <= x <= 8 and 7 <= y <= 8:
                return shade(core, -20)
            return shade(jacket, noise[y][x] + 12)

        def run(x, y):
            if name == "fiber":
                return shade(core, noise[y][x] // 2) if x in (7, 8) else shade(jacket, noise[y][x])
            # A stripe every eight pixels, one pixel wide with a half-lit one behind it, so that it repeats from
            # block to block and winds round the cable (the client chooses each face's strip).
            step = (x + y) % 8
            if step == 0:
                return shade(core, noise[y][x] // 3)
            if step == 1:
                return shade(tuple((a + b) // 2 for a, b in zip(core, jacket)), noise[y][x] // 2)
            return shade(jacket, noise[y][x])

        def collar(x, y):
            corner = x in (4, 11) and y in (4, 11)
            return shade(jacket, noise[y][x] // 2 + (-20 if corner else 24))

        save(BLOCK / f"{name}_cable.png", run)
        save(BLOCK / f"{name}_cable_collar.png", collar)
        save(BLOCK / f"{name}_cable_end.png", end)
        save(BLOCK / f"{name}_cable_joint.png", joint)
    # The patch cable samples columns 7 and 8: a light and a shaded half, so that it looks round.
    save(BLOCK / "patch_cable.png", lambda x, y: shade((226, 150, 62) if x % 2 else (196, 118, 46), noise[y][x]))
    save(BLOCK / "cable_plug.png",
         lambda x, y: shade((168, 173, 184), noise[y][x] - (30 if (x + y) % 5 == 0 else 0)))


def face(texture, uv, rotation=None, cull=None):
    out = {"texture": texture, "uv": uv}
    if rotation:
        out["rotation"] = rotation
    if cull:
        out["cullface"] = cull
    return out


def run(z1, z2):
    """The four long faces of a length of cable along z: the texture's stripe (along V) follows it."""
    return {"up": face("#c", [5, z1, 11, z2]), "down": face("#c", [5, 16 - z2, 11, 16 - z1]),
            "west": face("#c", [5, z1, 11, z2], 90), "east": face("#c", [5, z1, 11, z2], 90)}


def model(name, elements):
    textures = {"c": f"trunkline:block/{name}_cable", "end": f"trunkline:block/{name}_cable_end",
                "particle": f"trunkline:block/{name}_cable"}
    return {"parent": "minecraft:block/block", "textures": textures, "elements": elements}


def write(path, data):
    path.write_text(json.dumps(data, indent=2) + "\n")


def cables():
    """The block is drawn by the client from its neighbours (CableMesh): the block files only name a texture for
    its particles. The item is a straight length."""
    end = [5, 5, 11, 11]
    for name in ("copper", "fiber"):
        for part in ("arm", "core", "joint"):
            for suffix in ("", "_jacket"):
                (ASSETS / f"models/block/{name}_cable_{part}{suffix}.json").unlink(missing_ok=True)
        write(ASSETS / f"models/block/{name}_cable.json", {"textures": {"particle": f"trunkline:block/{name}_cable"}})
        write(ASSETS / f"blockstates/{name}_cable.json", {"variants": {"": {"model": f"trunkline:block/{name}_cable"}}})
        item = dict(run(0, 16), north=face("#end", end), south=face("#end", end))
        write(ASSETS / f"models/item/{name}_cable.json", model(name, [{"from": [5, 5, 0], "to": [11, 11, 16], "faces": item}]))


def patch_cable():
    # The block is drawn by the client from its neighbours (PatchCableModel): the files only name its textures.
    write(ASSETS / "models/block/patch_cable.json",
          {"textures": {"particle": "trunkline:block/patch_cable", "plug": "trunkline:block/cable_plug"}})
    write(ASSETS / "blockstates/patch_cable.json", {"variants": {"": {"model": "trunkline:block/patch_cable"}}})
    write(ASSETS / "models/item/patch_cable.json",
          {"parent": "minecraft:item/generated", "textures": {"layer0": "trunkline:item/patch_cable"}})


if __name__ == "__main__":
    textures()
    cables()
    patch_cable()
    gen_cable_jackets.main()
