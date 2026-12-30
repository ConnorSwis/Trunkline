#!/usr/bin/env python3
"""Stored data: damaged, truncated, wrong version, missing, and two worlds in one directory."""
import hashlib
import json
import re
import shutil

import lib
import net
from lib import h, check, note

Y = lib.Y
DOMAIN = "keep.craft"


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()[:16] if path.exists() else "absent"


def boot(password, run):
    server = h.Server(password, run)
    return server


def stop(server):
    server.rcon.command("save-all flush")
    server.stop()
    server.cleanup()


PROBE = """
    local out = {}
    local names = {}
    for name in pairs(trunkline and trunkline.interfaces() or {}) do names[#names + 1] = name end
    out.interfaces = table.concat(names, ',')
    local nic = peripheral.find('trunkline_nic')
    if nic then
      local ok, a, b, c = pcall(nic.info)
      out.nic = tostring(ok) .. ' ' .. tostring(a and textutils.serialise(a, { compact = true })) .. ' ' .. tostring(b) .. ' ' .. tostring(c)
      local ok2, d, e = pcall(nic.diagnose)
      out.diagnose = tostring(ok2) .. ' ' .. tostring(d) .. ' ' .. tostring(e)
    else
      out.nic = 'no peripheral'
    end
    out.ip = output('ip')
    out.ping = output('ping', '192.168.1.1', '1')
    out.nslookup = output('nslookup', 'keep.craft')
    out.ls = output('ls')
    return textutils.serialiseJSON(out)"""


