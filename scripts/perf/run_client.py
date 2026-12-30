#!/usr/bin/env python3
"""Client measurements: real clients driven by the harness against a dedicated server (two clients, through the
byte-counting proxy) or in integrated singleplayer. Opens game windows (hidden by the harness); loopback only; no
microphone is opened.

Usage: run_client.py [--loader fabric|neoforge] [--version baseline|candidate] [--mode server|single]
                     [--fps N] [--cycles N] [--rate BYTES_PER_SECOND --latency-ms N]
Build the launch file first: ./gradlew :<loader>:clientDriveLaunch (candidate); for the baseline this script runs
it in .work/baseline/src after adding the frame-time mixin there. Frame times need that mixin (see
the mixin list of common/src/clientshots for the candidate); without it they are reported as not measured.

For each state it records process CPU, frame times, heap after a forced collection, bytes on the wire, and the
files the client wrote. Results: reports/client/measure/<loader>/<version>/client-<mode>-<fps>.json
"""
import argparse
import json
import os
import pathlib
import random
import re
import shutil
import subprocess
import sys
import time

sys.dont_write_bytecode = True
HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path[:0] = [str(HERE), str(ROOT / "scripts" / "lib"), str(ROOT / "scripts" / "server-test"),
                str(ROOT / "scripts" / "client-test")]
import baseline  # noqa: E402
import fsnap  # noqa: E402
import loader as lib  # noqa: E402
import netproxy  # noqa: E402
import phones  # noqa: E402
import scenario  # noqa: E402
import session  # noqa: E402

base = session.base
NAMES = ("Ada", "Bo")
# What a closed screen must not leave behind.
SCREEN_CLASS = re.compile(r"dev\.trunkline\.client\..*(Screen|Page|Pages)(\$\w+)?$")
# Four of the largest pictures a page may hold (Pictures: 164 by 81).
PICTURE = "\n".join("".join("0123456789abcdef"[(x + y) % 16] for x in range(164)) for y in range(81))


def percentiles(values):
    values = sorted(values)
    if not values:
        return None
    pick = lambda f: round(values[min(len(values) - 1, int(len(values) * f))] / 1e6, 3)
    return {"frames": len(values), "avgMs": round(sum(values) / len(values) / 1e6, 3), "p95Ms": pick(.95),
            "p99Ms": pick(.99), "worstMs": pick(1.0)}


def cpu_seconds(pid):
    text = subprocess.check_output(["ps", "-o", "time=", "-p", str(pid)], text=True).strip()
    total = 0.0
    for part in text.replace("-", ":").split(":"):
        total = total * 60 + float(part)
    return total


