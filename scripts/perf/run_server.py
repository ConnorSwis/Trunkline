#!/usr/bin/env python3
"""Dedicated server benchmarks with real CC computers.
Usage: run_server.py [--loader fabric|neoforge] [--version baseline|candidate] [--only NAME ...] [--soak SECONDS]
                     [--repeat N]
(A town with stand-in players and phones: scripts/load/loadtest.py.)
(default loader fabric and candidate; build first: scripts/build.sh; the baseline is frozen by baseline.py).
Run baseline and candidate one after the other on a quiet machine. Results are kept per version and repetition.

Every run is a fresh throwaway production server in .work/perf-server/<loader> (same artifacts and EULA rule as
scripts/server-test, whose helpers this reuses), bound to 127.0.0.1 on random ports. Nobody is online; the area
is force loaded. Writes reports/performance/<loader>/server-results.json and server-series-<run>.csv for the
soak. Compare the loaders only on runs made one after the other on an idle machine.
"""
import argparse
import json
import os
import pathlib
import random
import shutil
import subprocess
import sys
import time
import zipfile

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path[:0] = [str(HERE), str(ROOT / "scripts" / "server-test")]
import run as harness  # noqa: E402
sys.path.insert(0, str(ROOT / "scripts" / "lib"))
import fsnap  # noqa: E402
import loader as lib  # noqa: E402
from jfr_summary import io_summary, java_home, summarise  # noqa: E402

REPORTS = ROOT / "reports" / "performance"
WORK = ROOT / ".work" / "perf-logs"
X, Y, Z = 1000, -60, 1000
PER_SEGMENT = 25

# name: computers, what they do, is Trunkline installed, CC computer_threads, profiled
RUNS = {
    "empty-no-trunkline": (0, "idle", False, 1, False),
    "idle-10-no-trunkline": (10, "idle", False, 1, False),
    "idle-100-no-trunkline": (100, "idle", False, 1, False),
    "idle-10": (10, "idle", True, 1, False),
    "idle-100": (100, "idle", True, 1, False),
    "traffic-10": (10, "traffic", True, 1, True),
    "traffic-100": (100, "traffic", True, 1, True),
    "traffic-100-threads4": (100, "traffic", True, 4, False),
    "soak-100": (100, "traffic", True, 1, False),
    # Saturation: every client sends datagrams as fast as CC lets it run.
    "flood-100": (100, "flood", True, 1, True),
    "flood-100-threads4": (100, "flood", True, 4, True),
    # The same saturation with ten well-behaved datagram clients, to see what they get.
    "flood-100-bystanders": (100, "bystanders", True, 1, False),
    "flood-100-bystanders-threads4": (100, "bystanders", True, 4, False),
    # Ten server racks keep their chunks loaded with nobody online and nothing force loaded.
    "racks-offline": (10, "racks", True, 1, False),
    # The same load with the new optional features switched off and on (candidate only).
    "new-off": (100, "traffic", True, 1, False),
    "new-on": (100, "traffic", True, 1, False),
}
CANDIDATE_ONLY = ("new-off", "new-on")
# trunkline.json of new-off: every optional part of this update which has a switch.
NEW_OFF = {"version": 2, "commerce": {"enabled": False}, "web": {"appsEnabled": False}, "stats": {"enabled": False},
           "network": {"backbone": "off"}}


def chat_package(directory):
    """The chat server is not part of the mod: examples/chat on the computer's disk, as its README says."""
    shutil.copytree(HERE.parents[1] / "examples" / "chat", directory / "pkg" / "chat", dirs_exist_ok=True)


def probe_classpath(build):
    """What the loader's entry of the probe is compiled against."""
    versions = harness.properties()
    if harness.LOADER == "neoforge":
        # The jars of the installed server: event bus, loader annotations and NeoForge's events.
        libraries = harness.neoforge_installation() / "libraries" / "net" / "neoforged"
        return [str(jar) for jar in sorted(libraries.rglob("*.jar"))]
    api = harness.cached("net.fabricmc.fabric-api", "fabric-api", versions["fabric_api_version"])
    classpath = [str(harness.cached("net.fabricmc", "fabric-loader", versions["loader_version"]))]
    with zipfile.ZipFile(api) as outer:
        for entry in outer.namelist():
            if entry.startswith("META-INF/jars/") and ("lifecycle-events" in entry or "api-base" in entry):
                target = build / "nested" / pathlib.Path(entry).name
                target.write_bytes(outer.read(entry))
                classpath.append(str(target))
    return classpath


