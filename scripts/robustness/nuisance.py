#!/usr/bin/env python3
"""A player who tries to be a nuisance with programs: four computers flood the network with large datagrams,
broadcasts, sockets, connections, pings and name lookups. The limits hold, a network of somebody else is served as
before, the server keeps its ticks and logs nothing. Two computers on the flooded cable itself share its bandwidth
with the flood; what they lose is noted.

Usage: nuisance.py [--loader fabric|neoforge]
"""
import json
import re
import time

import lib
from lib import h, check, note

Y = lib.Y
SECONDS = 90
ATTACKERS = ("c", "d", "e", "f")

FLOOD = """
local net = require("trunkline.net")
local target = fs.open("/target", "r").readAll()
local codes, sent, held = {}, 0, 0
local function count(ok, code) if ok then sent = sent + 1 else codes[tostring(code)] = (codes[tostring(code)] or 0) + 1 end end
local big = ("x"):rep(8000)
while true do
  local sockets = {}
  for i = 1, 300 do
    local u, code = net.udp()
    if not u then count(nil, code) break end
    sockets[#sockets + 1] = u
  end
  held = math.max(held, #sockets)
  local first = sockets[1]
  if first then
    for i = 1, 150 do
      count(first:send("255.255.255.255", 9, big))
      count(first:send(target, 9, big))
      count(first:send(target, 9, ("y"):rep(200000)))
    end
  end
  for i = 1, 20 do count(net.raw().connect(target, 1000 + i)) end
  for i = 1, 10 do count(net.resolve("no-such-name-" .. math.random(1, 1e9) .. ".craft", { timeout = 0.05 })) end
  pcall(net.ping, target, nil, 0.05)
  for _, u in ipairs(sockets) do u:close() end
  local out = fs.open("/flood", "w")
  out.write(textutils.serialiseJSON({ sent = sent, codes = codes, held = held }))
  out.close()
  sleep(0)
end
"""


def pings(bench, to, count, by="a"):
    out = bench.ask(by, f"""
        local net = require('trunkline.net')
        local ok, worst = 0, 0
        for i = 1, {count} do
          local reply = net.ping('{to}', nil, 3)
          if reply then ok = ok + 1 if reply.rtt > worst then worst = reply.rtt end end
          sleep(0.25)
        end
        return ok .. ' ' .. worst""", seconds=count * 4 + 60)
    good, worst = out.split()
    return int(good), float(worst)


def tick(server):
    said = server.rcon.command("tick query")
    found = re.search(r"Average time per tick: ([\d.]+)", said)
    return float(found.group(1)) if found else None


def main():
    lib.setup("nuisance")
    try:
        password = h.install(lib.jar())
        server = h.Server(password, 1)
        bench = lib.Bench(server)
        lib.forceload(server, -4, -4, 20, 8)
        lib.put(server, 0, Y, 0, "trunkline:router")
        for i in range(1, 10):
            lib.put(server, i, Y, 0, "trunkline:copper_cable")
        for number, (name, x) in enumerate((("a", 2), ("b", 3), ("c", 4), ("d", 5), ("e", 6), ("f", 7)), 100):
            lib.put(server, x, Y + 1, 0, "trunkline:network_interface")
            bench.install(name, number)
            bench.computer(name, x, Y + 1, -1)
        # Somebody else's house: a router of its own, not joined to the flooded cable.
        lib.put(server, 0, Y, 6, "trunkline:router")
        for i in range(1, 5):
            lib.put(server, i, Y, 6, "trunkline:copper_cable")
        for number, (name, x) in enumerate((("g", 2), ("i", 3)), 106):
            lib.put(server, x, Y + 1, 6, "trunkline:network_interface")
            bench.install(name, number)
            bench.computer(name, x, Y + 1, 5)
        addresses = {}
        for name in "abcdefgi":
            addresses[name] = bench.until(name, "local i = trunkline.interfaces().eth0 return i and i.address or ''",
                                          lambda a: a.startswith("192.168."), 60, f"an address on {name}")
        good, worst = pings(bench, addresses["b"], 20)
        check("quiet: every ping answers", good == 20, f"{good}/20, worst {worst} ms")
        good, worst = pings(bench, addresses["i"], 10, by="g")
        check("quiet: the other house answers", good == 10, f"{good}/10, worst {worst} ms")
        calm = tick(server)
        note("quiet: ms per tick", calm)

        def aim(targets):
            for name, target in zip(ATTACKERS, targets):
                (h.disk(bench.ids[name]) / "target").write_text(addresses[target])
                (h.disk(bench.ids[name]) / "startup.lua").write_text(FLOOD)
                bench.computer_command("shutdown", name)
                bench.computer_command("turn-on", name)
            time.sleep(15)

        # First at each other and at everybody: the two others use the cable which carries it all.
        aim(("d", "e", "f", "c"))
        good, worst = pings(bench, addresses["i"], 40, by="g")
        check("flooded: the other house is served as before", good == 40, f"{good}/40 pings, worst {worst} ms")
        good, worst = pings(bench, addresses["b"], 40)
        note("flooded: pings between two others on the flooded cable", f"{good}/40, worst {worst} ms")
        ticks = []
        for _ in range(SECONDS // 10):
            time.sleep(10)
            ticks.append(tick(server))
        note("flooded: ms per tick, every 10 s", ticks)
        check("flooded: the server keeps 20 ticks a second", all(t is not None and t < 45 for t in ticks), ticks)
        for name in ATTACKERS:
            path = h.disk(bench.ids[name]) / "flood"
            report = json.loads(path.read_text()) if path.exists() else {}
            note(f"flooded: what computer {name} was told", report)
        report = json.loads((h.disk(bench.ids["c"]) / "flood").read_text())
        check("flooded: the limits refuse with codes", report["codes"] and report["held"] < 300, report)
        note("figures of the mod", server.rcon.command("trunkline stats"))
        # Then all four at one of the two: what reaches that computer shares its cable port with the flood.
        aim(("b", "b", "b", "b"))
        good, worst = pings(bench, addresses["b"], 20)
        note("flooded on purpose: pings to the computer which is the target", f"{good}/20, worst {worst} ms")
        check("flooded on purpose: the target is slowed, not cut off", good >= 1, f"{good}/20, worst {worst} ms")
        check("flooded: the server never fell behind", "Can't keep up" not in server.text())
        check("flooded: no errors in the server log", not lib.errors(server.text()), lib.errors(server.text())[:5])
        for name in ATTACKERS:
            bench.computer_command("shutdown", name)
        server.rcon.command("save-all flush")
        note("size of the stored network", lib.dat().stat().st_size)
        server.stop()
        server.cleanup()
    finally:
        lib.stop_all()
        lib.finish()


if __name__ == "__main__":
    main()
