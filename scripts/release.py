#!/usr/bin/env python3
"""Builds the release of both loaders into dist/<version>/: the two production jars, one Modrinth pack and one demonstration world per loader, the sources,
the documentation, the licence and
notices, DEPENDENCIES.md, RELEASE_MANIFEST.json and SHA256SUMS. Nothing else in dist/ is touched: older releases
stay as they are.

The order, from a clean checkout:
  scripts/build.sh
  python3 scripts/release.py --skip-build
  python3 scripts/verify_release.py
THIRD_PARTY below must name the versions of gradle.properties; this is checked.

Usage: release.py [--skip-build] [--replace]
  --skip-build   use the jars already in fabric/build/libs and neoforge/build/libs
  --replace      write dist/<version>/ again if it exists

Third-party mods are never put in dist/: a pack only lists where to download them. Their sizes and hashes are
computed from the files themselves and must equal what the Modrinth API reports; a copy already on this machine
(Gradle cache or .work/downloads) is used when its sha512 is the published one. Making a demonstration world
starts a server, only under .work/release-build, on loopback, and only with TRUNKLINE_ACCEPT_EULA=true
(you accept the Minecraft EULA). The NeoForge server is installed as scripts/server-test/run.py describes.
"""
import argparse
import gzip
import hashlib
import json
import os
import pathlib
import shutil
import socket
import struct
import subprocess
import sys
import urllib.parse
import urllib.request
import zipfile
import zlib

ROOT = pathlib.Path(__file__).resolve().parents[1]
DIST = ROOT / "dist"
WORK = ROOT / ".work" / "release-build"
DOWNLOADS = ROOT / ".work" / "downloads"
sys.path[:0] = [str(ROOT / "scripts" / "server-test"), str(ROOT / "scripts")]
import compare_jars  # noqa: E402
import run  # noqa: E402  (the server handling of the dedicated server test)

AGENT = {"User-Agent": "mod-release-tool"}
VOICE_LICENCE = "All Rights Reserved"
CC_LICENCE = "MPL-2.0 and ComputerCraft Public License (mixed per file)"
# Per loader: title, Modrinth project, version id, expected version number, how the pack marks it, licence.
THIRD_PARTY = {
    "fabric": (
        ("Fabric API", "fabric-api", "xAFIszFy", "0.116.19+1.21.1", "required", "Apache-2.0"),
        ("CC: Tweaked", "cc-tweaked", "KN2WFTly", "1.122.0", "required", CC_LICENCE),
        # The screen library: needed by players, never by a Fabric server.
        ("owo-lib", "owo-lib", "JB1fLQnc", "0.12.15.4+1.21", "client", "MIT"),
        ("Simple Voice Chat", "simple-voice-chat", "qhaeuCW2", "fabric-1.21.1-2.6.28", "optional", VOICE_LICENCE),
    ),
    "neoforge": (
        ("CC: Tweaked", "cc-tweaked", "2jhB1Ii4", "1.122.0", "required", CC_LICENCE),
        # On NeoForge the server needs it too: without it, it refuses clients which have it.
        ("owo-lib", "owo-lib", "wbdHEItB", "0.12.15.6-beta.1+1.21", "required", "MIT"),
        ("Simple Voice Chat", "simple-voice-chat", "1xbK8gcD", "neoforge-1.21.1-2.6.28", "optional", VOICE_LICENCE),
    ),
}
LOADERS = run.LOADERS
STAMP = (2026, 1, 1, 0, 0, 0)
# Every line of `/trunkline demo status` in a freshly built demonstration.
DEMO_LINES = 14
# The only place the pack may send a launcher to: Modrinth's own file server, at the pinned version.
OFFICIAL = "https://cdn.modrinth.com/data/{project}/versions/{version}/"


def versions():
    return run.properties()


def release_directory(version=None):
    return DIST / (version or versions()["mod_version"])


