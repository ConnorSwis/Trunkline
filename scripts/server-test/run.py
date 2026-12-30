#!/usr/bin/env python3
"""The dedicated server test: the vertical slice, then the 18-step scenario (scenario.py), each on a world of
its own which is run, stopped and run again. On Fabric and on NeoForge.

Builds a throwaway production server in .work/server-test/<loader> and installs the release-form Trunkline jar
with what its players' server needs (Fabric: Fabric API and CC: Tweaked; NeoForge: CC: Tweaked and owo-lib),
all taken from the Gradle cache. It builds two routed networks by command through RCON, then stops the server,
starts it again and checks what survived.

The Fabric server is put together from the Gradle cache alone (nothing is downloaded). The NeoForge server is
made once by NeoForge's official installer, whose sha256 is pinned here, in .work/neoforge-server/; the
installer is downloaded from maven.neoforged.net and itself downloads Minecraft and libraries.

Usage: run.py [--loader fabric|neoforge] [--jar PATH] [--only slice|scenario|commerce|devices|journeys]
              [--voice] [--keep]
Both loaders unless --loader is given; --jar needs --loader. Build first: scripts/build.sh
Without --voice the server has no Simple Voice Chat; with it the voice mod is installed, bound to loopback.
Logs and results are written to reports/server-test/<loader>/ (<loader>-voice/ with --voice). The Minecraft EULA is accepted only inside the
server directory under .work/, and only if TRUNKLINE_ACCEPT_EULA=true says that you accept it.
"""
import argparse
import hashlib
import json
import os
import pathlib
import re
import secrets
import shutil
import signal
import socket
import struct
import subprocess
import sys
import time
import traceback
import urllib.request
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[2]
HERE = pathlib.Path(__file__).resolve().parent
LOADERS = ("fabric", "neoforge")
# Which loader the functions below serve; change it with set_loader().
LOADER = "fabric"
# Whether the server gets Simple Voice Chat, the optional dependency (--voice).
VOICE = False
SERVER = ROOT / ".work" / "server-test" / LOADER
REPORTS = ROOT / "reports" / "server-test" / LOADER
NEOFORGE = ROOT / ".work" / "neoforge-server"
NEOFORGE_MAVEN = "https://maven.neoforged.net/releases/net/neoforged/neoforge"
# sha256 of the official installer, as published beside it on maven.neoforged.net (read 2026-12-26).
NEOFORGE_INSTALLERS = {"21.1.268": "6e9da1f350ab34b303ebdec2d446389bd176632d84b61f7ba52eb5a80086c8ff"}
MARKER = ".trunkline-test-server"
HOST = "127.0.0.1"
# Other ports when another run holds these.
GAME_PORT = int(os.environ.get("TRUNKLINE_TEST_PORT", "25673"))
RCON_PORT = GAME_PORT + 1

# The web server's networks are in chunk (250, 0); the client's are nine chunks (144 blocks) further south.
X, Y, Z_SERVER, Z_CLIENT = 4004, -60, 4, 148
SERVER_ID, CLIENT_ID = 1, 2
BACKBONE_BREAK = f"{X} {Y} 80"
RACK = f"{X - 2} {Y + 1} {Z_SERVER}"

FLAT = json.dumps({"biome": "minecraft:plains", "layers": [
    {"block": "minecraft:bedrock", "height": 1}, {"block": "minecraft:dirt", "height": 2},
    {"block": "minecraft:grass_block", "height": 1}]}, separators=(",", ":")).replace(":", "\\:")
# The one error this script causes itself, by pointing Mojang's services at a closed loopback port.
EXPECTED_ERRORS = ("Failed to request yggdrasil public key",)

checks = []


def log(message):
    line = f"[{time.strftime('%H:%M:%S')}] {message}"
    print(line, flush=True)
    with open(REPORTS / "driver.log", "a") as out:
        out.write(sanitise(line) + "\n")


def sanitise(text):
    return text.replace(str(ROOT), "<project>").replace(str(pathlib.Path.home()), "~")


def check(name, ok, detail=""):
    checks.append({"check": name, "ok": bool(ok), "detail": str(detail)})
    log(f"{'PASS' if ok else 'FAIL'}: {name}" + (f"  ({detail})" if detail else ""))
    if not ok:
        raise AssertionError(name)


