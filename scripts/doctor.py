#!/usr/bin/env python3
"""Says what this machine lacks for building and testing Trunkline, and how to get it. Changes nothing.

Usage: doctor.py     Exit status 1 if something the quick checks need is missing. Standard library only.
"""
import os
import pathlib
import re
import shutil
import socket
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
bad = 0


def say(state, what, detail=""):
    global bad
    bad += state == "MISSING"
    print(f"{state:8} {what}" + (f": {detail}" if detail else ""))


def output(*command):
    try:
        done = subprocess.run(command, text=True, capture_output=True, timeout=60)
    except (OSError, subprocess.TimeoutExpired):
        return ""
    return done.stdout + done.stderr


def jdks():
    """Major versions of the JDKs which Gradle can find on this machine."""
    homes = [os.environ.get(name) for name in os.environ if re.fullmatch(r"JAVA_HOME(_\w+)?", name)]
    for folder in ("/Library/Java/JavaVirtualMachines", "/usr/lib/jvm", "~/.sdkman/candidates/java", "~/.gradle/jdks"):
        base = pathlib.Path(folder).expanduser()
        homes += [p / "Contents/Home" if (p / "Contents/Home").is_dir() else p for p in base.glob("*")]
    found = set()
    for home in filter(None, homes):
        release = pathlib.Path(home) / "release"
        match = release.is_file() and re.search(r'JAVA_VERSION="(\d+)', release.read_text(errors="replace"))
        if match:
            found.add(int(match.group(1)))
    return found


def main():
    versions = jdks()
    for wanted, why in ((21, "compiles and runs the mod"), (25, "runs the Gradle daemon")):
        say("ok" if wanted in versions else "MISSING", f"JDK {wanted}", why if wanted in versions else
            f"{why}; install Temurin {wanted} (https://adoptium.net)")
    say("ok" if sys.version_info >= (3, 11) else "MISSING", "Python 3.11 or newer", sys.version.split()[0])
    node = re.search(r"v(\d+)\.(\d+)", output("node", "-v"))
    new_enough = bool(node) and (int(node[1]), int(node[2])) >= (22, 19)
    say("ok" if new_enough else "MISSING", "Node 22.19 or newer", node[0] if node else "for targets mcp and web")
    if new_enough and (ROOT / "testing/web/node_modules").is_dir():
        browser = output("node", "-e", "console.log(require(process.argv[1]).chromium.executablePath())",
                         str(ROOT / "testing/web/node_modules/playwright-core")).strip()
        say("ok" if pathlib.Path(browser).is_file() else "MISSING", "Chromium for Playwright",
            "for target web" if pathlib.Path(browser).is_file() else
            "for target web (npx --prefix testing/web playwright-core install chromium)")
    say("ok" if shutil.which("magick") else "MISSING", "ImageMagick", "for targets docs and web (brew install imagemagick)")
    for tool, why in (("ruff", "undefined and unused names in Python"), ("shellcheck", "shell scripts"),
                      ("gh", "CI results")):
        say("ok" if shutil.which(tool) else "optional", tool, why)
    say("ok" if os.environ.get("TRUNKLINE_ACCEPT_EULA") == "true" else "note", "TRUNKLINE_ACCEPT_EULA",
        "needed as `true` for targets neoforge and e2e; docs/STATUS.md says whether the owner accepts the EULA")
    free = shutil.disk_usage(ROOT).free // 2**30
    say("ok" if free >= 15 else "MISSING", f"{free} GB free on disk", "a full run in one worktree needs about 5 GB")
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as voice:
        try:
            voice.bind(("", 24454))
            say("ok", "UDP port 24454", "free for the voice chat mod")
        except OSError:
            say("note", "UDP port 24454", "in use: a Minecraft server is running, and GameTests with the voice mod "
                "will fail. Find it with `lsof -nP -iUDP:24454`; stop it only if you started it")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
