#!/usr/bin/env python3
"""Opens a copy of a world on a throwaway production server of either loader, twice, and compares what it holds
(compare.py) before, after the first run and after the restart. Every difference is printed; nothing is hidden.

Usage: check.py --loader fabric|neoforge --name LABEL [--jar PATH] (--world ZIP_OR_FOLDER | --create)
  --world   a world to open; it is copied, never changed
  --create  no world given: build the demonstration (/trunkline demo build) in a new one
Ready means: the demonstration's own status check passes; any other world is given 30 seconds. Every chunk with one of
our blocks is kept loaded during a run.
Works under .work/worlds/<LABEL>/ (server, reports, readings, console logs); the finished world stays there.
The Minecraft EULA is accepted only inside that folder, only with TRUNKLINE_ACCEPT_EULA=true.
"""
import argparse
import gzip
import json
import pathlib
import re
import shutil
import sys
import time

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path[:0] = [str(HERE), str(HERE.parent), str(HERE.parent / "server-test")]
import compare  # noqa: E402
import release  # noqa: E402
import run  # noqa: E402

WORK = ROOT / ".work" / "worlds"


def load_everything(server, reading):
    """Keeps every chunk which holds one of our blocks loaded, so that the server reads and writes them all."""
    chunks = set()
    for place in reading["blocks"]:
        dimension, x, _, z = place.split(" ")
        name = {"DIM-1": "minecraft:the_nether", "DIM1": "minecraft:the_end"}.get(dimension, "minecraft:overworld")
        chunks.add((name, int(x), int(z)) if ":" not in dimension else (dimension, int(x), int(z)))
    chunks = {(name, x >> 4, z >> 4) for name, x, z in chunks}
    for name, x, z in sorted(chunks):
        server.rcon.command(f"execute in {name} run forceload add {x * 16} {z * 16}")
    return sorted(chunks)


def release_chunks(server, chunks):
    for name, x, z in chunks:
        server.rcon.command(f"execute in {name} run forceload remove {x * 16} {z * 16}")


def demonstration(world):
    """Whether this world holds a built demonstration (the file of a removed one stays behind, empty)."""
    path = world / "data" / "trunkline_demo.dat"
    return path.is_file() and bool(compare.nbt(gzip.decompress(path.read_bytes())).get("data"))


def ready(server, world, label):
    """Waits for the world to work again and returns what it says about itself."""
    command = server.rcon.command
    answers = {}
    if demonstration(world):
        def demo():
            answer = command("trunkline demo status")
            counts = re.search(r"(\d+) of (\d+) checks pass", answer)
            return answer if counts and counts.group(1) == counts.group(2) else None

        answers["demo"] = run.wait(demo, 300, f"{label}: the demonstration", server.process)
        run.check(f"{label}: the demonstration works", True, re.search(r"\d+ of \d+", answers["demo"]).group(0))
    else:
        time.sleep(30)  # nothing in such a world reports that it is ready
    for name in ("trunkline status", "trunkline rack list"):
        answers[name] = command(name)
    return answers


def note(path, reading):
    path.write_text(json.dumps(reading, indent=1, sort_keys=True))
    print(f"{path.stem}: {compare.summary(reading)}", flush=True)


def report(title, before, after, out):
    found = list(compare.differences(before, after))
    lines = [f"{title}: {len(found)} differences"] + [f"  {p}: {w}" for p, w in found]
    out.write_text("\n".join(lines) + "\n")
    print("\n".join(lines[:60]), flush=True)
    return len(found)


def session(password, number, world, label, first_build=None):
    server = run.Server(password, number)
    try:
        if first_build:
            first_build(server)
        loaded = load_everything(server, compare.read(world)) if not first_build else []
        answers = ready(server, world, label)
        release_chunks(server, loaded)
        server.rcon.command("save-all flush")
        server.stop()
        return answers
    finally:
        server.cleanup()
        lines = [line for line in server.text().splitlines()
                 if re.search(r"/(WARN|ERROR|FATAL)\]", line)
                 and not any(e in line for e in run.EXPECTED_ERRORS)]
        (run.REPORTS / f"warnings-run{number}.txt").write_text(run.sanitise("\n".join(lines)) + "\n")


def build_demo(server):
    layout = json.loads((ROOT / "demo" / "world.json").read_text())
    x, y, z = layout["origin"]
    command = server.rcon.command
    command(f"forceload add {x - 2} {z - 1} {x + 24} {z + 26}")
    run.wait(lambda: "not loaded" not in command(f"setblock {x + 6} {y + 6} {z + 6} minecraft:air"), 60,
             "chunks", server.process)
    command(f"trunkline demo build {x} {y} {z}")

    def built():
        answer = command("trunkline demo status")
        counts = re.search(r"(\d+) of (\d+) checks pass", answer)
        return counts and counts.group(1) == counts.group(2)

    run.wait(built, 300, "the new demonstration", server.process)
    command(f"forceload remove {x - 2} {z - 1} {x + 24} {z + 26}")


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--loader", choices=run.LOADERS, required=True)
    parser.add_argument("--name", required=True)
    parser.add_argument("--jar", type=pathlib.Path)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--world", type=pathlib.Path)
    source.add_argument("--create", action="store_true")
    arguments = parser.parse_args()
    run.set_loader(arguments.loader)
    jar = (arguments.jar or run.mod_jar()).resolve()
    work = WORK / arguments.name
    work.mkdir(parents=True, exist_ok=True)
    release.use_directory(work)
    password = release.install_server([jar, *run.dependencies(), run.helper_jar()])
    world = run.SERVER / "world"
    readings = {}
    if arguments.world:
        if arguments.world.is_dir():
            shutil.copytree(arguments.world, world)
            (world / "session.lock").unlink(missing_ok=True)
        else:
            compare.unpack(arguments.world, world)
        readings["0-as-given"] = compare.read(world)
        note(run.REPORTS / "0-as-given.json", readings["0-as-given"])
    failed = None
    try:
        for number, key in ((1, "1-first-run"), (2, "2-restarted")):
            answers = session(password, number, world, f"run {number}",
                              build_demo if number == 1 and arguments.create else None)
            (run.REPORTS / f"answers-run{number}.json").write_text(run.sanitise(json.dumps(answers, indent=1)))
            readings[key] = compare.read(world)
            note(run.REPORTS / f"{key}.json", readings[key])
    except AssertionError as error:
        failed = str(error)
        print(f"FAILED: {failed}", flush=True)
        readings["failed"] = compare.read(world)
        note(run.REPORTS / "failed.json", readings["failed"])
    finally:
        if (run.SERVER / run.MARKER).exists():
            run.write_properties("")
    names = list(readings)
    for before, after in zip(names, names[1:]):
        report(f"{before} -> {after}", readings[before], readings[after], run.REPORTS / f"diff-{after}.txt")
    # The next use of this folder installs the server again; only the world, its console and the mark that this
    # script's server helpers made the folder are worth their room.
    for path in run.SERVER.iterdir():
        if path.name in ("world", run.MARKER) or path.name.startswith("console"):
            continue
        shutil.rmtree(path) if path.is_dir() else path.unlink()
    print(f"{arguments.name}: {'FAILED: ' + failed if failed else 'ran'}; reports in {run.REPORTS}")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
