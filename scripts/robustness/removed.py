#!/usr/bin/env python3
"""The jar taken out of a world and put back: the server starts both times, nothing is left over in the network
for blocks the game dropped, stored data survives, and the network can be built again at the same place.

Usage: removed.py [--loader fabric|neoforge]
"""
import re
import shutil

import lib
import net
from lib import h, check, note

Y = lib.Y
DOMAIN = "back.craft"


def stop(server):
    server.rcon.command("save-all flush")
    server.stop()
    server.cleanup()


def key(bench):
    found = re.search(r"pub: ?\s*([0-9a-f\s]{64,80})", bench.ask("a", f"return output('domain', 'info', '{DOMAIN}')"))
    return found.group(1).replace("\n", "").strip() if found else None


def main():
    lib.setup("removed")
    try:
        password = h.install(lib.jar())
        server = h.Server(password, 1)
        small = net.Small(server).build()
        small.address("a")
        bench = small.bench
        bench.ask("a", f"return output('domain', 'register', '{DOMAIN}')")
        before = key(bench)
        check("before: a domain is registered", before, before)
        server.rcon.command("reload")
        bench.ask("a", "return 'ok'")
        check("/reload: the domain, the address and the log are as before", key(bench) == before
              and small.address("a") and not lib.errors(server.text()), lib.errors(server.text())[:5])
        stop(server)

        jar = h.SERVER / "mods" / lib.jar().name
        aside = h.SERVER / jar.name
        shutil.move(jar, aside)
        server = h.Server(password, 2)
        lib.forceload(server, -4, -4, 20, 8)
        check("without the jar: the server starts", "trunkline" not in h.loaded_mods(server))
        note("without the jar: what the log says about our blocks and data", [line for line in server.text().splitlines()
             if "trunkline" in line.lower() and ("WARN" in line or "ERROR" in line)][:5])
        data = lib.dat().read_bytes()
        stop(server)
        check("without the jar: the stored network is left as it was", lib.dat().read_bytes() == data)

        shutil.move(aside, jar)
        server = h.Server(password, 3)
        bench.reset_steps(server)
        lib.forceload(server, -4, -4, 20, 8)
        text = server.text()
        check("jar back: no errors in the server log", not lib.errors(text), lib.errors(text)[:5])
        kept = server.rcon.command(f"execute if block 0 {Y} 0 trunkline:router")
        note("jar back: the router block", "kept" if "passed" in kept else "dropped by the game while the jar was out")
        present, graph = "passed" in kept, lib.in_graph(server, 0, Y, 0)
        check("jar back: the network holds a router exactly where there is one", present == graph,
              f"block={present}, network={graph}")
        if not present:
            small = net.Small(server, bench)
            x, z = small.x, small.z
            lib.put(server, x, Y, z, "trunkline:router")
            for i in range(1, 8):
                lib.put(server, x + i, Y, z, "trunkline:copper_cable")
            lib.put(server, x + 8, Y, z, "trunkline:registry_node")
            for at in (2, 5):
                lib.put(server, x + at, Y + 1, z, "trunkline:network_interface")
        for name, at in (("a", 2), ("b", 5)):
            server.rcon.command(f"setblock {at} {Y + 1} -1 minecraft:air")
            bench.computer(name, at, Y + 1, -1)
        small = net.Small(server, bench)
        address = small.address("a")
        check("jar back: a computer gets an address again", address, address)
        after = key(bench)
        check("jar back: the domain still has the same owner", after == before, f"{before} -> {after}")
        check("jar back: still no errors", not lib.errors(server.text()), lib.errors(server.text())[:5])
        stop(server)
    finally:
        lib.stop_all()
        lib.finish()


if __name__ == "__main__":
    main()
