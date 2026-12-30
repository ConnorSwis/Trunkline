#!/usr/bin/env python3
"""Reads the GameTest reports of the loaders: counts per loader, and the same tests on both.

Usage: test_reports.py [--loader fabric|neoforge]     (default: both, and their test names are compared)
       test_reports.py --manifests                    (only the manifests; Gradle's compareManifests)
A report which is missing or holds no test is a failure: a run which found nothing has proved nothing.
With both loaders, what their GameTest runs wrote to <loader>/build/manifest (registry, payload and test names,
public API) must be the same too.
"""
import argparse
import collections
import pathlib
import re
import sys
import xml.etree.ElementTree as ElementTree

ROOT = pathlib.Path(__file__).resolve().parents[1]
LOADERS = ("fabric", "neoforge")


def report(loader):
    return ROOT / loader / "build" / "test-results" / "gametest" / "junit.xml"


def read(path):
    """(test names, failed, skipped). A name is the method part, which both loaders' reports share."""
    cases = list(ElementTree.parse(path).getroot().iter("testcase"))
    names = collections.Counter(case.get("name", "").rsplit(":", 1)[-1].rsplit(".", 1)[-1].lower()
                                for case in cases)
    failed = sum(case.find("failure") is not None or case.find("error") is not None for case in cases)
    skipped = sum(case.find("skipped") is not None for case in cases)
    return names, failed, skipped


def loader_only(loader, root=ROOT):
    """Names of the tests written in the loader's own sources: the other loader is not meant to run them."""
    sources = (root / loader / "src" / "gametest" / "java").rglob("*.java")
    return {name.lower() for path in sources
            for name in re.findall(r"void (\w+)\(GameTestHelper", path.read_text(encoding="utf-8"))}


def manifest_differences(root=ROOT):
    """Every way the manifests of the two GameTest runs disagree; empty when they agree."""
    problems = []
    for name in ("registry", "payloads", "api", "tests"):
        files = [root / loader / "build" / "manifest" / f"{name}.txt" for loader in LOADERS]
        if not all(path.is_file() for path in files):
            problems.append(f"{name}: not written by both loaders")
            continue
        fabric, neoforge = (set(path.read_text(encoding="utf-8").splitlines()) for path in files)
        if not fabric:
            problems.append(f"{name}: empty")
        problems += [f"{name}: only on Fabric: {line}" for line in sorted(fabric - neoforge)]
        problems += [f"{name}: only on NeoForge: {line}" for line in sorted(neoforge - fabric)]
    return problems


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--loader", choices=LOADERS)
    parser.add_argument("--manifests", action="store_true", help="compare the two loaders' manifests only")
    arguments = parser.parse_args()
    if arguments.manifests:
        problems = manifest_differences()
        for problem in problems:
            print(f"manifest {problem}")
        print("compareManifests: " + ("FAILED" if problems else "OK"))
        return 1 if problems else 0
    found, ok = {}, True
    for loader in [arguments.loader] if arguments.loader else LOADERS:
        path = report(loader)
        if not path.is_file():
            print(f"{loader}: no GameTest report at {path.relative_to(ROOT)}")
            ok = False
            continue
        names, failed, skipped = read(path)
        total = sum(names.values())
        print(f"{loader}: {total} GameTests, {total - failed - skipped} passed, {failed} failed, "
              f"{skipped} optional failures or skipped")
        ok = ok and total > 0 and not failed
        found[loader] = names
    if len(found) == 2:
        fabric, neoforge = found["fabric"], found["neoforge"]
        for loader, title, extra in (("fabric", "Fabric", fabric - neoforge), ("neoforge", "NeoForge", neoforge - fabric)):
            own = loader_only(loader)
            extra = collections.Counter({name: count for name, count in extra.items() if name not in own})
            if extra:
                print(f"GameTests only run on {title}: {', '.join(sorted(extra.elements()))}")
                ok = False
    if not arguments.loader:
        for problem in manifest_differences():
            print(f"manifest {problem}")
            ok = False
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
