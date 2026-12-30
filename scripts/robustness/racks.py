#!/usr/bin/env python3
"""Server racks with nobody online for more than ten minutes, the quotas, and the interface limit of a rack chunk."""
import json
import re
import time

import lib
import net
from lib import h, check, note

Y = lib.Y
SOAK_SECONDS = 660
BEAT = """
while true do
  local f = fs.open('/beats', 'a') f.writeLine(tostring(os.epoch('utc'))) f.close()
  sleep(1)
end
"""
# A server on one computer, a client on the other: traffic for the whole soak.
ECHO = """
local net = require('trunkline.net')
while not (trunkline.interfaces().eth0 or {}).address do sleep(0.5) end
net.serve(7000, function(c)
  while true do local line = c:readLine(30) if not line then return end c:send(line .. '\\n') end
end)
"""
CALLER = """
local net = require('trunkline.net')
local target = %r
local ok, bad, last = 0, 0, ''
while true do
  local c, code = net.connect(target, 7000, 10)
  if c then
    c:send('x\\n')
    if c:readLine(10) == 'x' then ok = ok + 1 else bad = bad + 1 end
    c:close()
  else bad = bad + 1 last = tostring(code) end
  local f = fs.open('/traffic', 'w') f.write(textutils.serialiseJSON({ ok = ok, bad = bad, last = last })) f.close()
  sleep(5)
end
"""


def beats(computer):
    path = h.disk(computer) / "beats"
    return [int(t) for t in path.read_text().split()] if path.exists() else []


def racks(server):
    answer = server.rcon.command("trunkline rack list")
    found = re.findall(r"(minecraft:\w+),(-?\d+),(-?\d+),(-?\d+) owner=([0-9a-f-]{36}) (.*?)(?=\n|minecraft:|$)", answer)
    return [{"x": int(x), "z": int(z), "owner": owner, "status": status.strip()}
            for _, x, _, z, owner, status in found]


def soak(server, password):
    small = net.Small(server)
    bench = small.bench
    small.build(rack=True)
    address = small.address("a")
    small.address("b")
    for name, program in (("a", ECHO), ("b", CALLER % address)):
        (bench.disk(name) / "startup.lua").write_text(
            "_G.shell, _G.require = shell, require\n"
            f"parallel.waitForAll(function() {BEAT} end, function() {program} end)\n")
        bench.restart_computer(name)
    # A computer with no rack, far away: the control which shows that nothing else keeps chunks running.
    lib.forceload(server, 2000, 2000, 2003, 2003)
    bench.install("control", 110)
    (h.disk(110) / "startup.lua").write_text(BEAT)
    bench.computer("control", 2000, Y, 2000)
    h.wait(lambda: len(beats(110)) > 3 and (h.disk(101) / "traffic").exists(), 60, "heartbeats", server.process)
    server.rcon.command("save-all flush")
    server.rcon.command("forceload remove all")
    check("soak: nobody is online and nothing is force loaded",
          "There are 0 of" in server.rcon.command("list") and "No force loaded" in server.rcon.command("forceload query"))
    start = time.time()
    time.sleep(30)
    control = len(beats(110))
    before = {c: len(beats(c)) for c in (100, 101)}
    traffic0 = json.loads((h.disk(101) / "traffic").read_text())
    while time.time() - start < SOAK_SECONDS:
        time.sleep(30)
        if server.process.poll() is not None:
            break
    seconds = time.time() - start
    check("soak: the server is still running after ten minutes with nobody online", server.process.poll() is None,
          f"{seconds:.0f} s")
    for computer in (100, 101):
        stamps = [s for s in beats(computer)][before[computer]:]
        gap = max((b - a for a, b in zip(stamps, stamps[1:])), default=0)
        note(f"soak: computer {computer}", f"{len(stamps)} beats in {seconds - 30:.0f} s, largest gap {gap} ms")
        check(f"soak: computer {computer} in the rack chunk ran the whole time",
              len(stamps) > (seconds - 30) * 0.7 and gap < 10_000, f"{len(stamps)} beats, gap {gap} ms")
    traffic = json.loads((h.disk(101) / "traffic").read_text())
    check("soak: streams between the two computers kept working", traffic["ok"] > traffic0["ok"] + 80
          and traffic["bad"] == traffic0["bad"], f"{traffic0} -> {traffic}")
    check("soak: the computer outside any rack chunk stopped", len(beats(110)) == control,
          f"{control} beats 30 s after leaving, {len(beats(110))} at the end")
    check("soak: no errors in the server log", not lib.errors(server.text()), lib.errors(server.text())[:5])
    return bench


