#!/usr/bin/env python3
"""Checks a release in dist/<version>/ as somebody who only has that folder would use it. Reads it only.

SHA256SUMS; that no third-party code is bundled; that nothing of examples/ lies in a jar; a
plain server starts clean; that both jars hold the same shared content; then for each
loader: the pack's index, that it lists the official Modrinth files with their published hashes and sides
(owo-lib for clients only on Fabric, for both sides on NeoForge); a new production server under
.work/release-check with the pack's jar and downloads; the loaded mod versions from its log; the dedicated
server slice of scripts/server-test (a network, a domain, a rack, a restart and what persisted);
and a start of the demonstration world.

Usage: verify_release.py [--dir dist/<version>] [--loader fabric|neoforge]
The mods under test come only from that folder and the pack's URLs (a local file with the published sha512
counts as that download; the URL is still asked for its size). Minecraft and the loader, which the pack names
as dependencies, come checked as scripts/server-test/run.py installs them. The demonstration world is started
with the test-only helper mod (<loader>/build/servertest/trunkline-servertest.jar; scripts/build.sh makes it).
"""
import argparse
import io
import json
import pathlib
import shutil
import sys
import traceback
import urllib.request
import zipfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import release  # noqa: E402

run = release.run
ROOT = release.ROOT
WORK = ROOT / ".work" / "release-check"
# The folder under test; main() sets it.
DIST = release.release_directory()


def checksums():
    listed = {}
    for line in (DIST / "SHA256SUMS").read_text().splitlines():
        value, name = line.split("  ", 1)
        listed[name] = value
    present = {p.relative_to(DIST).as_posix() for p in release.files(DIST)} - {"SHA256SUMS"}
    run.check("SHA256SUMS lists exactly the files of the release", set(listed) == present, set(listed) ^ present)
    wrong = [name for name, value in listed.items() if release.digest(DIST / name, "sha256") != value]
    run.check("every checksum matches", not wrong, wrong or f"{len(listed)} files")
    manifest = json.loads((DIST / "RELEASE_MANIFEST.json").read_text())
    sizes = [name for name, size in manifest["files"].items() if (DIST / name).stat().st_size != size]
    run.check("the manifest's sizes match", not sizes, sizes)
    return manifest


def licences(version):
    """Nothing of anybody else's is shipped: no third-party classes in our jars, no other jar in the folder."""
    jars = sorted(DIST.glob("*.jar"))
    wanted = sorted(release.jar_name(loader, version) for loader in release.LOADERS)
    sources = release.sources_name(version)
    run.check("the release holds no mod but ours, one per loader and the sources",
              [j.name for j in jars] == sorted([*wanted, sources]),
              [j.name for j in DIST.glob("*.jar")])
    with zipfile.ZipFile(DIST / sources) as opened:
        names = opened.namelist()
    run.check("the sources jar holds Trunkline's Java sources and no classes or jars",
              any(n.endswith("dev/trunkline/mod/TrunklineMod.java") for n in names)
              and not any(n.endswith((".class", ".jar")) for n in names), len(names))
    jars = [j for j in jars if j.name != sources]
    for jar in jars:
        foreign = release.foreign_content(jar)
        run.check(f"{jar.name} bundles no third-party classes or libraries", not foreign, foreign[:5])
    for jar in jars:
        with zipfile.ZipFile(jar) as archive:
            bundled = [n for n in archive.namelist() if n.endswith(BUSINESS_PROGRAMS) or any(p in n for p in EXAMPLE_PATHS)]
        run.check(f"{jar.name} holds nothing of the examples", not bundled, bundled[:5])
    differences = release.compare_jars.differences(DIST / wanted[0], DIST / wanted[1])
    run.check("both jars hold the same shared resources, ROM and classes", not differences, differences[:5])
    for archive in sorted(DIST.glob("*.zip")):
        with zipfile.ZipFile(archive) as opened:
            inside = [n for n in opened.namelist() if n.endswith(".jar")]
        run.check(f"{archive.name} holds no jar", not inside, inside)
    notices = (DIST / "THIRD_PARTY_NOTICES.md").read_text()
    missing = [title for mods in release.THIRD_PARTY.values() for title, *_ in mods if title not in notices]
    run.check("the notices name every mod the packs download", not missing, missing)


