#!/usr/bin/env python3
"""The two production jars must carry the same Trunkline (docs/ARCHITECTURE.md): the same
shared resources and ROM files byte for byte, and the same shared classes by name (their bytes differ, because
Fabric's jar is remapped).

Usage: compare_jars.py [FABRIC_JAR NEOFORGE_JAR]     (default: the jars in fabric/ and neoforge/build/libs)
"""
import pathlib
import sys
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[1]
# The only entries which may differ or be missing on one side: each loader's metadata and the jar manifest.
PLATFORM_ENTRIES = {"fabric.mod.json", "META-INF/neoforge.mods.toml", "META-INF/MANIFEST.MF"}
PLATFORM_CLASSES = ("dev/trunkline/fabric/", "dev/trunkline/neoforge/")
ROM = "data/computercraft/lua/rom/"
REQUIRED = (ROM + "apis/trunkline_core.lua", "trunkline.mixins.json", "assets/trunkline/lang/en_us.json")


def entries(jar):
    with zipfile.ZipFile(jar) as archive:
        return {info.filename: archive.read(info) for info in archive.infolist() if not info.is_dir()}


def differences(fabric_jar, neoforge_jar):
    """Every way the two jars disagree about shared content; empty when they agree."""
    fabric, neoforge = entries(fabric_jar), entries(neoforge_jar)
    problems = []

    def shared(jar, classes):
        return {name for name in jar if name.endswith(".class") == classes and name not in PLATFORM_ENTRIES
                and not name.startswith(PLATFORM_CLASSES)}

    for classes, kind in ((False, "resource"), (True, "class")):
        left, right = shared(fabric, classes), shared(neoforge, classes)
        problems += [f"{kind} only in the Fabric jar: {name}" for name in sorted(left - right)]
        problems += [f"{kind} only in the NeoForge jar: {name}" for name in sorted(right - left)]
        if not classes:
            problems += [f"resource differs: {name}" for name in sorted(left & right) if fabric[name] != neoforge[name]]
    if not shared(fabric, True):
        problems.append("no classes")
    if not any(name.startswith("assets/trunkline/") for name in fabric):
        problems.append("no assets")
    for name in REQUIRED:
        problems += [f"{loader} jar lacks {name}" for loader, jar in (("Fabric", fabric), ("NeoForge", neoforge))
                     if name not in jar]
    return problems


def default_jars():
    properties = dict(line.split("=", 1) for line in (ROOT / "gradle.properties").read_text().splitlines()
                      if "=" in line and not line.startswith("#"))
    version, game = properties["mod_version"].strip(), properties["minecraft_version"].strip()
    return [ROOT / loader / "build" / "libs" / f"trunkline-{loader}-{game}-{version}.jar"
            for loader in ("fabric", "neoforge")]


def main():
    if len(sys.argv) not in (1, 3):
        raise SystemExit(__doc__)
    jars = [pathlib.Path(a) for a in sys.argv[1:]] or default_jars()
    missing = [str(jar) for jar in jars if not jar.is_file()]
    if missing:
        raise SystemExit(f"missing {', '.join(missing)}; run scripts/build.sh")
    problems = differences(*jars)
    if problems:
        print("The jars do not hold the same shared content:\n  " + "\n  ".join(problems))
        return 1
    print("compare_jars: shared resources and ROM files are identical, shared classes match")
    return 0


if __name__ == "__main__":
    sys.exit(main())