def pin_problems():
    """The mods the packs download are the versions gradle.properties builds against."""
    pins = versions()
    names = {"fabric": {"fabric-api": "fabric_api_version", "cc-tweaked": "cc_version", "owo-lib": "owo_version",
                        "simple-voice-chat": "voicechat_mod_version"},
             "neoforge": {"cc-tweaked": "cc_version", "owo-lib": "owo_neoforge_version",
                          "simple-voice-chat": "voicechat_neoforge_mod_version"}}
    problems = []
    for loader, mods in THIRD_PARTY.items():
        for title, project, _, number, *_ in mods:
            key = names[loader][project]
            if pins[key] != number:
                problems.append(f"{loader} {title}: release.py has {number}, gradle.properties {key} is {pins[key]}")
    return problems


def jar_name(loader, version):
    return f"trunkline-{loader}-{versions()['minecraft_version']}-{version}.jar"


def pack_name(loader, version):
    return f"Trunkline-{version}-{loader}.mrpack"


def world_name(loader):
    return f"trunkline-demo-world-{loader}.zip"


def pack_dependencies(loader):
    """What the pack's index names as the game and loader."""
    pins = versions()
    if loader == "fabric":
        return {"minecraft": pins["minecraft_version"], "fabric-loader": pins["loader_version"]}
    return {"minecraft": pins["minecraft_version"], "neoforge": pins["neoforge_version"]}


def digest(path, kind):
    return hashlib.new(kind, path.read_bytes()).hexdigest()


def fetch_json(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers=AGENT), timeout=60) as answer:
        return json.load(answer)


def local_copy(url, size, sha512):
    """The file at `url`: an identical copy already here, or else a fresh download into .work/downloads."""
    name = urllib.parse.unquote(url.rsplit("/", 1)[1])
    if name != pathlib.Path(name).name or not name.endswith(".jar"):
        raise SystemExit(f"unexpected file name in {url}")
    target = DOWNLOADS / name
    cache = run.gradle_home() / "caches" / "modules-2" / "files-2.1"
    for found in [target, *cache.rglob("*.jar")]:
        if found.is_file() and found.stat().st_size == size and digest(found, "sha512") == sha512:
            return found, "local copy"
    if not url.startswith("https://cdn.modrinth.com/"):
        raise SystemExit(f"refusing to download from {url}")
    DOWNLOADS.mkdir(parents=True, exist_ok=True)
    print(f"downloading {name} ({size} bytes) from {url}", flush=True)
    with urllib.request.urlopen(urllib.request.Request(url, headers=AGENT), timeout=300) as answer:
        data = answer.read()
    if len(data) != size or hashlib.sha512(data).hexdigest() != sha512:
        raise SystemExit(f"{name}: the download does not have the published size and sha512")
    target.write_bytes(data)
    return target, "downloaded"


def third_party(loader):
    entries = []
    for title, project, version_id, number, side, licence in THIRD_PARTY[loader]:
        published = fetch_json(f"https://api.modrinth.com/v2/version/{version_id}")
        if (published["version_number"] != number or loader not in published["loaders"]
                or versions()["minecraft_version"] not in published["game_versions"]):
            raise SystemExit(f"{title}: Modrinth version {version_id} is not {number} for this game and loader")
        file = next((f for f in published["files"] if f["primary"]), published["files"][0])
        if not file["url"].startswith(OFFICIAL.format(project=published["project_id"], version=version_id)):
            raise SystemExit(f"{title}: {file['url']} is not Modrinth's own download of this version")
        path, origin = local_copy(file["url"], file["size"], file["hashes"]["sha512"])
        hashes = {kind: digest(path, kind) for kind in ("sha1", "sha512")}
        if hashes != {kind: file["hashes"][kind] for kind in hashes} or path.stat().st_size != file["size"]:
            raise SystemExit(f"{title}: the file does not match the Modrinth API")
        print(f"{title} {number}: {file['filename']}, {file['size']} bytes, sha1 and sha512 match ({origin})")
        entries.append({"title": title, "project": project, "version": number, "licence": licence, "path": path,
                        "side": side, "clientOnly": side == "client",
                        "entry": {"path": f"mods/{file['filename']}", "hashes": hashes,
                                  "env": environment(side),
                                  "downloads": [file["url"]], "fileSize": file["size"]}})
    return entries