def official(loader, entries):
    """The pack's downloads are the pinned versions, as Modrinth itself publishes them."""
    pinned = release.THIRD_PARTY[loader]
    run.check(f"the {loader} pack lists exactly the pinned mods", len(entries) == len(pinned),
              [e["path"] for e in entries])
    by_url = {url: entry for entry in entries for url in entry["downloads"]}
    for title, project, version_id, number, side, _ in pinned:
        published = release.fetch_json(f"https://api.modrinth.com/v2/version/{version_id}")
        file = next((f for f in published["files"] if f["primary"]), published["files"][0])
        entry = by_url.get(file["url"])
        run.check(f"{title} {number}: downloaded from its official Modrinth file",
                  published["version_number"] == number and loader in published["loaders"] and entry is not None
                  and entry["downloads"] == [file["url"]]
                  and file["url"].startswith(release.OFFICIAL.format(
                      project=published["project_id"], version=version_id)), file["url"])
        run.check(f"{title}: the pack's size and hashes are the published ones",
                  entry is not None and entry["fileSize"] == file["size"]
                  and entry["hashes"] == {kind: file["hashes"][kind] for kind in ("sha1", "sha512")})
        run.check(f"{title}: marked {side}", entry is not None and entry["env"] == release.environment(side),
                  entry and entry["env"])


def pack(loader, version):
    """The mods of the pack, as a launcher would install them for a server."""
    mods_directory = WORK / loader / "pack-mods"
    shutil.rmtree(mods_directory, ignore_errors=True)
    mods_directory.mkdir(parents=True)
    jar = release.jar_name(loader, version)
    with zipfile.ZipFile(DIST / release.pack_name(loader, version)) as archive:
        index = json.loads(archive.read("modrinth.index.json"))
        names = archive.namelist()
        run.check("the pack holds the index and our jar only",
                  sorted(names) == ["modrinth.index.json", f"overrides/mods/{jar}"], names)
        run.check("the pack's jar is the released jar",
                  archive.read(f"overrides/mods/{jar}") == (DIST / jar).read_bytes())
        (mods_directory / jar).write_bytes(archive.read(f"overrides/mods/{jar}"))
    run.check("index header", (index["formatVersion"], index["game"]) == (1, "minecraft"))
    run.check("index dependencies", index["dependencies"] == release.pack_dependencies(loader),
              index["dependencies"])
    official(loader, index["files"])
    mods = [mods_directory / jar]
    for entry in index["files"]:
        path = pathlib.PurePosixPath(entry["path"])
        if path.parent.as_posix() != "mods" or ".." in path.parts:
            raise AssertionError(f"unexpected path in the pack: {path}")
        url, = entry["downloads"]
        request = urllib.request.Request(url, headers=release.AGENT, method="HEAD")
        with urllib.request.urlopen(request, timeout=60) as answer:
            length = int(answer.headers["Content-Length"])
        source, origin = release.local_copy(url, entry["fileSize"], entry["hashes"]["sha512"])
        run.check(f"{path.name}: the URL answers and size, sha1 and sha512 are right",
                  length == entry["fileSize"] == source.stat().st_size
                  and all(release.digest(source, kind) == value for kind, value in entry["hashes"].items()),
                  f"{length} bytes, {origin}")
        if entry["env"]["server"] != "unsupported":
            mods.append(pathlib.Path(shutil.copy(source, mods_directory / path.name)))
    return mods


def loaded(server, version):
    pins = release.versions()
    voice = pins["voicechat_mod_version" if run.LOADER == "fabric" else "voicechat_neoforge_mod_version"]
    wanted = {"minecraft": pins["minecraft_version"], "trunkline": version, "computercraft": pins["cc_version"],
              # The mod calls itself by the game and its own version, without the loader in front.
              "voicechat": voice.split("-", 1)[1]}
    if run.LOADER == "fabric":
        wanted.update({"fabricloader": pins["loader_version"], "fabric-api": pins["fabric_api_version"]})
    else:
        wanted.update({"neoforge": pins["neoforge_version"], "owo": pins["owo_neoforge_version"]})
    found = run.loaded_mods(server)
    for mod, number in wanted.items():
        run.check(f"loaded {mod} {number}", found.get(mod) == number, found.get(mod))


# Where a business program or anything else of examples/ would lie: the jar holds none of it.
BUSINESS_PROGRAMS = ("programs/bank.lua", "programs/shop.lua", "programs/isp.lua", "programs/searchd.lua",
                     "programs/maild.lua", "programs/ircd.lua", "programs/printd.lua", "programs/pbxd.lua",
                     "programs/membersd.lua", "programs/hostd.lua", "programs/desk.lua")
