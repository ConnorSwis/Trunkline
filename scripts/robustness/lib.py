"""Shared plumbing of the failure tests. Reuses the server handling of scripts/server-test.

Every script takes `--loader fabric|neoforge` (default fabric); build first: scripts/build.sh
"""
import gzip
import io
import json
import pathlib
import random
import shutil
import socket
import struct
import sys
import time

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / "scripts" / "server-test"))
import run as h  # noqa: E402  (scripts/server-test/run.py)
import scenario  # noqa: E402

DRIVE = ROOT / "testing/lua-tests/src/test/resources/support/drive.lua"
Y = -60
results = []


def free_port():
    while True:
        port = random.randint(26001, 60000)
        with socket.socket() as probe:
            if probe.connect_ex(("127.0.0.1", port)) != 0:
                return port


def setup(phase):
    """Points the server-test harness at the loader asked for, and at a server directory, ports and report
    directory of this phase."""
    h.set_loader(h.loader_argument())
    if len(sys.argv) > 1:
        raise SystemExit(f"unknown arguments {sys.argv[1:]}; only --loader fabric|neoforge")
    h.SERVER = directory(phase)
    h.REPORTS = ROOT / "reports" / "robustness" / h.LOADER / phase
    shutil.rmtree(h.REPORTS, ignore_errors=True)
    h.REPORTS.mkdir(parents=True)
    h.SERVER.parent.mkdir(parents=True, exist_ok=True)
    h.GAME_PORT, h.RCON_PORT = free_port(), free_port()


def directory(phase):
    return ROOT / ".work" / "robust" / h.LOADER / phase


def jar():
    return h.mod_jar()


def helper():
    return h.helper_jar()


def check(name, ok, detail=""):
    """Records a result and goes on: a failure is a finding, not the end of the run."""
    results.append({"check": name, "ok": bool(ok), "detail": h.sanitise(str(detail))[:1500]})
    h.log(f"{'PASS' if ok else 'FAIL'}: {name}" + (f"  ({str(detail)[:600]})" if detail else ""))
    return bool(ok)


def note(name, detail):
    """A measurement or observation which is neither a pass nor a fail."""
    results.append({"check": name, "ok": None, "detail": h.sanitise(str(detail))[:3000]})
    h.log(f"NOTE: {name}: {str(detail)[:800]}")


def finish():
    (h.REPORTS / "results.json").write_text(json.dumps(results, indent=2) + "\n")
    if (h.SERVER / h.MARKER).exists():
        h.write_properties("")
    h.log(f"{sum(r['ok'] is True for r in results)} passed, {sum(r['ok'] is False for r in results)} failed, "
          f"{sum(r['ok'] is None for r in results)} notes")


def stop_all():
    for server in h.Server.started:
        server.cleanup()
    for console in h.REPORTS.glob("server-run*.log"):
        # Kept as evidence: *.log is ignored by git, and only the lines that say something are wanted.
        lines = [line for line in console.read_text(errors="replace").splitlines()
                 if any(word in line for word in ("/ERROR", "/FATAL", "/WARN", "Done (", "trunkline", "Trunkline",
                                                  "Exception", "Caused by", "\tat dev."))]
        console.with_suffix(".txt").write_text(h.sanitise("\n".join(lines[:400])) + "\n")
        console.unlink()


def kill(server):
    """SIGKILL of the server process this run started, as a power cut or an OOM killer would do."""
    server.process.kill()
    server.process.wait()
    if server.rcon:
        server.rcon.socket.close()
    server.cleanup()
    h.log(f"server run {server.run} SIGKILLed, pid {server.process.pid}")


def send_only(server, command):
    """Sends a command and does not wait, so that the server can be killed while it runs."""
    body = struct.pack("<ii", 8, 2) + command.encode() + b"\0\0"
    server.rcon.socket.sendall(struct.pack("<i", len(body)) + body)


def errors(server_text):
    return [line for line in server_text.splitlines()
            if ("/ERROR]" in line or "/FATAL]" in line or ("Exception" in line and "trunkline" in line.lower()))
            and not any(e in line for e in h.EXPECTED_ERRORS)]


def loaded(server, position, dim=None):
    prefix = f"execute in {dim} run " if dim else ""
    h.wait(lambda: "not loaded" not in server.rcon.command(f"{prefix}setblock {position} minecraft:air keep"), 90,
           f"chunk of {position}", server.process)


def forceload(server, x1, z1, x2, z2, dim=None):
    prefix = f"execute in {dim} run " if dim else ""
    server.rcon.command(f"{prefix}forceload add {x1} {z1} {x2} {z2}")
    for x, z in ((x1, z1), (x2, z2)):
        loaded(server, f"{x} 100 {z}", dim)


def put(server, x, y, z, block, dim=None):
    prefix = f"execute in {dim} run " if dim else ""
    answer = server.rcon.command(f"{prefix}setblock {x} {y} {z} {block}")
    if not answer.startswith("Changed the block"):
        raise AssertionError(f"setblock {x} {y} {z} {block}: {answer}")


