#!/usr/bin/env python3
"""A long play: stand-in players come and go with phones, browse and call each other; computers beside devices open
sockets, watch them and restart; a far network's chunks are unloaded and loaded again. The server's heap after a
collection and the instances of the mod's classes are taken early and at the end, to see what only grows.

Usage: longplay.py [--loader fabric|neoforge] [--minutes N]   (default 25)
"""
import json
import random
import re
import subprocess
import sys
import time

import lib
import net
from lib import h, check, note

Y = lib.Y
ORIGIN = lib.scenario.ORIGIN
AT = " ".join(str(o + r) for o, r in zip(ORIGIN, (9, 0, 0)))
FAR = 400
NAMES = [f"p{i:02d}" for i in range(20)]
EARLY = 5

PROGRAM = """
local net = require("trunkline.net")
local held = {}
for i = 1, math.random(3, 20) do held[#held + 1] = net.udp() end
for _, side in ipairs(peripheral.getNames()) do peripheral.wrap(side) end
local server = net.udp(4000)
for i = 1, 3 do net.raw().connect("192.168.1.1", 1000 + i) end
pcall(net.ping, "192.168.1.1", nil, 1)
local own = trunkline.interfaces().eth0
local f = fs.open("/boots", "a") f.write("x") f.close()
os.startTimer(math.random(20, 60))
while true do
  local event = os.pullEvent()
  if event == "timer" then break end
end
os.reboot()
"""


def jcmd(server, *what):
    home = pathlib_home()
    return subprocess.run([f"{home}/bin/jcmd", str(server.process.pid), *what], capture_output=True, text=True,
                          timeout=120).stdout


def pathlib_home():
    return h.java_binary().rsplit("/bin/", 1)[0]


def measure(server, label):
    jcmd(server, "GC.run")
    time.sleep(3)
    jcmd(server, "GC.run")
    time.sleep(3)
    histogram = jcmd(server, "GC.class_histogram")
    (h.REPORTS / f"histogram-{label}.txt").write_text(histogram)
    mine, total, players = {}, 0, 0
    for line in histogram.splitlines():
        row = re.match(r"\s*\d+:\s+(\d+)\s+(\d+)\s+(\S+)", line)
        if row:
            total += int(row.group(2))
            if row.group(3) in ("net.minecraft.class_3222", "net.minecraft.server.level.ServerPlayer"):
                players = int(row.group(1))
            if "dev.trunkline" in row.group(3):
                mine[row.group(3)] = int(row.group(1))
    stats = server.rcon.command("trunkline stats --json", quiet=True)
    (h.REPORTS / f"stats-{label}.json").write_text(stats)
    return total, mine, stats, players


def gauges(text):
    try:
        return {name: gauge.get("value") for name, gauge in json.loads(text).get("gauges", {}).items()
                if not name.startswith("busiest")}
    except (ValueError, AttributeError):
        return {}


class Players:
    def __init__(self, server):
        self.server, self.online, self.failures = server, {}, {}
        self.joins = self.calls = self.pages = 0

    def test(self, text):
        answer = self.server.rcon.command(f"trunklinetest {text}", quiet=True)
        if re.match(r"refused|Unknown|Incorrect|Expected", answer):
            key = re.sub(r"p\d\d", "p", f"{' '.join(text.split()[:3])}: {answer[:60]}")
            self.failures[key] = self.failures.get(key, 0) + 1
        return answer

    def step(self, north, south):
        absent = [n for n in NAMES if n not in self.online]
        if absent and (len(self.online) < 8 or random.random() < 0.3):
            name = random.choice(absent)
            self.test(f"player {name} join {AT}")
            self.test(f"cell {name} use")
            self.test(f"cell {name} join Trunkline-Demo")
            self.online[name] = time.time()
            self.joins += 1
        elif self.online and (len(self.online) > 16 or random.random() < 0.3):
            # Most leave with their screen open, some in the middle of a call.
            name = random.choice(list(self.online))
            self.test(f"player {name} leave")
            del self.online[name]
        if not self.online:
            return
        name = random.choice(list(self.online))
        what = random.random()
        if what < 0.4:
            self.test(f"cell {name} browse http://{random.choice((north, south))}/")
            self.pages += 1
        elif what < 0.7 and len(self.online) > 1:
            other = random.choice([n for n in self.online if n != name])
            found = re.search(r"address=(\d[\d.]+)", self.test(f"cell {other} screen"))
            if found:
                self.test(f"cell {name} use")
                self.test(f"cell {name} dial ip:{found.group(1)}")
                if random.random() < 0.7:
                    self.test(f"cell {other} pickup")
                    self.calls += 1
                if random.random() < 0.5:
                    self.test(f"cell {name} hangup")
        else:
            self.test(f"cell {name} use")


