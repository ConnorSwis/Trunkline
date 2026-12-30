#!/usr/bin/env python3
"""A live session: one dedicated server on loopback and one or two real clients driven by the harness.

Everything is created under .work/ of this checkout, per loader. Build first: scripts/build.sh, then
./gradlew :fabric:clientDriveLaunch or :neoforge:clientDriveLaunch. Every command takes --loader
fabric|neoforge (default fabric); use the same for a whole session.

  session.py server               install a fresh test server and run it (stays in the foreground)
  session.py client NAME [--no-voice]
                                  start a harness client named NAME and join the server (foreground)
  session.py rcon COMMAND...      run a server command
  session.py do NAME 'cmd; cmd'   send commands to a client (see InputDriver) and print the reply
  session.py stop                 stop the server cleanly

Offline mode, loopback only. No microphone is opened (the harness suppresses the capture thread).
"""
import importlib.util
import json
import os
import pathlib
import random
import shutil
import subprocess
import sys
import time

sys.dont_write_bytecode = True
HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[1]
spec = importlib.util.spec_from_file_location("servertest", ROOT / "scripts/server-test/run.py")
base = importlib.util.module_from_spec(spec)
spec.loader.exec_module(base)

WORK = STATE = None  # set by use(), once the loader is known


def use(loader):
    global WORK, STATE
    base.set_loader(loader)
    WORK = ROOT / ".work" / "client-test" / loader
    STATE = WORK / "session.json"
    base.SERVER = WORK / "server"
    base.REPORTS = WORK


def state():
    return json.loads(STATE.read_text())


def server():
    WORK.mkdir(parents=True, exist_ok=True)
    base.GAME_PORT, base.RCON_PORT, voice_port = random.sample(range(26001, 60000), 3)
    password = base.install(base.mod_jar(), [base.voice_mod()])
    properties = base.SERVER / "server.properties"
    text = properties.read_text().replace("white-list=true", "white-list=false").replace("max-players=1", "max-players=4")
    text = text.replace("view-distance=4", "view-distance=8")
    properties.write_text(text)
    config = base.SERVER / "config" / "voicechat"
    config.mkdir(parents=True, exist_ok=True)
    (config / "voicechat-server.properties").write_text(f"port={voice_port}\nbind_address=127.0.0.1\n")
    STATE.write_text(json.dumps({"game": base.GAME_PORT, "rcon": base.RCON_PORT, "voice": voice_port,
                                 "password": password}))
    STATE.chmod(0o600)
    command = base.server_command()
    print(f"ports: game {base.GAME_PORT}, rcon {base.RCON_PORT}, voice {voice_port}", flush=True)
    with open(base.SERVER / "console.log", "w") as out:
        process = subprocess.Popen(command, cwd=base.SERVER, stdin=subprocess.DEVNULL, stdout=out,
                                   stderr=subprocess.STDOUT)
    print(f"server pid {process.pid}", flush=True)
    try:
        sys.exit(process.wait())
    finally:
        if process.poll() is None:
            process.terminate()


def argument_file(source, target, drop):
    """A copy of one of ModDevGradle's @argument files without the lines `drop` chooses."""
    kept, skip = [], 0
    for line in pathlib.Path(source[1:]).read_text().splitlines():
        skip = skip or drop(line.strip().strip('"'))
        if skip:
            skip -= 1
        else:
            kept.append(line)
    target.write_text("\n".join(kept) + "\n")
    return f"@{target}"


def launch_arguments(launch, directory):
    """The JVM and program arguments of the harness client, without what this script sets itself."""
    jvm, program = launch["jvmArgs"], launch["args"]
    if base.LOADER == "fabric":
        return [a for a in jvm if not a.startswith("@")], program
    # NeoForge keeps its arguments in files: the scripted screenshot run and the game directory come out.
    jvm = [argument_file(a, directory / "vm.args", lambda line: int(line.startswith("-Dtrunkline.shots=")))
           if a.startswith("@") else a for a in jvm if not a.startswith("-Dtrunkline.shots")]
    program = [argument_file(a, directory / "program.args",
                             lambda line: 2 if line in ("--gameDir", "--username") else 0)
               if a.startswith("@") else a for a in program]
    # owo-lib turns its handshake on in a development environment, which this client is, and off in a production
    # one, which the server is; NeoForge then refuses the connection. A player's client has it off.
    return [*jvm, "-Dowo.handshake.enabled=false"], program