# ---------------------------------------------------------------------------- installation

def set_loader(loader):
    """Makes every later install and server one of this loader, in its own directory and report folder."""
    global LOADER, SERVER, REPORTS, request_number
    if loader not in LOADERS:
        raise SystemExit(f"unknown loader {loader}; one of {', '.join(LOADERS)}")
    LOADER = loader
    SERVER = ROOT / ".work" / "server-test" / loader
    REPORTS = ROOT / "reports" / "server-test" / loader
    request_number = 0
    Server.started.clear()


def loader_argument(arguments=None, default="fabric"):
    """Takes `--loader X` out of an argument list (sys.argv by default) for scripts without their own parser."""
    arguments = sys.argv if arguments is None else arguments
    if "--loader" not in arguments:
        return default
    at = arguments.index("--loader")
    if at + 1 >= len(arguments) or arguments[at + 1] not in LOADERS:
        raise SystemExit("--loader needs fabric or neoforge")
    loader = arguments[at + 1]
    del arguments[at:at + 2]
    return loader


def properties():
    pairs = (line.split("=", 1) for line in (ROOT / "gradle.properties").read_text().splitlines()
             if "=" in line and not line.startswith("#"))
    return {key.strip(): value.strip() for key, value in pairs}


def mod_jar():
    """The production jar of the current loader, as scripts/build.sh leaves it."""
    return ROOT / LOADER / "build" / "libs" / f"trunkline-{LOADER}-{properties()['minecraft_version']}-{properties()['mod_version']}.jar"


def helper_jar():
    """The test-only mod of the current loader which the scenario installs beside ours."""
    return ROOT / LOADER / "build" / "servertest" / "trunkline-servertest.jar"


def java_binary():
    home = os.environ.get("JAVA_HOME") or subprocess.check_output(
        ["/usr/libexec/java_home", "-v", "21"], text=True).strip()
    return f"{home}/bin/java"


def gradle_home():
    return pathlib.Path(os.environ.get("GRADLE_USER_HOME") or pathlib.Path.home() / ".gradle")


def find_cached(group, artifact, version):
    found = sorted((gradle_home() / "caches/modules-2/files-2.1" / group / artifact / version)
                   .glob(f"*/{artifact}-{version}{'-v2' if artifact == 'intermediary' else ''}.jar"))
    return found[0] if found else None


def cached(group, artifact, version):
    found = find_cached(group, artifact, version)
    if found is None:
        raise SystemExit(f"{group}:{artifact}:{version} is not in the Gradle cache; run scripts/build.sh first")
    return found


def neoforge_cached(*coordinates):
    """A NeoForge runtime mod. A build alone does not download all of them (only a run does), so Gradle is
    asked for the runtime classpath when one is missing."""
    if find_cached(*coordinates) is None:
        subprocess.run([str(ROOT / "gradlew"), "-q", "-I", str(ROOT / "scripts" / "resolve-runtime.init.gradle"),
                        ":neoforge:resolveRuntimeMods"], cwd=ROOT, check=True)
    return cached(*coordinates)


def dependencies():
    """What a dedicated server of the current loader needs beside Trunkline."""
    versions = properties()
    mc = versions["minecraft_version"]
    if LOADER == "fabric":
        return [cached("net.fabricmc.fabric-api", "fabric-api", versions["fabric_api_version"]),
                cached("cc.tweaked", f"cc-tweaked-{mc}-fabric", versions["cc_version"])]
    # owo-lib too: on NeoForge a server without it refuses clients which have it.
    return [neoforge_cached("cc.tweaked", f"cc-tweaked-{mc}-forge", versions["cc_version"]),
            neoforge_cached("io.wispforest", "owo-lib-neoforge", versions["owo_neoforge_version"])]


def voice_mod():
    versions = properties()
    group = ("maven.modrinth", "simple-voice-chat")
    if LOADER == "fabric":
        return cached(*group, versions["voicechat_mod_version"])
    return neoforge_cached(*group, versions["voicechat_neoforge_mod_version"])


