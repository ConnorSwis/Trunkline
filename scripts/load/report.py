"""Turns the measurements of loadtest.py into phases.csv, series.csv, bursts.csv, results.json and summary.md, and reads
the flight recordings."""
import collections
import csv
import datetime
import json
import re
import statistics

from jfr_summary import duration_ms, events

# A phase's timing is not to be trusted if other programs took more than this (percent of one core).
BUSY_OTHER_CPU = 150

MEANING = {"idle": "everything in place, nobody does anything", "normal": "walking, some calls, texts, pages",
           "busy": "many calls, texts, pages, datagrams",
           "storm": "cables and interfaces broken and replaced; all phones rejoin in one tick",
           "continued": "normal use after save and restart"}


def percentile(values, fraction):
    return values[min(len(values) - 1, int(len(values) * fraction))] if values else 0


def over(phase, ticks, marks):
    """Tick times (ms) of a phase, without ticks the harness itself disturbed."""
    window = [(t, n) for t, n in ticks if phase["from"] + 100 <= t <= phase["to"]]
    return window, sorted(n / 1e6 for t, n in window if not any(a <= t <= b + 100 for a, b in marks))


def delta(phase, *path):
    def get(snapshot):
        for key in path:
            snapshot = (snapshot or {}).get(key)
        return float(snapshot or 0)

    return get(phase["after"]) - get(phase["before"])


def byte_count(snapshot, kind):
    return int((snapshot["bytes"].get(kind) or "0:0").split(":")[0])


KINDS = ("mod_payloads", "block_entity", "block_updates", "chunks_and_light", "entities", "other", "other_payloads")


def row(phase, ticks, samples, marks):
    seconds = (phase["to"] - phase["from"]) / 1000
    window, clean = over(phase, ticks, marks)
    inside = [s for s in samples if phase["from"] <= s["t"] <= phase["to"]]
    heaps = [h["heapMB"] for h in phase["heaps"]]
    out = {"phase": phase["name"], "kind": phase["kind"], "modRunning": not phase["dormant"],
           "seconds": round(seconds, 1), "ticks": len(window), "ticksPerSecond": round(len(window) / seconds, 2),
           "tickMsMedian": round(percentile(clean, .5), 2), "tickMsP95": round(percentile(clean, .95), 2),
           "tickMsP99": round(percentile(clean, .99), 2), "tickMsMax": round(clean[-1] if clean else 0, 2),
           "ticksOver50ms": sum(x > 50 for x in clean),
           "heapAfterGcMBStart": heaps[0], "heapAfterGcMBEnd": heaps[-1],
           "threadsMax": max((s.get("threads", 0) for s in inside), default=0),
           "saveSeconds": phase["save"]["saveSeconds"], "worldMB": round(phase["save"]["worldBytes"] / 1048576, 2),
           "modDataKB": round(phase["save"]["modDataBytes"] / 1024, 1)}
    total = 0
    for kind in KINDS:
        used = byte_count(phase["after"], kind) - byte_count(phase["before"], kind)
        total += used
        out[f"KBps_{kind}"] = round(used / 1024 / seconds, 2)
    out["KBpsToClients"] = round(total / 1024 / seconds, 2)
    if not phase["dormant"]:
        stats_ns = delta(phase, "stats", "counters", "net.tick_ns_total")
        network = (phase["after"]["stats"].get("timings") or {}).get("server.network") or {}
        out["modStatsMsPerTick"] = round(stats_ns / 1e6 / max(1, len(window)), 3)
        out["modStatsP99Ms"] = round(network.get("p99Nanos", 0) / 1e6, 3)
        out["modStatsMaxMs"] = round(network.get("maxNanos", 0) / 1e6, 3)
        refreshes = int(delta(phase, "work", "refreshes"))
        cost = statistics.median(phase["rebuildMs"])
        out["rebuilds"] = refreshes
        out["rebuildsPerSecond"] = round(refreshes / seconds, 2)
        out["oneRebuildMs"] = round(cost, 3)
        # An estimate: the count times what one costs when asked for on its own.
        out["rebuildMsPerTickEstimate"] = round(refreshes * cost / max(1, len(window)), 3)
        out["topologyFull"] = int(delta(phase, "stats", "counters", "topology.full"))
        out["topologyPartial"] = int(delta(phase, "stats", "counters", "topology.partial"))
        out["phonesOnline"] = int(phase["phones"].get("online", 0))
        out["phonesRegistered"] = int(phase["phones"].get("registered", 0))
        out["phonePagesShown"] = int(phase["pagesOnPhones"].get("loaded", 0))
    for key in ("calls", "pickups", "texts", "pageRequests", "lockerCodes", "blocksChanged"):
        out[key] = phase["activity"].get(key, 0)
    out["computerPagesOk"] = int(delta(phase, "computers", "ok"))
    out["computerPagesFailed"] = int(delta(phase, "computers", "failed"))
    out["logErrors"] = phase["log"]["errors"]
    out["cantKeepUp"] = phase["log"]["cantKeepUp"]
    out["modWarnings"] = phase["log"]["modWarnings"]
    out["load1Max"] = max(m["load1"] for m in phase["machine"])
    out["otherCpuPercentMax"] = max(m["otherCpuPercent"] for m in phase["machine"])
    out["timingsUnreliable"] = out["otherCpuPercentMax"] > BUSY_OTHER_CPU
    return out


