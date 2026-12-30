#!/usr/bin/env python3
"""A nearly full and a full disk, on a disk image of this test's own under .work/: the whole server folder lives
on the image and a filler file leaves 8 MB, 1 MB and then nothing free. The user's disk is never filled.

The server must stay up, refuse new things clearly, never shorten or empty what it already has, and start cleanly
once there is room again. macOS only (hdiutil); elsewhere it says so and does nothing.

Usage: diskfull.py [--loader fabric|neoforge]
"""
import errno
import os
import platform
import subprocess
import sys
import time

import lib
from lib import h, check, note
import town as towns

SIZE = "1024m"
MB = 1 << 20


def attach(image, mount):
    if not image.exists():
        subprocess.run(["hdiutil", "create", "-size", SIZE, "-type", "SPARSE", "-fs", "HFS+", "-volname",
                        "trunkline-full", str(image)], check=True)
    mount.mkdir(parents=True, exist_ok=True)
    subprocess.run(["hdiutil", "attach", "-nobrowse", "-mountpoint", str(mount), str(image)], check=True)


def fill(path, leave):
    """Grows the filler until only `leave` bytes are free on its volume."""
    with open(path, "ab") as out:
        while True:
            free = os.statvfs(path.parent).f_bavail * os.statvfs(path.parent).f_frsize
            step = min(free - leave, MB)
            if step <= 0:
                return free
            try:
                out.write(b"\1" * step)
                out.flush()
                os.fsync(out.fileno())
            except OSError as e:
                if e.errno != errno.ENOSPC:
                    raise
                return 0


def sizes(world):
    return {str(p.relative_to(world)): p.stat().st_size for p in towns.data_files(world)}


def activity(town, label):
    """A save, a new domain, a text and a payment-free page: each may be refused, none may break anything."""
    s, story = town.s, town.story
    s.command("save-all flush")
    answer = s.do("diag", f"""
        local ok, code, message = require('trunkline.registry').register('full-{label}.craft')
        return tostring(ok and true or false) .. ' ' .. tostring(code) .. ' ' .. tostring(message)""")
    note(f"{label}: a new domain", answer)
    note(f"{label}: a page on a phone", story.phone("cora", f"browse http://{s.north}/"))
    return answer


def main():
    lib.setup("diskfull")
    if platform.system() != "Darwin":
        note("disk full", "not measured: this test needs hdiutil (macOS)")
        lib.finish()
        return
    work = lib.ROOT / ".work" / "robust" / h.LOADER
    work.mkdir(parents=True, exist_ok=True)
    image, mount = work / "full.sparseimage", work / "mnt-full"
    attach(image, mount)
    try:
        h.SERVER = mount / "server"
        password = h.install(lib.jar(), [lib.helper()])
        server = h.Server(password, 1)
        town = towns.Town(server)
        town.build()
        town.s.command("save-all flush")
        books, world = town.books(), h.SERVER / "world"
        before = sizes(world)
        town.phone()
        for label, leave in (("8mb", 8 * MB), ("1mb", MB), ("none", 0)):
            free = fill(mount / "filler", leave)
            note(f"{label}: free bytes", free)
            # The free space is read at most every 30 seconds, and the call which asks still sees the old figure.
            time.sleep(32)
            # With nothing at all free the computer cannot even be handed a program: only the server is asked.
            if leave:
                activity(town, f"{label}-first")
                time.sleep(2)
                refused = activity(town, label)
                check(f"{label}: new things are refused while the reserve is used up", refused.startswith("false"),
                      refused)
            else:
                town.s.command("save-all flush")
            check(f"{label}: the server is still running", server.process.poll() is None)
            check(f"{label}: every data file is whole", not towns.unreadable(world), towns.unreadable(world))
            after = sizes(world)
            check(f"{label}: no data file vanished or became empty",
                  all(after.get(name, 0) > 0 for name in before), [n for n in before if not after.get(n)])
        (mount / "filler").unlink()
        town.s.command("save-all flush")
        server.stop()
        server.cleanup()
        server = h.Server(password, 2)
        town.restarted(server)
        check("with room again the world starts and the domain owners are unchanged", town.books() == books)
        check("every data file is whole after the restart", not towns.unreadable(world), towns.unreadable(world))
        town.phone()
        activity(town, "room")
        server.stop()
        server.cleanup()
    finally:
        # A run which broke off leaves the filler: without room nothing below could be written.
        (mount / "filler").unlink(missing_ok=True)
        try:
            lib.stop_all()
            lib.finish()
        finally:
            # Only the image this run attached; the sparse file goes too.
            subprocess.run(["hdiutil", "detach", str(mount)], check=False)
            image.unlink(missing_ok=True)
    sys.exit(any(r["ok"] is False for r in lib.results))


if __name__ == "__main__":
    main()