def variants(good):
    def nbt(change):
        def apply(path):
            root = lib.read_nbt(path)
            change(root)
            lib.write_nbt(path, root)
        return apply

    return [
        ("truncated-half", lambda p: p.write_bytes(good[:len(good) // 2])),
        ("truncated-64-bytes", lambda p: p.write_bytes(good[:-64])),
        ("empty-file", lambda p: p.write_bytes(b"")),
        ("garbage", lambda p: p.write_bytes(b"not a data file\n" * 40)),
        ("version-99", nbt(lambda r: lib.network_of(r)["version"].__setitem__(1, 99))),
        ("version-0", nbt(lambda r: lib.network_of(r)["version"].__setitem__(1, 0))),
        ("damaged-routers", nbt(lambda r: lib.network_of(r).__setitem__("routers", [lib.STRING, "gone"]))),
        ("damaged-racks", nbt(lambda r: r["data"][1].__setitem__(
            "racks", [lib.COMPOUND, {"racks": [lib.LIST, [lib.COMPOUND, [{"pos": [lib.STRING, "nonsense"]}]]]}]))),
        ("no-network-tag", nbt(lambda r: r["data"][1].pop("network"))),
    ]


def domain_info(bench, name="a"):
    return bench.ask(name, f"return output('domain', 'info', '{DOMAIN}')")


def public_key(text):
    found = re.search(r"pub: ?\s*([0-9a-f\s]{64,80})", text)
    return found.group(1).replace("\n", "").strip() if found else None


def part_damaged(password):
    server = boot(password, 1)
    small = net.Small(server).build()
    bench = small.bench
    address = small.address("a")
    small.address("b")
    out = bench.until("a", f"return output('domain', 'register', '{DOMAIN}')",
                      lambda t: "Registered" in t or "exists" in t, 90, "registration")
    check("base world: domain registered", "Registered" in out or "exists" in out, out)
    bench.ask("a", f"return output('domain', 'set', '{DOMAIN}', '@', 'A', '{address}')")
    server.rcon.command(f"trunkline password set 0 {Y} 0 routerpass")
    key = public_key(domain_info(bench))
    check("base world: domain has an owner key", key, domain_info(bench))
    baseline = json.loads(bench.ask("a", PROBE))
    note("base world probe", baseline)
    stop(server)
    good = lib.dat().read_bytes()
    base = h.SERVER / "world.base"
    shutil.copytree(h.SERVER / "world", base)

    run = 1
    for label, damage in [*variants(good), ("missing-file", lambda p: p.unlink())]:
        shutil.rmtree(h.SERVER / "world")
        shutil.copytree(base, h.SERVER / "world")
        damage(lib.dat())
        before = sha(lib.dat())
        run += 1
        try:
            server = boot(password, run)
        except AssertionError as e:
            check(f"{label}: the server still starts", False, e)
            for each in h.Server.started:
                each.cleanup()
            continue
        check(f"{label}: the server still starts", True)
        bench.reset_steps(server)
        lib.forceload(server, -4, -4, 20, 8)
        status = server.rcon.command("trunkline status")
        answers = {"status": status,
                   "diagnose": server.rcon.command(f"trunkline diagnose 1 {Y} 0"),
                   "racks": server.rcon.command("trunkline rack list"),
                   "demo": server.rcon.command("trunkline demo status"),
                   "place": server.rcon.command(f"setblock 10 {Y} 3 trunkline:network_interface"),
                   "break": server.rcon.command(f"setblock 10 {Y} 3 minecraft:air")}
        note(f"{label}: operator commands", answers)
        try:
            probe = json.loads(bench.ask("a", PROBE, seconds=90))
            note(f"{label}: computer probe", probe)
            alive = True
        except AssertionError as e:
            check(f"{label}: computers still run programs", False, e)
            alive = False
        if alive:
            check(f"{label}: computers still run programs", True)
        said = [line for line in server.text().splitlines() if "cannot be used" in line or "cannot be read" in line]
        unexpected = [line for line in lib.errors(server.text())
                      if "cannot be used" not in line and "cannot be read" not in line
                      and "Error loading saved data" not in line
                      and "dev.trunkline.core.persist.PersistException" not in line]
        if label == "missing-file":
            check(f"{label}: a new network is made and the blocks rejoin it",
                  lib.in_graph(server, 1, Y, 0) and lib.in_graph(server, 0, Y, 0), answers["diagnose"])
            if alive:
                got = small.address("a")
                info = domain_info(bench)
                note(f"{label}: what was lost", f"address before {address}, after {got}; domain info: {info}")
                note(f"{label}: log lines saying that stored data was expected but missing",
                     [line for line in server.text().splitlines() if "trunkline" in line.lower()
                      and ("missing" in line.lower() or "new network" in line.lower())] or "none")
        else:
            check(f"{label}: the operator is told in the log", said, said)
        check(f"{label}: no other errors (commands, block changes, computers)", not unexpected, unexpected[:8])
        recovered = any("using the previous copy" in line for line in server.text().splitlines())
        stop(server)
        if label != "missing-file":
            # A file recovered from its .bak is saved again; its own bytes must then be kept beside it.
            kept = lib.dat().with_name(lib.dat().name + ".damaged") if recovered else lib.dat()
            check(f"{label}: the unusable file is left byte for byte as it was", sha(kept) == before,
                  f"{before} -> {sha(kept)} in {kept.name}")
            # The way back: the operator restores a good copy.
            if label in ("truncated-half", "version-99"):
                lib.dat().write_bytes(good)
                run += 1
                server = boot(password, run)
                bench.reset_steps(server)
                lib.forceload(server, -4, -4, 20, 8)
                got = small.address("a")
                check(f"{label}: restoring a good file brings the network back with the same owner and address",
                      got == address and public_key(domain_info(bench)) == key, f"{got}, {domain_info(bench)}")
                stop(server)
    shutil.rmtree(base)
    return run


def part_trailer(password, run):
    """Only the 8 byte gzip trailer lost: every byte of data is still there."""
    base = h.SERVER / "world"
    good = lib.dat().read_bytes()
    lib.dat().write_bytes(good[:-8])
    run += 1
    server = boot(password, run)
    bench = lib.Bench(server)
    lib.forceload(server, -4, -4, 20, 8)
    status = server.rcon.command("trunkline status")
    check("gzip trailer cut off: the data is complete and loads", status.startswith("Packets"), status)
    stop(server)
    check("gzip trailer cut off: the file is whole again after the next save", lib.readable(lib.dat()) == "ok",
          lib.readable(lib.dat()))
    return run


def part_worlds(password, run):
    """world, then world2 in the same server directory and config, then world again."""
    current = ["world"]
    h.disk = lambda computer: h.SERVER / current[0] / "computercraft" / "computer" / str(computer)
    shutil.rmtree(h.SERVER / "world")

    def use(world):
        current[0] = world
        properties = h.SERVER / "server.properties"
        properties.write_text(re.sub(r"level-name=\S+", f"level-name={world}", properties.read_text()))

    keys, states = {}, {}
    for step, world in enumerate(("world", "world2", "world"), 1):
        use(world)
        run += 1
        server = boot(password, run)
        fresh = not (h.SERVER / world / "computercraft").exists()
        if fresh:
            small = net.Small(server).build(rack=(world == "world"))
        else:
            small = net.Small(server, bench)
            lib.forceload(server, -4, -4, 20, 8)
            small.bench.reset_steps(server)
        bench = small.bench
        address = small.address("a")
        small.address("b")
        if fresh:
            check(f"{world}: the name {DOMAIN} is free in a new world",
                  "free" in (out := bench.ask("a", f"return output('domain', 'check', '{DOMAIN}')")).lower()
                  or "available" in out.lower(), out)
            racks = server.rcon.command("trunkline rack list")
            if world == "world2":
                check("world2 starts with no racks from world", racks.startswith("Server racks: 0"), racks)
            out = bench.until("a", f"return output('domain', 'register', '{DOMAIN}')",
                              lambda t: "Registered" in t or "exists" in t, 90, "registration")
            keys[world] = public_key(domain_info(bench))
            states[world] = (address, sha(lib.dat(world)))
        else:
            check("back in the first world: same owner key and address",
                  public_key(domain_info(bench)) == keys["world"] and address == states["world"][0],
                  f"{public_key(domain_info(bench))} / {keys['world']}, {address}")
        check(f"step {step} ({world}): no errors in the server log", not lib.errors(server.text()),
              lib.errors(server.text())[:5])
        stop(server)
        bench.sent = dict(bench.sent)
        if world == "world2":
            bench = keep
        else:
            keep = bench
    check("the two worlds hold different owners for the same name", keys["world"] != keys["world2"], keys)


def main():
    lib.setup("data")
    try:
        password = h.install(lib.jar(), [lib.helper()])
        run = part_damaged(password)
        run = part_trailer(password, run)
        part_worlds(password, run)
    finally:
        lib.stop_all()
        lib.finish()


if __name__ == "__main__":
    main()