def main():
    minutes = 25
    if "--minutes" in sys.argv:
        at = sys.argv.index("--minutes")
        minutes = int(sys.argv[at + 1])
        del sys.argv[at:at + 2]
    lib.setup("longplay")
    try:
        password = h.install(lib.jar(), [lib.helper()])
        properties = h.SERVER / "server.properties"
        properties.write_text(properties.read_text().replace("max-players=1", "max-players=30")
                              .replace("white-list=true", "white-list=false"))
        server = h.Server(password, 1)
        command = server.rcon.command
        command(f"forceload add {ORIGIN[0] - 2} {ORIGIN[2] - 1} {ORIGIN[0] + 23} {ORIGIN[2] + 24}")
        h.wait(lambda: "not loaded" not in command(f"setblock {ORIGIN[0]} -50 {ORIGIN[2]} minecraft:air"), 90,
               "chunks", server.process)
        built = command(f"trunkline demo build {ORIGIN[0]} {ORIGIN[1]} {ORIGIN[2]}")
        north, south = re.search(r"with (\S+) and (\S+)\. ", built).groups()

        bench = lib.Bench(server)
        far = net.Small(server, bench, x=FAR, z=FAR, first_id=400).build(files={})
        for name in ("a", "b"):
            (h.disk(bench.ids[name]) / "startup.lua").write_text(PROGRAM)
            command(f"computercraft turn-on #{bench.ids[name]}")
        h.wait(lambda: "FAIL" not in command("trunkline demo status"), 240, "the demonstration", server.process)

        players = Players(server)
        start = time.time()
        early = None
        last_toggle = last_boot = start
        loaded = True
        area = f"{FAR - 4} {FAR - 4} {FAR + 20} {FAR + 8}"
        toggles = boots = 0
        ticks = []
        while time.time() - start < minutes * 60:
            players.step(north, south)
            time.sleep(1.5)
            now = time.time()
            if now - last_toggle > 75:
                command(f"forceload {'remove' if loaded else 'add'} {area}")
                loaded, last_toggle, toggles = not loaded, now, toggles + 1
                found = re.search(r"Average time per tick: ([\d.]+)", command("tick query"))
                ticks.append(float(found.group(1)) if found else None)
            if now - last_boot > 45:
                name = random.choice(("web-north", "web-south", "diag", "alice", "bob"))
                lines = {n: d for n, (_, d) in bench.demo_status()[0].items()}
                found = re.search(r"computer (\d+)", lines.get(name, ""))
                if found:
                    command(f"computercraft shutdown #{found.group(1)}")
                    command(f"computercraft turn-on #{found.group(1)}")
                    boots += 1
                last_boot = now
            if early is None and now - start > EARLY * 60:
                early = measure(server, "early")
        # Everybody goes home, and everything settles: what is left is what the server keeps.
        for name in list(players.online):
            players.test(f"player {name} leave")
        players.online.clear()
        if not loaded:
            command(f"forceload add {area}")
        time.sleep(90)
        late = measure(server, "late")
        early = early or late

        note("play", f"{players.joins} joins, {players.calls} calls picked up, {players.pages} pages, {boots} computer "
                     f"restarts, {toggles} chunk loads and unloads, far computers booted "
                     f"{[len((h.disk(bench.ids[n]) / 'boots').read_text()) for n in ('a', 'b') if (h.disk(bench.ids[n]) / 'boots').exists()]} times")
        note("play: commands of stand-ins which were refused", sorted(players.failures.items(), key=lambda x: -x[1])[:8])
        note("ms per tick, at each chunk toggle", ticks)
        note("heap after collection, early and late", f"{early[0] / 1e6:.1f} MB -> {late[0] / 1e6:.1f} MB")
        grown = {k: (early[1].get(k, 0), v) for k, v in late[1].items() if v > early[1].get(k, 0) + 20}
        note("classes of the mod with over 20 more instances at the end", dict(sorted(grown.items(),
             key=lambda x: x[1][0] - x[1][1])))
        before, after = gauges(early[2]), gauges(late[2])
        note("figures of the mod, early and late", {k: (before.get(k), v) for k, v in after.items()
                                                   if v != before.get(k) or re.search("connect|call|session|watch", k)})
        check("nobody who left is still held", late[3] == 0, f"{early[3]} players early, {late[3]} with nobody online")
        check("the heap does not grow by more than a tenth", late[0] < early[0] * 1.1, (early[0], late[0]))
        check("no errors in the server log", not lib.errors(server.text()), lib.errors(server.text())[:8])
        check("the server never fell behind", "Can't keep up" not in server.text())
        server.stop()
        server.cleanup()
    finally:
        lib.stop_all()
        lib.finish()


if __name__ == "__main__":
    main()