def leak(phases):
    """Slope of the heap after forced collections within one server, over the phases of use."""
    by_server = collections.defaultdict(list)
    for phase in phases:
        if not phase["dormant"] and phase["kind"] != "idle":
            by_server[phase["server"]] += [(h["t"] / 3.6e6, h["heapMB"]) for h in phase["heaps"]]
    out = []
    for server, points in sorted(by_server.items()):
        if len(points) < 3:
            continue
        x = statistics.fmean(p[0] for p in points)
        y = statistics.fmean(p[1] for p in points)
        spread = sum((p[0] - x) ** 2 for p in points)
        if not spread:
            continue
        hours = max(p[0] for p in points) - min(p[0] for p in points)
        out.append({"server": server, "samples": len(points), "hours": round(hours, 3),
                    "MBPerHour": round(sum((p[0] - x) * (p[1] - y) for p in points) / spread, 1),
                    "firstMB": points[0][1], "lastMB": points[-1][1]})
    return out


def table(path, rows):
    keys = []
    for r in rows:
        keys += [k for k in r if k not in keys]
    with open(path, "w", newline="") as out:
        writer = csv.DictWriter(out, keys)
        writer.writeheader()
        writer.writerows(rows)


def write(directory, records, phases, bursts, ticks, samples, marks):
    rows = [row(p, ticks, samples, marks) for p in phases]
    for burst in bursts:
        inside = [n / 1e6 for t, n in ticks if burst["from"] <= t <= burst["to"]]
        burst["worstTickMs"] = round(max(inside, default=0), 2)
    if rows:
        table(directory / "phases.csv", rows)
    if bursts:
        table(directory / "bursts.csv", bursts)
    series = []
    for sample in samples:
        phase = next((p["name"] for p in phases if p["from"] <= sample["t"] <= p["to"]), "")
        series.append({"t": sample["t"], "phase": phase, "heapUsedMB": round(sample["heapUsed"] / 1048576, 1),
                       "heapAfterLastGcMB": round(sample["heapAfterGc"] / 1048576, 1), "forcedGc": sample["forcedGc"],
                       "threads": sample.get("threads"), "gcCount": sample["gcCount"], "gcMillis": sample["gcMillis"],
                       "gcLongestPauseMs": sample["gcMaxMillis"]})
    if series:
        table(directory / "series.csv", series)
    (directory / "results.json").write_text(json.dumps(
        {"records": records, "rows": rows, "leak": leak(phases), "bursts": bursts, "phases": phases}, indent=1) + "\n")
    (directory / "summary.md").write_text(summary(records, rows, phases, bursts))


def lines_of(rows, columns):
    head = "| " + " | ".join(title for title, _ in columns) + " |"
    out = [head, "|" + "---|" * len(columns)]
    for r in rows:
        out.append("| " + " | ".join(str(r.get(key, "")) for _, key in columns) + " |")
    return out


