#!/usr/bin/env python3
"""Freezes the baseline: an earlier build, per loader, under .work/baseline/<loader>/ with its
production jar, its test helper jar, BASELINE.json and SHA256SUMS. Do this before anything is compared.

Usage: baseline.py --ref COMMIT [--release dist/<version>]
  --ref       the commit of the first dual-loader release; its helper and harness are built from it
  --release   take the production jars from this release folder instead of building them (checked against its
              SHA256SUMS), so that the comparison uses the very files which were handed out
The source is checked out as a git worktree in .work/baseline/src and kept for the client runs, which need its
client harness; `baseline.py --remove-source` removes it.
"""
import argparse
import json
import os
import pathlib
import shutil
import subprocess
import sys

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / "scripts" / "lib"))
import loader as lib  # noqa: E402

SOURCE = lib.BASELINE / "src"
# The client harness file which measures frame times; the baseline does not have it, so it is copied in.
FRAME_MIXIN = HERE / "client" / "FrameTimeMixin.java"


def git(*arguments, cwd=ROOT):
    return subprocess.check_output(["git", "-C", str(cwd), *arguments], text=True).strip()


def add_frame_mixin(source):
    """Puts the frame-time mixin into a source tree's client harness. Done for the baseline checkout only."""
    harness = source / "common" / "src" / "clientshots"
    target = harness / "java" / "dev" / "trunkline" / "shots" / "mixin" / FRAME_MIXIN.name
    if target.exists():
        return
    shutil.copy(FRAME_MIXIN, target)
    config = harness / "resources" / "trunkline_shots.mixins.json"
    data = json.loads(config.read_text())
    data.setdefault("client", []).append(FRAME_MIXIN.stem)
    config.write_text(json.dumps(data, indent=2) + "\n")


def checkout(ref):
    commit = git("rev-parse", f"{ref}^{{commit}}")
    if SOURCE.exists():
        if git("rev-parse", "HEAD", cwd=SOURCE) != commit:
            raise SystemExit(f"{SOURCE} holds another commit; remove it with --remove-source")
    else:
        lib.BASELINE.mkdir(parents=True, exist_ok=True)
        git("worktree", "add", "--detach", str(SOURCE), commit)
    return commit


def build(release):
    tasks = [":fabric:serverTestJar", ":neoforge:serverTestJar"]
    if release is None:
        tasks = [":fabric:assemble", ":neoforge:assemble", *tasks]
    subprocess.run([str(SOURCE / "gradlew"), "-p", str(SOURCE), *tasks], cwd=SOURCE, check=True)


def released_jar(release, loader):
    """The jar of that loader in a release folder, checked against the folder's SHA256SUMS."""
    listed = dict(reversed(line.split("  ", 1)) for line in (release / "SHA256SUMS").read_text().splitlines())
    found = [name for name in listed if name.startswith(f"trunkline-{loader}-") and name.endswith(".jar")
             and "examples" not in name]
    if len(found) != 1 or lib.sha256(release / found[0]) != listed[found[0]]:
        raise SystemExit(f"{release} has no {loader} jar which matches its SHA256SUMS")
    return release / found[0]


def freeze(loader, release, commit):
    if release:
        jar = released_jar(release, loader)
    else:
        found = [p for p in (SOURCE / loader / "build" / "libs").glob(f"trunkline-{loader}-*.jar")]
        if len(found) != 1:
            raise SystemExit(f"expected one {loader} jar in the baseline build, found {found}")
        jar = found[0]
    helper = SOURCE / loader / "build" / "servertest" / "trunkline-servertest.jar"
    target = lib.BASELINE / loader
    target.mkdir(parents=True, exist_ok=True)
    shutil.copy(jar, target / jar.name)
    shutil.copy(helper, target / helper.name)
    info = {"commit": commit, "jar": jar.name, "jarSha256": lib.sha256(target / jar.name),
            "helper": helper.name, "helperSha256": lib.sha256(target / helper.name),
            "from": "release folder" if release else "built from the commit"}
    (target / "BASELINE.json").write_text(json.dumps(info, indent=2) + "\n")
    (target / "SHA256SUMS").write_text(f"{info['jarSha256']}  {jar.name}\n{info['helperSha256']}  {helper.name}\n")
    print(f"{loader}: {jar.name} sha256={info['jarSha256']} from {commit[:12]}")


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--ref")
    parser.add_argument("--release", type=pathlib.Path)
    parser.add_argument("--remove-source", action="store_true")
    arguments = parser.parse_args()
    if arguments.remove_source:
        if SOURCE.exists():
            git("worktree", "remove", "--force", str(SOURCE))  # our own checkout: only build output is in it
        return
    if not arguments.ref:
        parser.error("--ref is needed")
    if any((lib.BASELINE / loader / "BASELINE.json").exists() for loader in lib.run.LOADERS):
        raise SystemExit("a baseline is already frozen; remove .work/baseline/<loader> yourself to replace it")
    lib.require_free()
    os.environ.setdefault("JAVA_HOME", str(pathlib.Path(lib.run.java_binary()).parents[1]))
    release = arguments.release.resolve() if arguments.release else None
    commit = checkout(arguments.ref)
    build(release)
    for loader in lib.run.LOADERS:
        freeze(loader, release, commit)


if __name__ == "__main__":
    main()