def add(archive, name, data):
    info = zipfile.ZipInfo(name, STAMP)
    info.compress_type = zipfile.ZIP_DEFLATED
    info.external_attr = 0o100644 << 16
    archive.writestr(info, data)


def environment(side):
    """The pack's env of a mod; "client" means a dedicated server must not install it."""
    return {"client": "required", "server": "unsupported"} if side == "client" else {"client": side, "server": side}


def foreign_content(jar):
    """Entries of our jar which are not Trunkline's own: nested libraries or classes of somebody else."""
    with zipfile.ZipFile(jar) as archive:
        return [name for name in archive.namelist()
                if name.endswith(".jar") or name.endswith(".class") and not name.startswith("dev/trunkline/")]


def pack(jar, mods, loader, directory):
    version = versions()["mod_version"]
    index = {
        "formatVersion": 1, "game": "minecraft", "versionId": version,
        "name": "Trunkline (NeoForge)" if loader == "neoforge" else "Trunkline",
        "summary": "A CC: Tweaked add-on which adds the internet to Minecraft: domains, websites, https, providers and phones, run by players. Inside the game world only.",
        "files": [mod["entry"] for mod in mods],
        "dependencies": pack_dependencies(loader),
    }
    with zipfile.ZipFile(directory / pack_name(loader, version), "w") as archive:
        add(archive, "modrinth.index.json", json.dumps(index, indent=2) + "\n")
        add(archive, f"overrides/mods/{jar.name}", jar.read_bytes())


# The source of what is in the jar, as written.
SOURCES = ("common/src/main", "common/src/client", "fabric/src/main", "fabric/src/client", "neoforge/src/main",
           "neoforge/src/client", "core/src/main", "luabridge/src/main")


def sources_name(version):
    return f"trunkline-{version}-sources.jar"


def sources_jar(directory):
    with zipfile.ZipFile(directory / sources_name(versions()["mod_version"]), "w") as archive:
        add(archive, "LICENSE", (ROOT / "LICENSE").read_bytes())
        for name in git("ls-files", "--", *SOURCES).splitlines():
            add(archive, name, (ROOT / name).read_bytes())


# ---------------------------------------------------------------------------- a production server

def free_port():
    while True:
        with socket.socket() as probe:
            port = 26001 + int.from_bytes(os.urandom(2), "big") % 30000
            try:
                probe.bind(("127.0.0.1", port))
                return port
            except OSError:
                continue


def use_directory(directory):
    """Points the server test's helpers at another directory and at random loopback ports."""
    run.SERVER = directory / "server"
    run.REPORTS = directory / "reports"
    run.GAME_PORT, run.RCON_PORT = free_port(), free_port()
    run.REPORTS.mkdir(parents=True, exist_ok=True)
    (run.REPORTS / "driver.log").write_text("")


def install_server(mods):
    """A new server of run.LOADER with exactly these mods; the game and loader as run.install provides them."""
    password = run.install(mods[0], mods[1:])
    # run.install adds the Gradle cache's copies of the loader's dependencies: keep only what was asked for.
    wanted = {mod.name for mod in mods}
    for found in (run.SERVER / "mods").iterdir():
        if found.name not in wanted:
            found.unlink()
    config = run.SERVER / "config" / "voicechat"
    config.mkdir(parents=True)
    (config / "voicechat-server.properties").write_text(f"bind_address=127.0.0.1\nport={free_port()}\n")
    path = run.SERVER / "server.properties"
    path.write_text(path.read_text() + "gamemode=creative\n")
    return password


# ---------------------------------------------------------------------------- level.dat

# A minimal NBT reader and writer: a tag is (type, value); compounds are dicts, lists are (type, [values]).
FIXED = {1: ">b", 2: ">h", 3: ">i", 4: ">q", 5: ">f", 6: ">d"}
ARRAYS = {7: ">b", 11: ">i", 12: ">q"}


