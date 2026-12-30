#!/usr/bin/env python3
"""The before-and-after tables, from the result files of run_server.py, run_core.py and run_client.py.

Usage: compare.py [--out FILE]     prints (or writes) Markdown tables of baseline against candidate, per loader

A figure is flagged when the candidate's median is worse than the baseline's by more than 10 per cent AND by more
than a floor (0.2 ms a tick, 5 MB of heap, 0.5 ms a frame, ...) AND lies outside every baseline repetition. What
one side did not measure says "not measured"; nothing is filled in.
"""
import argparse
import json
import pathlib
import statistics

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[1]
SERVER = ROOT / "reports" / "performance"
CLIENT = ROOT / "reports" / "client" / "measure"
RELATIVE = 0.10

# key path in a result, label, floor of a difference worth flagging, True when more is better
SERVER_FIGURES = (
    (("tickMs", "avg"), "tick ms, average", 0.2, False),
    (("tickMs", "p95"), "tick ms, p95", 0.2, False),
    (("tickMs", "p99"), "tick ms, p99", 0.5, False),
    (("tickMs", "max"), "tick ms, worst", 5, False),
    (("tps",), "ticks per second", 0.5, True),
    (("processCpuCores",), "server CPU, cores", 0.05, False),
    (("serverThreadCpuCores",), "server thread CPU, cores", 0.02, False),
    (("engineTickMs", "avg"), "network engine ms per tick", 0.05, False),
    (("heapAfterFullGcMB",), "heap after full GC, MB", 5, False),
    (("allocationMBPerSecond",), "allocation, MB/s", 5, False),
    (("longestGcPauseMs",), "longest GC pause, ms", 5, False),
    (("end", "saveMillis"), "save, ms", 50, False),
    (("files", "atEnd", "all", "files"), "server files", 5, False),
    (("files", "atEnd", "all", "allocated"), "server disk, bytes", 1 << 20, False),
    (("files", "duringWindow", "all", "rewritten"), "files rewritten in the window", 10, False),
)
CLIENT_FIGURES = (
    (("cpuCores",), "client CPU, cores", 0.05, False),
    (("frames", "avgMs"), "frame ms, average", 0.5, False),
    (("frames", "p99Ms"), "frame ms, p99", 1.0, False),
    (("heapMB",), "client heap after full GC, MB", 10, False),
    (("screenObjects",), "screen objects alive", 1, False),
    (("filesWritten", "all", "rewritten"), "client files rewritten", 2, False),
    (("filesWritten", "all", "bytesGrown"), "client bytes added", 65536, False),
)


def dig(value, path):
    for key in path:
        if not isinstance(value, dict) or key not in value:
            return None
        value = value[key]
    return value if isinstance(value, (int, float)) and not isinstance(value, bool) else None


def verdict(before, after, floor, more_is_better):
    """(change text, flagged) for the repetitions of each side."""
    if not before or not after:
        return "not measured", False
    old, new = statistics.median(before), statistics.median(after)
    worse = old - new if more_is_better else new - old
    change = f"{(new - old) / old * 100:+.0f}%" if old else f"{new - old:+g}"
    flagged = (worse > floor and worse > RELATIVE * abs(old)
               and (new < min(before) if more_is_better else new > max(before)))
    return change, flagged


def show(values):
    if not values:
        return "not measured"
    middle = statistics.median(values)
    text = f"{middle:.3g}" if abs(middle) < 1000 else f"{middle:,.0f}"
    return text if len(values) == 1 else f"{text} ({min(values):g} to {max(values):g})"


def table(title, figures, before, after):
    """`before` and `after` are lists of results (one per repetition)."""
    lines = [f"### {title}", "", "| figure | baseline | candidate | change | |", "|---|---|---|---|---|"]
    flags = 0
    for path, label, floor, more in figures:
        old = [v for r in before if (v := dig(r, path)) is not None]
        new = [v for r in after if (v := dig(r, path)) is not None]
        if not old and not new:
            continue
        change, flagged = verdict(old, new, floor, more)
        flags += flagged
        lines.append(f"| {label} | {show(old)} | {show(new)} | {change} | {'WORSE' if flagged else ''} |")
    errors = [r["error"] for r in [*before, *after] if "error" in r]
    if errors:
        lines.append(f"\nFailed runs: {len(errors)}; first: {errors[0][:200]}")
    return lines + [""], flags


def grouped(path):
    """Scenario name to its repetitions; "name#2" is the second run of "name"."""
    if not path.is_file():
        return {}
    out = {}
    for key, result in json.loads(path.read_text()).get("results", {}).items():
        out.setdefault(key.split("#")[0], []).append(result)
    return out


def numbers(results):
    """Every numeric key path of core results, which have no fixed shape."""
    found = []

    def walk(value, path):
        if isinstance(value, dict):
            for key, child in value.items():
                if key not in ("profile", "series"):
                    walk(child, (*path, key))
        elif isinstance(value, (int, float)) and not isinstance(value, bool) and path not in found:
            found.append(path)

    for result in results:
        walk(result, ())
    return found


def report():
    lines, flags = ["# Before and after", ""], 0
    for loader in ("fabric", "neoforge"):
        old = grouped(SERVER / loader / "baseline" / "server-results.json")
        new = grouped(SERVER / loader / "candidate" / "server-results.json")
        lines.append(f"## Server, {loader}" + ("" if old or new else ": not measured"))
        for name in sorted({*old, *new}):
            added, count = table(name, SERVER_FIGURES, old.get(name, []), new.get(name, []))
            lines, flags = lines + added, flags + count
        states = {}
        for side in ("baseline", "candidate"):
            for path in sorted((CLIENT / loader / side).glob("client-*.json")):
                for state, record in json.loads(path.read_text())["states"].items():
                    for client, values in record.items():
                        if isinstance(values, dict):
                            key = f"{path.stem} {state} ({client})"
                            states.setdefault(key, {"baseline": [], "candidate": []})[side].append(values)
        lines.append(f"## Client, {loader}" + ("" if states else ": not measured"))
        for key, sides in states.items():
            added, count = table(key, CLIENT_FIGURES, sides["baseline"], sides["candidate"])
            lines, flags = lines + added, flags + count
    old = json.loads((SERVER / "core-results-baseline.json").read_text())["results"] \
        if (SERVER / "core-results-baseline.json").is_file() else {}
    new = json.loads((SERVER / "core-results-candidate.json").read_text())["results"] \
        if (SERVER / "core-results-candidate.json").is_file() else {}
    lines.append("## Core" + ("" if old or new else ": not measured"))
    for name in sorted({*old, *new}):
        sides = [[old[name]] if name in old else [], [new[name]] if name in new else []]
        # Times and sizes; one run each, so nothing is flagged here without a second look.
        figures = [(path, ".".join(path), float("inf"), False) for path in numbers([*sides[0], *sides[1]])]
        added, _ = table(name, figures, *sides)
        lines += added
    lines.insert(2, f"{flags} figure(s) flagged as worse. A flag must be reproduced before it is called a "
                    "regression.\n")
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--out", type=pathlib.Path)
    arguments = parser.parse_args()
    text = report()
    if arguments.out:
        arguments.out.parent.mkdir(parents=True, exist_ok=True)
        arguments.out.write_text(text)
    else:
        print(text)


if __name__ == "__main__":
    main()