def build_probe():
    """Compiles the probe mod for the current loader."""
    build = ROOT / ".work" / "perf-probe" / harness.LOADER
    shutil.rmtree(build, ignore_errors=True)
    (build / "nested").mkdir(parents=True)
    classpath = probe_classpath(build)
    javac = f"{java_home()}/bin/javac"
    subprocess.run([javac, "-d", str(build / "stubs"),
                    str(HERE / "mod/stubs/net/minecraft/server/MinecraftServer.java")], check=True)
    # First: a jar of the loader may hold the real class, which needs more of the game than it brings.
    classpath.insert(0, str(build / "stubs"))
    entry = "FabricProbe" if harness.LOADER == "fabric" else "NeoForgeProbe"
    subprocess.run([javac, "-d", str(build / "classes"), "-cp", os.pathsep.join(classpath),
                    str(HERE / "mod/java/trunklineperf/PerfProbe.java"),
                    str(HERE / "mod" / harness.LOADER / "trunklineperf" / f"{entry}.java")], check=True)
    metadata = "fabric.mod.json" if harness.LOADER == "fabric" else "META-INF/neoforge.mods.toml"
    (build / "classes" / metadata).parent.mkdir(exist_ok=True)
    shutil.copy(HERE / "mod" / harness.LOADER / metadata, build / "classes" / metadata)
    jar = build / "trunkline-perf-probe.jar"
    subprocess.run([f"{java_home()}/bin/jar", "--create", "--file", str(jar), "-C", str(build / "classes"), "."],
                   check=True)
    return jar


