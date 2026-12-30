#!/usr/bin/env python3
"""Tower backhaul over distance, keyed towers, a keyed access point with a turtle's wireless interface, and a
backbone link to the Nether."""
import time

import lib
from lib import h, check, note

Y = lib.Y
NETHER = "minecraft:the_nether"
BEACON = "while true do sleep(1) end"


def admin(bench, name, x, y, z, dim=None):
    """A computer beside a device, which is its peripheral."""
    bench.computer(name, x, y, z, dim=dim)


def address(bench, name, interface="eth0", seconds=40):
    try:
        return bench.until(name, f"local i = trunkline.interfaces().{interface} return i and i.address or ''",
                           lambda a: a.startswith("192.168."), seconds, "an address")
    except AssertionError:
        return None


def configure(bench, name, table):
    return bench.ask(name, f"""
        local d = peripheral.find('trunkline_tower') or peripheral.find('trunkline_access_point')
        d.unlock('pw')
        local ok, code, message = d.set({table})
        return tostring(ok) .. ' ' .. tostring(code) .. ' ' .. tostring(message)""")


def ping(bench, name, to):
    out = bench.ask(name, f"return output('ping', '{to}', '1')")
    return "reply" in out, out.replace("\n", " | ")


def set_address(bench, name):
    """Drops the lease and asks again, so that an old address does not look like a live link."""
    bench.ask(name, "trunkline.release('eth0') trunkline.renew('eth0') return 'ok'")
    time.sleep(3)


def towers(server, bench):
    x0, z = 0, 0
    lib.forceload(server, -4, -4, 12, 4)
    lib.put(server, 0, Y, z, "trunkline:router")
    for i in (1, 2, 3):
        lib.put(server, i, Y, z, "trunkline:copper_cable")
    lib.put(server, 2, Y + 1, z, "trunkline:network_interface")
    bench.computer("a", 2, Y + 1, z - 1)
    lib.put(server, 4, Y, z, "trunkline:radio_tower")
    server.rcon.command(f"trunkline password set 4 {Y} {z} pw")
    admin(bench, "near", 4, Y, z - 1)
    note("tower: configure near", configure(bench, "near", "{ channel = 'hill', key = 'k1' }"))

    def far(distance, z):
        x = 4 + distance
        lib.forceload(server, x - 2, z - 2, x + 4, z + 2)
        lib.put(server, x, Y, z, "trunkline:radio_tower")
        server.rcon.command(f"trunkline password set {x} {Y} {z} pw")
        lib.put(server, x + 1, Y, z, "trunkline:copper_cable")
        lib.put(server, x + 1, Y + 1, z, "trunkline:network_interface")
        bench.computer("b", x + 1, Y + 1, z - 1)
        bench.computer("farcfg", x, Y, z - 1)
        return x

    results = {}
    a = address(bench, "a")
    check("tower: the wired computer has an address", a, a)
    for distance, masts_near, masts_far in ((100, 0, 0), (150, 0, 0), (150, 1, 0), (150, 1, 1), (300, 3, 3)):
        x = far(distance, 0)
        note("tower: configure far", configure(bench, "farcfg", "{ channel = 'hill', key = 'k1' }"))
        for m in range(1, 4):
            server.rcon.command(f"setblock 4 {Y + m} 0 " + ("trunkline:tower_mast" if m <= masts_near else "minecraft:air"))
            server.rcon.command(f"setblock {x} {Y + m} 0 " + ("trunkline:tower_mast" if m <= masts_far else "minecraft:air"))
        set_address(bench, "b")
        b = address(bench, "b", seconds=20)
        linked = bool(b)
        results[(distance, masts_near, masts_far)] = linked
        note(f"tower: {distance} blocks, masts {masts_near}+{masts_far}", f"linked={linked} {b}")
        if linked and distance == 150 and masts_far == 1:
            server.rcon.command(f"forceload remove 16 -4 {x - 20} 4")
            ok, out = ping(bench, "a", b)
            check("tower: traffic crosses the backhaul with the chunks between unloaded", ok, out)
            note("tower: wrong key", configure(bench, "farcfg", "{ key = 'other' }"))
            time.sleep(1)
            ok, out = ping(bench, "a", b)
            check("tower: towers with different keys do not link", not ok, out)
            configure(bench, "farcfg", "{ key = 'k1' }")
            time.sleep(1)
            ok, out = ping(bench, "a", b)
            check("tower: the right key links them again", ok, out)
            server.rcon.command(f"setblock {x} {Y} 0 minecraft:air")
            time.sleep(1)
            ok, out = ping(bench, "a", b)
            check("tower: breaking the far tower cuts the link", not ok, out)
        for m in range(1, 4):
            server.rcon.command(f"setblock {x} {Y + m} 0 minecraft:air")
        for pos in ((x, Y, 0), (x + 1, Y, 0), (x + 1, Y + 1, 0), (x + 1, Y + 1, -1), (x, Y, -1)):
            server.rcon.command("setblock %d %d %d minecraft:air" % pos)
    check("tower: 100 blocks links without masts (range 128)", results[(100, 0, 0)])
    check("tower: 150 blocks does not link without masts", not results[(150, 0, 0)])
    check("tower: 150 blocks links with masts on both (192)", results[(150, 1, 1)])
    check("tower: 300 blocks links with three masts on both (320)", results[(300, 3, 3)])
    note("tower: 150 blocks with a mast on one side only", results[(150, 1, 0)])
    for m in range(1, 4):
        server.rcon.command(f"setblock 4 {Y + m} 0 minecraft:air")
    server.rcon.command(f"setblock 4 {Y} -1 minecraft:air")
    server.rcon.command(f"setblock 4 {Y} 0 trunkline:copper_cable")
    return a