EXAMPLE_PATHS = ("lua/rom/trunkline/shelf/", "lua/rom/trunkline/templates/payment/", "lua/rom/modules/main/biz/",
                 "trunkline/desk/bank.lua", "trunkline/desk/shop.lua", "trunkline/desk/isp.lua",
                 "trunkline/desk/billing.lua", "trunkline/desk/plans.lua")


def base_only(mods, version):
    """A clean install: it starts and loads."""
    password = release.install_server(mods)
    server = None
    try:
        server = run.Server(password, 5)
        loaded(server, version)
        server.rcon.command("trunkline status")
        server.stop()
        run.no_errors(5)
    finally:
        if server is not None:
            server.cleanup()


def scenario_on_fresh_server(mods, version):
    """A network, a domain, a rack and a restart, with exactly the pack's mods."""
    password = release.install_server(mods)
    # The slice says whether voice chat loaded; the pack's optional voice chat is on this server.
    run.VOICE = any("voicechat" in mod.name for mod in mods)
    try:
        run.slice_runs(password, lambda server: loaded(server, version))
    finally:
        run.VOICE = False


def demonstration_world(mods, version):
    password = release.install_server([*mods, run.helper_jar()])
    name = json.loads((ROOT / "demo" / "world.json").read_text())["name"]
    with zipfile.ZipFile(io.BytesIO((DIST / release.world_name(run.LOADER)).read_bytes())) as archive:
        names = archive.namelist()
        tops = {pathlib.PurePosixPath(n).parts[0] for n in names}
        run.check("the world zip is one folder without player data or a session lock",
                  tops == {name} and not any(
                      "playerdata/" in n or "/stats/" in n or n.endswith("session.lock") for n in names), tops)
        archive.extractall(run.SERVER / "unpacked")
    (run.SERVER / "unpacked" / name).rename(run.SERVER / "world")
    _, level = release.read_level((run.SERVER / "world" / "level.dat").read_bytes())
    data = level[b"Data"][1]
    run.check("cheats are on and there is no player", data[b"allowCommands"][1] == 1 and b"Player" not in data)
    server = None
    try:
        server = run.Server(password, 3)
        loaded(server, version)
        forced = server.rcon.command("forceload query")
        run.check("no chunk is force loaded in the world", "No force loaded chunks" in forced, forced)
        answer = release.demo_ready(server)
        run.check("the demonstration world's computers start by themselves and are all ready", True, answer)
        server.stop()
        run.no_errors(3)
    finally:
        if server is not None:
            server.cleanup()


def check_loader(loader, version):
    run.set_loader(loader)
    release.use_directory(WORK / loader)
    run.log(f"--- {loader}")
    try:
        mods = pack(loader, version)
        base_only(mods, version)
        scenario_on_fresh_server(mods, version)
        demonstration_world(mods, version)
        return True
    except Exception:
        # The other loader is still checked.
        run.log(traceback.format_exc())
        return False
    finally:
        if (run.SERVER / run.MARKER).exists():
            run.write_properties("")


def main():
    global DIST
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--dir", type=pathlib.Path, help="the release folder (default: dist/<mod_version>)")
    parser.add_argument("--loader", choices=release.LOADERS)
    arguments = parser.parse_args()
    DIST = (arguments.dir or release.release_directory()).resolve()
    if not (DIST / "SHA256SUMS").is_file():
        raise SystemExit(f"{DIST} holds no release; run scripts/release.py")
    release.use_directory(WORK / "files")
    passed = False
    try:
        manifest = checksums()
        version = manifest["version"]
        release.privacy_check(DIST)
        run.check("no local path or user name in the release", True)
        licences(version)
        results = [check_loader(loader, version)
                   for loader in ([arguments.loader] if arguments.loader else release.LOADERS)]
        passed = all(results)
    finally:
        WORK.mkdir(parents=True, exist_ok=True)
        (WORK / "results.json").write_text(run.sanitise(json.dumps(
            {"passed": passed, "checks": run.checks}, indent=2)) + "\n")
        run.log(f"{sum(c['ok'] for c in run.checks)} checks passed, {sum(not c['ok'] for c in run.checks)} failed; "
                f"{'PASSED' if passed else 'FAILED'}")
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
