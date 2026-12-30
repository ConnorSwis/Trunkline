#!/usr/bin/env python3
"""Reads what a saved world holds of Trunkline and CC: Tweaked, and compares two such readings by meaning.

Usage: compare.py WORLD OTHER        two world folders, zips or saved readings (.json); exit status 1 if they differ
       compare.py WORLD              prints the reading as JSON

Read: data/trunkline*.dat and their .bak copies, every computer's files and computercraft/ids.json, every
block of Trunkline and CC: Tweaked, every block entity (with the items in it and their components), and the
items in item frames and on the ground, in all dimensions. It does not read players (the released worlds carry
none). The same on both loaders: it needs no game. What may differ between readings is listed in VOLATILE below,
with the reason; status lamps (the block property "lights") are not read.
"""
import argparse
import gzip
import hashlib
import io
import json
import math
import pathlib
import re
import struct
import sys
import tempfile
import zipfile
import zlib

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))
import release  # noqa: E402  (its NBT reader)

OURS = ("trunkline:", "computercraft:")
NETWORK = r"data/trunkline\.dat/"
# What may differ between two readings of a world nobody changed: (regular expression over "section/key/key",
# how it may differ, why). "any": the value may be another one; "grows": a number may only increase; "appends":
# a text may only be continued; "readable": both must be readable data; a regular expression: the values must be equal once what it matches is left out.
# A value which is missing on one side is always reported: none of this lets something be lost.
VOLATILE = [
    (NETWORK + r"network/(now|claims)", "grows", "the network's own clock and its count of address claims"),
    (NETWORK + r"network/interfaces/[^/]+/claim", "grows", "the order in which interfaces claimed addresses"),
    (NETWORK + r"network/routers/[^/]+/ports/\d+/leases/\d+/expires", "grows", "a renewed DHCP lease"),
    (NETWORK + r"network/routers/[^/]+/usage/\w+/(up|down|seen)", "grows", "traffic meters and when a device was heard"),
    (NETWORK + r"racks/racks/\d+/ownerSeen", "grows", "when the owner of a rack was last seen"),
    (r"backups/[^/]+", "readable",
     "a backup is the save before the last one, so it may be older or newer; it must be there and be readable"),
    (r"blockEntities/[^/]+/Levels", "any", "a vanilla beacon's count of its base, worked out again when loaded"),
    (r"computers/\d+/(.*/)?[^/]+\.log", "appends", "a log"),
    (r"computers/\d+/srv/service/status", r"\b(boot|at) = [\"\d-]+", "when the services of a computer started"),
    (r"computers/\d+/srv/pbxd/registrations", "any",
     "telephones' two-minute registrations, written now and then; the demonstration's status check asks for them"),
    (r"computers/\d+/srv/desk/remote/\w+", "any", "the town desk's cached copy of other computers' pages"),
    (r"computers/\d+/srv/searchd/index", "any", "the search engine's cache, crawled again after a start"),
    (r"computers/\d+/srv/bank/counter", "any", "the bank's one-time counter number, drawn anew at each start"),
]
# Block state properties which show what the block is doing at this moment: the status lamps.
LIVE_PROPERTIES = {"lights"}


def plain(kind, value):
    """A typed NBT tag as JSON; number types other than int keep their suffix, so that a change of type shows."""
    if kind == 8:
        return value.decode("utf-8", "replace")
    if kind == 10:
        return {name.decode("utf-8", "replace"): plain(*tag) for name, tag in value.items()}
    if kind == 9:
        return [plain(value[0], v) for v in value[1]]
    if kind in (1, 2, 4, 5, 6):
        return f"{value}{ {1: 'b', 2: 's', 4: 'L', 5: 'f', 6: 'd'}[kind] }"
    if kind == 7:
        return f"bytes:{bytes(v & 255 for v in value).hex()}"
    return value


def nbt(raw):
    name, offset = release.nbt_read(raw, 1, 8)
    root, end = release.nbt_read(raw, offset, raw[0])
    return plain(raw[0], root)


# Lists which the mod writes out of a hash map, or in the order of last use: read by what names an entry, so
# that another order is no difference. (list in the data file, the fields which name an entry)
UNORDERED = (("network/interfaces", ("device",)), ("network/nodes", ("device",)), ("network/prefixes", ("prefix",)),
             ("network/registry/domains", ("name",)), ("network/routers", ("pos",)), ("network/locks", ("pos",)),
             ("network/phones", ("domain", "number")), ("phones", ("id",)))


def keyed(entries, fields):
    """A list of compounds as a mapping; left as it is if the fields do not name every entry once."""
    if not isinstance(entries, list) or not all(isinstance(e, dict) and all(f in e for f in fields) for e in entries):
        return entries
    named = {" ".join(str(e[f]).replace("/", "|") for f in fields): e for e in entries}
    return named if len(named) == len(entries) else entries