def plan(count, work):
    """Role, segment and peers of every computer."""
    segments = max(2, (count + PER_SEGMENT - 1) // PER_SEGMENT) if count else 0
    size = -(-count // segments) if segments else 0
    computers = [{"id": i + 1, "segment": i // size, "slot": i % size, "role": "idle"} for i in range(count)]
    if work in ("flood", "bystanders"):
        for s in range(segments):
            next(c for c in computers if c["segment"] == s)["role"] = "echo"
        for computer in computers:
            if computer["role"] == "idle":
                computer["role"] = "flood"
        if work == "bystanders":
            for computer in [c for c in computers if c["role"] == "flood"][::9][:10]:
                computer["role"] = "datagram"
        return segments, computers
    if work != "traffic":
        return segments, computers
    members = [[c for c in computers if c["segment"] == s] for s in range(segments)]
    members[0][0]["role"] = "irc"
    for s in range(segments):
        first = 1 if s == 0 else 0
        members[s][first]["role"] = "web"
        members[s][first + 1]["role"] = "echo"
    clients = [c for c in computers if c["role"] == "idle"]
    chat = 0
    for n, computer in enumerate(clients):
        computer["role"] = ("chat", "datagram", "browse")[n % 3]
        if computer["role"] == "chat":
            computer["channel"] = f"#bench{chat // 5}"
            chat += 1
    return segments, computers


def position(computer):
    """(NIC block, computer block) of a computer."""
    x = X + 1 + computer["slot"] * 2 + 1
    z = Z + computer["segment"] * 4
    return f"{x} {Y + 1} {z}", f"{x} {Y + 1} {z + 1}"


def build(server, segments, computers, trunkline):
    rcon = server.rcon
    depth = max(1, segments) * 4
    rcon.command(f"forceload add {X - 4} {Z - 4} {X + 60} {Z + depth + 4}")
    harness.wait(lambda: "not loaded" not in rcon.command(f"setblock {X} {Y} {Z - 2} minecraft:stone"),
                 90, "chunks to load", server.process)
    rcon.command(f"setblock {X} {Y} {Z - 2} minecraft:air")
    if trunkline and computers:
        rcon.command(f"fill {X - 1} {Y} {Z} {X - 1} {Y} {Z + (segments - 1) * 4} trunkline:fiber_cable")
        for s in range(segments):
            used = max(c["slot"] for c in computers if c["segment"] == s) + 1
            harness.setblock(rcon, f"{X} {Y} {Z + s * 4}", "trunkline:router")
            rcon.command(f"fill {X + 1} {Y} {Z + s * 4} {X + used * 2} {Y} {Z + s * 4} trunkline:copper_cable")
    for computer in computers:
        nic, place = position(computer)
        directory = harness.disk(computer["id"])
        directory.mkdir(parents=True, exist_ok=True)
        shutil.copy(HERE / "lua" / "node.lua", directory / "startup.lua")
        chat_package(directory)
        (directory / "role.json").write_text(json.dumps({"role": computer["role"], "network": trunkline,
                                                         "channel": computer.get("channel")}))
        if trunkline:
            harness.setblock(rcon, nic, "trunkline:network_interface")
        harness.setblock(rcon, place, f"computercraft:computer_advanced{{ComputerId:{computer['id']},On:1b}}")


def read_json(computer, name):
    try:
        return json.loads((harness.disk(computer) / name).read_text())
    except (OSError, json.JSONDecodeError):
        return None


def release(server, segments, computers, trunkline):
    """Waits until every computer is up (and addressed), then tells each where the servers are."""
    addresses = {}
    if trunkline:
        def addressed():
            for c in computers:
                if c["id"] not in addresses:
                    status = read_json(c["id"], "status.json")
                    if status:
                        addresses[c["id"]] = status["address"]
            return len(addresses) == len(computers)

        harness.wait(addressed, 600, "every computer to get an address", server.process)
    servers = {(c["role"], c["segment"]): addresses.get(c["id"]) for c in computers if c["role"] in ("web", "echo")}
    irc = next((addresses.get(c["id"]) for c in computers if c["role"] == "irc"), None)
    for c in computers:
        # Always the server on the next segment, so that traffic crosses routers.
        other = (c["segment"] + 1) % max(1, segments)
        (harness.disk(c["id"]) / "go.json").write_text(json.dumps(
            {"irc": irc, "web": servers.get(("web", other)), "echo": servers.get(("echo", other))}))


def percentile(values, fraction):
    return values[min(len(values) - 1, int(len(values) * fraction))] if values else None


def describe(values, scale=1.0):
    values = sorted(values)
    if not values:
        return {"n": 0}
    return {"n": len(values), "avg": round(sum(values) / len(values) * scale, 3),
            "p50": round(percentile(values, .5) * scale, 3), "p95": round(percentile(values, .95) * scale, 3),
            "p99": round(percentile(values, .99) * scale, 3), "max": round(values[-1] * scale, 3)}


def jar_has_stats(jar):
    """Whether this jar answers /trunkline stats (the baseline does not)."""
    with zipfile.ZipFile(jar) as archive:
        return "dev/trunkline/mod/persist/StatsCommand.class" in archive.namelist()


def cpu_seconds(pid):
    text = subprocess.check_output(["ps", "-o", "time=", "-p", str(pid)], text=True).strip()
    total = 0.0
    for part in text.replace("-", ":").split(":"):
        total = total * 60 + float(part)
    return total


def size(path):
    if path.is_file():
        return path.stat().st_size
    total = 0
    for item in path.rglob("*"):
        try:
            if item.is_file():
                total += item.stat().st_size
        except OSError:
            pass
    return total


def jsonl(path):
    out = []
    for line in path.read_text().splitlines():
        try:
            out.append(json.loads(line))
        except json.JSONDecodeError:
            pass  # the line being written
    return out


class Run:
    def __init__(self, server):
        self.server = server
        self.marks = []  # (from ms, to ms) of ticks disturbed by the benchmark itself

    def world(self):
        start = int(time.time() * 1000)
        self.server.rcon.command("save-all flush")
        save_millis = int(time.time() * 1000) - start
        time.sleep(1)
        self.marks.append((start, int(time.time() * 1000)))
        world = harness.SERVER / "world"
        data = world / "data" / "trunkline.dat"
        own = {"startup.lua", "role.json", "status.json", "go.json", "stats.json", "error.json"}
        computers = world / "computercraft" / "computer"
        written = [p for p in computers.glob("*/**/*") if p.is_file() and p.name not in own] if computers.exists() else []
        split = world / "data" / "trunkline"
        return {"worldBytes": size(world), "trunklineDatBytes": data.stat().st_size if data.exists() else 0,
                "trunklineStoreBytes": size(split) if split.exists() else 0, "saveMillis": save_millis,
                "computercraftBytes": size(world / "computercraft"),
                # What the services themselves wrote (site, chat data, logs): the benchmark's own files left out.
                "serviceFileBytes": sum(size(p) for p in written),
                "serviceLogBytes": sum(size(p) for p in written if "log" in str(p.relative_to(computers)))}

    def heap(self):
        """One full collection, then the heap in use."""
        samples = harness.SERVER / "perf" / "samples.jsonl"
        before = sum(1 for s in jsonl(samples) if s["forcedGc"])
        start = int(time.time() * 1000)
        (harness.SERVER / "perf" / "gc").touch()
        found = harness.wait(lambda: [s for s in jsonl(samples) if s["forcedGc"]][before:], 60, "a heap sample",
                             self.server.process)[0]
        self.marks.append((start, found["t"] + 1000))
        return found

    def lua(self, computers):
        return {c["id"]: read_json(c["id"], "stats.json") for c in computers}


def build_racks(server, computers):
    """Each computer beside a rack of its own, one per chunk, and no forced chunk left afterwards."""
    rcon = server.rcon
    for n, computer in enumerate(computers):
        x, z = X + 4 + n * 32, Z + 4
        rcon.command(f"forceload add {x} {z}")
        harness.wait(lambda: "not loaded" not in rcon.command(f"setblock {x} {Y} {z - 2} minecraft:air"), 90,
                     "chunks to load", server.process)
        directory = harness.disk(computer["id"])
        directory.mkdir(parents=True, exist_ok=True)
        shutil.copy(HERE / "lua" / "node.lua", directory / "startup.lua")
        chat_package(directory)
        (directory / "role.json").write_text(json.dumps({"role": "idle", "network": False}))
        harness.setblock(rcon, f"{x} {Y} {z}", "trunkline:server_rack")
        harness.setblock(rcon, f"{x} {Y} {z + 1}", f"computercraft:computer_advanced{{ComputerId:{computer['id']},On:1b}}")
    for n in range(len(computers)):
        rcon.command(f"forceload remove {X + 4 + n * 32} {Z + 4}")
    listed = rcon.command("trunkline rack list")
    if listed.count("loading") < len(computers):
        raise AssertionError(f"not every rack is loading its chunk: {listed}")


def measure(name, seconds, warmup, jar, probe):
    count, work, trunkline, threads, profiled = RUNS[name]
    mods = [probe]
    password = harness.install(jar, mods)
    if not trunkline:
        (harness.SERVER / "mods" / jar.name).unlink()
    if name.startswith("new-"):
        (harness.SERVER / "config").mkdir(exist_ok=True)
        (harness.SERVER / "config" / "trunkline.json").write_text(
            json.dumps(NEW_OFF if name == "new-off" else {"version": 2}))
    if threads != 1:
        config = harness.SERVER / "world" / "serverconfig"
        config.mkdir(parents=True)
        (config / "computercraft-server.toml").write_text(f"[execution]\n\tcomputer_threads = {threads}\n")
    server = None
    result = {"computers": count, "work": work, "trunkline": trunkline, "computerThreadsRequested": threads}
    try:
        server = harness.Server(password, 1)
        run = Run(server)
        segments, computers = plan(count, work)
        result["segments"] = segments
        result["roles"] = {r: sum(c["role"] == r for c in computers) for r in {c["role"] for c in computers}}
        if work == "racks":
            build_racks(server, computers)
            result["secondsUntilAllAddressed"] = None
        else:
            build(server, segments, computers, trunkline)
            booted = time.time()
            release(server, segments, computers, trunkline)
            result["secondsUntilAllAddressed"] = round(time.time() - booted, 1) if trunkline and count else None
        time.sleep(warmup)

        first_world = run.world()
        first_heap = run.heap()
        time.sleep(3)
        if profiled:
            subprocess.check_output([f"{java_home()}/bin/jcmd", str(server.process.pid), "JFR.start", "name=perf",
                                     "settings=profile", "jdk.FileWrite#threshold=0ms", "jdk.FileForce#threshold=0ms"])
        start_lua = run.lua(computers)
        start_cpu, start_wall = cpu_seconds(server.process.pid), time.time()
        start_ms = int(start_wall * 1000)
        files_before = fsnap.snapshot(harness.SERVER)
        series = []
        next_heap, next_world = 120, 300
        while time.time() - start_wall < seconds:
            time.sleep(min(5, max(0.1, seconds - (time.time() - start_wall))))
            elapsed = time.time() - start_wall
            if seconds >= 600 and elapsed >= next_heap and elapsed < seconds - 5:
                sample = run.heap()
                row = {"second": round(elapsed), "heapAfterFullGcMB": round(sample["heapUsed"] / 1048576, 1)}
                if elapsed >= next_world:
                    row.update(run.world())
                    next_world += 300
                series.append(row)
                print(name, row, flush=True)
                next_heap += 120
        end_ms = int(time.time() * 1000)
        cores = (cpu_seconds(server.process.pid) - start_cpu) / (time.time() - start_wall)
        end_lua = run.lua(computers)
        if profiled:
            recording = WORK / f"{name}.jfr"
            subprocess.check_output([f"{java_home()}/bin/jcmd", str(server.process.pid), "JFR.dump", "name=perf",
                                     f"filename={recording}"])
            subprocess.check_output([f"{java_home()}/bin/jcmd", str(server.process.pid), "JFR.stop", "name=perf"])
        files_after = fsnap.snapshot(harness.SERVER)
        result["files"] = {"atStart": fsnap.totals(files_before), "atEnd": fsnap.totals(files_after),
                           "duringWindow": fsnap.difference(files_before, files_after)}
        last_heap = run.heap()
        last_world = run.world()
        if jar_has_stats(jar):
            result["stats"] = server.rcon.command("trunkline stats --json")
        result["tickQuery"] = server.rcon.command("tick query")
        server.stop()

        ticks = [line.split(",") for line in (harness.SERVER / "perf" / "ticks.csv").read_text().splitlines()]
        ticks = [(int(t), int(n), int(q)) for t, n, q in ticks]
        window = [x for x in ticks if start_ms <= x[0] <= end_ms]
        # The probe reports a tick's time on the following tick, hence the 100 ms margin.
        clean = [x for x in window if not any(a <= x[0] <= b + 100 for a, b in run.marks)]
        duration = (end_ms - start_ms) / 1000
        result["windowSeconds"] = round(duration, 1)
        result["msPerTick"] = describe([x[1] for x in clean], 1e-6)
        result["ticksExcludedForSaveOrForcedGc"] = len(window) - len(clean)
        result["ticksOver50ms"] = sum(x[1] > 50e6 for x in clean)
        result["ticksPerSecond"] = round(len(window) / duration, 2)
        result["queueDepth"] = describe([x[2] for x in clean if x[2] >= 0]) if trunkline else None
        result["processCpuCores"] = round(cores, 3)

        samples = [s for s in jsonl(harness.SERVER / "perf" / "samples.jsonl") if start_ms <= s["t"] <= end_ms]
        if len(samples) > 1:
            a, b = samples[0], samples[-1]
            span = (b["t"] - a["t"]) / 1000
            result["serverThreadCores"] = round((b["serverThreadCpu"] - a["serverThreadCpu"]) / 1e9 / span, 3)
            result["ccThreadCores"] = round((b["computerCpu"] - a["computerCpu"]) / 1e9 / span, 3)
            result["ccThreads"] = b["ccThreadNames"]
            result["allocationMBPerSecond"] = round((b["allocated"] - a["allocated"]) / 1048576 / span, 2)
            result["serverThreadAllocationMBPerSecond"] = round(
                (b["serverThreadAllocated"] - a["serverThreadAllocated"]) / 1048576 / span, 2)
            result["longestGcPauseMs"] = max(s["gcMaxMillis"] for s in samples[1:])
            if "stats" in b:
                result["trunklineCounters"] = {k: v - a.get("stats", {}).get(k, 0) for k, v in b["stats"].items()}
            result["gcCount"] = b["gcCount"] - a["gcCount"]
            result["gcMillis"] = b["gcMillis"] - a["gcMillis"]
            if trunkline:
                result["engine"] = {k: round((b.get(k, 0) - a.get(k, 0)) / span, 1)
                                    for k in ("hops", "delivered", "forwarded")}
                result["engine"]["unit"] = "per second"
                result["drops"] = {k: v - a.get("drops", {}).get(k, 0) for k, v in b.get("drops", {}).items()
                                   if v - a.get("drops", {}).get(k, 0)}
        result["heapAfterFullGcMB"] = {"start": round(first_heap["heapUsed"] / 1048576, 1),
                                       "end": round(last_heap["heapUsed"] / 1048576, 1)}
        result["world"] = {"start": first_world, "end": last_world}
        if series:
            result["series"] = series
            keys = ["second", "heapAfterFullGcMB", "trunklineStoreBytes", "saveMillis", "worldBytes", "trunklineDatBytes", "computercraftBytes", "serviceFileBytes",
                    "serviceLogBytes"]
            (REPORTS / f"server-series-{name}.csv").write_text(
                "\n".join([",".join(keys)] + [",".join(str(r.get(k, "")) for k in keys) for r in series]) + "\n")
        workloads = {}
        for c in computers:
            before, after = start_lua.get(c["id"]) or {}, end_lua.get(c["id"]) or {}
            if c["role"] in ("idle", "irc", "web"):
                continue
            w = workloads.setdefault(c["role"], {"computers": 0, "silent": 0, "sent": 0, "ok": 0, "failed": 0,
                                                  "errors": {}, "latency": []})
            w["computers"] += 1
            w["silent"] += after.get("ok", 0) == before.get("ok", 0)
            for k in ("sent", "ok", "failed"):
                w[k] += after.get(k, 0) - before.get(k, 0)
            for k, v in (after.get("errors") or {}).items():
                delta = v - (before.get("errors") or {}).get(k, 0)
                if delta:
                    w["errors"][k] = w["errors"].get(k, 0) + delta
            w["latency"] += (after.get("latency") or [])[len(before.get("latency") or []):]
        for w in workloads.values():
            w["latencyMs"] = describe(w.pop("latency"))
            w["okPerSecond"] = round(w["ok"] / duration, 2)
        result["workloads"] = workloads
        errors = [c["id"] for c in computers if (harness.disk(c["id"]) / "error.json").exists()]
        result["computersWithProgramErrors"] = {i: read_json(i, "error.json") for i in errors[:5]}
        text = server.text()
        result["serverLogErrorLines"] = [harness.sanitise(x) for x in text.splitlines()
                                         if ("/ERROR]" in x or "Can't keep up" in x)
                                         and not any(e in x for e in harness.EXPECTED_ERRORS)][:8]
        config = harness.SERVER / "world" / "serverconfig" / "computercraft-server.toml"
        if config.exists():
            result["ccConfigLines"] = [x.strip() for x in config.read_text().splitlines()
                                       if x.strip().startswith(("computer_threads", "max_main_"))]
        if profiled:
            result["profile"] = {"serverThread": summarise(recording, 12, "Server thread"),
                                 "computerThreads": summarise(recording, 12, "ComputerCraft"),
                                 "io": io_summary(recording)}
            recording.unlink()
        return result
    finally:
        if server is not None:
            server.cleanup()
        if (harness.SERVER / harness.MARKER).exists():
            shutil.rmtree(harness.SERVER)


def main():
    global REPORTS, WORK
    parser = argparse.ArgumentParser()
    parser.add_argument("--loader", choices=harness.LOADERS, default="fabric")
    parser.add_argument("--only", nargs="*", choices=list(RUNS))
    parser.add_argument("--seconds", type=int, default=150)
    parser.add_argument("--warmup", type=int, default=60)
    parser.add_argument("--soak", type=int, default=1200)
    parser.add_argument("--version", choices=lib.VERSIONS, default="candidate")
    parser.add_argument("--repeat", type=int, default=1)
    args = parser.parse_args()
    harness.set_loader(args.loader)
    REPORTS = REPORTS / args.loader / args.version
    WORK = WORK / args.loader / args.version
    jar = lib.jar(args.version, args.loader)
    if not jar.is_file():
        raise SystemExit(f"{jar} is missing; run scripts/build.sh (or baseline.py)")
    WORK.mkdir(parents=True, exist_ok=True)
    REPORTS.mkdir(parents=True, exist_ok=True)
    harness.SERVER = ROOT / ".work" / "perf-server" / args.loader
    harness.REPORTS = WORK
    harness.GAME_PORT, harness.RCON_PORT = random.sample(range(26001, 60000), 2)
    probe = build_probe()
    out = REPORTS / "server-results.json"
    results = json.loads(out.read_text())["runs"] if out.exists() else {}
    names = args.only or [n for n in RUNS if args.version == "candidate" or n not in CANDIDATE_ONLY]
    for repetition, name in [(r, n) for r in range(1, args.repeat + 1) for n in names]:
        key = name if args.repeat == 1 else f"{name}#{repetition}"
        lib.require_free()
        print(f"=== {key} {args.version} (load {os.getloadavg()[0]:.1f})", flush=True)
        load = os.getloadavg()[0]
        try:
            long = name.startswith("soak")
            result = measure(name, args.soak if long else args.seconds, args.warmup, jar, probe)
        except (AssertionError, RuntimeError, OSError, subprocess.CalledProcessError) as error:
            result = {"error": harness.sanitise(str(error))}
        result["loadAverage"] = [round(load, 1), round(os.getloadavg()[0], 1)]
        result["measured"] = time.strftime("%Y-%m-%d %H:%M")
        result["jarSha256"] = lib.sha256(jar)
        results[key] = result
        out.write_text(harness.sanitise(json.dumps({"runs": results}, indent=1)) + "\n")
        print(json.dumps({k: v for k, v in result.items() if k not in ("profile", "series")}), flush=True)


if __name__ == "__main__":
    main()
