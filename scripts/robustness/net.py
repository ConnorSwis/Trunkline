"""A small network built by command: one router, a copper run, two computers on interfaces and a registry node."""
import lib
from lib import h

Y = lib.Y


class Small:
    def __init__(self, server, bench=None, x=0, z=0, first_id=100):
        self.server, self.x, self.z = server, x, z
        self.bench = bench or lib.Bench(server)
        self.first_id = first_id

    def build(self, files=None, rack=True):
        x, z, s = self.x, self.z, self.server
        lib.forceload(s, x - 4, z - 4, x + 20, z + 8)
        lib.put(s, x, Y, z, "trunkline:router")
        for i in range(1, 8):
            lib.put(s, x + i, Y, z, "trunkline:copper_cable")
        lib.put(s, x + 8, Y, z, "trunkline:registry_node")
        for name, at, offset in (("a", 2, 0), ("b", 5, 1)):
            lib.put(s, x + at, Y + 1, z, "trunkline:network_interface")
            self.bench.install(name, self.first_id + offset, (files or {}).get(name))
            self.bench.computer(name, x + at, Y + 1, z - 1)
        if rack:
            lib.put(s, x + 3, Y, z + 1, "trunkline:server_rack")
        return self

    def address(self, name, seconds=60):
        return self.bench.until(name, "local i = trunkline.interfaces().eth0 return i and i.address or ''",
                                lambda a: a.startswith("192.168."), seconds, f"an address on {name}")
