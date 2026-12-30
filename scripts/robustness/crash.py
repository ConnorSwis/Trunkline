#!/usr/bin/env python3
"""SIGKILL during traffic and saving, on the demonstration network; then what survived.

Part 1: several kills of a server with web traffic running, with and without a save in flight.
Part 2: kills timed to the moment trunkline.dat is being rewritten, on a network big enough to make that
moment measurable.
"""
import json
import os
import random
import re
import shutil
import time

import lib
from lib import h, check, note

ORIGIN = lib.scenario.ORIGIN
AREA = (ORIGIN[0] - 2, ORIGIN[2] - 1, ORIGIN[0] + 16, ORIGIN[2] + 14)
# The demonstration's computers which are driven; the others run by themselves.
REMOTES = ("alice", "bob", "diag")
ROUNDS = 6
RACE_ROUNDS = 10

BROWSING = """
    local ok = 0
    for i = 1, 40 do
      pcall(drive, { 'browser', '@NORTH@' }, function(s) s.waitFor('Welcome to', 20) ok = ok + 1 s.char('q') end)
    end
    return ok"""


def demo_up(server):
    lib.forceload(server, *AREA)
    built = server.rcon.command(f"trunkline demo build {ORIGIN[0]} {ORIGIN[1]} {ORIGIN[2]}")
    found = re.search(r"with (\S+) and (\S+)\. ", built)
    check("demonstration built", found, built)
    bench = lib.Bench(server)
    bench.north, bench.south = found.group(1), found.group(2)
    lines, answer = bench.wait_ready("the demonstration to set itself up")
    bench.ids = {name: int(re.search(r"computer (\d+)", detail).group(1))
                 for name, (_, detail) in lines.items() if detail.startswith("computer ")}
    bench.remotes = REMOTES
    bench.install_remotes()
    return bench


def owners(bench):
    registry = lib.network_of(lib.read_nbt(lib.dat()))["registry"][1]
    return json.dumps(registry, sort_keys=True)


def domain_keys(bench):
    # Straight after a restart the asking computer may not have its address back yet.
    h.wait(lambda: re.search(r"addr \d", bench.output("diag", "ip")), 60, "an address on diag", bench.server.process)
    out = {}
    for domain in (bench.north, bench.south):
        info = bench.output("diag", "domain", "info", domain)
        found = re.search(r"pub: ?\s*([0-9a-f\s]{64,80})", info)
        out[domain] = found.group(1).replace("\n", "").strip() if found else info
    return out


def files_containing(directory, needle):
    found = []
    if directory.exists():
        for path in directory.rglob("*"):
            if path.is_file() and needle.encode() in path.read_bytes():
                found.append(str(path.relative_to(directory)))
    return found


def verify(bench, label, keys):
    server = bench.server
    text = server.text()
    check(f"{label}: stored network loads", "cannot be used" not in text and "cannot be read" not in text,
          [line for line in text.splitlines() if "cannot be" in line])
    check(f"{label}: no errors in the server log", not lib.errors(text), lib.errors(text)[:6])
    try:
        lines, answer = bench.wait_ready(f"{label}: everything serving again")
        check(f"{label}: every computer, domain and phone network is back by itself", True)
    except AssertionError:
        lines, answer = bench.demo_status()
        check(f"{label}: every computer, domain and phone network is back by itself", False,
              {n: d for n, (ok, d) in lines.items() if not ok} or answer)
    now = domain_keys(bench)
    check(f"{label}: domain owners unchanged", now == keys, f"{keys} -> {now}")
    try:
        bench.browse("bob", bench.north, f"Welcome to {bench.north}", None)
        check(f"{label}: page loads by name across the router", True)
    except AssertionError as e:
        check(f"{label}: page loads by name across the router", False, e)


