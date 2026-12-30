"""The town of the load test: where everything stands, the same for the same size, built by command over RCON.

One street holds ten houses. West end: the street's provider router (access role, carrier tier); the street copper
runs east from it, a fibre stub west of it joins a fibre spine along all streets, a radio tower stands on its south
side and on top of a riser a switch with the web server's computer, a fax machine and a locker. Each house hangs off
the street by one cable: a home router (every second one managed by the provider), a switch, patch cable, a network
interface with a computer, and a Wi-Fi access point with a password.
"""
import json
import pathlib
import shutil

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[1]

SIZES = {"small": 1, "medium": 5, "large": 20}
HOUSES = 10
X0, Y, Z0 = 8000, -60, 8000
STREET = 16
SPACING = 6
WALK_WEST, WALK_EAST = X0 + 2, X0 + 4 + SPACING * HOUSES


class Town:
    def __init__(self, size):
        self.streets = SIZES[size]
        self.houses = self.streets * HOUSES
        # computer id -> (role, position)
        self.computers = {}

    # ---- positions (1-based house n, 0-based street s) ----

    def z(self, street):
        return Z0 + street * STREET

    def house(self, n):
        street, index = divmod(n - 1, HOUSES)
        return X0 + 4 + index * SPACING, self.z(street)

    def street_router(self, s):
        return f"{X0} {Y} {self.z(s)}"

    def home_router(self, n):
        x, z = self.house(n)
        return f"{x} {Y} {z + 2}"

    def interface(self, n):
        x, z = self.house(n)
        return f"{x} {Y} {z + 5}"

    def computer_at(self, n):
        x, z = self.house(n)
        return f"{x} {Y} {z + 6}"

    def fax(self, s):
        return f"{X0 + 1} {Y + 2} {self.z(s)}"

    def locker(self, s):
        return f"{X0 - 1} {Y + 2} {self.z(s)}"

    def plan(self):
        for n in range(1, self.houses + 1):
            self.computers[n] = ("client", self.computer_at(n))
        for s in range(self.streets):
            self.computers[1000 + s] = ("web", f"{X0} {Y + 2} {self.z(s) - 2}")
        self.computers[2000] = ("exchange", f"{X0} {Y + 2} {self.z(0) + 2}")
        return self.computers

    def disks(self, disk):
        """The computers' files, before the server has seen them."""
        for number, (role, _) in self.plan().items():
            directory = disk(number)
            directory.mkdir(parents=True, exist_ok=True)
            shutil.copy(HERE / "node.lua", directory / "startup.lua")
            (directory / "role.json").write_text(json.dumps({"role": role}))
            if role == "exchange":
                shutil.copytree(ROOT / "examples" / "exchange", directory / "pkg" / "exchange", dirs_exist_ok=True)
                (directory / "etc").mkdir(exist_ok=True)
                (directory / "etc" / "pbxd.cfg").write_text(
                    '{ domain = "town.craft", signup = { enabled = true, first = 1000, last = 9999, '
                    "perAddress = 16 } }")

    # ---- building ----

    def build(self, command, setblock, wait):
        """command(text) -> answer; setblock(position, block) fails unless the block changed."""
        west, east = X0 - 2, X0 + 4 + SPACING * HOUSES
        north, south = self.z(0) - 8, self.z(self.streets - 1) + STREET
        # forceload takes at most 256 chunks at once.
        for z in range(north, south, 64):
            command(f"forceload add {west - 8} {z} {east + 8} {min(south, z + 63)}")
        for s in range(self.streets):
            wait(f"{east} {Y} {self.z(s) + 10}")
        for gamerule in ("doDaylightCycle false", "doWeatherCycle false", "doMobSpawning false"):
            command(f"gamerule {gamerule}")
        fiber, copper = "trunkline:fiber_cable", "trunkline:copper_cable"
        command(f"fill {X0 - 2} {Y} {self.z(0)} {X0 - 2} {Y} {self.z(self.streets - 1)} {fiber}")
        for s in range(self.streets):
            z = self.z(s)
            setblock(f"{X0 - 1} {Y} {z}", fiber)
            setblock(self.street_router(s), "trunkline:router")
            command(f"trunklinetest load owner {self.street_router(s)} provider")
            command(f"trunklinetest load settings {self.street_router(s)} role=access tier=carrier")
            command(f"fill {X0 + 1} {Y} {z} {X0 + 4 + SPACING * (HOUSES - 1)} {Y} {z} {copper}")
            setblock(f"{X0} {Y} {z + 1}", "trunkline:radio_tower")
            command(f"trunklinetest load settings {X0} {Y} {z + 1} channel=town{s}")
            setblock(f"{X0} {Y + 1} {z}", copper)
            setblock(f"{X0} {Y + 2} {z}", "trunkline:network_switch")
            setblock(f"{X0} {Y + 2} {z - 1}", "trunkline:network_interface")
            setblock(self.fax(s), "trunkline:fax_machine")
            setblock(self.locker(s), "trunkline:pickup_locker")
            command(f"trunklinetest load owner {self.locker(s)} p{s * HOUSES + 1}")
            command(f"item replace block {self.fax(s)} container.1 with minecraft:paper 64")
            command(f"item replace block {self.fax(s)} container.2 with minecraft:black_dye 64")
        setblock(f"{X0} {Y} {self.z(0) - 1}", "trunkline:registry_node")
        setblock(f"{X0} {Y + 2} {self.z(0) + 1}", "trunkline:network_interface")
        for n in range(1, self.houses + 1):
            x, z = self.house(n)
            setblock(f"{x} {Y} {z + 1}", copper)
            setblock(self.home_router(n), "trunkline:router")
            command(f"trunklinetest load owner {self.home_router(n)} p{n}")
            setblock(f"{x} {Y} {z + 3}", "trunkline:network_switch")
            setblock(f"{x} {Y} {z + 4}", "trunkline:patch_cable")
            setblock(self.interface(n), "trunkline:network_interface")
            setblock(f"{x - 1} {Y} {z + 3}", "trunkline:access_point")
            command(f"trunklinetest load settings {x - 1} {Y} {z + 3} ssid=home{n} key=housekey{n}")
            if n % 2 == 0:
                command(f"trunklinetest load managed {self.home_router(n)} customer{n}pass")
        for number, (_, position) in self.computers.items():
            setblock(position, f"computercraft:computer_advanced{{ComputerId:{number},On:1b}}")

    def walking_pack(self, world):
        """A data pack which walks the stand-ins tagged "walk" up and down their street, a little every tick."""
        pack = world / "datapacks" / "loadwalk"
        tick = pack / "data" / "minecraft" / "tags" / "function"
        step = pack / "data" / "loadwalk" / "function"
        tick.mkdir(parents=True)
        step.mkdir(parents=True)
        (pack / "pack.mcmeta").write_text('{"pack":{"pack_format":48,"description":"load test walkers"}}')
        (tick / "tick.json").write_text('{"values":["loadwalk:step"]}')
        band = "y=-64,z=0,dy=64,dz=1000000"
        (step / "step.mcfunction").write_text("\n".join([
            "execute as @a[tag=walk,tag=!back] at @s run tp @s ~0.2 ~ ~",
            "execute as @a[tag=walk,tag=back] at @s run tp @s ~-0.2 ~ ~",
            f"tag @a[tag=walk,tag=!back,x={WALK_EAST},dx=500,{band}] add back",
            f"tag @a[tag=back,x={WALK_WEST - 500},dx=500,{band}] remove back",
        ]) + "\n")

    def join(self, first, last):
        """The driver operation which puts stand-ins first..last in front of their houses, all in one tick."""
        return f"join {first} {last} {X0 + 4} {Y} {Z0 + 8} {SPACING} {STREET} {HOUSES}"
