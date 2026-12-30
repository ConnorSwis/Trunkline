"""The demonstration on a server of the failure tests, with one player who has a phone on its network. Used by
diskfull.py and interrupted.py."""
import re
import shutil

import lib
from lib import h
import commerce
import crash


class Town:
    def __init__(self, server):
        self.s = lib.scenario.Scenario(h, server)
        shutil.rmtree(self.s.evidence, ignore_errors=True)
        self.s.evidence.mkdir(parents=True)
        self.story = commerce.Commerce(self.s)

    def build(self):
        s = self.s
        origin = commerce.ORIGIN
        s.command(f"forceload add {origin[0] - 2} {origin[2] - 1} {origin[0] + 23} {origin[2] + 24}")
        h.wait(lambda: "not loaded" not in s.command(f"setblock {commerce.at((6, 6, 6))} minecraft:air"), 90,
               "chunks", s.server.process)
        built = s.command(f"trunkline demo build {commerce.at((0, 0, 0))}")
        found = re.search(r"with (\S+) and (\S+)\. ", built)
        if not found:
            raise AssertionError(f"demo build: {built}")
        s.north, s.south = found.group(1), found.group(2)
        lines, _ = s.wait_ready("the demonstration")
        s.ids = {name: int(re.search(r"computer (\d+)", detail).group(1))
                 for name, (_, detail) in lines.items() if detail.startswith("computer ")}
        s.remotes = ("diag",)
        s.install_remotes()

    def restarted(self, server):
        """The same world on a new server process; steps which were in flight are dropped."""
        self.s.server = server
        self.s.wait_ready("the demonstration to come back")
        directory = self.s.disk("diag") / "remote"
        done = 0
        while (directory / f"{done + 1}.out").exists():
            done += 1
        for pending in directory.glob("*.lua"):
            if pending.stem.isdigit() and int(pending.stem) > done:
                pending.unlink()
        self.s.sent["diag"] = done

    def phone(self):
        """A player with a phone on the demonstration's network; a player who is already there is used as it is."""
        story = self.story
        if "network=Trunkline-Demo" not in story.test("cell cora screen"):
            story.join("cora")
            story.phone("cora", "join Trunkline-Demo")
        return story.screen("cora", "network=Trunkline-Demo.*address=1", "cora's phone on the network")

    def books(self):
        """What must never change by accident: the owners of the two domains."""
        return crash.domain_keys(self.s)


def data_files(world):
    """Every data file of the mod in a world, the split ones included."""
    data = world / "data"
    if not data.is_dir():
        return []
    # trunkline_demo.dat belongs to the test-only helper mod which builds the demonstration.
    return sorted([*(p for p in data.glob("trunkline*.dat") if p.name != "trunkline_demo.dat"),
                   *(data / "trunkline").rglob("*.dat")])


def unreadable(world):
    return {p.name: why for p in data_files(world) if (why := lib.readable(p)) != "ok"}
