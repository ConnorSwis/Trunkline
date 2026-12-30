#!/usr/bin/env python3
"""Takes the wiki's pictures with a real, hidden, silent game client. Development tool; nothing of it ships.

Items: every item listed in wiki/pictures.json, every Trunkline item and every ingredient of its recipes, as a
256 px transparent PNG drawn by the game's item renderer. Scenes and screens: the command files wiki/shots/*.txt
(see wiki/shots/README.md), each of which builds something in a throwaway flat world and takes one or more
pictures; every `scene` and `screen` line of wiki/pictures.json should be taken by one of them. Results go to
wiki/images/; renders of other mods' and the game's items are listed in images/NOTICE.md.

Usage: wiki_pictures.py [--loader fabric|neoforge] [--only items|scene|screen] [--id ID ...] [--no-build]

The client runs under .work/ of this checkout, opens no microphone and makes no sound. While it runs this holds
the lock directory .work/heavy.lock of the main checkout. Needs JAVA_HOME of JDK 21 (or an installed one). Scenes are made smaller if the Python
running this has Pillow.
"""
import argparse
import importlib.util
import json
import os
import pathlib
import shutil
import subprocess
import sys
import time

sys.dont_write_bytecode = True
ROOT = pathlib.Path(__file__).resolve().parents[1]
WIKI = ROOT / "wiki"
# Simple Voice Chat is left out of the classpath; the player name is one of the game's own default names.
PLAYER = "Alex"
SPACING = 1024  # blocks between two pictures' origins