def quotas(server, password, bench):
    # 18 racks in chunks of their own, placed by command (nobody owns them), beside the one already there.
    positions = [(400 + 48 * i, 400) for i in range(18)]
    for x, z in positions:
        lib.forceload(server, x, z, x, z)
        lib.put(server, x, Y, z, "trunkline:server_rack")
    listed = racks(server)
    working = [r for r in listed if r["status"] == "loading its chunk"]
    note("quota: racks listed", f"{len(listed)} listed, {len(working)} working, others: "
         f"{sorted({r['status'] for r in listed} - {'loading its chunk'})}")
    check("quota: at most 16 racks work (racks.maxGlobal)", len(listed) == 19 and len(working) == 16,
          f"{len(working)} of {len(listed)}")
    lib.put(server, 401, Y, 400, "trunkline:server_rack")
    second = [r for r in racks(server) if r["x"] == 401]
    check("quota: a second rack in one chunk does not work",
          second and second[0]["status"] == "another rack is active in this chunk", second)
    server.rcon.command("setblock 401 -60 400 minecraft:air")
    server.rcon.command(f"setblock {positions[0][0]} {Y} 400 minecraft:air")
    listed = racks(server)
    check("quota: removing a rack frees its place for the next",
          len([r for r in listed if r["status"] == "loading its chunk"]) == 16 and len(listed) == 18,
          [r["status"] for r in listed])
    server.rcon.command("forceload remove all")
    server.rcon.command("save-all flush")
    server.stop()
    server.cleanup()

    # Owners cannot be had without players, so the stored list is given some, as placement by players would.
    root = lib.read_nbt(lib.dat())
    stored = root["data"][1]["racks"][1]["racks"][1][1]
    player = [1, 2, 3, 4]
    for rack in stored[:5]:
        rack["owner"] = [lib.INTS, player]
    lib.write_nbt(lib.dat(), root)
    server = h.Server(password, server.run + 1)
    time.sleep(5)
    listed = racks(server)
    owned = [r for r in listed if r["owner"] == "00000001-0000-0002-0000-000300000004"]
    check("quota: the rack list survives a restart", len(listed) == 18, len(listed))
    check("quota: one player gets at most 2 working racks (racks.maxPerPlayer)",
          len(owned) == 5 and sum(r["status"] == "loading its chunk" for r in owned) == 2
          and sum(r["status"] == "owner's rack limit reached" for r in owned) == 3, [r["status"] for r in owned])
    return server


def interfaces(server, bench):
    """Ten interfaces with computers in one rack chunk; the limit is 8."""
    x, z = 1600, 1600
    lib.forceload(server, x, z, x + 15, z + 15)
    lib.put(server, x, Y, z + 1, "trunkline:router")
    for i in range(1, 14):
        lib.put(server, x + i, Y, z + 1, "trunkline:copper_cable")
    lib.put(server, x + 1, Y, z + 2, "trunkline:server_rack")
    status = [r for r in racks(server) if r["x"] == x + 1]
    note("interfaces: the rack of this chunk", status)
    if not status or status[0]["status"] != "loading its chunk":
        # The global quota is full: make room.
        for i in range(1, 4):
            lib.forceload(server, 400 + 48 * i, 400, 400 + 48 * i, 400)
            server.rcon.command(f"setblock {400 + 48 * i} {Y} 400 minecraft:air")
    server.rcon.command("kill @e[type=item]")
    cells = [(x + 2 + 2 * i, z + 1) for i in range(5)]
    cells += [(x + 2 + 2 * i, z + 5) for i in range(5)]
    for i in range(2, 5):
        lib.put(server, x + 13, Y, z + i, "trunkline:copper_cable")
    lib.put(server, x + 13, Y, z + 5, "trunkline:copper_cable")
    for i in range(1, 13):
        lib.put(server, x + i, Y, z + 5, "trunkline:copper_cable")
    program = ("while true do local n = 0 for name in pairs(trunkline.interfaces()) do n = n + 1 end "
               "local f = fs.open('/count', 'w') f.write(tostring(n)) f.close() sleep(1) end")
    for index, (cx, cz) in enumerate(cells):
        lib.put(server, cx, Y + 1, cz, "trunkline:network_interface")
        computer = 200 + index
        h.disk(computer).mkdir(parents=True, exist_ok=True)
        (h.disk(computer) / "startup.lua").write_text(program)
        lib.put(server, cx, Y + 1, cz - 1, f"computercraft:computer_advanced{{ComputerId:{computer},On:1b}}")
    time.sleep(10)
    counts = [(h.disk(200 + i) / "count").read_text() if (h.disk(200 + i) / "count").exists() else "?"
              for i in range(10)]
    served = sum(c == "1" for c in counts)
    check("interfaces: a rack chunk connects at most 8 (racks.maxInterfaces)", served == 8, counts)
    # Which eight are served is not fixed, so one which is not is asked about.
    left = next((i for i, count in enumerate(counts) if count != "1"), len(cells) - 1)
    said = server.rcon.command(f"trunkline diagnose {cells[left][0]} {Y + 1} {cells[left][1]}")
    check("interfaces: diagnose says why a ninth is not served",
          "at its interface limit" in said or served != 8, said)


def main():
    lib.setup("racks")
    try:
        password = h.install(lib.jar())
        server = h.Server(password, 1)
        bench = soak(server, password)
        lib.forceload(server, -4, -4, 20, 8)
        server = quotas(server, password, bench)
        interfaces(server, bench)
        server.rcon.command("save-all flush")
        server.stop()
    finally:
        lib.stop_all()
        lib.finish()


if __name__ == "__main__":
    main()