def nbt_read(data, offset, kind):
    def number(form, at):
        return struct.unpack_from(form, data, at)[0], at + struct.calcsize(form)

    if kind in FIXED:
        return number(FIXED[kind], offset)
    if kind == 8:
        length, offset = number(">H", offset)
        return data[offset:offset + length], offset + length
    if kind in ARRAYS:
        length, offset = number(">i", offset)
        values = []
        for _ in range(length):
            value, offset = number(ARRAYS[kind], offset)
            values.append(value)
        return values, offset
    if kind == 9:
        inner, offset = number(">b", offset)
        length, offset = number(">i", offset)
        values = []
        for _ in range(length):
            value, offset = nbt_read(data, offset, inner)
            values.append(value)
        return (inner, values), offset
    if kind == 10:
        out = {}
        while True:
            inner, offset = number(">b", offset)
            if inner == 0:
                return out, offset
            name, offset = nbt_read(data, offset, 8)
            value, offset = nbt_read(data, offset, inner)
            out[name] = (inner, value)
    raise ValueError(f"unknown NBT tag {kind}")


def nbt_write(kind, value):
    if kind in FIXED:
        return struct.pack(FIXED[kind], value)
    if kind == 8:
        return struct.pack(">H", len(value)) + value
    if kind in ARRAYS:
        return struct.pack(">i", len(value)) + b"".join(struct.pack(ARRAYS[kind], v) for v in value)
    if kind == 9:
        inner, values = value
        return struct.pack(">bi", inner, len(values)) + b"".join(nbt_write(inner, v) for v in values)
    return b"".join(struct.pack(">b", t) + nbt_write(8, name) + nbt_write(t, v)
                    for name, (t, v) in value.items()) + b"\0"


def read_level(data):
    raw = gzip.decompress(data)
    name, offset = nbt_read(raw, 1, 8)
    root, end = nbt_read(raw, offset, raw[0])
    if end != len(raw):
        raise SystemExit("level.dat was not read to its end")
    return name, root


def cheats_on(path, title):
    name, root = read_level(path.read_bytes())
    level = root[b"Data"][1]
    if b"Player" in level:
        raise SystemExit("level.dat holds player data")
    level[b"allowCommands"] = (1, 1)
    level[b"LevelName"] = (8, title.encode())
    raw = b"\x0a" + nbt_write(8, name) + nbt_write(10, root)
    path.write_bytes(gzip.compress(raw, mtime=0))


# ---------------------------------------------------------------------------- the demonstration world

def demo_ready(server):
    """Waits until every line of /trunkline demo status is OK and returns the answer."""
    def ready():
        answer = server.rcon.command("trunkline demo status")
        return answer if answer.count("OK ") >= DEMO_LINES and "FAIL " not in answer else None

    return run.wait(ready, 240, "the demonstration computers", server.process)


def demo_world(mods, loader, directory):
    """Built by a server of this loader: worlds are not promised to move between loaders."""
    layout = json.loads((ROOT / "demo" / "world.json").read_text())
    x, y, z = layout["origin"]
    area = f"{x - 2} {z - 1} {x + 24} {z + 26}"
    run.set_loader(loader)
    use_directory(WORK / loader)
    # /trunkline demo comes from the test-only helper mod; the packed world holds none of it.
    if not run.helper_jar().exists():
        raise SystemExit(f"{run.helper_jar()} is missing; run scripts/build.sh")
    password = install_server([*mods, run.helper_jar()])
    server = None
    try:
        server = run.Server(password, 1)
        command = server.rcon.command
        command(f"forceload add {area}")
        run.wait(lambda: "not loaded" not in command(f"setblock {x + 6} {y + 6} {z + 6} minecraft:air"), 60,
                 "chunks", server.process)
        built = command(f"trunkline demo build {x} {y} {z}")
        demo_ready(server)
        for rule in ("doDaylightCycle false", "doWeatherCycle false", "spawnRadius 0"):
            command(f"gamerule {rule}")
        command("time set noon")
        command("setworldspawn {} {} {} {}".format(*layout["spawn"], layout["spawnAngle"]))
        command(f"forceload remove {area}")
        if "No force loaded chunks" not in command("forceload query"):
            raise SystemExit(f"a chunk is still force loaded after building: {built}")
        command("save-all flush")
        server.stop()
        run.no_errors(1)
    finally:
        if server is not None:
            server.cleanup()
        if (run.SERVER / run.MARKER).exists():
            run.write_properties("")

    world = run.SERVER / "world"
    cheats_on(world / "level.dat", layout["name"])
    skip = ("playerdata", "stats", "advancements")
    with zipfile.ZipFile(directory / world_name(loader), "w") as archive:
        for path in sorted(world.rglob("*")):
            relative = path.relative_to(world)
            if (not path.is_file() or relative.parts[0] in skip or path.name == "session.lock"
                    or path.name.endswith("_old")):
                continue
            add(archive, f"{layout['name']}/{relative.as_posix()}", path.read_bytes())


