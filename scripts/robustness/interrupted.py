#!/usr/bin/env python3
"""Interrupted saves. (1) The server is SIGKILLed again and again while it writes, after page loads
have dirtied its stores; every data file must be whole afterwards and the domain owners unchanged. (2) Each data file is
cut in half, and left-over temporary files are planted; the server must start, say so, keep the damaged file and
never silently start that store empty.

Usage: interrupted.py [--loader fabric|neoforge] [--rounds N]   (default 20 kills)
"""
import random
import sys
import time

import lib
from lib import h, check, note
import town as towns


def kills(town, password, rounds):
    world = h.SERVER / "world"
    books = town.books()
    run = 1
    bad = []
    random.seed(7)
    for n in range(rounds):
        town.phone()
        town.story.phone("cora", f"browse http://{town.s.north}/")
        town.story.phone("cora", f"browse http://{town.s.south}/")
        lib.send_only(town.s.server, "save-all flush")
        time.sleep(random.random() * 1.5)
        lib.kill(town.s.server)
        broken = towns.unreadable(world)
        if broken:
            bad.append((n, broken))
        run += 1
        town.restarted(h.Server(password, run))
        now = town.books()
        if now != books:
            bad.append((n, f"the domain owners changed: {books} -> {now}"))
            break
    check(f"{rounds} kills during a save leave every file whole and the domain owners unchanged", not bad, bad[:5])
    return run


def damaged(town, password, run):
    world = h.SERVER / "world"
    town.s.command("save-all flush")
    town.s.server.stop()
    town.s.server.cleanup()
    files = towns.data_files(world)
    note("data files", [str(p.relative_to(world)) for p in files])
    for path in files:
        good = path.read_bytes()
        keep = {p: p.read_bytes() for p in files}
        path.write_bytes(good[:len(good) // 2])
        # What a save which died half way leaves behind.
        (path.parent / (path.name + ".tmp")).write_bytes(good[:7])
        run += 1
        server = h.Server(password, run)
        server.rcon.command("save-all flush")
        server.stop()
        server.cleanup()
        text = (h.SERVER / f"console-{run}.log").read_text(errors="replace")
        said = [line for line in text.splitlines() if path.name in line or "damaged" in line.lower()]
        aside = [p for p in path.parent.iterdir() if p.name.startswith(path.stem) and p != path
                 and not p.name.endswith(".tmp")]
        # With no earlier copy to fall back on, the damaged file is left as it is; else it is put aside.
        left = path.exists() and path.read_bytes() == good[:len(good) // 2]
        check(f"{path.name} cut in half: the server starts, says so and keeps the damaged bytes",
              said and (aside or left), {"said": said[:3], "kept": [p.name for p in aside], "left alone": left})
        check(f"{path.name} cut in half: no empty file replaces it",
              not path.exists() or path.stat().st_size > len(good) // 4, path.exists() and path.stat().st_size)
        for other, data in keep.items():
            other.write_bytes(data)
    return run


def main():
    rounds = 20
    if "--rounds" in sys.argv:
        at = sys.argv.index("--rounds")
        rounds = int(sys.argv[at + 1])
        del sys.argv[at:at + 2]
    lib.setup("interrupted")
    try:
        password = h.install(lib.jar(), [lib.helper()])
        town = towns.Town(h.Server(password, 1))
        town.build()
        run = kills(town, password, rounds)
        damaged(town, password, run)
    finally:
        lib.stop_all()
        lib.finish()
    sys.exit(any(r["ok"] is False for r in lib.results))


if __name__ == "__main__":
    main()
