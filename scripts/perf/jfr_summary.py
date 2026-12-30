#!/usr/bin/env python3
"""Summarises a JFR recording: CPU samples and sampled allocations by method. Usage: jfr_summary.py FILE [TOP]"""
import collections
import json
import os
import subprocess
import sys


def java_home():
    return os.environ.get("JAVA_HOME") or subprocess.check_output(["/usr/libexec/java_home", "-v", "21"], text=True).strip()


def events(path, kind):
    out = subprocess.check_output([f"{java_home()}/bin/jfr", "print", "--json", "--events", kind, str(path)])
    return json.loads(out)["recording"]["events"]


def frames(stack):
    return [f["method"]["type"]["name"].replace("/", ".") + "." + f["method"]["name"]
            for f in (stack or {}).get("frames", [])]


def duration_ms(text):
    """An ISO-8601 duration as jfr prints it, such as PT0.012S."""
    if not text or not text.startswith("PT"):
        return 0.0
    total, number = 0.0, ""
    for char in text[2:]:
        if char in "HMS":
            total += float(number) * {"H": 3600, "M": 60, "S": 1}[char]
            number = ""
        else:
            number += char
    return total * 1000


def io_summary(path):
    """File writes, forces to disk and collection pauses of a recording: counts, bytes and longest times only, so
    that no path of this machine gets into a report."""
    writes = events(path, "jdk.FileWrite")
    forces = events(path, "jdk.FileForce")
    pauses = [duration_ms(e["values"].get("duration")) for e in events(path, "jdk.GCPhasePause")]
    return {"fileWrites": len(writes), "fileWriteBytes": sum(e["values"].get("bytesWritten", 0) for e in writes),
            "fileForces": len(forces),
            "longestForceMs": round(max((duration_ms(e["values"].get("duration")) for e in forces), default=0), 2),
            "gcPauses": len(pauses), "longestGcPauseMs": round(max(pauses, default=0), 2)}


def summarise(path, top=15, thread_prefix=None):
    self_time, inclusive, ours, threads = (collections.Counter() for _ in range(4))
    samples = 0
    for event in events(path, "jdk.ExecutionSample"):
        values = event["values"]
        thread = (values.get("sampledThread") or {}).get("javaName") or "?"
        stack = frames(values.get("stackTrace"))
        if not stack or thread_prefix and not thread.startswith(thread_prefix):
            continue
        samples += 1
        threads[thread] += 1
        self_time[stack[0]] += 1
        first = next((f for f in stack if f.startswith("dev.trunkline")), None)
        if first:
            ours[first] += 1
        inclusive.update({f for f in stack if f.startswith("dev.trunkline")})
    allocation = collections.Counter()
    for event in events(path, "jdk.ObjectAllocationSample"):
        values = event["values"]
        thread = (values.get("eventThread") or {}).get("javaName") or "?"
        if thread_prefix and not thread.startswith(thread_prefix):
            continue
        stack = frames(values.get("stackTrace"))
        first = next((f for f in stack if f.startswith("dev.trunkline")), None)
        if first:
            allocation[first] += values["weight"]

    def table(counter, total):
        return [{"method": m, "percent": round(100 * n / total, 1)} for m, n in counter.most_common(top)] if total else []

    return {"cpuSamples": samples, "threads": dict(threads.most_common(8)),
            "topSelf": table(self_time, samples),
            "trunklineInclusive": table(inclusive, samples),
            "firstTrunklineFrame": table(ours, samples),
            "trunklineSharePercent": round(100 * sum(ours.values()) / samples, 1) if samples else 0,
            "trunklineAllocationSites": [{"method": m, "megabytes": round(n / 1048576)}
                                         for m, n in allocation.most_common(top)]}


if __name__ == "__main__":
    print(json.dumps(summarise(sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 15), indent=2))