def neoforge_installation():
    """A NeoForge server made by the official installer, kept under .work/neoforge-server/ and copied from."""
    version = properties()["neoforge_version"]
    home = NEOFORGE / version
    if (home / ".complete").exists():
        return home
    pinned = NEOFORGE_INSTALLERS.get(version)
    if pinned is None:
        raise SystemExit(f"no pinned installer checksum for NeoForge {version}: add it to NEOFORGE_INSTALLERS")
    NEOFORGE.mkdir(parents=True, exist_ok=True)
    name = f"neoforge-{version}-installer.jar"
    installer = NEOFORGE / name
    if not installer.is_file() or hashlib.sha256(installer.read_bytes()).hexdigest() != pinned:
        url = f"{NEOFORGE_MAVEN}/{version}/{name}"
        log(f"downloading {url}")
        request = urllib.request.Request(url, headers={"User-Agent": "mod-test-tool"})
        with urllib.request.urlopen(request, timeout=300) as answer:
            data = answer.read()
        if hashlib.sha256(data).hexdigest() != pinned:
            raise SystemExit(f"{name}: the download does not have the pinned sha256")
        installer.write_bytes(data)
    shutil.rmtree(home, ignore_errors=True)
    home.mkdir(parents=True)
    log(f"installing the NeoForge {version} server (official installer)")
    with open(NEOFORGE / f"install-{version}.log", "w") as out:
        subprocess.run([java_binary(), "-jar", str(installer), "--installServer", str(home)], cwd=home,
                       stdout=out, stderr=subprocess.STDOUT, check=True, timeout=1800)
    if not (home / neoforge_args(version)).is_file():
        raise SystemExit(f"the NeoForge installer left no {neoforge_args(version)}")
    (home / ".complete").write_text("")
    return home


def neoforge_args(version):
    return f"libraries/net/neoforged/neoforge/{version}/{'win' if os.name == 'nt' else 'unix'}_args.txt"


def link_or_copy(source, target):
    try:
        os.link(source, target)
    except OSError:
        shutil.copy2(source, target)


def install_fabric():
    versions = properties()
    mc, loader = versions["minecraft_version"], versions["loader_version"]
    loom = gradle_home() / "caches/fabric-loom" / mc
    vanilla = loom / "minecraft-server.jar"
    wanted = json.loads((loom / "minecraft-info.json").read_text())["downloads"]["server"]["sha1"]
    if hashlib.sha1(vanilla.read_bytes()).hexdigest() != wanted:
        raise SystemExit("the cached Minecraft server jar does not match Mojang's checksum")
    shutil.copy(vanilla, SERVER / "server.jar")

    (SERVER / "libraries").mkdir()
    loader_jar = cached("net.fabricmc", "fabric-loader", loader)
    libraries = [loader_jar, cached("net.fabricmc", "intermediary", mc)]
    installer = json.loads(zipfile.ZipFile(loader_jar).read("fabric-installer.json"))
    for library in installer["libraries"]["common"] + installer["libraries"]["server"]:
        libraries.append(cached(*library["name"].split(":")[:3]))
    for library in libraries:
        shutil.copy(library, SERVER / "libraries" / library.name)


def install_neoforge():
    shutil.copytree(neoforge_installation() / "libraries", SERVER / "libraries", copy_function=link_or_copy)
    (SERVER / "config").mkdir()
    # NeoForge would otherwise look for newer versions on the network at every start.
    (SERVER / "config" / "fml.toml").write_text("versionCheck = false\n")
    # NeoForge would also announce a dedicated server to the local network, over UDP from every interface.
    (SERVER / "config" / "neoforge-server.toml").write_text("advertiseDedicatedServerToLan = false\n")


def install(jar, extra=()):
    """A new throwaway server."""
    if os.environ.get("TRUNKLINE_ACCEPT_EULA") != "true":
        raise SystemExit("set TRUNKLINE_ACCEPT_EULA=true if you accept https://aka.ms/MinecraftEULA; not starting a server")
    if SERVER.exists():
        if not (SERVER / MARKER).exists():
            raise SystemExit(f"{SERVER} exists and was not made by this script; remove it yourself")
        shutil.rmtree(SERVER)
    (SERVER / "mods").mkdir(parents=True)
    (SERVER / MARKER).write_text("Throwaway server made by scripts/server-test/run.py\n")

    if LOADER == "fabric":
        install_fabric()
    else:
        install_neoforge()

    if VOICE:
        extra = [*extra, voice_mod()]
        config = SERVER / "config" / "voicechat"
        config.mkdir(parents=True)
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as probe:
            probe.bind((HOST, 0))
            (config / "voicechat-server.properties").write_text(
                f"port={probe.getsockname()[1]}\nbind_address={HOST}\n")

    for mod in [jar, *dependencies(), *extra]:
        shutil.copy(mod, SERVER / "mods" / mod.name)
        log(f"mod {mod.name} sha256={hashlib.sha256(mod.read_bytes()).hexdigest()[:16]}")

    (SERVER / "eula.txt").write_text(
        "# Accepted for this local test server only, because TRUNKLINE_ACCEPT_EULA=true was set.\n"
        "eula=true\n")
    password = secrets.token_hex(24)
    write_properties(password)
    return password