class Client:
    def __init__(self, name, launch_root, port, fps, world=None):
        frames = base.SERVER.parent / f"frames-{name}.csv"
        command, self.directory = session.client_command(
            name, True, launch_root, port, world, fps, [f"-Dtrunkline.frames={frames}"])
        self.name, self.frames = name, frames
        frames.unlink(missing_ok=True)
        with open(self.directory / "console.log", "w") as out:
            self.process = subprocess.Popen(command, cwd=self.directory, stdin=subprocess.DEVNULL, stdout=out,
                                            stderr=subprocess.STDOUT)
        print(f"client {name} pid {self.process.pid}", flush=True)

    def do(self, script, seconds=90):
        """Sends commands to the harness and returns its reply."""
        drive = self.directory / "drive"
        stamp = f"{time.time_ns()}"
        (drive / f"{stamp}.tmp").write_text("".join(f"{p.strip()}\n" for p in script.split(";") if p.strip()))
        (drive / f"{stamp}.tmp").rename(drive / f"{stamp}.cmd")
        reply = drive / f"{stamp}.out"
        base.wait(reply.exists, seconds, f"a reply of client {self.name}", self.process)
        text = reply.read_text()
        reply.unlink()
        return text

    def widgets(self):
        """(label, x, y) of the middle of every widget on the screen."""
        found = []
        for match in re.finditer(r"(?m)^  \S+ '(.*)' (\d+),(\d+) (\d+)x(\d+)", self.do("screen")):
            label, x, y, w, h = match.groups()
            found.append((label, int(x) + int(w) // 2, int(y) + int(h) // 2))
        return found

    def jcmd(self, *arguments):
        jcmd = pathlib.Path(base.java_binary()).with_name("jcmd")
        return subprocess.check_output([str(jcmd), str(self.process.pid), *arguments], text=True, timeout=120)

    def memory(self):
        """Heap in use after a full collection, and how many screen and page objects are still alive."""
        self.jcmd("GC.run")
        time.sleep(1)
        used = re.search(r"used (\d+)K", self.jcmd("GC.heap_info"))
        alive = 0
        for line in self.jcmd("GC.class_histogram").splitlines():
            fields = line.split()
            if len(fields) >= 4 and SCREEN_CLASS.match(fields[3]):
                alive += int(fields[1])
        return {"heapMB": round(int(used.group(1)) / 1024, 1) if used else None, "screenObjects": alive}

    def stop(self):
        if self.process.poll() is None:
            try:
                self.do("quit", 30)
                self.process.wait(timeout=60)
            except (AssertionError, subprocess.TimeoutExpired):
                self.process.terminate()
                self.process.wait(timeout=30)


class Measurement:
    def __init__(self, clients, proxy):
        self.clients, self.proxy, self.states = clients, proxy, {}

    def state(self, name, seconds=30, during=None):
        """Holds the current state for `seconds` and records it for every client."""
        print(f"--- {name}", flush=True)
        before = {c.name: (cpu_seconds(c.process.pid), fsnap.snapshot(c.directory)) for c in self.clients}
        bytes_before = self.proxy.totals() if self.proxy else None
        start = time.time()
        while time.time() - start < seconds:
            if during:
                during()
            time.sleep(1)
        duration = time.time() - start
        record = {"seconds": round(duration, 1)}
        for c in self.clients:
            cpu, files = before[c.name]
            window = []
            if c.frames.exists():
                for line in c.frames.read_text().splitlines():
                    at, _, nanos = line.partition(",")
                    if nanos and start * 1000 <= int(at) <= (start + duration) * 1000:
                        window.append(int(nanos))
            record[c.name] = {"cpuCores": round((cpu_seconds(c.process.pid) - cpu) / duration, 3),
                              "frames": percentiles(window), **c.memory(),
                              "filesWritten": fsnap.difference(files, fsnap.snapshot(c.directory))}
        if self.proxy:
            after = self.proxy.totals()
            record["bytesToClients"] = after["toClient"] - bytes_before["toClient"]
            record["bytesToServer"] = after["toServer"] - bytes_before["toServer"]
        self.states[name] = record


def server_world(work, jar, helper):
    """A fresh server with the demonstration built, running, and where the players stand."""
    base.SERVER = work / "server"
    base.REPORTS = work
    base.GAME_PORT, base.RCON_PORT, voice = random.sample(range(26001, 60000), 3)
    password = base.install(jar, [helper, base.voice_mod()])
    properties = base.SERVER / "server.properties"
    text = properties.read_text().replace("white-list=true", "white-list=false").replace("max-players=1",
                                                                                      "max-players=8")
    properties.write_text(text.replace("view-distance=4", "view-distance=8"))
    config = base.SERVER / "config" / "voicechat"
    config.mkdir(parents=True, exist_ok=True)
    (config / "voicechat-server.properties").write_text(f"port={voice}\nbind_address=127.0.0.1\n")
    server = base.Server(password, 1)
    town = phones.Town(base, server, "phones")
    story = town.story
    story.command(f"forceload add {phones.ORIGIN[0] - 2} {phones.ORIGIN[2] - 1} {phones.ORIGIN[0] + 23} "
                  f"{phones.ORIGIN[2] + 24}")
    base.wait(lambda: "not loaded" not in story.command(f"setblock {phones.at((6, 6, 6))} minecraft:air"), 90,
              "chunks", server.process)
    built = story.command(f"trunkline demo build {phones.at((0, 0, 0))}")
    found = re.search(r"with (\S+) and (\S+)\. ", built)
    if not found:
        raise AssertionError(f"demo build: {built}")
    story.north, story.south = found.group(1), found.group(2)
    lines, _ = story.wait_ready("the town")
    identity = int(re.search(r"computer (\d+)", lines["web-north"][1]).group(1))
    www = base.disk(identity) / "www"
    images = []
    for n in range(4):
        (www / f"p{n}.nfp").write_text(PICTURE)
        images.append(f"<img src=\"p{n}.nfp\">")
    (www / "pictures.html").write_text("<title>Pictures</title>" + "".join(images))
    story.command("gamerule doDaylightCycle false")
    return server, story


def phone_states(measure, clients, rcon, story):
    first = clients[0]
    for c in clients:
        rcon(f"gamemode creative {c.name}")
        rcon(f"tp {c.name} {phones.at(phones.SPOT)}")
        rcon(f"item replace entity {c.name} hotbar.0 with trunkline:cellphone")
        c.do("press 1; wait 40")
    measure.state("phone closed", 60)
    for c in clients:
        c.do("press right; wait 40")
    measure.state("phone open, home screen", 60)
    labels = [label for label, _, _ in first.widgets() if label]
    for label in labels:
        for c in clients:
            spot = next(((x, y) for text, x, y in c.widgets() if text == label), None)
            if spot:
                c.do(f"click {spot[0]} {spot[1]}; wait 20")
        measure.state(f"app: {label}", 20)
        for c in clients:
            c.do("press escape; wait 10; press escape; wait 10; press right; wait 30")
    # The web page with four of the largest pictures.
    for c in clients:
        widgets = c.widgets()
        browser = next(((x, y) for text, x, y in widgets if text.lower() in ("web", "browser")), None)
        if browser:
            c.do(f"click {browser[0]} {browser[1]}; wait 20")
            boxes = re.search(r"(?m)^  EditBox '.*' (\d+),(\d+) (\d+)x(\d+)", c.do("screen"))
            if boxes:
                x, y, w, h = map(int, boxes.groups())
                c.do(f"click {x + w // 2} {y + h // 2}; type http://{story.north}/pictures.html; press enter; "
                     "wait 100")
    measure.state("web page with four large pictures", 30)
    for c in clients:
        c.do("press escape; wait 10; press escape; wait 20")
    measure.state("phone closed after use", 30)


def burst(measure, clients, rcon, story):
    """Thirty texts to the first client's phone while its screen is closed."""
    first = clients[0]
    first.do("press right; wait 40")
    spot = next(((x, y) for text, x, y in first.widgets()
                 if "sign up" in text.lower() or "number" in text.lower()), None)
    if spot:
        first.do(f"click {spot[0]} {spot[1]}; wait 100")
    number = re.search(r"\b([12]\d{3})\b", first.do("screen"))
    first.do("press escape; wait 20")
    if not number:
        measure.states["notification burst"] = {"notMeasured": "the client's phone got no number"}
        return
    rcon(f"trunklinetest player buzz join {phones.at(phones.SPOT)}")
    base.wait(lambda: "carrier=" in rcon("trunklinetest cell buzz state"), 90, "the sender's signal")
    rcon("trunklinetest cell buzz signup")
    base.wait(lambda: "registered=true" in rcon("trunklinetest cell buzz state"), 90, "the sender's number")
    sent = [0]

    def send():
        if sent[0] < 30:
            sent[0] += 1
            rcon(f"trunklinetest cell buzz send {number.group(1)} \"note {sent[0]}\"")

    measure.state("notification burst", 40, send)
    rcon("trunklinetest player buzz leave")


def device_screen(measure, clients, rcon):
    router = [o + r for o, r in zip(phones.ORIGIN, (0, 0, 2))]
    for c in clients:
        rcon(f"tp {c.name} {router[0] - 1.5} {router[1]} {router[2] + 0.5} -90 30")
        c.do(f"press 2; wait 40; lookat {router[0] + 0.5} {router[1] + 0.5} {router[2] + 0.5}; press right; wait 40")
    measure.state("router screen open", 30)
    for c in clients:
        c.do("press escape; wait 20")
    measure.state("router screen closed", 30)


def cycles(measure, clients, port, count):
    for n in range(1, count + 1):
        for c in clients:
            c.do("press escape; wait 10")
            leave = next(((x, y) for text, x, y in c.widgets() if text in ("Disconnect", "Save and Quit to Title")),
                         None)
            if not leave:
                measure.states["join/leave cycles"] = {"notMeasured": "no way out of the pause menu found"}
                return
            c.do(f"click {leave[0]} {leave[1]}; wait 60", 120)
            for label in ("Multiplayer", "Direct Connection"):
                spot = next(((x, y) for text, x, y in c.widgets() if text == label), None)
                if spot:
                    c.do(f"click {spot[0]} {spot[1]}; wait 20")
            box = re.search(r"(?m)^  EditBox '.*' (\d+),(\d+) (\d+)x(\d+)", c.do("screen"))
            if not box:
                measure.states["join/leave cycles"] = {"notMeasured": "no address box found"}
                return
            x, y, w, h = map(int, box.groups())
            c.do(f"click {x + w // 2} {y + h // 2}; press a 0 2; press backspace; type 127.0.0.1:{port}; "
                 "press enter; wait 200", 120)
        if n in (1, 10, 20, count):
            measure.state(f"after {n} join/leave cycles", 15)


def run(args):
    lib.require_free(6)
    session.use(args.loader)
    work = ROOT / ".work" / "client-measure" / args.loader / args.version
    launch_root = ROOT
    if args.version == "baseline":
        launch_root = baseline.SOURCE
        baseline.add_frame_mixin(launch_root)
        subprocess.run([str(launch_root / "gradlew"), "-p", str(launch_root), f":{args.loader}:clientDriveLaunch"],
                       cwd=launch_root, check=True)
    if not (launch_root / args.loader / "build" / "client-drive" / "launch.json").is_file():
        raise SystemExit(f"run ./gradlew :{args.loader}:clientDriveLaunch first")
    jar, helper = lib.jar(args.version, args.loader), lib.helper(args.version, args.loader)
    shutil.rmtree(work, ignore_errors=True)
    work.mkdir(parents=True)
    session.WORK = work
    server, proxy, clients = None, None, []
    try:
        server, story = server_world(work, jar, helper)
        rcon = lambda text: server.rcon.command(text, quiet=True)
        if args.mode == "server":
            proxy = netproxy.Proxy(0, base.GAME_PORT, args.rate, args.latency_ms).start()
            for name in NAMES:
                clients.append(Client(name, launch_root, proxy.port, args.fps))
            for name in NAMES:
                base.wait(lambda: name in rcon("list"), 600, f"{name} to join")
        else:
            rcon("save-all flush")
            server.stop()
            saves = work / NAMES[0] / "saves" / "town"
            shutil.copytree(base.SERVER / "world", saves)
            clients.append(Client(NAMES[0], launch_root, None, args.fps, world="town"))
            rcon = None
        time.sleep(30)
        measure = Measurement(clients, proxy)
        for c in clients:
            c.do("wait 100", 600)
        measure.state("in the world, nothing open", 60)
        if rcon:
            phone_states(measure, clients, rcon, story)
            burst(measure, clients, rcon, story)
            device_screen(measure, clients, rcon)
            cycles(measure, clients, proxy.port, args.cycles)
        else:
            # No console in singleplayer: the player's own chat commands (cheats are on in this world copy).
            c = clients[0]
            c.do("press t; wait 10; type /give @s trunkline:cellphone; press enter; wait 40; press 1; wait 20")
            measure.state("phone closed", 60)
            c.do("press right; wait 40")
            measure.state("phone open, home screen", 60)
            c.do("press escape; wait 20")
            measure.state("phone closed after use", 60)
        out = ROOT / "reports" / "client" / "measure" / args.loader / args.version
        out.mkdir(parents=True, exist_ok=True)
        (out / f"client-{args.mode}-{args.fps}.json").write_text(base.sanitise(json.dumps(
            {"version": args.version, "loader": args.loader, "mode": args.mode, "fps": args.fps,
             "rateBytesPerSecond": args.rate, "latencyMs": args.latency_ms, "states": measure.states},
            indent=1)) + "\n")
    finally:
        for c in clients:
            c.stop()
        if proxy:
            proxy.close()
        if server is not None:
            server.cleanup()
        lib.remove_own(work)


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--loader", choices=base.LOADERS, default="fabric")
    parser.add_argument("--version", choices=lib.VERSIONS, default="candidate")
    parser.add_argument("--mode", choices=("server", "single"), default="server")
    parser.add_argument("--fps", type=int, default=60, help="260 is unlimited, for frame times")
    parser.add_argument("--cycles", type=int, default=30)
    parser.add_argument("--rate", type=int, default=0, help="slow the link to this many bytes a second")
    parser.add_argument("--latency-ms", type=int, default=0)
    run(parser.parse_args())


if __name__ == "__main__":
    main()