# ---------------------------------------------------------------------------- privacy

def unpacked(name, data):
    """The bytes of a file and of whatever is compressed inside it."""
    yield data
    if data[:2] == b"\x1f\x8b":
        yield gzip.decompress(data)
    elif name.endswith((".zip", ".jar", ".mrpack")):
        import io
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            for entry in archive.namelist():
                yield entry.encode()
                yield from unpacked(entry, archive.read(entry))
    elif name.endswith(".mca"):
        for index in range(min(1024, len(data) // 4)):
            start = int.from_bytes(data[index * 4:index * 4 + 3], "big") * 4096
            if start:
                length = int.from_bytes(data[start:start + 4], "big")
                compression, chunk = data[start + 4], data[start + 5:start + 4 + length]
                if compression not in (1, 2, 3):
                    raise SystemExit(f"{name}: chunk compression {compression} cannot be inspected")
                yield chunk if compression == 3 else zlib.decompress(chunk, 47)


def privacy_check(directory):
    home = pathlib.Path.home()
    needles = {str(ROOT).encode(), str(home).encode()}
    if len(home.name) > 3:
        needles.add(home.name.encode())
    for path in sorted(directory.rglob("*")):
        if path.is_file():
            for blob in unpacked(path.name, path.read_bytes()):
                if any(needle in blob for needle in needles):
                    raise SystemExit(f"{path.relative_to(directory)} contains a local path or user name")


# ---------------------------------------------------------------------------- the release

def side_text(side):
    return {"required": "client and server", "client": "client only", "optional": "optional, client and server"}[side]


def notices(mods, directory):
    """`mods` is loader to the entries of third_party()."""
    lines = ["", "## Downloaded by the modpacks",
             "None of these files is in this folder or inside a pack: a pack only tells the launcher where "
             "to download them from.", "",
             "| Loader | Mod | Version | Licence | Source |", "|---|---|---|---|---|"]
    lines += [f"| {loader} | {m['title']} | {m['version']} | {m['licence']} | "
              f"https://modrinth.com/mod/{m['project']} |" for loader, entries in mods.items() for m in entries]
    lines += ["", "Trunkline is not affiliated with Mojang or Microsoft."]
    own = (ROOT / "THIRD_PARTY_NOTICES.md").read_text()
    (directory / "THIRD_PARTY_NOTICES.md").write_text(own + "\n".join(lines) + "\n")


def dependency_list(mods, directory):
    pins = versions()
    lines = ["# Dependencies", "", f"Trunkline {pins['mod_version']} (alpha), Minecraft "
             f"{pins['minecraft_version']}, Java 21. Install the jar of your loader, on the server and on every "
             "client. NeoForge is the newer build, and its owo-lib is a beta."]
    for loader, entries in mods.items():
        game = pack_dependencies(loader)
        title = "Fabric" if loader == "fabric" else "NeoForge"
        key = "fabric-loader" if loader == "fabric" else "neoforge"
        lines += ["", f"## {title}", "",
                  f"`{jar_name(loader, pins['mod_version'])}`, pack `{pack_name(loader, pins['mod_version'])}`, "
                  f"tested with {key} {game[key]}.", "",
                  "| Mod | Tested version | Where |", "|---|---|---|"]
        lines += [f"| {m['title']} | {m['version']} | {side_text(m['side'])} |" for m in entries]
    lines += ["", "Simple Voice Chat is only needed for call audio. A client and a server on different loaders "
              "are not supported, and neither is moving a world from one loader to the other."]
    (directory / "DEPENDENCIES.md").write_text("\n".join(lines) + "\n")


def documentation(directory):
    for name in ("LICENSE", "README.md", "CHANGELOG.md"):
        if (ROOT / name).is_file():
            shutil.copy(ROOT / name, directory / name)
    shutil.copytree(ROOT / "docs", directory / "docs", ignore=shutil.ignore_patterns(".DS_Store"))
    shutil.copy(ROOT / "demo" / "README.md", directory / "DEMO_WORLD.md")


def git(*arguments):
    return subprocess.check_output(["git", "-C", str(ROOT), *arguments], text=True).strip()


def files(directory):
    return sorted(p for p in directory.rglob("*") if p.is_file())


def manifest(mods, directory):
    pins = versions()
    version = pins["mod_version"]
    data = {
        "name": "Trunkline", "version": version,
        "gitCommit": git("rev-parse", "HEAD"),
        "uncommittedSources": bool(git("status", "--porcelain", "--", ".", ":!dist")),
        "minecraft": pins["minecraft_version"],
        "loaders": {loader: {
            "dependencies": pack_dependencies(loader),
            "jar": jar_name(loader, version), "pack": pack_name(loader, version), "demoWorld": world_name(loader),
            "thirdParty": [{"name": m["title"], "version": m["version"], "side": m["side"],
                            "file": m["entry"]["path"], "bytes": m["entry"]["fileSize"],
                            "sha512": m["entry"]["hashes"]["sha512"]} for m in entries],
        } for loader, entries in mods.items()},
        "files": {p.relative_to(directory).as_posix(): p.stat().st_size for p in files(directory)},
    }
    (directory / "RELEASE_MANIFEST.json").write_text(json.dumps(data, indent=2) + "\n")
    (directory / "SHA256SUMS").write_text("".join(
        f"{digest(p, 'sha256')}  {p.relative_to(directory).as_posix()}\n"
        for p in files(directory) if p.name != "SHA256SUMS"))


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--skip-build", action="store_true", help="use what is already in build/")
    parser.add_argument("--replace", action="store_true", help="write dist/<version>/ again")
    arguments = parser.parse_args()
    if pin_problems():
        raise SystemExit("third-party versions differ:\n  " + "\n  ".join(pin_problems()))
    version = versions()["mod_version"]
    target = release_directory(version)
    if target.exists() and not arguments.replace:
        raise SystemExit(f"{target.relative_to(ROOT)} exists; keep it, or say --replace")
    if not arguments.skip_build:
        subprocess.run([str(ROOT / "gradlew"), "clean", "assemble", "verifyJar", "verifyAssets"],
                       cwd=ROOT, check=True)
    built = {loader: ROOT / loader / "build" / "libs" / jar_name(loader, version) for loader in LOADERS}
    missing = [str(jar.relative_to(ROOT)) for jar in built.values() if not jar.is_file()]
    if missing:
        raise SystemExit(f"missing {', '.join(missing)}")
    differences = compare_jars.differences(built["fabric"], built["neoforge"])
    if differences:
        raise SystemExit("the two jars differ in shared content:\n  " + "\n  ".join(differences))
    mods = {loader: third_party(loader) for loader in LOADERS}
    # Assembled beside the target and moved there at the end: a failure leaves dist/ as it was.
    stage = WORK / "stage"
    shutil.rmtree(stage, ignore_errors=True)
    stage.mkdir(parents=True)
    for loader in LOADERS:
        jar = pathlib.Path(shutil.copy(built[loader], stage / built[loader].name))
        if foreign_content(jar):
            raise SystemExit(f"{jar.name} bundles third-party content: {foreign_content(jar)[:5]}")
        pack(jar, mods[loader], loader, stage)
        demo_world([jar, *(m["path"] for m in mods[loader] if not m["clientOnly"])], loader, stage)
    sources_jar(stage)
    documentation(stage)
    notices(mods, stage)
    dependency_list(mods, stage)
    privacy_check(stage)
    manifest(mods, stage)
    if target.exists():
        shutil.rmtree(target)
    DIST.mkdir(exist_ok=True)
    shutil.move(stage, target)
    for path in files(target):
        print(f"{path.stat().st_size:>10}  {path.relative_to(ROOT).as_posix()}")


if __name__ == "__main__":
    main()