def server_command():
    """The command which starts the installed server, run in SERVER. Nothing here leaves the machine: the
    vanilla server's calls to Mojang's services are pointed at a closed loopback port."""
    offline = [f"-Dminecraft.api.{host}.host=http://127.0.0.1:9"
               for host in ("auth", "account", "session", "services", "profiles")]
    start = [java_binary(), "-Xms512M", "-Xmx2G", *offline]
    if LOADER == "neoforge":
        return [*start, f"@{neoforge_args(properties()['neoforge_version'])}", "nogui"]
    classpath = os.pathsep.join(f"libraries/{p.name}" for p in sorted((SERVER / "libraries").iterdir()))
    return [*start, "-Dfabric.gameJarPath=server.jar", "-cp", classpath,
            "net.fabricmc.loader.impl.launch.knot.KnotServer", "nogui"]


def loaded_mods(server):
    """Mod id to version, as the loader listed them when this server started."""
    text = server.text()
    if LOADER == "fabric":
        pattern, id_at, version_at = r"- ([a-z0-9_\-]+) (\S+)", 0, 1
    else:
        # FML's "Mod List:" lines are "<name> <version> (<id>)" behind two tabs.
        debug = SERVER / "logs" / "debug.log"
        if "Mod List:" not in text and debug.exists():
            text = debug.read_text(errors="replace")
        pattern, id_at, version_at = r"(?m)^\t\t.+ (\S+) \(([a-z0-9_]+)\)\s*$", 1, 0
    found = {}
    for groups in re.findall(pattern, text):
        found.setdefault(groups[id_at], groups[version_at])
    return found


def write_properties(password):
    path = SERVER / "server.properties"
    path.write_text("\n".join([
        f"server-ip={HOST}", f"server-port={GAME_PORT}",
        "enable-rcon=true", f"rcon.port={RCON_PORT}", f"rcon.password={password}", "broadcast-rcon-to-ops=false",
        "enable-query=false", "enable-status=false", "online-mode=false", "white-list=true", "max-players=1",
        "level-name=world", "level-type=minecraft\\:flat", f"generator-settings={FLAT}", "generate-structures=false", "spawn-protection=0",
        "view-distance=4", "simulation-distance=4", "spawn-monsters=false", "difficulty=peaceful",
    ]) + "\n")
    path.chmod(0o600)


# ---------------------------------------------------------------------------- running

class Rcon:
    def __init__(self, password):
        self.socket = socket.create_connection((HOST, RCON_PORT), timeout=60)
        if self._exchange(3, password)[0] == -1:
            raise RuntimeError("RCON refused the password")

    def _read(self, count):
        data = b""
        while len(data) < count:
            chunk = self.socket.recv(count - len(data))
            if not chunk:
                raise RuntimeError("RCON connection closed")
            data += chunk
        return data

    def _exchange(self, kind, text):
        body = struct.pack("<ii", 7, kind) + text.encode() + b"\0\0"
        self.socket.sendall(struct.pack("<i", len(body)) + body)
        length, = struct.unpack("<i", self._read(4))
        reply = self._read(length)
        return struct.unpack("<i", reply[:4])[0], reply[8:-2].decode(errors="replace")

    def command(self, text, quiet=False):
        answer = self._exchange(2, text)[1]
        # The server cuts a long reply into packets of 4096 characters; the next one follows at once, if any.
        piece = answer
        while len(piece) == 4096:
            self.socket.settimeout(2)
            try:
                length, = struct.unpack("<i", self._read(4))
                piece = self._read(length)[8:-2].decode(errors="replace")
                answer += piece
            except socket.timeout:
                break
            finally:
                self.socket.settimeout(60)
        # NeoForge ends every message it answers with a line break; Fabric does not.
        answer = answer.rstrip("\n")
        if not quiet:
            log(f"> {text}  ->  {answer}")
        return answer

    def close(self):
        self.socket.close()


