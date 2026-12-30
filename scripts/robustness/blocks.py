#!/usr/bin/env python3
"""Network blocks removed and moved by commands, pistons and explosions, and a graph which disagrees with the
world when a chunk is loaded."""
import re
import shutil
import time

import lib
import net
from lib import h, check, note

Y = lib.Y


def block_is(server, x, y, z, block):
    return "passed" in server.rcon.command(f"execute if block {x} {y} {z} {block}")


def agrees(server, label, positions):
    """positions: (x, y, z, block or None). The world holds that block and the network a node exactly when so."""
    wrong = []
    for x, y, z, block in positions:
        there = block is not None and block_is(server, x, y, z, f"trunkline:{block}")
        known = lib.in_graph(server, x, y, z)
        if known != (block is not None) or there != (block is not None):
            wrong.append(f"({x},{y},{z}) expected={block} world={there} network={known}")
    check(f"{label}: network and world agree", not wrong, wrong)


def ping(bench, to, expect=True, label=""):
    out = bench.ask("a", f"return output('ping', '{to}', '1')")
    ok = "reply" in out
    check(f"{label}: ping {'answers' if expect else 'fails'}", ok == expect, out.replace("\n", " | "))


def removals(server, small):
    bench, b = small.bench, small.address("b")
    a = small.address("a")
    cut = (4, Y, 0)
    ping(bench, b, True, "before anything")

    cases = [
        ("setblock air", f"setblock 4 {Y} 0 minecraft:air"),
        ("setblock destroy", f"setblock 4 {Y} 0 minecraft:air destroy"),
        ("setblock another block", f"setblock 4 {Y} 0 minecraft:stone"),
        ("fill air", f"fill 4 {Y} 0 4 {Y} 0 minecraft:air"),
        ("fill replace", f"fill 3 {Y - 1} -2 5 {Y + 1} 2 minecraft:air replace trunkline:copper_cable"),
        ("fill destroy", f"fill 4 {Y} 0 4 {Y} 0 minecraft:air destroy"),
    ]
    for label, command in cases:
        answer = server.rcon.command(command)
        cables = [(i, Y, 0, "copper_cable") for i in range(1, 8)]
        removed = (3, 4, 5) if label == "fill replace" else (4,)
        expected = [(i, y, z, None if i in removed else block) for i, y, z, block in cables]
        agrees(server, label, expected)
        ping(bench, b, False, label)
        if label == "setblock air":
            # From the side which lost its router. Both computers stay on: the path is what is gone.
            out = bench.ask("b", f"return output('ping', '{a}', '1')")
            check("cut off from the router, the other computer (which is on) is not reported as switched off",
                  "host_down" not in out, out.replace("\n", " | "))
        for i in removed:
            lib.put(server, i, Y, 0, "trunkline:copper_cable")
        ping(bench, b, True, f"{label}, repaired")

    # A clone over the cable.
    server.rcon.command(f"setblock 4 {Y} 3 minecraft:stone")
    server.rcon.command(f"clone 4 {Y} 3 4 {Y} 3 4 {Y} 0")
    agrees(server, "clone over a cable", [(*cut, None)])
    lib.put(server, *cut, "trunkline:copper_cable")

    # A piston pushes the cable out of line, then pulls it back.
    lib.put(server, 4, Y, -1, "minecraft:sticky_piston[facing=south]")
    server.rcon.command(f"setblock 4 {Y} -2 minecraft:redstone_block")
    time.sleep(1)
    moved = block_is(server, 4, Y, 1, "trunkline:copper_cable")
    note("piston: the cable was pushed", moved)
    agrees(server, "piston push", [(4, Y, 1, "copper_cable" if moved else None)]
           + ([] if not moved else [(3, Y, 0, "copper_cable")]))
    if moved:
        ping(bench, b, False, "cable pushed out of line")
        server.rcon.command(f"setblock 4 {Y} -2 minecraft:air")
        time.sleep(1)
        agrees(server, "piston pull", [(4, Y, 0, "copper_cable"), (4, Y, 1, None)])
        ping(bench, b, True, "cable pulled back")
    server.rcon.command(f"setblock 4 {Y} -2 minecraft:air")
    server.rcon.command(f"setblock 4 {Y} -1 minecraft:air")
    server.rcon.command(f"setblock 4 {Y} 1 minecraft:air")
    server.rcon.command(f"setblock {cut[0]} {Y} 0 trunkline:copper_cable")
    # Devices hold a block entity and stay where they are.
    lib.put(server, 8, Y, -1, "minecraft:piston[facing=south]")
    server.rcon.command(f"setblock 8 {Y} -2 minecraft:redstone_block")
    time.sleep(1)
    check("piston: a device block is not moved", block_is(server, 8, Y, 0, "trunkline:registry_node"))
    server.rcon.command(f"setblock 8 {Y} -2 minecraft:air")
    server.rcon.command(f"setblock 8 {Y} -1 minecraft:air")

    # Explosion, away from the computers: a field of cable and devices, then TNT among them.
    lib.forceload(server, 40, -8, 63, 15)
    field = [(x, Y, z) for x in range(44, 53) for z in range(0, 5)]
    for x, y, z in field:
        lib.put(server, x, y, z, "trunkline:network_switch" if (x + z) % 3 == 0 else "trunkline:copper_cable")
    for x in (46, 48, 50):
        server.rcon.command(f"summon minecraft:tnt {x} {Y + 1} 2 {{fuse:5}}")
    time.sleep(3)
    wrong, destroyed = [], 0
    for x, y, z in field:
        there = (block_is(server, x, y, z, "trunkline:network_switch")
                 or block_is(server, x, y, z, "trunkline:copper_cable"))
        destroyed += not there
        if there != lib.in_graph(server, x, y, z):
            wrong.append((x, y, z, there))
    note("explosion", f"{destroyed} of {len(field)} network blocks destroyed")
    check("explosion: network and world agree", destroyed > 0 and not wrong, wrong)
    ping(bench, b, True, "after all removals")


