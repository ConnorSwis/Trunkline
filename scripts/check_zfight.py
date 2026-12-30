#!/usr/bin/env python3
"""Lists faces that would flicker: two faces in one plane, pointing the same way, overlapping, and not the same
picture. Looks within each block model and across the parts a block state can show together. Exits 1 if any.
Usage: check_zfight.py"""
import itertools
import json
import math
import pathlib
import sys

ASSETS = pathlib.Path(__file__).resolve().parent.parent / "common/src/main/resources/assets/trunkline"
# face: (axis, high side, the two corners' other axes)
FACES = {"west": (0, 0), "east": (0, 1), "down": (1, 0), "up": (1, 1), "north": (2, 0), "south": (2, 1)}


def load(ref):
    path = ref.split(":")[-1]
    model = json.loads((ASSETS / f"models/{path}.json").read_text())
    textures, elements = {}, []
    if model.get("parent", "").startswith("trunkline:"):
        textures, elements = load(model["parent"])
    return {**textures, **model.get("textures", {})}, model.get("elements", elements)


def turn(point, axis, degrees, origin):
    """point turned about one axis (0 x, 1 y, 2 z) through origin."""
    c, s = math.cos(math.radians(degrees)), math.sin(math.radians(degrees))
    i, j = [(1, 2), (2, 0), (0, 1)][axis]
    out = list(point)
    a, b = point[i] - origin[i], point[j] - origin[j]
    out[i], out[j] = origin[i] + c * a - s * b, origin[j] + s * a + c * b
    return out


def faces(apply):
    textures, elements = load(apply["model"])
    x, y = apply.get("x", 0), apply.get("y", 0)
    for number, element in enumerate(elements):
        for name, face in element["faces"].items():
            axis, high = FACES[name]
            ref = face["texture"]
            while ref.startswith("#"):
                ref = textures.get(ref[1:], ref[1:])
            corners = [list(element["from"]), list(element["to"])]
            for corner in corners:
                corner[axis] = element["to" if high else "from"][axis]
            normal = [0, 0, 0]
            normal[axis] = 1 if high else -1
            # an element's own turn: faces compare in the unturned frame, and only with the same turn
            own = element.get("rotation")
            frame = None
            if own and own["angle"]:
                frame = (own["axis"], own["angle"], tuple(own["origin"]), x, y)
            for a, degrees in ((0, -x), (1, -y)):
                if frame is None:
                    corners = [turn(p, a, degrees, (8, 8, 8)) for p in corners]
                    normal = turn(normal, a, degrees, (0, 0, 0))
            normal = [round(v) for v in normal]
            n = next(i for i in range(3) if normal[i])
            low = [round(min(p[i] for p in corners), 3) for i in range(3)]
            top = [round(max(p[i] for p in corners), 3) for i in range(3)]
            yield dict(frame=frame, n=n, way=normal[n], plane=low[n], low=low, top=top,
                       look=(ref, face.get("tintindex")), who=f"{apply['model'].split('/')[-1]}#{number} {name}")


def clauses(when):
    if not when:
        return [{}]
    if "OR" in when:
        return [c for w in when["OR"] for c in clauses(w)]
    if "AND" in when:
        out = [{}]
        for w in when["AND"]:
            out = [{**a, **b} for a in out for b in clauses(w)]
        return out
    return [{k: set(v.split("|")) for k, v in when.items()}]


def together(a, b):
    return any(all(x[k] & y[k] for k in x.keys() & y.keys()) for x in a for y in b)


def overlap(a, b):
    if (a["frame"], a["n"], a["way"]) != (b["frame"], b["n"], b["way"]) or abs(a["plane"] - b["plane"]) > 0.01:
        return False
    return all(min(a["top"][i], b["top"][i]) - max(a["low"][i], b["low"][i]) > 0.001
               for i in range(3) if i != a["n"])


def overlay(a, b):
    """A dyed cable's jacket on exactly its cable's face: identical corners draw in a fixed order, as the grass
    block's side does, and do not flicker."""
    return "_jacket#" in a["who"] + b["who"] and a["low"] == b["low"] and a["top"] == b["top"]


def main():
    found = {}
    for path in sorted((ASSETS / "blockstates").glob("*.json")):
        state = json.loads(path.read_text())
        if "multipart" in state:
            parts = [(clauses(p.get("when")), p["apply"]) for p in state["multipart"]]
        else:
            parts = [([{"variant": {key}}], a) for key, a in state["variants"].items()]
        drawn = [(when, list(faces(a[0] if isinstance(a, list) else a))) for when, a in parts]
        pairs = [(a, b) for _, f in drawn for a, b in itertools.combinations(f, 2)]
        pairs += [(a, b) for (wa, fa), (wb, fb) in itertools.combinations(drawn, 2) if together(wa, wb)
                  for a in fa for b in fb]
        for a, b in pairs:
            if a["look"] != b["look"] and overlap(a, b) and not overlay(a, b):
                found.setdefault((path.stem, *sorted((a["who"], b["who"]))), None)
    for block, a, b in found:
        print(f"{block}: {a} / {b}")
    print(f"{len(found)} flickering pairs")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