class Server:
    started = []

    def __init__(self, password, run):
        self.password = password
        self.run = run
        self.console = SERVER / f"console-{run}.log"
        self.rcon = None
        for port in (GAME_PORT, RCON_PORT):
            with socket.socket() as probe:
                if probe.connect_ex((HOST, port)) == 0:
                    raise SystemExit(f"port {port} is already in use")
        with open(self.console, "w") as out:
            self.process = subprocess.Popen(server_command(), cwd=SERVER, stdin=subprocess.DEVNULL, stdout=out,
                                            stderr=subprocess.STDOUT)
        Server.started.append(self)
        log(f"server run {run} started, pid {self.process.pid}")
        started = wait(lambda: "RCON running on" in self.text() and re.search(r'Done \([\d.]+s\)!', self.text()),
                       300, f"server start {run}", self.process)
        log(started.group(0))
        self.rcon = Rcon(password)

    def text(self):
        return self.console.read_text(errors="replace")

    def sockets(self):
        """(protocol, address, state) of every network socket of the server process."""
        out = subprocess.run(["lsof", "-nP", "-a", "-p", str(self.process.pid), "-i"], capture_output=True, text=True)
        found = []
        for line in out.stdout.splitlines()[1:]:
            fields = line.split()
            state = fields.pop() if fields[-1].startswith("(") else ""
            found.append((fields[-2], fields[-1], state.strip("()")))
        return found

    def stop(self):
        self.rcon.command("stop")
        self.rcon.close()
        code = self.process.wait(timeout=120)
        check(f"run {self.run}: server stopped cleanly", code == 0 and "All dimensions are saved" in self.text(),
              f"exit code {code}")

    def cleanup(self):
        """Stops only the process this object started."""
        if self.process.poll() is None:
            self.process.terminate()
            try:
                self.process.wait(timeout=30)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait()
        if self.console.exists():
            (REPORTS / f"server-run{self.run}.log").write_text(sanitise(self.text()))


def wait(condition, seconds, what, process=None):
    deadline = time.time() + seconds
    while time.time() < deadline:
        value = condition()
        if value:
            return value
        if process is not None and process.poll() is not None:
            raise AssertionError(f"the server exited while waiting for {what}")
        time.sleep(0.5)
    raise AssertionError(f"timed out after {seconds}s waiting for {what}")


def disk(computer):
    return SERVER / "world" / "computercraft" / "computer" / str(computer)


def read(computer, name):
    path = disk(computer) / name
    return path.read_text(errors="replace") if path.exists() else None


def read_json(computer, name):
    try:
        return json.loads(read(computer, name) or "")
    except json.JSONDecodeError:
        return None  # not written yet, or half written


def problem():
    for computer in (SERVER_ID, CLIENT_ID):
        if read(computer, "error"):
            raise AssertionError(f"computer {computer}: {read(computer, 'error')}")


def status(server, minimum_boot=1):
    def current():
        problem()
        value = read_json(SERVER_ID, "status")
        return value if value and value["boot"] >= minimum_boot and value.get("published") and value.get("address") \
            else None
    try:
        return wait(current, 180, "the web server computer", server.process)
    except AssertionError:
        for name in ("status", "register.txt", "publish.txt"):
            log(f"server computer {name}: {read(SERVER_ID, name)}")
        raise


request_number = 0


def fetch(server, label):
    """Has the client computer run the programs once."""
    global request_number
    request_number += 1
    number = request_number
    (disk(CLIENT_ID) / "request").write_text(str(number))

    def result():
        problem()
        return read_json(CLIENT_ID, f"result.{number}")

    value = wait(result, 180, f"client request {number}", server.process)
    log(f"--- {label}: browser screen ---\n{value['screen']}")
    for key in ("records", "lookup", "trace"):
        log(f"--- {label}: {key} ---\n{value[key]}")
    return value


# ---------------------------------------------------------------------------- the scenario