def copies(server, bench):
    """A configured access point copied by command: what the copy is."""
    server.rcon.command(f"trunkline password set 20 {Y} 4 pw")
    lib.put(server, 20, Y, 4, "trunkline:access_point")
    server.rcon.command(f"trunkline password set 20 {Y} 4 apsecret")
    lib.put(server, 20, Y, 3, "computercraft:computer_advanced{ComputerId:120,On:0b}")
    bench.install("cfg", 120)
    lib.put(server, 20, Y, 3, "minecraft:air")
    bench.computer("cfg", 20, Y, 3)
    out = bench.ask("cfg", """
        local ap = peripheral.find('trunkline_access_point')
        ap.unlock('apsecret')
        local ok, code = ap.set({ ssid = 'private', key = 'hunter2' })
        return tostring(ok) .. ' ' .. tostring(code) .. ' ' .. textutils.serialise(ap.info(), { compact = true })""")
    check("copy: the original access point is configured with a key", "private" in out and "secured=true" in out, out)
    server.rcon.command("save-all flush")
    data = server.rcon.command(f"data get block 20 {Y} 4")
    note("copy: the block entity keeps the settings", data)
    server.rcon.command(f"clone 20 {Y} 4 20 {Y} 4 22 {Y} 4")
    lib.put(server, 22, Y, 3, "minecraft:stone")
    server.rcon.command(f"setblock 22 {Y} 3 computercraft:computer_advanced{{ComputerId:121,On:0b}}")
    bench.install("cfg2", 121)
    server.rcon.command(f"setblock 22 {Y} 3 minecraft:air")
    bench.computer("cfg2", 22, Y, 3)
    copy = bench.ask("cfg2", """
        local ap = peripheral.find('trunkline_access_point')
        return textutils.serialise(ap.info(), { compact = true })""")
    check("copy: a cloned access point keeps its name and key", "private" in copy and "secured=true" in copy,
          f"clone reports {copy}")


def mismatch(server, password, small):
    """The stored graph is put back to an earlier moment than the world: what a crash between the two writes,
    or an edit of the world with the mod absent, leaves behind."""
    bench = small.bench
    lib.put(server, 30, Y, 4, "trunkline:router")
    lib.put(server, 31, Y, 4, "trunkline:copper_cable")
    note("computers, first run", server.rcon.command("computercraft dump"))
    server.rcon.command("save-all flush")
    server.stop()
    server.cleanup()
    old = lib.dat().read_bytes()

    server = h.Server(password, server.run + 1)
    bench.reset_steps(server)
    lib.forceload(server, -4, -4, 36, 8)
    time.sleep(5)
    note("computers, second run", server.rcon.command("computercraft dump"))
    server.rcon.command(f"setblock 31 {Y} 4 minecraft:air")
    server.rcon.command(f"setblock 30 {Y} 4 minecraft:stone")
    lib.put(server, 32, Y, 4, "trunkline:network_switch")
    lib.put(server, 33, Y, 4, "trunkline:fiber_cable")
    server.rcon.command("save-all flush")
    server.stop()
    server.cleanup()
    lib.dat().write_bytes(old)

    server = h.Server(password, server.run + 1)
    bench.reset_steps(server)
    lib.forceload(server, -4, -4, 36, 8)
    time.sleep(3)
    agrees(server, "stale graph, after the chunk loads",
           [(30, Y, 4, None), (31, Y, 4, None), (32, Y, 4, "network_switch"), (33, Y, 4, "fiber_cable")])
    note("computers after the restart", [server.rcon.command("computercraft dump"),
         server.rcon.command(f"data get block 5 {Y + 1} -1"), server.rcon.command(f"data get block 2 {Y + 1} -1")])
    b = small.address("b")
    ping(bench, b, True, "stale graph reconciled")

    # Unload and reload: nothing changes, and a cable in an unloaded chunk still carries traffic.
    address = small.address("a")
    server.rcon.command("forceload remove all")
    time.sleep(10)
    lib.forceload(server, -4, -4, 36, 8)
    bench.reset_steps(server)
    check("unload and reload: same address", small.address("a", 90) == address, address)
    ping(bench, b, True, "after unload and reload")
    check("blocks: no errors in the server log", not lib.errors(server.text()), lib.errors(server.text())[:5])
    server.stop()


def main():
    lib.setup("blocks")
    try:
        password = h.install(lib.jar())
        server = h.Server(password, 1)
        small = net.Small(server).build(rack=False)
        lib.forceload(server, -4, -4, 36, 8)
        removals(server, small)
        copies(server, small.bench)
        mismatch(server, password, small)
    finally:
        lib.stop_all()
        lib.finish()


if __name__ == "__main__":
    main()