def summary(records, rows, phases, bursts):
    out = [f"# Load test: {records['size']} town, {records['loader']}", "",
           f"Started {records.get('started', '')}. {records['houses']} houses, {records['computers']} computers, "
           f"{records['standInPlayers']} phones carried by stand-in players. Server heap {records['heap']}, "
           f"{records['cpus']} CPUs, seed {records['seed']}.",
           "",
           "**Stand-ins, not real clients:** phone use, walking and network bytes (encoded size before compression "
           "of what would have been sent) come from server players without a game client. No voice audio, no "
           "client frame rate, no real network.",
           ""]
    if not records.get("finished"):
        out += ["**The run has not finished (or stopped early).**", ""]
    marked = [r["phase"] for r in rows if r["timingsUnreliable"]]
    if marked:
        out += [f"**Unreliable timings** (other programs took more than {BUSY_OTHER_CPU}% of a core): "
                + ", ".join(marked) + ".", ""]
    out += ["## Tick time (ms)", ""]
    out += lines_of(rows, [("phase", "phase"), ("s", "seconds"), ("median", "tickMsMedian"), ("95%", "tickMsP95"),
                           ("99%", "tickMsP99"), ("max", "tickMsMax"), (">50", "ticksOver50ms"),
                           ("TPS", "ticksPerSecond"), ("mod (own stats) ms/tick", "modStatsMsPerTick"),
                           ("load", "load1Max"), ("other CPU %", "otherCpuPercentMax")])
    out += ["", "\"dormant-\" phases are the same saved world with the mod's network stopped. \"mod (own stats)\" is "
            "the server.network figure of /trunkline stats: the network engine, telephones, fax, lockers, lamps; "
            "not the cellphone and phone screen ticks (see the profile).", "", "## Rebuilds", ""]
    out += lines_of([r for r in rows if r["modRunning"]],
                    [("phase", "phase"), ("rebuilds", "rebuilds"), ("per s", "rebuildsPerSecond"),
                     ("one rebuild ms", "oneRebuildMs"), ("estimated ms/tick", "rebuildMsPerTickEstimate"),
                     ("topology full", "topologyFull"), ("topology partial", "topologyPartial")])
    if bursts:
        out += ["", "All phones joining in one tick:", ""]
        out += lines_of(bursts, [("players", "players"), ("rebuilds", "rebuilds"), ("worst tick ms", "worstTickMs"),
                                 ("join command ms", "joinCommandMs")])
    out += ["", "## Memory, threads, disk, bytes", ""]
    out += lines_of(rows, [("phase", "phase"), ("heap MB after GC start", "heapAfterGcMBStart"),
                           ("end", "heapAfterGcMBEnd"), ("threads", "threadsMax"), ("save s", "saveSeconds"),
                           ("world MB", "worldMB"), ("mod data KB", "modDataKB"), ("KB/s to clients", "KBpsToClients"),
                           ("mod payloads", "KBps_mod_payloads"), ("block entity", "KBps_block_entity"),
                           ("block updates", "KBps_block_updates")])
    out += ["", "Heap trend in phases of use (a short run cannot show a leak; warm-up and caches look like one):", ""]
    out += lines_of(leak(phases), [("server start", "server"), ("hours", "hours"), ("samples", "samples"),
                                   ("MB/hour", "MBPerHour"), ("first MB", "firstMB"), ("last MB", "lastMB")])
    out += ["", "## What happened", ""]
    out += lines_of(rows, [("phase", "phase"), ("phones registered", "phonesRegistered"), ("calls", "calls"),
                           ("answered", "pickups"), ("texts", "texts"), ("phone page requests", "pageRequests"),
                           ("phones showing a page", "phonePagesShown"), 
                           ("locker", "lockerCodes"), ("blocks changed", "blocksChanged"),
                           ("computer pages ok", "computerPagesOk"), ("failed", "computerPagesFailed"),
                           ("log errors", "logErrors"), ("can't keep up", "cantKeepUp"),
                           ("mod warnings", "modWarnings")])
    back = records.get("comeback")
    if back:
        out += ["", f"After the storm, all phones joining in one tick once more: {back['registered']}/{back['of']} "
                    f"registered at the exchange again after {back['seconds']} s."]
    restart = records.get("restart")
    out += ["", "## Start, build, restart", "",
            f"First start {records.get('startSeconds')} s, town built in {records.get('buildSeconds')} s, computers "
            f"with an address {records.get('computersAddressed')}/{records['computers']}, computers whose program "
            f"failed {records.get('computerErrors')}."]
    if restart and "after" in restart:
        out.append(f"Restart {restart['startSeconds']} s; {restart['computersAddressed']}/{records['computers']} "
                   f"computers addressed again after {restart['secondsUntilAddressed']} s; before the save "
                   f"{restart['beforeSave']['work'].get('devices')} devices and "
                   f"{restart['beforeSave']['phones'].get('numbered')} numbered phones, after it "
                   f"{restart['after']['work'].get('devices')} and {restart['after']['phones'].get('numbered')}.")
    profile = records.get("profile")
    if profile:
        out += ["", "## Profile (server thread, Java Flight Recorder)", "",
                "Share of the server thread's running samples with a frame of the mod in them.", ""]
        out += lines_of([{"phase": k, **v} for k, v in profile["phases"].items()],
                        [("phase", "phase"), ("samples", "samples"), ("mod %", "modPercent"),
                         ("load test driver %", "driverPercent")])
        for name, lines in profile["hot"].items():
            out += ["", f"Deepest mod frame, {name} (percent of that phase's server thread samples):", ""]
            out += [f"- {percent}% {where}" for where, percent in lines]
        if profile.get("slowTicks"):
            out += ["", "Worst ticks over 50 ms:", ""]
            out += lines_of([{**s, "modFrames": "; ".join(s["modFrames"])} for s in profile["slowTicks"][:10]],
                            [("phase", "phase"), ("ms", "ms"), ("GC pause ms", "gcPauseMs"),
                             ("mod frames sampled meanwhile", "modFrames")])
    refused = {p["server"]: p["refused"] for p in phases if p.get("refused")}
    if refused:
        out += ["", "Refusals of stand-in actions, by code (server start: totals): "
                + "; ".join(f"{k}: {v}" for k, v in refused.items()) + "."]
    errors = [(p["name"], line) for p in phases for line in p["log"]["first"]][:10]
    if errors:
        out += ["", "## First log problems", ""] + [f"- {name}: `{line}`" for name, line in errors]
    if records["notes"]:
        out += ["", "## Notes", ""] + [f"- {note}" for note in records["notes"]]
    return "\n".join(out) + "\n"