def setblock(rcon, position, block):
    answer = rcon.command(f"setblock {position} {block}")
    if not answer.startswith("Changed the block"):
        raise AssertionError(f"setblock {position} {block}: {answer}")


def build(server, name):
    rcon = server.rcon
    area = f"{X - 4} 0 {X + 4} {Z_CLIENT + 4}"
    rcon.command(f"forceload add {area}")
    wait(lambda: "not loaded" not in rcon.command(f"setblock {X} {Y} {Z_CLIENT + 2} minecraft:stone"),
         60, "chunks to load", server.process)
    rcon.command(f"setblock {X} {Y} {Z_CLIENT + 2} minecraft:air")

    # One home network: the router at the web server's end, fibre (copper reaches 64 blocks) to the client's chunk.
    setblock(rcon, f"{X} {Y} {Z_SERVER}", "trunkline:router")
    for z in (Z_SERVER, Z_CLIENT):
        setblock(rcon, f"{X + 1} {Y} {z}", "trunkline:fiber_cable")
        setblock(rcon, f"{X + 1} {Y + 1} {z}", "trunkline:network_interface")
    setblock(rcon, f"{X + 2} {Y} {Z_CLIENT}", "trunkline:registry_node")
    answer = rcon.command(f"fill {X} {Y} {Z_SERVER + 1} {X} {Y} {Z_CLIENT} trunkline:fiber_cable")
    check("backbone laid", f"filled {Z_CLIENT - Z_SERVER} block" in answer, answer)
    setblock(rcon, RACK, "trunkline:server_rack")

    for computer, program in ((SERVER_ID, "server.lua"), (CLIENT_ID, "client.lua")):
        disk(computer).mkdir(parents=True, exist_ok=True)
        shutil.copy(HERE / program, disk(computer) / "startup.lua")
        shutil.copy(HERE / "common.lua", disk(computer) / "common.lua")
        (disk(computer) / "name").write_text(name)
    for computer, z in ((SERVER_ID, Z_SERVER), (CLIENT_ID, Z_CLIENT)):
        setblock(rcon, f"{X} {Y + 1} {z}", f"computercraft:computer_advanced{{ComputerId:{computer},On:1b}}")
    return area


def phase_one(server, name):
    sockets = server.sockets()
    log(f"sockets of the server process: {sockets}")
    listening = [s for s in sockets if s[2] == "LISTEN" or s[0] == "UDP"]
    check("every listening socket is on loopback",
          len(listening) >= 2 and all(s[1].startswith("127.0.0.1:") for s in listening), listening)
    remote = [s for s in sockets if "->" in s[1] and not s[1].split("->")[1].startswith("127.0.0.1:")]
    check("no connection leaves the machine", not remote, remote)
    wanted = ("trunkline", "computercraft", *(("fabric-api",) if LOADER == "fabric" else ("neoforge", "owo")))
    loaded = loaded_mods(server)
    check(f"{', '.join(wanted)} loaded", all(mod in loaded for mod in wanted), sorted(loaded))
    check(f"Simple Voice Chat {'is' if VOICE else 'is not'} loaded", ("voicechat" in loaded) == VOICE, sorted(loaded))

    area = build(server, name)
    web = status(server)
    first = fetch(server, "run 1")
    check("web server leased an address", web["address"].startswith("192.168."), web["address"])
    check("client has another address", first["address"] != web["address"],
          f"server {web['address']}, client {first['address']}")
    check("page fetched by domain name", first["page"] == "ok" and name in first["screen"], first["page"])
    check("name resolves to the web server", web["address"] in first["lookup"], first["lookup"].replace("\n", " | "))
    racks = server.rcon.command("trunkline rack list")
    check("the rack is working", "loading its chunk" in racks, racks)
    check("nobody is online", "There are 0 of" in server.rcon.command("list"))
    server.rcon.command("save-all flush")
    removed = server.rcon.command(f"forceload remove {area}")
    check("no chunk is force loaded", "No force loaded chunks" in server.rcon.command("forceload query"), removed)
    before = {"web": web["address"], "client": first["address"], "records": first["records"], "beat": web["beat"], "boot": web["boot"]}
    log("state before restart: " + json.dumps(before))
    return before


def beats():
    value = read_json(SERVER_ID, "status")
    return (value["boot"], value["beat"]) if value else None