def in_graph(server, x, y, z, dim=None):
    """Whether the network holds a node or rack there, asked through /trunkline diagnose."""
    prefix = f"execute in {dim} run " if dim else ""
    answer = server.rcon.command(f"{prefix}trunkline diagnose {x} {y} {z}")
    if "not loaded" in answer or "Unknown" in answer or "Incorrect" in answer or "unavailable" in answer.lower():
        raise AssertionError(f"diagnose {x} {y} {z}: {answer}")
    return "no trunkline device" not in answer.lower() and "not part of the network" not in answer.lower()


class Bench(scenario.Scenario):
    """Computers driven by scripts/server-test/remote.lua: each step is a piece of Lua with its printed answer."""

    def __init__(self, server):
        super().__init__(h, server)
        self.evidence = h.REPORTS / "evidence"
        self.evidence.mkdir(exist_ok=True)

    def save(self, name, text):
        if not name.startswith("None"):
            super().save(name, text)

    def install(self, name, computer_id, files=None):
        self.ids[name] = computer_id
        directory = h.disk(computer_id)
        (directory / "remote").mkdir(parents=True, exist_ok=True)
        shutil.copy(DRIVE, directory / "remote" / "drive.lua")
        shutil.copy(h.HERE / "remote.lua", directory / "startup.lua")
        for path, text in (files or {}).items():
            (directory / path).write_text(text)

    def computer(self, name, x, y, z, kind="computer_advanced", extra="", dim=None):
        put(self.server, x, y, z, f"computercraft:{kind}{{ComputerId:{self.ids[name]},On:1b{extra}}}", dim)

    def reset_steps(self, server):
        """After a kill: drops steps which were in flight, so that they do not run a second time."""
        self.server = server
        for name in self.ids:
            directory = self.disk(name) / "remote"
            for pending in list(directory.glob("*.lua")):
                if pending.stem.isdigit() and not pending.with_suffix(".out").exists():
                    pending.unlink()
            done = 0
            while (directory / f"{done + 1}.out").exists():
                done += 1
            self.sent[name] = done

    def ask(self, name, code, seconds=60):
        return self.do(name, code, seconds=seconds)

    def until(self, name, code, predicate, seconds=60, what="the answer"):
        last = [None]

        def poll():
            last[0] = self.ask(name, code)
            return predicate(last[0]) and (last[0] or True)

        return h.wait(poll, seconds, what, self.server.process)


# ------------------------------------------------------------------ NBT, enough to read and rewrite trunkline.dat

END, BYTE, SHORT, INT, LONG, FLOAT, DOUBLE, BYTES, STRING, LIST, COMPOUND, INTS, LONGS = range(13)
_FIXED = {BYTE: ">b", SHORT: ">h", INT: ">i", LONG: ">q", FLOAT: ">f", DOUBLE: ">d"}


def _text(stream):
    return stream.read(struct.unpack(">H", stream.read(2))[0]).decode()


def _payload(stream, kind):
    if kind in _FIXED:
        return struct.unpack(_FIXED[kind], stream.read(struct.calcsize(_FIXED[kind])))[0]
    if kind == STRING:
        return _text(stream)
    if kind in (BYTES, INTS, LONGS):
        count, = struct.unpack(">i", stream.read(4))
        code = {BYTES: "b", INTS: "i", LONGS: "q"}[kind]
        return list(struct.unpack(f">{count}{code}", stream.read(count * struct.calcsize(code))))
    if kind == LIST:
        element, count = struct.unpack(">bi", stream.read(5))
        return [element, [_payload(stream, element) for _ in range(count)]]
    out = {}
    while True:
        child = stream.read(1)[0]
        if child == END:
            return out
        name = _text(stream)
        out[name] = [child, _payload(stream, child)]


def _write(out, kind, value):
    def text(s):
        raw = s.encode()
        out.write(struct.pack(">H", len(raw)) + raw)

    if kind in _FIXED:
        out.write(struct.pack(_FIXED[kind], value))
    elif kind == STRING:
        text(value)
    elif kind in (BYTES, INTS, LONGS):
        code = {BYTES: "b", INTS: "i", LONGS: "q"}[kind]
        out.write(struct.pack(f">i{len(value)}{code}", len(value), *value))
    elif kind == LIST:
        out.write(struct.pack(">bi", value[0], len(value[1])))
        for element in value[1]:
            _write(out, value[0], element)
    else:
        for name, (child, payload) in value.items():
            out.write(bytes([child]))
            text(name)
            _write(out, child, payload)
        out.write(b"\0")


def read_nbt(path):
    stream = io.BytesIO(gzip.decompress(pathlib.Path(path).read_bytes()))
    kind = stream.read(1)[0]
    _text(stream)
    return _payload(stream, kind)


def write_nbt(path, root):
    out = io.BytesIO()
    out.write(bytes([COMPOUND]) + b"\0\0")
    _write(out, COMPOUND, root)
    pathlib.Path(path).write_bytes(gzip.compress(out.getvalue()))


def network_of(root):
    return root["data"][1]["network"][1]


def dat(world="world"):
    return h.SERVER / world / "data" / "trunkline.dat"


def readable(path):
    """'ok', or why the file is not a whole gzip NBT file."""
    try:
        read_nbt(path)
        return "ok"
    except Exception as e:  # a truncated file fails in several ways
        return f"{type(e).__name__}: {e}"