def part_traffic(server, password):
    bench = demo_up(server)
    keys = domain_keys(bench)
    server.rcon.command("save-all flush")
    modes = ["during save-all", "during save-all flush", "no save asked", "during save-all flush",
             "just after a change, no save", "during shutdown"]
    for number in range(1, ROUNDS + 1):
        mode = modes[number - 1]
        bench.post("alice", BROWSING.replace("@NORTH@", bench.south))
        bench.post("bob", BROWSING.replace("@NORTH@", bench.north))
        time.sleep(3 + random.uniform(0, 3))
        x = ORIGIN[0] + number + 2
        if mode == "just after a change, no save":
            lib.put(server, x, ORIGIN[1], ORIGIN[2] + 5, "trunkline:copper_cable")
        if mode.startswith("during save-all"):
            lib.send_only(server, mode.removeprefix("during "))
            delay = random.uniform(0.0, 0.15)
        elif mode == "during shutdown":
            lib.send_only(server, "stop")
            delay = random.uniform(0.0, 0.6)
        else:
            delay = 0.0
        time.sleep(delay)
        lib.kill(server)
        state = lib.readable(lib.dat())
        check(f"kill {number} ({mode}, {delay * 1000:.0f} ms after): trunkline.dat on disk is a whole file",
              state == "ok", state)
        server = h.Server(password, number + 1)
        bench.reset_steps(server)
        query = server.rcon.command("forceload query")
        if "No force loaded" in query:
            note(f"kill {number}: forced chunks", "the forceload itself was lost; added again")
        lib.forceload(server, *AREA)
        if mode == "just after a change, no save":
            block = server.rcon.command(f"execute if block {x} {ORIGIN[1]} {ORIGIN[2] + 5} trunkline:copper_cable")
            present = "passed" in block
            graph = lib.in_graph(server, x, ORIGIN[1], ORIGIN[2] + 5)
            check("kill after an unsaved change: block and network agree after restart", present == graph,
                  f"block present={present}, in network={graph}")
            if present:
                server.rcon.command(f"setblock {x} {ORIGIN[1]} {ORIGIN[2] + 5} minecraft:air")
        for name in REMOTES:
            bench.restart_computer(name)
        verify(bench, f"restart {number}", keys)
    return server, bench


def part_race(server, password, bench):
    """Kills at the instant trunkline.dat starts being rewritten."""
    x, z = ORIGIN[0] + 40, ORIGIN[2] + 40
    lib.forceload(server, x, z, x + 175, z + 175)
    nodes = 0
    for layer in range(3):
        answer = server.rcon.command(f"fill {x} {ORIGIN[1] + 2 * layer} {z} {x + 175} {ORIGIN[1] + 2 * layer} "
                                     f"{z + 175} trunkline:copper_cable")
        got = re.search(r"filled (\d+)", answer)
        nodes += int(got.group(1)) if got else 0
    server.rcon.command("save-all flush")
    note("race: network size", f"{nodes} cables added; trunkline.dat is {lib.dat().stat().st_size} bytes")
    keep = h.SERVER / "trunkline.dat.good"
    truncated = []
    run = server.run
    for attempt in range(1, RACE_ROUNDS + 1):
        shutil.copy(lib.dat(), keep)
        before = os.stat(lib.dat())
        lib.send_only(server, "save-all")
        deadline = time.time() + 20
        seen = False
        while time.time() < deadline:
            now = os.stat(lib.dat())
            if now.st_mtime_ns != before.st_mtime_ns or now.st_size != before.st_size:
                server.process.kill()
                seen = True
                break
        lib.kill(server)
        size = lib.dat().stat().st_size
        state = lib.readable(lib.dat())
        note(f"race {attempt}", f"saw the rewrite={seen}; {before.st_size} bytes before, {size} after the kill: {state}")
        if state != "ok":
            truncated.append(attempt)
        run += 1
        if state != "ok" and len(truncated) == 1:
            # What the player finds on the next start.
            server = h.Server(password, run)
            status = server.rcon.command("trunkline status")
            text = server.text()
            check("after a kill during the write, the next start still has a network", "cannot be" not in text,
                  [line for line in text.splitlines() if "cannot be" in line or "trunkline status" in line][:3]
                  + [status])
            names = [p.name for p in lib.dat().parent.iterdir() if p.name.startswith("trunkline")]
            note("race: files left beside trunkline.dat (no backup copy to recover from)", names)
            server.rcon.command("stop")
            server.process.wait(timeout=120)
            server.cleanup()
            shutil.copy(keep, lib.dat())
            run += 1
        elif state != "ok":
            shutil.copy(keep, lib.dat())
        if len(truncated) >= 3:
            break
        server = h.Server(password, run)
        lib.forceload(server, x, z, x + 175, z + 175)
    check(f"trunkline.dat survives a kill during its rewrite ({attempt} timed kills)", not truncated,
          f"left truncated in attempts {truncated}")
    return server


def main():
    lib.setup("crash")
    try:
        password = h.install(lib.jar(), [lib.helper()])
        server = h.Server(password, 1)
        server, bench = part_traffic(server, password)
        # The demonstration world, saved cleanly, is what the damaged-data phase starts from.
        server.rcon.command("save-all flush")
        part_race(server, password, bench)
    finally:
        lib.stop_all()
        lib.finish()


if __name__ == "__main__":
    main()
