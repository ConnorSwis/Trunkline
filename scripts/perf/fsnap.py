#!/usr/bin/env python3
"""File and byte snapshots of a server or client folder: count, logical bytes, allocated bytes and, between two
snapshots, what was created, removed and rewritten (a new modification time or inode). Needs no privilege.

Usage: fsnap.py DIRECTORY            one snapshot, as JSON totals by category
       fsnap.py DIRECTORY --watch SECONDS --every N --out FILE    totals every N seconds as JSON lines

Writes made and undone between two snapshots are not seen; the number of rewrites is a lower bound.
"""
import argparse
import json
import os
import pathlib
import stat
import time

# First match wins; paths are relative to the folder, with forward slashes.
CATEGORIES = (
    ("instrumentation", lambda p: p.startswith("perf/") or p.startswith("drive/") or p.endswith(".jfr")),
    ("logs", lambda p: p.startswith("logs/") or p.endswith(".log")),
    ("computercraft", lambda p: p.startswith("world/computercraft/") or "/computercraft/computer/" in p),
    ("trunkline data", lambda p: "data/trunkline" in p or "trunkline-backup/" in p),
    ("world", lambda p: p.startswith("world/") or p.startswith("saves/")),
    ("install", lambda p: p.startswith(("libraries/", "mods/", "versions/", ".fabric/")) or p.endswith(".jar")),
)


def category(relative):
    for name, matches in CATEGORIES:
        if matches(relative):
            return name
    return "other"


def snapshot(directory):
    """relative path to (logical bytes, allocated bytes, mtime in ns, inode)."""
    directory = pathlib.Path(directory)
    found = {}
    for base, _, names in os.walk(directory):
        for name in names:
            path = os.path.join(base, name)
            try:
                info = os.lstat(path)
            except OSError:
                continue  # removed while walking
            if stat.S_ISREG(info.st_mode):
                relative = os.path.relpath(path, directory).replace(os.sep, "/")
                found[relative] = (info.st_size, getattr(info, "st_blocks", 0) * 512, info.st_mtime_ns, info.st_ino)
    return found


def totals(snap):
    """Category to {files, bytes, allocated}, with "all"."""
    out = {}
    for path, (size, allocated, _, _) in snap.items():
        for name in (category(path), "all"):
            entry = out.setdefault(name, {"files": 0, "bytes": 0, "allocated": 0})
            entry["files"] += 1
            entry["bytes"] += size
            entry["allocated"] += allocated
    return out


def difference(before, after):
    """Category to {created, removed, rewritten, bytesGrown}, with "all"."""
    out = {}

    def add(path, key, amount=1):
        for name in (category(path), "all"):
            entry = out.setdefault(name, {"created": 0, "removed": 0, "rewritten": 0, "bytesGrown": 0})
            entry[key] += amount

    for path, value in after.items():
        old = before.get(path)
        if old is None:
            add(path, "created")
            add(path, "bytesGrown", value[0])
        else:
            if (value[2], value[3]) != (old[2], old[3]):
                add(path, "rewritten")
            add(path, "bytesGrown", value[0] - old[0])
    for path, value in before.items():
        if path not in after:
            add(path, "removed")
            add(path, "bytesGrown", -value[0])
    return out


def watch(directory, seconds, every, out):
    """Totals and the difference to the previous snapshot every `every` seconds; also adds up the rewrites seen."""
    previous = snapshot(directory)
    end = time.time() + seconds
    with open(out, "w") as stream:
        while True:
            current = snapshot(directory)
            stream.write(json.dumps({"t": int(time.time() * 1000), "totals": totals(current),
                                     "since": difference(previous, current)}) + "\n")
            stream.flush()
            previous = current
            if time.time() >= end:
                return
            time.sleep(min(every, max(0.1, end - time.time())))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("directory", type=pathlib.Path)
    parser.add_argument("--watch", type=float)
    parser.add_argument("--every", type=float, default=10)
    parser.add_argument("--out", type=pathlib.Path)
    arguments = parser.parse_args()
    if arguments.watch:
        if not arguments.out:
            parser.error("--watch needs --out")
        watch(arguments.directory, arguments.watch, arguments.every, arguments.out)
    else:
        print(json.dumps(totals(snapshot(arguments.directory)), indent=2))


if __name__ == "__main__":
    main()