def phase_two(server, before):
    check("world data was saved", (SERVER / "world" / "data" / "trunkline.dat").stat().st_size > 0)
    query = server.rcon.command("forceload query")
    check("still no force loaded chunk after restart", "No force loaded chunks" in query, query)
    online = server.rcon.command("list")
    check("still nobody online", "There are 0 of" in online, online)
    web = status(server, before["boot"] + 1)
    check("the web server computer started again by itself", web["boot"] > before["boot"], f"boot {web['boot']}")
    listening = [s for s in server.sockets() if s[2] == "LISTEN" or s[0] == "UDP"]
    check("after restart every listening socket is still on loopback",
          len(listening) >= 2 and all(s[1].startswith("127.0.0.1:") for s in listening), listening)
    # Control: ask the client computer for a fetch now. Its chunk is not loaded, so nothing may answer.
    (disk(CLIENT_ID) / "request").write_text("2")

    # Vanilla stops ticking block entities 300 ticks after the last player or forced chunk, and CC drops a
    # computer whose block stopped ticking. Wait well past both.
    start = beats()
    log(f"waiting 60 s with nobody online, heartbeat {start}")
    time.sleep(60)
    end = beats()
    check("the computer kept running for 60 s with only the rack", end[0] == start[0] and end[1] - start[1] >= 45,
          f"heartbeat {start} -> {end}")
    check("meanwhile the unloaded client computer did not run", not (disk(CLIENT_ID) / "result.2").exists())

    # Control: without the rack the same computer stops, so it was the rack keeping it alive.
    server.rcon.command(f"trunkline rack disable {RACK}")
    time.sleep(20)
    stopped = beats()
    time.sleep(10)
    check("with the rack disabled the computer stops", beats() == stopped, f"heartbeat stayed at {stopped}")
    server.rcon.command(f"trunkline rack enable {RACK}")
    wait(lambda: beats() and beats()[0] > stopped[0], 60, "the computer to restart with the rack", server.process)
    check("with the rack enabled again it restarts", True, f"heartbeat {beats()}")
    web = status(server, stopped[0] + 1)

    # Now load only the client's chunk; the web server stays on the rack, the backbone between stays unloaded.
    server.rcon.command(f"forceload add {X} {Z_CLIENT}")
    after = fetch(server, "run 2")
    check("page fetched after restart, backbone chunks unloaded", after["page"] == "ok", after["page"])
    check("web server address persisted", web["address"] == before["web"], web["address"])
    check("client address persisted", after["address"] == before["client"], after["address"])
    check("domain records persisted", after["records"] == before["records"] and before["web"] in after["records"],
          after["records"].replace("\n", " | "))
    query = server.rcon.command("forceload query")
    check("only the client chunk is force loaded",
          query.startswith("A force loaded chunk") and f"[{X >> 4}, {Z_CLIENT >> 4}]" in query, query)

    def edit_backbone(block):
        chunk = f"{X} 80"
        server.rcon.command(f"forceload add {chunk}")
        wait(lambda: "not loaded" not in server.rcon.command(f"setblock {BACKBONE_BREAK} {block}"),
             60, "the backbone chunk", server.process)
        server.rcon.command(f"forceload remove {chunk}")

    edit_backbone("minecraft:air")
    broken = fetch(server, "backbone broken")
    check("with the backbone broken the browser reports it",
          broken["page"] in ("no_route", "unreachable", "timeout") and f"Code: {broken['page']}" in broken["screen"]
          and "SLICE-OK" not in broken["screen"], broken["page"])
    edit_backbone("trunkline:fiber_cable")
    repaired = fetch(server, "backbone repaired")
    check("after repair the page loads again", repaired["page"] == "ok", repaired["page"])


def no_errors(*runs):
    for run in runs:
        text = (SERVER / f"console-{run}.log").read_text(errors="replace")
        errors = [line for line in text.splitlines()
                  if (re.search(r"/(ERROR|FATAL)\]", line) or "trunkline" in line.lower() and "Exception" in line)
                  and not any(expected in line for expected in EXPECTED_ERRORS)]
        check(f"run {run}: no errors in the server log", not errors, errors[:5])


def run_slice(jar):
    slice_runs(install(jar))