def load(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def wanted_items(listed):
    wiki = load("wiki", ROOT / "scripts/wiki.py")
    errors = wiki.Errors()
    facts = wiki.Facts(ROOT, errors)
    if errors:
        raise SystemExit("the mod's data cannot be read:\n" + "\n".join(errors))
    ids = {f"trunkline:{name}" for name in facts.items}
    for recipe in facts.recipes:
        ids.add(recipe["result"])
        ids.update(full for full in recipe["grid"] if full)
    pictured = {entry["id"].replace("/", ":", 1) for entry in listed if entry["kind"] == "item"}
    for full in sorted(ids - pictured):
        print(f"warning: {full} is not in wiki/pictures.json; add its line, or the wiki build rejects the file")
    return sorted(ids | pictured)


class Lock:
    """The one heavy job at a time: a directory which whoever runs a game or a build holds."""

    def __init__(self):
        inside = ROOT.parent.name == "wt" and ROOT.parent.parent.name == ".work"
        self.path = (ROOT.parent.parent if inside else ROOT / ".work") / "heavy.lock"

    def __enter__(self):
        self.path.parent.mkdir(parents=True, exist_ok=True)
        told = False
        while True:
            try:
                self.path.mkdir()
                break
            except FileExistsError:
                if not told:
                    print("waiting for .work/heavy.lock", flush=True)
                    told = True
                time.sleep(10)
        (self.path / "owner").write_text(f"wiki_pictures.py pid {os.getpid()}\n")
        return self

    def __exit__(self, *error):
        (self.path / "owner").unlink(missing_ok=True)
        self.path.rmdir()


class Client:
    def __init__(self, session, loader):
        base = session.base
        launch = json.loads((ROOT / loader / "build/client-drive/launch.json").read_text())
        self.directory = session.WORK / "wiki"
        self.drive = self.directory / "drive"
        # A throwaway directory of this script's own: no world, picture or command is carried over.
        shutil.rmtree(self.directory, ignore_errors=True)
        self.drive.mkdir(parents=True)
        (self.directory / "options.txt").write_text("".join(f"{line}\n" for line in (
            "onboardAccessibility:false", "pauseOnLostFocus:false", "tutorialStep:none", "soundCategory_master:0.0",
            "soundCategory_music:0.0", "narrator:0", "enableVsync:false", "maxFps:30", "renderDistance:16",
            'renderClouds:"false"', "bobView:false", "gamma:0.8", "fov:0.0", "guiScale:3", "showSubtitles:false")))
        config = self.directory / "config/voicechat"
        config.mkdir(parents=True)
        (config / "voicechat-client.properties").write_text("config_version=1\nonboarding_finished=true\nmuted=true\n")
        classpath = [p for p in launch["classpath"] if "simple-voice-chat" not in pathlib.Path(p).name]
        jvm, program = session.launch_arguments(launch, self.directory)
        command = [base.java_binary(), *jvm, "-Xmx2G", f"-Dtrunkline.drive={self.drive}", "-cp",
                   os.pathsep.join(classpath), launch["main"], *program, "--username", PLAYER, "--gameDir",
                   str(self.directory)]
        with open(self.directory / "console.log", "w") as out:
            self.process = subprocess.Popen(command, cwd=self.directory, stdin=subprocess.DEVNULL, stdout=out,
                                            stderr=subprocess.STDOUT)
        print(f"client pid {self.process.pid}; log {self.directory / 'console.log'}", flush=True)

    def do(self, *commands, seconds=300):
        """Sends commands to the harness and returns its reply; raises on a failed command."""
        stamp = f"{time.time_ns()}"
        temporary = self.drive / f"{stamp}.tmp"
        temporary.write_text("".join(f"{command}\n" for command in commands))
        temporary.rename(self.drive / f"{stamp}.cmd")
        reply = self.drive / f"{stamp}.out"
        deadline = time.time() + seconds
        while not reply.exists():
            if self.process.poll() is not None:
                raise SystemExit(f"the client ended with status {self.process.returncode}; see its console.log")
            if time.time() > deadline:
                raise SystemExit("no reply from the client")
            time.sleep(0.2)
        text = reply.read_text()
        reply.unlink()
        if any(line.startswith("ERROR ") for line in text.splitlines()):
            raise RuntimeError(text.strip())
        return text

    def open_world(self):
        deadline = time.time() + 600
        while "title" not in self.do("wiki status", seconds=600):
            if time.time() > deadline:
                raise SystemExit("the client never reached the title screen")
            time.sleep(2)
        self.do("size 1280 720", "wiki world")
        while "in-world" not in self.do("wiki status", seconds=600):
            if time.time() > deadline:
                raise SystemExit("the world never opened")
            time.sleep(2)
        self.do("wait 60", "wiki setup", "hidegui true")

    def stop(self):
        """Only the process this script started."""
        if self.process.poll() is None:
            try:
                self.do("quit", seconds=30)
                self.process.wait(timeout=60)
            except BaseException:  # also "no reply" and an ended client
                self.process.terminate()
                self.process.wait(timeout=30)


def install(client, computer, folder):
    """Copies a folder of examples/ to /pkg/<folder> on the computer with this id (the servers are not in the jar)."""
    worlds = sorted((client.directory / "saves").iterdir(), key=lambda each: each.stat().st_mtime)
    target = worlds[-1] / "computercraft/computer" / str(computer) / "pkg" / folder
    shutil.copytree(ROOT / "examples" / folder, target, dirs_exist_ok=True,
                    ignore=shutil.ignore_patterns("tests"))


def put(client, computer, source, target):
    """Copies a file of wiki/shots onto the computer with this id."""
    worlds = sorted((client.directory / "saves").iterdir(), key=lambda each: each.stat().st_mtime)
    path = worlds[-1] / "computercraft/computer" / str(computer) / target.lstrip("/")
    path.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(WIKI / "shots" / source, path)


def town(client):
    """Builds the town of wiki/shots/town around the origin, as a data pack function: much faster than one command
    at a time, and a tree which does not fit is simply left out."""
    builder = load("build_town", WIKI / "shots/town/build_town.py")
    commands = []

    def place(x, y, z, block, to=None):
        if to is None:
            commands.append(f"setblock ~{x} ~{y} ~{z} {block}")
        else:
            commands.append(f"fill ~{x} ~{y} ~{z} ~{to[0]} ~{to[1]} ~{to[2]} {block}")

    builder.build(place)
    builder.backdrop(commands.append)
    worlds = sorted((client.directory / "saves").iterdir(), key=lambda each: each.stat().st_mtime)
    pack = worlds[-1] / "datapacks/pictures"
    (pack / "data/pictures/function").mkdir(parents=True, exist_ok=True)
    (pack / "pack.mcmeta").write_text(json.dumps({"pack": {"pack_format": 48, "description": "Picture town"}}))
    (pack / "data/pictures/function/town.mcfunction").write_text("\n".join(commands + ["return 1"]) + "\n")
    client.do("wiki cmd reload", "wait 100", "wiki cmd function pictures:town", "wait 100", seconds=600)


def photo(client, ident):
    """A full-size view: the game's own screenshot key, then 1920x1080 in scene/ of the client's results."""
    client.do("press f2", "wait 40")
    shot = max((client.directory / "screenshots").glob("*.png"), key=lambda each: each.stat().st_mtime)
    target = client.drive / "scene" / f"{ident}.png"
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(shot, target)


def play(client, commands):
    """One file of wiki/shots. "install", "put", "town" and "photo" lines are done here."""
    batch = []
    for line in commands:
        words = line.split()
        if words[0] in ("town", "install", "put", "photo"):
            if batch:
                client.do(*batch, seconds=1800)
            batch = []
            if words[0] == "town":
                town(client)
            elif words[0] == "install":
                for folder in words[2:]:
                    install(client, int(words[1]), folder)
            elif words[0] == "put":
                put(client, int(words[1]), words[2], words[3])
            else:
                photo(client, words[1])
        else:
            batch.append(line)
    if batch:
        client.do(*batch, seconds=1800)


def compress(path):
    """Scenes are mostly grass noise: smaller and in 256 colours. Without Pillow the file is left as it is."""
    try:
        from PIL import Image
    except ImportError:
        print(f"warning: Pillow is missing; {path.name} is not compressed")
        return
    with Image.open(path) as picture:
        small = picture.convert("RGB")
    # The website's views keep their size; the wiki's are shown small.
    size = 1920 if path.name.startswith("site-") else 960
    small.thumbnail((size, size), Image.LANCZOS)
    small.quantize(256, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.FLOYDSTEINBERG).save(path, optimize=True)


def keep(client, kind, ident):
    """Copies one result of the client to wiki/images/."""
    source = client.drive / kind / f"{ident}.png"
    if not source.is_file():
        return False
    target = WIKI / "images" / kind / f"{ident}.png"
    target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(source, target)
    if kind == "scene":
        compress(target)
    return True


def update_notice():
    """Lists every render of another's item in images/NOTICE.md."""
    notice = WIKI / "images/NOTICE.md"
    text = notice.read_text(encoding="utf-8")
    owners = {"minecraft": "Mojang", "computercraft": "CC: Tweaked authors"}
    lines = []
    for file in sorted((WIKI / "images/item").glob("*/*.png")):
        mod = file.parent.name
        relative = f"item/{mod}/{file.name}"
        if mod != "trunkline" and f"- {relative}:" not in text:
            lines.append(f"- {relative}: {owners.get(mod, mod + ' authors')}\n")
    if lines:
        notice.write_text(text.rstrip("\n") + "\n\n" + "".join(lines), encoding="utf-8")


def read_script(path):
    """The commands of one file of wiki/shots, and the (kind, id) pictures it takes."""
    commands = [line.strip() for line in path.read_text(encoding="utf-8").splitlines()]
    commands = [line for line in commands if line and not line.startswith("#")]
    words = [line.split() for line in commands]
    taken = [(word[2], word[3]) for word in words if word[:2] == ["wiki", "shot"]]
    return commands, taken + [("scene", word[1]) for word in words if word[0] == "photo"]


def take(client, items, scripts):
    failed = []
    client.open_world()
    if items:
        reply = client.do("wiki items " + " ".join(items), seconds=600)
        for full in items:
            if f"MISSING {full}" in reply.splitlines() or not keep(client, "item", full.replace(":", "/", 1)):
                failed.append(full)
        update_notice()
    for number, (script, commands, pictures) in enumerate(scripts, 1):
        print(f"running {script.name}", flush=True)
        try:
            # Closing what the last file left open, then a fresh, empty origin (a file may choose its own).
            if "screen=none" not in client.do("screen"):
                client.do("press escape", "wait 10")
            client.do("scale 3", "size 1280 720", "hidegui true", f"wiki origin {number * SPACING} 0", "wait 100")
            play(client, commands)
        except RuntimeError as error:
            failed.append(f"{script.name}: {error}")
        for kind, ident in pictures:
            if keep(client, kind, ident):
                print(f"{kind} {ident}", flush=True)
            else:
                failed.append(f"{kind}:{ident} (no picture was written by {script.name})")
    return failed


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--loader", choices=("fabric", "neoforge"), default="fabric")
    parser.add_argument("--only", choices=("items", "scene", "screen"))
    parser.add_argument("--id", nargs="+", default=[], help="only these pictures (items as mod/name)")
    parser.add_argument("--no-build", action="store_true", help="use the launch file of the last build")
    options = parser.parse_args()

    listed = json.loads((WIKI / "pictures.json").read_text(encoding="utf-8"))["pictures"]
    items = wanted_items(listed) if options.only in (None, "items") else []
    if options.id:
        items = [full for full in items if full.replace(":", "/", 1) in options.id]
    wanted = [(entry["kind"], entry["id"]) for entry in listed
              if entry["kind"] != "item" and options.only in (None, entry["kind"])
              and (not options.id or entry["id"] in options.id)]
    scripts, taken = [], set()
    for script in sorted((WIKI / "shots").glob("*.txt")):
        commands, pictures = read_script(script)
        taken.update(pictures)
        if any(picture in wanted for picture in pictures):
            # A file may take more than the wiki lists: only what is listed is kept.
            listed_too = [p for p in pictures if any((e["kind"], e["id"]) == p for e in listed)]
            scripts.append((script, commands, listed_too))
    unscripted = [f"{kind}:{ident}" for kind, ident in wanted if (kind, ident) not in taken]
    if unscripted:
        print(f"{len(unscripted)} listed pictures are taken by no file of wiki/shots:\n  " + "\n  ".join(unscripted))
    if not items and not scripts:
        raise SystemExit("nothing to take")

    session = load("session", ROOT / "scripts/client-test/session.py")
    session.base.exit_on_terminate()
    session.use(options.loader)
    with Lock():
        if not options.no_build:
            subprocess.run([str(ROOT / "gradlew"), "--max-workers=4", ":core:jar", ":luabridge:jar",
                            f":{options.loader}:clientDriveLaunch"],
                           cwd=ROOT, check=True)
        client = Client(session, options.loader)
        try:
            failed = take(client, items, scripts)
        finally:
            client.stop()
    if failed:
        print(f"{len(failed)} pictures failed:\n  " + "\n  ".join(failed))
    return 1 if failed or unscripted else 0


if __name__ == "__main__":
    sys.exit(main())
