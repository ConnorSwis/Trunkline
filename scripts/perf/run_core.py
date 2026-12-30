#!/usr/bin/env python3
"""Core-only benchmarks. Usage: run_core.py [--only NAME] [--version baseline|candidate]
(candidate: build first with scripts/build.sh; baseline: built by baseline.py in .work/baseline/src).

The core has no loader, so this runs once per version, not per loader. Compiles core/PerfCore.java against the
core jar and runs every scenario in a JVM of its own (-Xmx2g, G1), with a JFR recording. Writes
reports/performance/core-results-<version>.json.
"""
import argparse
import json
import os
import pathlib
import platform
import shutil
import subprocess
import time

from jfr_summary import java_home, summarise

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[1]
WORK = ROOT / ".work" / "perf-core"
REPORTS = ROOT / "reports" / "performance"
SCENARIOS = [("hosts", 10), ("hosts", 100), ("hosts", 500), ("hosts", 1000), ("congestion", 100),
             ("invalid", 100), ("invalid", 1000), ("churn-lines", 1000), ("churn-lines", 10000),
             ("churn-lines", 100000), ("churn-grid", 1000), ("churn-grid", 10000), ("churn-grid", 100000),
             ("wireless", 50), ("wireless", 200)]
SOURCES = {"candidate": ROOT, "baseline": ROOT / ".work" / "baseline" / "src"}


def core_jar(version):
    source = SOURCES[version]
    libs = source / "core" / "build" / "libs"
    jars = [p for p in libs.glob("*.jar") if "sources" not in p.name]
    if not jars and version == "baseline" and (source / "gradlew").is_file():
        subprocess.run([str(source / "gradlew"), "-p", str(source), ":core:jar"], cwd=source, check=True)
        jars = [p for p in libs.glob("*.jar") if "sources" not in p.name]
    if len(jars) != 1:
        raise SystemExit(f"no core jar for {version}; run scripts/build.sh (or scripts/perf/baseline.py)")
    return jars[0]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--only")
    parser.add_argument("--version", choices=tuple(SOURCES), default="candidate")
    args = parser.parse_args()
    home = java_home()
    jar = core_jar(args.version)
    work = WORK / args.version
    shutil.rmtree(work, ignore_errors=True)
    classes = work / "classes"
    classes.mkdir(parents=True)
    REPORTS.mkdir(parents=True, exist_ok=True)
    subprocess.run([f"{home}/bin/javac", "-d", str(classes), "-cp", str(jar), str(HERE / "core" / "PerfCore.java")],
                   check=True)
    out_file = REPORTS / f"core-results-{args.version}.json"
    results = {}
    if args.only and out_file.exists():
        results = json.loads(out_file.read_text())["results"]
    for name, size in SCENARIOS:
        if args.only and args.only != name and args.only != f"{name}-{size}":
            continue
        recording = work / f"{name}-{size}.jfr"
        command = [f"{home}/bin/java", "-Xms256m", "-Xmx2g", "-XX:+UseG1GC",
                   f"-XX:StartFlightRecording=filename={recording},settings=profile", "-Xlog:disable",
                   "-Xlog:all=off", "-cp", f"{classes}{os.pathsep}{jar}", "PerfCore", name, str(size)]
        load = os.getloadavg()[0]
        print(f"{name} {size} (load {load:.1f})", flush=True)
        try:
            run = subprocess.run(command, capture_output=True, text=True, timeout=900, cwd=work)
        except subprocess.TimeoutExpired:
            results[f"{name}-{size}"] = {"error": "timed out after 900 s", "loadAverage": round(load, 1)}
            continue
        line = next((x for x in run.stdout.splitlines() if x.startswith("{")), None)
        if run.returncode or not line:
            results[f"{name}-{size}"] = {"error": (run.stderr or run.stdout)[-2000:].replace(str(ROOT), "<project>")}
        else:
            results[f"{name}-{size}"] = json.loads(line)
            results[f"{name}-{size}"]["loadAverage"] = round(load, 1)
            results[f"{name}-{size}"]["profile"] = summarise(recording, 10, "main")
        recording.unlink(missing_ok=True)
        print(json.dumps({k: v for k, v in results[f"{name}-{size}"].items() if k != "profile"}), flush=True)
        out_file.write_text(json.dumps({"machine": {"arch": platform.machine(), "cores": os.cpu_count()},
                                        "measured": time.strftime("%Y-%m-%d"),
                                        "jvm": "Temurin 21, -Xms256m -Xmx2g -XX:+UseG1GC, JFR profile",
                                        "results": results}, indent=1) + "\n")
    shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    main()
