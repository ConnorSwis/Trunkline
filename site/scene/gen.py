#!/usr/bin/env python3
"""Writes models.js and atlas.png for the 3D scene from the mod's own models and textures (needs `magick`).
Run from anywhere: python3 site/scene/gen.py"""
import json
import math
import subprocess
from pathlib import Path

HERE = Path(__file__).resolve().parent
ASSETS = HERE.parents[1] / "common/src/main/resources/assets/trunkline"
# name in the scene: model files drawn together (the block, then its lamps as they are when idle)
MODELS = {
    "cell": ["item/cellphone"],
    "ap": ["block/access_point", "block/lights/access_point_floor_idle"],
    "router": ["block/router", "block/lights/router_idle", "block/lights/router_links2"],
    "registry": ["block/registry_node", "block/lights/registry_node_idle", "block/lights/registry_node_index_still"],
    "server": ["block/server_rack", "block/lights/server_rack_idle", "block/lights/server_rack_load2"],
    "tower": ["block/radio_tower", "block/lights/radio_tower_idle"],  # far off behind the town
    "mast": ["block/tower_mast"],
}
# copper, fibre: the run, its joint box, the collar at a machine
CABLES = ["block/copper_cable", "block/fiber_cable"]
PARTS = ["", "_joint", "_collar"]
CELL, COLUMNS = 32, 8  # every texture's first frame is stretched to one cell
SHADE = {"up": 1.0, "north": 0.82, "south": 0.82, "east": 0.64, "west": 0.64, "down": 0.5}  # as the game does


def corners(face, a, b):
    """The four corners of a face as seen from outside: top left, top right, bottom right, bottom left."""
    (x1, y1, z1), (x2, y2, z2) = a, b
    return {
        "north": [(x2, y2, z1), (x1, y2, z1), (x1, y1, z1), (x2, y1, z1)],
        "south": [(x1, y2, z2), (x2, y2, z2), (x2, y1, z2), (x1, y1, z2)],
        "west": [(x1, y2, z1), (x1, y2, z2), (x1, y1, z2), (x1, y1, z1)],
        "east": [(x2, y2, z2), (x2, y2, z1), (x2, y1, z1), (x2, y1, z2)],
        "up": [(x1, y2, z1), (x2, y2, z1), (x2, y2, z2), (x1, y2, z2)],
        "down": [(x1, y1, z2), (x2, y1, z2), (x2, y1, z1), (x1, y1, z1)],
    }[face]


def default_uv(face, a, b):
    (x1, y1, z1), (x2, y2, z2) = a, b
    return {
        "north": [16 - x2, 16 - y2, 16 - x1, 16 - y1], "south": [x1, 16 - y2, x2, 16 - y1],
        "west": [z1, 16 - y2, z2, 16 - y1], "east": [16 - z2, 16 - y2, 16 - z1, 16 - y1],
        "up": [x1, z1, x2, z2], "down": [x1, 16 - z2, x2, 16 - z1],
    }[face]


def rotate(point, rotation):
    """A model element's own rotation about one axis."""
    if not rotation:
        return point
    axis = "xyz".index(rotation["axis"])
    i, j = [(1, 2), (2, 0), (0, 1)][axis]
    angle = math.radians(rotation["angle"])
    origin = rotation["origin"]
    scale = 1 / math.cos(angle) if rotation.get("rescale") else 1
    p = [point[k] - origin[k] for k in range(3)]
    out = list(p)
    out[i] = (p[i] * math.cos(angle) - p[j] * math.sin(angle)) * scale
    out[j] = (p[i] * math.sin(angle) + p[j] * math.cos(angle)) * scale
    return tuple(out[k] + origin[k] for k in range(3))


def main():
    textures = []

    def slot(ref):
        name = ref.split(":", 1)[-1]
        if name not in textures:
            textures.append(name)
        return textures.index(name)

    models = {}
    for name, files in MODELS.items():
        quads = []
        for file in files:
            model = json.loads((ASSETS / "models" / f"{file}.json").read_text())
            for element in model["elements"]:
                a, b = element["from"], element["to"]
                for face, spec in element["faces"].items():
                    ref = spec["texture"]
                    while ref.startswith("#"):
                        ref = model["textures"][ref[1:]]
                    index = slot(ref)
                    u1, v1, u2, v2 = spec.get("uv") or default_uv(face, a, b)
                    uv = [(u1, v1), (u2, v1), (u2, v2), (u1, v2)]
                    turn = spec.get("rotation", 0) // 90
                    uv = uv[-turn:] + uv[:-turn] if turn else uv
                    quad = []
                    for point, (u, v) in zip(corners(face, a, b), uv):
                        quad += [round(c / 16, 4) for c in rotate(point, element.get("rotation"))]
                        quad += [round((index % COLUMNS + u / 16) * CELL, 2), round((index // COLUMNS + v / 16) * CELL, 2)]
                    lamp = "/lights/" in f"/{file}"
                    quads.append(quad + [1.0 if lamp else SHADE[face]])
        models[name] = quads
    cables = [[slot(c + part) for part in PARTS] for c in CABLES]
    rows = math.ceil(len(textures) / COLUMNS)
    height = 1
    while height < rows * CELL:
        height *= 2
    command = ["magick", "-size", f"{COLUMNS * CELL}x{height}", "xc:none"]
    for index, name in enumerate(textures):
        path = ASSETS / "textures" / f"{name}.png"
        command += ["(", str(path), "-crop", "%[fx:w]x%[fx:w]+0+0", "+repage", "-filter", "point",
                    "-resize", f"{CELL}x{CELL}!", ")", "-geometry",
                    f"+{index % COLUMNS * CELL}+{index // COLUMNS * CELL}", "-composite"]
    subprocess.run(command + ["-strip", str(HERE / "atlas.png")], check=True)
    data = {"atlas": [COLUMNS * CELL, height], "cell": CELL, "columns": COLUMNS, "cables": cables, "models": models}
    (HERE / "models.js").write_text("// Made by gen.py from the mod's models; do not edit.\nexport default "
                                    + json.dumps(data, separators=(",", ":")) + ";\n")
    print(f"{len(textures)} textures, {sum(map(len, models.values()))} faces")


if __name__ == "__main__":
    main()