def slice_runs(password, started=None):
    """The two runs of the slice on the server installed with this password; `started` checks the first start."""
    name = f"slice{secrets.token_hex(3)}.craft"
    server = None
    try:
        server = Server(password, 1)
        if started:
            started(server)
        before = phase_one(server, name)
        server.stop()
        server.cleanup()
        server = Server(password, 2)
        phase_two(server, before)
        server.stop()
        no_errors(1, 2)
    finally:
        if server is not None:
            server.cleanup()


def run_scenario(jar, helper, module="scenario"):
    """Two runs on a new world (3 and 4; 5 and 6 for devices.py). Imported here so that the part gets this module,
    not a second copy."""
    import importlib
    part = importlib.import_module(module)
    password = install(jar, [helper])
    first = 5 if module == "devices" else 3
    server = None
    try:
        server = Server(password, first)
        server = part.run(sys.modules[__name__], server)
        server.stop()
        no_errors(first, first + 1)
    finally:
        # The scenario replaces the server when it restarts; whichever still runs is stopped here.
        for each in Server.started:
            if each.run >= first:
                each.cleanup()


def run_journeys(jar, helper):
    """The gameplay journeys (journeys.py), each on worlds of its own."""
    import journeys
    journeys.run_all(sys.modules[__name__], jar, helper)


def exit_on_terminate():
    """A terminated script still runs its `finally` blocks, so that what it started does not stay behind."""
    signal.signal(signal.SIGTERM, lambda number, frame: sys.exit(128 + number))


def test_loader(loader, jar, only, keep=False):
    """Everything for one loader; True when it passed. A failure does not keep the other loader from running."""
    global REPORTS
    set_loader(loader)
    checks.clear()
    if VOICE:
        REPORTS = REPORTS.parent / f"{loader}-voice"
    REPORTS.mkdir(parents=True, exist_ok=True)
    (REPORTS / "driver.log").write_text("")
    jar = (jar or mod_jar()).resolve()
    passed = False
    try:
        if only in (None, "slice"):
            run_slice(jar)
        if only in (None, "scenario", "commerce"):
            run_scenario(jar, helper_jar(), "commerce" if only == "commerce" else "scenario")
        if only in (None, "devices"):
            run_scenario(jar, helper_jar(), "devices")
        if only in (None, "journeys"):
            run_journeys(jar, helper_jar())
        passed = True
    except Exception:
        log(traceback.format_exc())
    finally:
        if (SERVER / MARKER).exists():
            write_properties("")  # the password is not kept
            # A passing run leaves nothing to look at, and the disk is small. Only a server this script made.
            if passed and not keep:
                shutil.rmtree(SERVER)
        (REPORTS / "results.json").write_text(sanitise(json.dumps(
            {"loader": loader, "passed": passed, "checks": checks}, indent=2)) + "\n")
        log(f"{loader}: {sum(c['ok'] for c in checks)} checks passed, {sum(not c['ok'] for c in checks)} failed; "
            f"{'PASSED' if passed else 'FAILED'}")
    return passed


def main():
    exit_on_terminate()
    parser = argparse.ArgumentParser()
    parser.add_argument("--loader", choices=LOADERS)
    parser.add_argument("--jar", type=pathlib.Path)
    parser.add_argument("--only", choices=("slice", "scenario", "commerce", "devices", "journeys"))
    parser.add_argument("--keep", action="store_true", help="keep the server directory of a passing run")
    parser.add_argument("--voice", action="store_true")
    arguments = parser.parse_args()
    if arguments.jar and not arguments.loader:
        parser.error("--jar needs --loader")
    global VOICE
    VOICE = arguments.voice
    loaders = [arguments.loader] if arguments.loader else list(LOADERS)
    # Looked for before anything starts, so that the second loader does not fail after an hour.
    for loader in loaders:
        set_loader(loader)
        missing = [p for p in (arguments.jar or mod_jar(), helper_jar() if arguments.only != "slice" else None)
                   if p is not None and not p.exists()]
        if missing:
            raise SystemExit(f"missing {', '.join(sanitise(str(p)) for p in missing)}; run scripts/build.sh")
    results = [test_loader(loader, arguments.jar, arguments.only, arguments.keep) for loader in loaders]
    return 0 if all(results) else 1


if __name__ == "__main__":
    sys.exit(main())