def client_command(name, voice, launch_root=ROOT, port=None, world=None, fps=30, extra_jvm=()):
    """Prepares the game directory of harness client `name` and returns (command, directory). `launch_root` is
    the checkout whose build wrote the launch file (the baseline's for a comparison); the client joins `port`, or
    opens the singleplayer `world` in its saves folder."""
    launch = json.loads((launch_root / base.LOADER / "build" / "client-drive" / "launch.json").read_text())
    directory = WORK / name
    # Screenshots from an earlier start under this name are kept; commands left over are not.
    drive = directory / "drive"
    drive.mkdir(parents=True, exist_ok=True)
    for stale in [*drive.glob("*.cmd"), *drive.glob("*.out")]:
        stale.unlink()
    (directory / "options.txt").write_text("".join(f"{line}\n" for line in (
        "onboardAccessibility:false", "pauseOnLostFocus:false", "skipMultiplayerWarning:true",
        "joinedFirstServer:true", "tutorialStep:none", "soundCategory_master:0.0", "soundCategory_music:0.0", "enableVsync:false",
        f"maxFps:{fps}", "renderDistance:8", "narrator:0")))
    config = directory / "config" / "voicechat"
    config.mkdir(parents=True, exist_ok=True)
    (config / "voicechat-client.properties").write_text("config_version=1\nonboarding_finished=true\nmuted=true\n")
    classpath = launch["classpath"]
    if not voice:
        classpath = [p for p in classpath if "simple-voice-chat" not in pathlib.Path(p).name]
    jvm, program = launch_arguments(launch, directory)
    target = ["--quickPlaySingleplayer", world] if world else \
        ["--quickPlayMultiplayer", f"127.0.0.1:{port or state()['game']}"]
    # owo-lib turns its handshake on in development runs only, and a production NeoForge server then refuses the
    # client; a player's client has it off.
    command = [base.java_binary(), *jvm, "-Xmx1536M", "-Dowo.handshake.enabled=false",
               f"-Dtrunkline.drive={drive}", *extra_jvm, "-cp", os.pathsep.join(classpath), launch["main"], *program,
               "--username", name, "--gameDir", str(directory), *target]
    return command, directory


def client(name, voice):
    command, directory = client_command(name, voice)
    with open(directory / "console.log", "w") as out:
        process = subprocess.Popen(command, cwd=directory, stdin=subprocess.DEVNULL, stdout=out,
                                   stderr=subprocess.STDOUT)
    print(f"client {name} pid {process.pid} voice={voice}", flush=True)
    try:
        sys.exit(process.wait())
    finally:
        if process.poll() is None:
            process.terminate()


def rcon(command):
    session = state()
    base.RCON_PORT = session["rcon"]
    base.log = lambda message: None
    connection = base.Rcon(session["password"])
    try:
        print(connection.command(command))
    finally:
        connection.close()


def do(name, script):
    drive = WORK / name / "drive"
    stamp = f"{time.time_ns()}"
    temporary = drive / f"{stamp}.tmp"
    temporary.write_text("".join(f"{part.strip()}\n" for part in script.split(";") if part.strip()))
    temporary.rename(drive / f"{stamp}.cmd")
    reply = drive / f"{stamp}.out"
    deadline = time.time() + 90
    while not reply.exists():
        if time.time() > deadline:
            raise SystemExit("no reply from the client")
        time.sleep(0.1)
    print(reply.read_text(), end="")
    reply.unlink()


if __name__ == "__main__":
    arguments = sys.argv[1:]
    base.exit_on_terminate()
    use(base.loader_argument(arguments))
    verb, *rest = arguments or [""]
    if verb == "server":
        server()
    elif verb == "client":
        client(rest[0], "--no-voice" not in rest)
    elif verb == "rcon":
        rcon(" ".join(rest))
    elif verb == "do":
        do(rest[0], rest[1])
    elif verb == "stop":
        rcon("stop")
    else:
        raise SystemExit(__doc__)