def access_point(server, bench, a):
    lib.forceload(server, -4, -4, 12, 79)
    lib.put(server, 6, Y, 0, "trunkline:copper_cable")
    lib.put(server, 5, Y, 0, "trunkline:copper_cable")
    lib.put(server, 7, Y, 0, "trunkline:access_point")
    server.rcon.command(f"trunkline password set 7 {Y} 0 pw")
    admin(bench, "apcfg", 7, Y, -1)
    note("ap: configure", configure(bench, "apcfg", "{ ssid = 'cafe', key = 'beans123' }"))
    bench.computer("turtle", 7, Y, 4, kind="turtle_advanced",
                   extra=',Fuel:5000,LeftUpgrade:{id:"trunkline:wireless_nic"}')
    out = bench.ask("turtle", "return tostring(peripheral.getType('left')) .. ' ' .. textutils.serialise(trunkline.networks('wlan0') or {}, { compact = true })")
    check("turtle: the wireless interface upgrade is there and sees the access point",
          "trunkline_nic" in out and "cafe" in out, out)
    check("turtle: a keyed access point gives no address without the key", not address(bench, "turtle", "wlan0", 8))
    wrong = bench.ask("turtle", "local ok, c = trunkline.join('wlan0', 'cafe', 'nope') sleep(2) local i = trunkline.interfaces().wlan0 "
                                "return tostring(ok) .. ' ' .. tostring(c) .. ' ' .. tostring(i.address) .. ' ' .. tostring(i.reason)")
    check("turtle: a wrong key gets no address", "192.168." not in wrong, wrong)
    bench.ask("turtle", "trunkline.join('wlan0', 'cafe', 'beans123') return 'ok'")
    w = address(bench, "turtle", "wlan0")
    check("turtle: the right key gets an address", w, w)
    if not w:
        return
    ok, out = ping(bench, "turtle", a)
    check("turtle: reaches the wired computer over the radio", ok, out)
    moved = bench.ask("turtle", "for i = 1, 4 do turtle.up() end local n = 0 while n < 40 and turtle.back() do n = n + 1 end return n", seconds=90)
    time.sleep(2)
    state = bench.ask("turtle", "local i = trunkline.interfaces().wlan0 return tostring(i.up) .. ' ' .. tostring(i.reason)")
    ok, out = ping(bench, "turtle", a)
    check("turtle: out of range (more than 24 blocks) the link drops", not ok and state.startswith("false"),
          f"moved {moved}; {state}; {out}")
    bench.ask("turtle", "local n = 0 while n < 40 and turtle.forward() do n = n + 1 end return n", seconds=90)
    time.sleep(3)
    ok, out = ping(bench, "turtle", a)
    check("turtle: back in range it works again with the key it was given", ok and address(bench, "turtle", "wlan0"), out)


