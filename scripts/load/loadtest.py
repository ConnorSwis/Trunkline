#!/usr/bin/env python3
"""Load test on an isolated dedicated server: a town with stand-in players, measured phase by phase.

    python3 scripts/load/loadtest.py --build --size large --hours 4           # the long run
    python3 scripts/load/loadtest.py --size small --minutes 5 [--loader neoforge]

Sizes: small 10 houses, medium 50, large 200 (town.py). Stand-in players are server players without a game client:
they carry cellphones, walk, call, text and open pages through the real services, and what the server would send
their clients is encoded and counted (before compression) instead of sent. Nothing here says anything about client
frame rate, voice audio or a real network.

Phases: idle, normal, busy, storm (cables broken and placed, devices leaving and joining, all phones coming online
in one tick), with --hours then normal/busy/storm in turn until the time is used; save, restart, "continued"; then
the same saved world restarted with the mod's network stopped ("dormant-...": the baseline, same blocks, computers,
players and walking).

Writes phases.csv, series.csv (heap, threads, collections over time), bursts.csv, results.json and summary.md to --out (default reports/load/<run>). The
server lives in .work/load/<run>/ and is removed afterwards unless --keep. The Minecraft EULA is accepted only there
and only if TRUNKLINE_ACCEPT_EULA=true is set. Stops only the server it started.
"""
import argparse
import json
import os
import pathlib
import random
import shutil
import socket
import subprocess
import sys
import time

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path[:0] = [str(HERE), str(ROOT / "scripts" / "server-test"), str(ROOT / "scripts" / "perf"),
                str(ROOT / "scripts" / "lib")]
import run as harness  # noqa: E402  (scripts/server-test/run.py)
import run_server  # noqa: E402  (scripts/perf/run_server.py, for its probe mod)
import report  # noqa: E402
import town as towns  # noqa: E402

# Seconds of one step of activity.
STEP = 5


def free_port():
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        return probe.getsockname()[1]


def machine(server_pid):
    """Load average, and the CPU other processes take now (percent of one core); no command lines are read."""
    other = 0.0
    for line in subprocess.check_output(["ps", "-A", "-o", "pid=,pcpu=,comm="], text=True).splitlines():
        fields = line.split(None, 2)
        if len(fields) == 3 and int(fields[0]) not in (server_pid, os.getpid()) and not fields[2].endswith("ps"):
            other += float(fields[1])
    return {"load1": round(os.getloadavg()[0], 2), "otherCpuPercent": round(other)}


def pairs(text):
    """key=value words of a command's answer."""
    out = {}
    for word in text.split():
        if "=" in word:
            key, value = word.split("=", 1)
            out[key] = value
    return out