def unordered(data):
    if not isinstance(data, dict):
        return data
    for path, fields in UNORDERED:
        *parents, last = path.split("/")
        holder = data
        for name in parents:
            holder = holder.get(name) or {}
        if last in holder:
            holder[last] = keyed(holder[last], fields)
    for router in (lambda r: r.values() if isinstance(r, dict) else r)((data.get("network") or {}).get("routers", ())):
        if "usage" in router:
            router["usage"] = keyed(router["usage"], ("device",))
    return data


def chunks(path):
    data = path.read_bytes()
    for index in range(min(1024, len(data) // 4)):
        start = int.from_bytes(data[index * 4:index * 4 + 3], "big") * 4096
        if start:
            length = int.from_bytes(data[start:start + 4], "big")
            compression, body = data[start + 4], data[start + 5:start + 4 + length]
            if compression not in (1, 2, 3):
                raise SystemExit(f"{path}: chunk compression {compression} is not read")
            yield nbt(body if compression == 3 else zlib.decompress(body, 47))


def blocks(chunk):
    """(position, state) of every block of ours in one chunk."""
    for section in chunk.get("sections", ()):
        states = section.get("block_states") or {}
        palette = states.get("palette", [])
        names = []
        for entry in palette:
            name = entry["Name"]
            if not name.startswith(OURS):
                names.append(None)
                continue
            shown = ",".join(f"{k}={v}" for k, v in sorted(entry.get("Properties", {}).items())
                             if k not in LIVE_PROPERTIES)
            names.append(f"{name}[{shown}]")
        if not any(names):
            continue
        bits = max(4, math.ceil(math.log2(len(palette)))) if len(palette) > 1 else 0
        longs = states.get("data") or []
        base = int(str(section["Y"]).rstrip("b")) * 16
        for i in range(4096):
            value = 0
            if bits:
                per = 64 // bits
                value = (longs[i // per] >> (i % per * bits)) & ((1 << bits) - 1)
            if names[value]:
                yield (chunk["xPos"] * 16 + i % 16, base + i // 256, chunk["zPos"] * 16 + i // 16 % 16), names[value]


def dimensions(world):
    yield "overworld", world
    for name in ("DIM-1", "DIM1"):
        yield name, world / name
    for region in sorted((world / "dimensions").glob("*/*")):
        yield f"{region.parent.name}:{region.name}", region


def read(world):
    """The reading of one world folder."""
    out = {"data": {}, "backups": {}, "computers": {}, "ids": None, "blocks": {}, "blockEntities": {}, "items": {}}
    for path in sorted((world / "data").glob("trunkline*.dat*")):
        kind = "backups" if path.name.endswith(".bak") else "data"
        try:
            out[kind][path.name] = nbt(gzip.decompress(path.read_bytes())).get("data")
        except Exception as error:  # a damaged or unexpected file is itself a difference
            out[kind][path.name] = f"unreadable: {type(error).__name__}"
    computers = world / "computercraft"
    if (computers / "ids.json").exists():
        out["ids"] = json.loads((computers / "ids.json").read_text())
    for path in sorted((computers / "computer").rglob("*")):
        if path.is_file():
            number, name = path.relative_to(computers / "computer").as_posix().split("/", 1)
            data = path.read_bytes()
            out["computers"].setdefault(number, {})[name] = (
                data.decode("utf-8") if (len(data) <= 4000 or name.endswith(".log")) and is_text(data)
                else f"sha256:{hashlib.sha256(data).hexdigest()} ({len(data)} bytes)")
    # Disks, printouts and other CC media.
    for path in sorted(computers.glob("*/**/*")):
        if path.is_file() and path.relative_to(computers).parts[0] != "computer":
            out["computers"].setdefault(path.relative_to(computers).parts[0], {})[
                path.relative_to(computers).as_posix()] = hashlib.sha256(path.read_bytes()).hexdigest()
    for dimension, folder in dimensions(world):
        for path in sorted((folder / "region").glob("*.mca")):
            for chunk in chunks(path):
                for (x, y, z), state in blocks(chunk):
                    out["blocks"][f"{dimension} {x} {y} {z}"] = state
                for entity in chunk.get("block_entities", ()):
                    place = f"{dimension} {entity['x']} {entity['y']} {entity['z']}"
                    out["blockEntities"][place] = {k: v for k, v in entity.items()
                                                   if k not in ("x", "y", "z", "keepPacked")}
        for path in sorted((folder / "entities").glob("*.mca")):
            for chunk in chunks(path):
                for entity in chunk.get("Entities", ()):
                    if "Item" not in entity:
                        continue
                    place = f"{dimension} {entity['id']} {' '.join(str(v) for v in entity.get('UUID', []))}"
                    out["items"][place] = {"Item": entity["Item"], "tags": entity.get("Tags"),
                                           "pos": [round(float(v.rstrip("d")), 1) for v in entity["Pos"]]}
    return normalised(out)


def is_text(data):
    try:
        data.decode("utf-8")
        return True
    except UnicodeDecodeError:
        return False


def load(path):
    """Reads a world folder, a zip holding one (unpacked into a temporary folder), or a reading saved as JSON."""
    path = pathlib.Path(path)
    if path.suffix == ".json":
        return normalised(json.loads(path.read_text()))
    if path.is_dir():
        return read(path)
    with tempfile.TemporaryDirectory() as temporary:
        return read(unpack(path, pathlib.Path(temporary) / "world"))


def unpack(archive, target):
    """The world inside a zip (the folder holding level.dat) as `target`."""
    with zipfile.ZipFile(archive) as source:
        level = min((n for n in source.namelist() if n.endswith("level.dat")), key=len)
        prefix = level[:-len("level.dat")]
        for name in source.namelist():
            if not name.startswith(prefix) or name.endswith("/"):
                continue
            to = (target / name[len(prefix):]).resolve()
            if not to.is_relative_to(target.resolve()):
                raise SystemExit(f"{archive}: {name} leaves the world folder")
            to.parent.mkdir(parents=True, exist_ok=True)
            to.write_bytes(source.read(name))
    return target


def allowed(path, before, after):
    """Whether this change of a value is one VOLATILE expects."""
    for pattern, how, _ in VOLATILE:
        if not re.fullmatch(pattern, path):
            continue
        if how == "readable":
            return isinstance(before, dict) and isinstance(after, dict)
        if how == "any":
            return True
        if how == "grows":
            return number(before) is not None and number(after) is not None and number(after) >= number(before)
        if how == "appends":
            return isinstance(before, str) and isinstance(after, str) and after.startswith(before)
        return isinstance(before, str) and isinstance(after, str) and re.sub(how, "", before) == re.sub(how, "", after)
    return False


def number(value):
    if isinstance(value, int):
        return value
    match = re.fullmatch(r"(-?\d+)[bsL]?", value) if isinstance(value, str) else None
    return int(match.group(1)) if match else None


def normalised(reading):
    """Takes the order out of unordered lists, and reads a computer whose screen has a blinking cursor
    ("state=blinking") as on."""
    for kind in ("data", "backups"):
        for name, data in reading[kind].items():
            reading[kind][name] = unordered(data)
    reading["blocks"] = {place: state.replace("state=blinking", "state=on") if state.startswith("computercraft:computer")
                         else state for place, state in reading["blocks"].items()}
    return reading


def differences(before, after, path=""):
    """(path, what) of every value which is not the same and not expected to change."""
    if before == after or allowed(path, before, after):
        return
    if isinstance(before, dict) and isinstance(after, dict):
        for key in sorted(set(before) | set(after), key=str):
            child = f"{path}/{key}" if path else str(key)
            if key in before and key in after:
                yield from differences(before[key], after[key], child)
            else:
                side, value = ("lost", before[key]) if key in before else ("added", after[key])
                yield child, f"{side}: {short(value)}"
    elif isinstance(before, list) and isinstance(after, list) and len(before) == len(after):
        for i, (a, b) in enumerate(zip(before, after)):
            yield from differences(a, b, f"{path}/{i}")
    else:
        yield path, f"{short(before)} -> {short(after)}"


def short(value):
    text = json.dumps(value, sort_keys=True)
    return text if len(text) <= 160 else text[:157] + "..."


def summary(reading):
    """One line of counts, so that a comparison of two empty readings cannot pass unnoticed."""
    components = {}

    def walk(value):
        if isinstance(value, dict):
            for key, child in value.items():
                if key == "components" and isinstance(child, dict):
                    for name in child:
                        components[name] = components.get(name, 0) + 1
                walk(child)
        elif isinstance(value, list):
            for child in value:
                walk(child)

    walk(reading["blockEntities"])
    walk(reading["items"])
    ours = {k: v for k, v in components.items() if k.startswith(OURS)}
    return (f"{len(reading['data'])} data files ({', '.join(sorted(reading['data']))}), {len(reading['backups'])} "
            f"backups, {len(reading['computers'])} computers with "
            f"{sum(len(v) for v in reading['computers'].values())} files, {len(reading['blocks'])} blocks, "
            f"{len(reading['blockEntities'])} block entities, {len(reading['items'])} item entities, components "
            f"{json.dumps(ours, sort_keys=True)}")


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("world")
    parser.add_argument("other", nargs="?")
    arguments = parser.parse_args()
    first = load(arguments.world)
    if arguments.other is None:
        print(json.dumps(first, indent=1, sort_keys=True))
        return 0
    second = load(arguments.other)
    found = list(differences(first, second))
    print(f"first:  {summary(first)}\nsecond: {summary(second)}")
    for path, what in found:
        print(f"{path}: {what}")
    print(f"{len(found)} differences")
    return 1 if found else 0


if __name__ == "__main__":
    sys.exit(main())