def moment(text):
    # jfr prints nanoseconds; Python reads microseconds.
    return datetime.datetime.fromisoformat(re.sub(r"(\.\d{6})\d+", r"\1", text).replace("Z", "+00:00")).timestamp() * 1000


def profile(recordings, phases, ticks, marks):
    """The server thread's samples by phase: the share with a frame of the mod, apart from what was called by the
    load test's own driver, the deepest such frame with its line, and for every tick over 50 ms the collector's pauses
    and the mod's frames sampled during it."""
    total, ours, driven = collections.Counter(), collections.Counter(), collections.Counter()
    hot = collections.defaultdict(collections.Counter)
    slow = []
    for t, nanos in ticks:
        millis = nanos / 1e6
        phase = next((p["name"] for p in phases if p["from"] + 100 <= t <= p["to"]), None)
        if millis > 50 and phase and not any(a <= t <= b + 100 for a, b in marks):
            # A tick's time is written down on the tick after it.
            slow.append({"phase": phase, "ms": round(millis, 1), "from": t - millis - 120, "to": t,
                         "gcMs": 0.0, "frames": collections.Counter()})
    for recording in recordings:
        for event in events(recording, "jdk.GarbageCollection"):
            values = event["values"]
            when, pause = moment(values["startTime"]), duration_ms(values.get("longestPause"))
            for tick in slow:
                if tick["from"] <= when <= tick["to"] and "Concurrent" not in (values.get("name") or ""):
                    tick["gcMs"] = round(tick["gcMs"] + pause, 1)
        for event in events(recording, "jdk.ExecutionSample"):
            values = event["values"]
            if ((values.get("sampledThread") or {}).get("javaName")) != "Server thread":
                continue
            when = moment(values["startTime"])
            phase = next((p["name"] for p in phases if p["from"] <= when <= p["to"]), None)
            if phase is None:
                continue
            total[phase] += 1
            stack = [(f["method"]["type"]["name"].replace("/", "."), f["method"]["name"], f.get("lineNumber"))
                     for f in (values.get("stackTrace") or {}).get("frames", [])]
            if any(kind.startswith("dev.trunkline.servertest") for kind, _, _ in stack):
                driven[phase] += 1
                continue
            first = next((f"{kind}.{method}:{line}" for kind, method, line in stack
                          if kind.startswith("dev.trunkline")), None)
            if first:
                ours[phase] += 1
                hot[phase][first] += 1
                for tick in slow:
                    if tick["from"] <= when <= tick["to"]:
                        tick["frames"][first] += 1
    return {"phases": {name: {"samples": total[name], "modPercent": round(100 * ours[name] / total[name], 1),
                              "driverPercent": round(100 * driven[name] / total[name], 1)} for name in total},
            "hot": {name: [(where, round(100 * n / total[name], 1)) for where, n in hot[name].most_common(12)]
                    for name in total if name in ("idle", "normal", "busy", "storm", "cycle1-busy")},
            "slowTicks": [{"phase": s["phase"], "ms": s["ms"], "gcPauseMs": s["gcMs"],
                           "modFrames": [f"{where} x{n}" for where, n in s["frames"].most_common(3)]}
                          for s in sorted(slow, key=lambda s: -s["ms"])[:40]]}