class Load:
    def __init__(self, args, work, out):
        self.args, self.work, self.out = args, work, out
        self.town = towns.Town(args.size)
        self.town.plan()
        self.server = None
        self.run_number = 0
        self.phases = []
        self.bursts = []
        self.ticks = []  # (when in ms, nanoseconds)
        self.marks = []  # (from ms, to ms) disturbed by the harness itself (saves, forced collections)
        self.turn = 0
        self.random = random.Random(args.seed)
        self.servers_at = []
        self.exchange_at = None
        self.records = {"size": args.size, "loader": args.loader, "houses": self.town.houses,
                        "standInPlayers": self.town.houses, "computers": len(self.town.computers),
                        "streets": self.town.streets, "seed": args.seed, "heap": args.heap,
                        "cpus": os.cpu_count(), "notes": []}

    # ---- plumbing ----

    def command(self, text):
        return self.server.rcon.command(text, quiet=True)

    def driver(self, text):
        answer = self.command(f"trunklinetest load {text}")
        if answer.startswith(("failed:", "refused", "unknown operation", "Unknown or incomplete")):
            raise AssertionError(f"load {text}: {answer}")
        return answer

    def setblock(self, position, block):
        harness.setblock(self.server.rcon_quiet, position, block)

    def wait(self, condition, seconds, what):
        return harness.wait(condition, seconds, what, self.server.process)

    def chunk(self, position):
        self.wait(lambda: "not loaded" not in self.command(f"execute if block {position} minecraft:air run time query gametime")
                  and "not loaded" not in self.command(f"setblock {position} minecraft:air"), 180, "chunks to load")

    def server_file(self, name):
        return harness.SERVER / name

    def start(self):
        self.run_number += 1
        began = time.time()
        self.server = harness.Server(self.password, self.run_number)
        rcon = self.server.rcon

        class Quiet:
            def command(_, text):
                return rcon.command(text, quiet=True)

        self.server.rcon_quiet = Quiet()
        print(f"server {self.run_number} up after {time.time() - began:.0f} s, pid {self.server.process.pid}", flush=True)
        return round(time.time() - began, 1)

    def stop(self):
        for name in ("ticks.csv", "samples.jsonl"):
            (self.work / "perf").mkdir(exist_ok=True)
        if self.server is None:
            return
        self.driver(f"leave 1 {self.town.houses}")
        self.server.stop()
        # The next start writes these anew.
        for name in ("ticks.csv", "samples.jsonl"):
            source = self.server_file("perf") / name
            if source.exists():
                shutil.copy(source, self.work / "perf" / f"{self.run_number}-{name}")
        self.server = None

    def go(self, interval, datagrams=0):
        text = json.dumps({"servers": self.servers_at, "interval": interval, "datagrams": datagrams})
        for number, (role, _) in self.town.computers.items():
            if role == "client":
                (harness.disk(number) / "go.json").write_text(text)

    def walk(self, on):
        self.command(f"tag @a {'add' if on else 'remove'} walk")

    def join_all(self):
        answer = self.driver(self.town.join(1, self.town.houses))
        if "channels=fabric" not in answer and "channels=neoforge" not in answer and "ok=0 " not in answer:
            self.records["notes"].append(f"stand-ins receive no mod payloads: {answer}")
        return answer

    def addressed(self, seconds):
        """Waits until every computer has said an address; returns how many have."""
        def count():
            return sum((harness.disk(n) / "status.json").exists() for n in self.town.computers)

        try:
            self.wait(lambda: count() == len(self.town.computers), seconds, "every computer to get an address")
        except AssertionError as error:
            if self.server.process.poll() is not None:
                raise
            self.records["notes"].append(f"only {count()} of {len(self.town.computers)} computers got an address")
        return count()

    def phone_setup(self):
        """Phones get numbers at the town's exchange; every fourth one joins its house's Wi-Fi."""
        began = time.time()
        status = {}
        while time.time() - began < 60 + self.town.houses:
            self.driver(f"signup {self.town.houses} {self.exchange_at}")
            time.sleep(5)
            status = pairs(self.driver(f"phones {self.town.houses}"))
            if int(status.get("numbered", 0)) >= self.town.houses:
                break
        for n in range(1, self.town.houses + 1, 4):
            self.driver(f"wifi {n} home{n} housekey{n}")
        return status

    # ---- measuring ----

    def sample_heap(self):
        samples = self.server_file("perf") / "samples.jsonl"

        def forced():
            return [s for s in run_server.jsonl(samples) if s["forcedGc"]] if samples.exists() else []

        before = len(forced())
        start = int(time.time() * 1000)
        (self.server_file("perf") / "gc").touch()
        found = self.wait(lambda: forced()[before:], 90, "a heap sample")[0]
        self.marks.append((start, found["t"] + 1500))
        return found

    def save(self):
        start = time.time()
        self.command("save-all flush")
        seconds = time.time() - start
        self.marks.append((int(start * 1000), int(time.time() * 1000) + 500))
        world = self.server_file("world")
        data = world / "data"
        own = sum(run_server.size(p) for p in [data / "trunkline.dat", data / "trunkline"] if p.exists())
        return {"saveSeconds": round(seconds, 3), "worldBytes": run_server.size(world), "modDataBytes": own}

    def computer_stats(self):
        total = {"ok": 0, "failed": 0, "millis": 0, "errors": {}}
        for number in self.town.computers:
            stats = harness.read_json(number, "stats.json")
            if not stats:
                continue
            for key in ("ok", "failed", "millis"):
                total[key] += stats.get(key, 0)
            for key, value in (stats.get("errors") or {}).items():
                total["errors"][key] = total["errors"].get(key, 0) + value
        return total

    def snapshot(self, dormant):
        out = {"computers": self.computer_stats(), "bytes": pairs(self.driver("bytes"))}
        out["stats"] = json.loads(self.command("trunkline stats --json") or "{}") if not dormant else {}
        if not dormant:
            out["work"] = pairs(self.driver("work"))
        return out

    def phase(self, name, seconds, step=None, dormant=False, kind=None):
        """One measured phase. step(n) is called every STEP seconds."""
        print(f"phase {name} ({seconds:.0f} s, load {os.getloadavg()[0]:.1f})", flush=True)
        log_from = self.server.console.stat().st_size
        heap_first = self.sample_heap()
        before = self.snapshot(dormant)
        machines = [machine(self.server.process.pid)]
        start = int(time.time() * 1000)
        heaps = [{"t": heap_first["t"], "heapMB": round(heap_first["heapUsed"] / 1048576, 1)}]
        activity = {}
        next_heap = time.time() + self.args.heap_every
        next_machine = time.time() + 30
        end = time.time() + seconds
        n = 0
        while time.time() < end:
            began = time.time()
            if step:
                for key, value in (step(n) or {}).items():
                    activity[key] = activity.get(key, 0) + value
            n += 1
            if time.time() >= next_heap and end - time.time() > 10:
                sample = self.sample_heap()
                heaps.append({"t": sample["t"], "heapMB": round(sample["heapUsed"] / 1048576, 1)})
                next_heap = time.time() + self.args.heap_every
            if time.time() >= next_machine:
                machines.append(machine(self.server.process.pid))
                next_machine = time.time() + 30
            time.sleep(max(0, min(STEP - (time.time() - began), end - time.time())))
        stop = int(time.time() * 1000)
        machines.append(machine(self.server.process.pid))
        after = self.snapshot(dormant)
        record = {"name": name, "kind": kind or name, "server": self.run_number, "from": start, "to": stop,
                  "dormant": dormant, "activity": activity, "before": before, "after": after, "machine": machines}
        heap_last = self.sample_heap()
        heaps.append({"t": heap_last["t"], "heapMB": round(heap_last["heapUsed"] / 1048576, 1)})
        record["heaps"] = heaps
        record["save"] = self.save()
        if not dormant:
            start_probe = int(time.time() * 1000)
            record["rebuildMs"] = [float(x) for x in self.driver("rebuild 7").removeprefix("ms=").split(",")]
            record["phones"] = pairs(self.driver(f"phones {self.town.houses}"))
            record["pagesOnPhones"] = pairs(self.driver(f"pages {self.town.houses}"))
            # Totals since this server started.
            record["refused"] = self.driver("refused")
            self.marks.append((start_probe, int(time.time() * 1000) + 500))
        with open(self.server.console, "rb") as console:
            console.seek(log_from)
            lines = console.read().decode(errors="replace").splitlines()
        bad = [x for x in lines if ("/ERROR]" in x or "Can't keep up" in x or "/WARN]" in x and "runkline" in x)
               and not any(e in x for e in harness.EXPECTED_ERRORS)]
        record["log"] = {"errors": sum("/ERROR]" in x for x in bad), "cantKeepUp": sum("Can't keep up" in x for x in bad),
                         "modWarnings": sum("/WARN]" in x for x in bad),
                         "first": [harness.sanitise(x)[:300] for x in bad[:8]]}
        self.phases.append(record)
        self.write()
        return record

    def write(self):
        ticks, samples = [], []
        for number in range(1, self.run_number + 1):
            for name, into in (("ticks.csv", ticks), ("samples.jsonl", samples)):
                saved = self.work / "perf" / f"{number}-{name}"
                if not saved.exists():
                    saved = self.server_file("perf") / name
                    if number != self.run_number or not saved.exists():
                        continue
                if name == "ticks.csv":
                    for line in saved.read_text().splitlines():
                        parts = line.split(",")
                        if len(parts) == 3 and parts[2]:
                            into.append((int(parts[0]), int(parts[1])))
                else:
                    into.extend(run_server.jsonl(saved))
        self.ticks = ticks
        report.write(self.out, self.records, self.phases, self.bursts, ticks, samples, self.marks)

    # ---- what happens in a phase ----

    def activity(self, calls, texts, browse, locker):
        """One step of phones being used; the arguments are the share of the stand-ins which act."""
        houses = self.town.houses

        def step(n):
            seed = self.args.seed * 100000 + self.turn
            self.turn += 1
            done = {}

            def add(name, answer):
                done[name] = done.get(name, 0) + int(pairs(answer).get("ok", 0))

            if n % 4 == 3:
                add("hangups", self.driver(f"hangup {houses}"))
            add("pickups", self.driver(f"pickup {houses}"))
            add("calls", self.driver(f"calls {houses} {max(1, round(houses * calls / 2))} {seed}"))
            add("texts", self.driver(f"texts {houses} {max(1, round(houses * texts))} {seed + 1}"))
            urls = " ".join(f"http://{a}/" for a in self.random.sample(self.servers_at, min(8, len(self.servers_at))))
            add("pageRequests", self.driver(f"browse {houses} {max(1, round(houses * browse))} {seed + 2} {urls}"))
            if locker and n % locker == 2:
                for street in range(self.town.streets):
                    add("lockerCodes", self.driver(
                        f"locker {self.town.locker(street)} {street * 10 + 1} "
                        f"{street * 10 + 2} {1000 + n % 9000}"))
            return done

        return step

    def storm(self):
        """Cables broken and placed, devices leaving and joining, and every few steps all phones at once."""
        def step(n):
            done = {"blocksChanged": 0}
            end = time.time() + STEP
            k = 0
            while time.time() < end - 0.5:
                street = self.random.randrange(self.town.streets)
                z = self.town.z(street)
                at = f"{towns.X0 + 2 + self.random.randrange(50)} {towns.Y} {z}"
                home = 1 + self.random.randrange(self.town.houses)
                nic = self.town.interface(home)
                self.command(f"setblock {at} minecraft:air")
                self.command(f"setblock {nic} minecraft:air")
                time.sleep(0.4)
                self.command(f"setblock {at} trunkline:copper_cable")
                self.command(f"setblock {nic} trunkline:network_interface")
                done["blocksChanged"] += 4
                time.sleep(0.4)
                k += 1
            if n % 3 == 1:
                self.burst("all phones at once")
            return done

        return step

    def burst(self, what):
        """Every stand-in leaves; then all come back in one tick."""
        self.driver(f"leave 1 {self.town.houses}")
        time.sleep(2)
        before = pairs(self.driver("work"))
        start = int(time.time() * 1000)
        self.join_all()
        command = int(time.time() * 1000) - start
        time.sleep(3)
        after = pairs(self.driver("work"))
        self.walk(True)
        self.bursts.append({"what": what, "from": start, "to": start + 3000 + command, "players": self.town.houses,
                            "joinCommandMs": command,
                            "rebuilds": int(after["refreshes"]) - int(before["refreshes"]),
                            "server": self.run_number})

    def comeback(self, limit=240):
        """All phones join in one tick once more; how long until every one is registered at the exchange again."""
        self.burst("all phones at once, watched")
        began = time.time()
        series = []
        while True:
            registered = int(pairs(self.driver(f"phones {self.town.houses}")).get("registered", 0))
            series.append([round(time.time() - began), registered])
            if registered >= self.town.houses or time.time() - began > limit:
                return {"registered": registered, "of": self.town.houses, "seconds": series[-1][0], "series": series}
            time.sleep(5)

    # ---- the run ----

    def run(self):
        args = self.args
        total = args.minutes * 60
        share = {"idle": .12, "normal": .2, "busy": .2, "storm": .12, "continued": .1,
                 "dormant-idle": .08, "dormant-normal": .09, "dormant-busy": .09}
        if args.hours:
            total = args.hours * 3600
            # Fixed phases take ten minutes each at most; the rest of the time goes to the repeated cycle.
            share = {key: min(600, total * value) / total for key, value in share.items()}
        seconds = {key: max(25, total * value) for key, value in share.items()}

        jar, helper = harness.mod_jar(), harness.helper_jar()
        for needed in (jar, helper):
            if not needed.is_file():
                raise SystemExit(f"{needed} is missing; run with --build")
        self.records["jarSha256"] = run_server.lib.sha256(jar)
        probe = run_server.build_probe()
        self.password = harness.install(jar, [probe, helper])
        self.town.walking_pack(self.server_file("world"))
        self.town.disks(harness.disk)
        (self.work / "perf").mkdir(exist_ok=True)

        self.records["startSeconds"] = self.start()
        began = time.time()
        self.town.build(self.command, self.setblock, self.chunk)
        self.records["buildSeconds"] = round(time.time() - began, 1)
        print(f"town built in {self.records['buildSeconds']} s", flush=True)
        self.records["computersAddressed"] = self.addressed(120 + len(self.town.computers))
        self.servers_at = [harness.read_json(1000 + s, "status.json")["address"] for s in range(self.town.streets)]
        self.exchange_at = harness.read_json(2000, "status.json")["address"]
        self.records["joined"] = self.join_all()
        time.sleep(3)
        self.records["phonesAtStart"] = self.phone_setup()
        print("phones", self.records["phonesAtStart"], flush=True)
        self.go(0)
        time.sleep(30)

        normal = dict(calls=.1, texts=.05, browse=.1, locker=8)
        busy = dict(calls=.4, texts=.3, browse=.5, locker=3)

        def measured(name, kind=None, dormant=False, length=None):
            base = kind or name.removeprefix("dormant-")
            self.walk(base != "idle")
            if not dormant:
                self.driver("close")
            self.go({"idle": 0, "normal": 30, "busy": 4, "storm": 15, "continued": 30}[base],
                    20 if base == "busy" else 0)
            step = None
            if not dormant:
                step = {"idle": None, "normal": self.activity(**normal), "busy": self.activity(**busy),
                        "storm": self.storm(), "continued": self.activity(**normal)}[base]
            return self.phase(name, length or seconds[name], step, dormant=dormant, kind=base)

        for name in ("idle", "normal", "busy", "storm"):
            measured(name)
        self.records["comeback"] = self.comeback()
        if args.hours:
            # What the fixed phases after the cycle will take, with their starts.
            later = sum(seconds[k] for k in ("continued", "dormant-idle", "dormant-normal", "dormant-busy")) + 600
            until = began + total - later
            cycle = 0
            while time.time() < until:
                cycle += 1
                for base, length in (("normal", 600), ("busy", 300), ("storm", 60)):
                    if time.time() < until:
                        measured(f"cycle{cycle}-{base}", kind=base, length=min(length, max(30, until - time.time())))
        self.walk(False)
        self.go(0)
        time.sleep(10)
        saved = self.save()
        counts = {"computersOnDisk": len(self.town.computers), "work": pairs(self.driver("work")),
                  "phones": pairs(self.driver(f"phones {self.town.houses}"))}
        self.stop()

        restart = {"beforeSave": counts, "finalSave": saved}
        for number in self.town.computers:
            (harness.disk(number) / "status.json").unlink(missing_ok=True)
            (harness.disk(number) / "stats.json").unlink(missing_ok=True)
        restart["startSeconds"] = self.start()
        began_again = time.time()
        restart["computersAddressed"] = self.addressed(120 + len(self.town.computers))
        restart["secondsUntilAddressed"] = round(time.time() - began_again, 1)
        self.join_all()
        time.sleep(15)
        restart["after"] = {"work": pairs(self.driver("work")),
                            "phones": pairs(self.driver(f"phones {self.town.houses}"))}
        self.records["restart"] = restart
        measured("continued")
        self.stop()

        # The baseline: the same saved world, everything in place, the mod's network not running.
        self.start()
        self.driver("dormant")
        self.join_all()
        time.sleep(30)
        for name in ("dormant-idle", "dormant-normal", "dormant-busy"):
            measured(name, dormant=True)
        self.stop()
        self.records["computerErrors"] = sum((harness.disk(n) / "error.json").exists() for n in self.town.computers)
        self.records["finished"] = True


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--loader", choices=harness.LOADERS, default="fabric")
    parser.add_argument("--size", choices=list(towns.SIZES), default="small")
    parser.add_argument("--minutes", type=float, default=5, help="total measured time of a short run")
    parser.add_argument("--hours", type=float, help="length of a long run; replaces --minutes")
    parser.add_argument("--seed", type=int, default=1)
    parser.add_argument("--heap", default="3G", help="server -Xmx")
    parser.add_argument("--heap-every", type=float, default=0, help="seconds between forced collections")
    parser.add_argument("--out", help="directory for the results (default reports/load/<run>)")
    parser.add_argument("--build", action="store_true", help="build the jars first (Gradle)")
    parser.add_argument("--no-profile", action="store_true", help="no Java Flight Recorder")
    parser.add_argument("--keep", action="store_true", help="keep the server directory and recordings")
    args = parser.parse_args()
    args.heap_every = args.heap_every or (300 if args.hours else 60)

    if args.build:
        tasks = ([":fabric:remapJar", ":fabric:serverTestJar"] if args.loader == "fabric"
                 else [":neoforge:jar", ":neoforge:serverTestJar"])
        subprocess.run([str(ROOT / "gradlew"), "--console=plain", "-q", *tasks], cwd=ROOT, check=True)

    name = f"{args.loader}-{args.size}-{time.strftime('%Y%m%d-%H%M')}"
    work = ROOT / ".work" / "load" / name
    out = pathlib.Path(args.out).resolve() if args.out else ROOT / "reports" / "load" / name
    work.mkdir(parents=True)
    out.mkdir(parents=True, exist_ok=True)
    harness.set_loader(args.loader)
    harness.SERVER = work / "server"
    harness.REPORTS = work
    harness.GAME_PORT, harness.RCON_PORT = free_port(), free_port()

    plain_command = harness.server_command

    def command():
        out_command = [f"-Xmx{args.heap}" if part == "-Xmx2G" else part for part in plain_command()]
        if not args.no_profile:
            number = len(list(work.glob("*.jfr"))) + 1
            out_command.insert(1, f"-XX:StartFlightRecording=settings=profile,jdk.ExecutionSample#period=10 ms,dumponexit=true,maxsize=400m,"
                                  f"filename={work / f'server{number}.jfr'}")
        return out_command

    harness.server_command = command
    load = Load(args, work, out)
    load.records["started"] = time.strftime("%Y-%m-%d %H:%M")
    try:
        load.run()
    except BaseException as error:
        load.records["notes"].append(f"the run stopped early: {harness.sanitise(repr(error))[:600]}")
        raise
    finally:
        if load.server is not None:
            load.server.cleanup()
        if not args.no_profile:
            try:
                load.write()
                load.records["profile"] = report.profile(sorted(work.glob("*.jfr")), load.phases, load.ticks,
                                                         load.marks)
            except Exception as error:  # the measurements stand without it
                load.records["notes"].append(f"profile not read: {error!r}")
        load.write()
        if not args.keep and load.records.get("finished"):
            shutil.rmtree(harness.SERVER, ignore_errors=True)
            for recording in work.glob("*.jfr"):
                recording.unlink()
        print(f"results: {out}/summary.md", flush=True)


if __name__ == "__main__":
    main()