def backbone(server, password, bench, a):
    """Pairing is a player's action with the analyzer, so the pair is written into the stored data."""
    lib.forceload(server, -4, -4, 24, 8)
    lib.forceload(server, -4, -4, 12, 4, NETHER)
    lib.put(server, 3, Y, 1, "trunkline:copper_cable")
    lib.put(server, 3, Y, 2, "trunkline:backbone_terminal")
    server.rcon.command(f"execute in {NETHER} run fill -2 99 -2 10 102 2 minecraft:air")
    lib.put(server, 0, 100, 0, "trunkline:backbone_terminal", NETHER)
    for i in (1, 2, 3):
        lib.put(server, i, 100, 0, "trunkline:copper_cable", NETHER)
    lib.put(server, 2, 101, 0, "trunkline:network_interface", NETHER)
    admin(bench, "nether", 2, 101, -1, NETHER)
    check("backbone: before pairing the Nether computer has no address", not address(bench, "nether", seconds=8))
    server.rcon.command("save-all flush")
    server.stop()
    server.cleanup()

    near, deep = f"minecraft:overworld,3,{Y},2", f"{NETHER},0,100,0"
    root = lib.read_nbt(lib.dat())
    paired = 0
    for node in lib.network_of(root)["nodes"][1][1]:
        partner = {near: deep, deep: near}.get(node["pos"][1])
        if partner:
            node["attributes"][1][0] = lib.STRING
            node["attributes"][1][1] += ["pair", partner]
            paired += 1
    lib.write_nbt(lib.dat(), root)
    check("backbone: both terminals are in the stored data", paired == 2, paired)

    def start(run):
        s = h.Server(password, run)
        bench.reset_steps(s)
        lib.forceload(s, -4, -4, 24, 8)
        lib.forceload(s, -4, -4, 12, 4, NETHER)
        return s

    server = start(server.run + 1)
    n = address(bench, "nether", seconds=60)
    check("backbone: across dimensions the Nether computer gets an address from the Overworld router", n, n)
    if n:
        ok, out = ping(bench, "nether", a)
        check("backbone: and reaches the Overworld computer", ok, out)
        ok, out = ping(bench, "a", n)
        check("backbone: and the other way round", ok, out)
        server.rcon.command(f"setblock 3 {Y} 2 minecraft:air")
        time.sleep(1)
        ok, out = ping(bench, "nether", a)
        check("backbone: breaking a terminal cuts the link", not ok, out)
        server.rcon.command(f"setblock 3 {Y} 2 trunkline:backbone_terminal")
        said = server.rcon.command(f"trunkline diagnose 3 {Y} 2")
        note("backbone: the replaced terminal", said)
        time.sleep(1)
        ok, out = ping(bench, "nether", a)
        check("backbone: a replaced terminal is unpaired and carries nothing", not ok and "not paired" in said, said)
    check("radio and backbone: no errors in the server log", not lib.errors(server.text()), lib.errors(server.text())[:5])
    server.stop()


def main():
    lib.setup("radio")
    try:
        password = h.install(lib.jar())
        server = h.Server(password, 1)
        bench = lib.Bench(server)
        for number, name in enumerate(("a", "b", "near", "farcfg", "apcfg", "turtle", "nether"), 100):
            bench.install(name, number)
        a = towers(server, bench)
        access_point(server, bench, a)
        backbone(server, password, bench, a)
    finally:
        lib.stop_all()
        lib.finish()


if __name__ == "__main__":
    main()
