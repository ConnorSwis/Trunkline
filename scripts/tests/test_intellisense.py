"""Asks the real Lua language server for completion and hover in the download for editors.

Skipped when there is no server: set LUA_LANGUAGE_SERVER, put lua-language-server on PATH, or install the VS Code
extension sumneko.lua. Run: python3 -m unittest scripts/tests/test_intellisense.py
"""
import glob
import json
import os
import queue
import re
import shutil
import subprocess
import tempfile
import threading
import time
import unittest
import zipfile
from pathlib import Path

REPO = Path(__file__).resolve().parents[2]
ZIP = REPO / "docs/api/generated/trunkline-lua-types.zip"
WAIT = 120  # seconds for the server to load the library


def find_server():
    named = os.environ.get("LUA_LANGUAGE_SERVER") or shutil.which("lua-language-server")
    if named:
        return named
    found = glob.glob(os.path.expanduser("~/.vscode/extensions/sumneko.lua-*/server/bin/lua-language-server"))
    return max(found, key=lambda p: [int(n) for n in re.findall(r"\d+", p)]) if found else None


class Client:
    def __init__(self, server, root: Path, scratch: Path):
        self.root, self.next, self.answers, self.diagnostics = root, 0, {}, {}
        self.process = subprocess.Popen([server, f"--logpath={scratch / 'log'}", f"--metapath={scratch / 'meta'}"],
                                        stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        self.inbox = queue.Queue()
        threading.Thread(target=self.read, daemon=True).start()
        self.request("initialize", {
            "processId": os.getpid(), "rootUri": root.as_uri(),
            "workspaceFolders": [{"uri": root.as_uri(), "name": root.name}],
            "capabilities": {"textDocument": {"completion": {"completionItem": {"snippetSupport": False}},
                                              "hover": {"contentFormat": ["markdown"]},
                                              "publishDiagnostics": {}}}})
        self.send({"method": "initialized", "params": {}})

    def read(self):
        out = self.process.stdout
        while True:
            length = 0
            while True:
                line = out.readline()
                if not line:
                    return
                if line == b"\r\n":
                    break
                name, _, value = line.partition(b":")
                if name.lower() == b"content-length":
                    length = int(value)
            self.inbox.put(json.loads(out.read(length)))

    def send(self, message):
        body = json.dumps({"jsonrpc": "2.0", **message}).encode()
        self.process.stdin.write(b"Content-Length: %d\r\n\r\n" % len(body) + body)
        self.process.stdin.flush()

    def handle(self, message):
        if "method" not in message:
            self.answers[message["id"]] = message
        elif message["method"] == "textDocument/publishDiagnostics":
            self.diagnostics[message["params"]["uri"]] = message["params"]["diagnostics"]
        elif "id" in message:  # the server asks: nothing is configured by the client
            result = [None] * len(message["params"]["items"]) if message["method"] == "workspace/configuration" else None
            self.send({"id": message["id"], "result": result})

    def pump(self, until, seconds):
        end = time.time() + seconds
        while not until():
            try:
                self.handle(self.inbox.get(timeout=max(0.01, end - time.time())))
            except queue.Empty:
                return False
        return True

    def request(self, method, params):
        self.next += 1
        number = self.next
        self.send({"id": number, "method": method, "params": params})
        if not self.pump(lambda: number in self.answers, WAIT):
            raise AssertionError(f"the language server did not answer {method}")
        answer = self.answers.pop(number)
        if "error" in answer:
            raise AssertionError(f"{method}: {answer['error']}")
        return answer["result"]

    def open(self, name, text):
        path = self.root / name
        path.write_text(text, encoding="utf-8")
        self.send({"method": "textDocument/didOpen", "params": {
            "textDocument": {"uri": path.as_uri(), "languageId": "lua", "version": 1, "text": text}}})
        return path.as_uri()

    def close(self):
        self.process.kill()
        self.process.wait()
        for pipe in (self.process.stdin, self.process.stdout):
            try:
                pipe.close()
            except OSError:
                pass


# Each case is one small program with "|" where the cursor is: ("complete", code, labels which must be offered)
# or ("hover", code, texts which must be shown). Programs are separate files of one opened folder.
NET = 'local net = require("trunkline.net")\n'
LOCKER = 'local locker = peripheral.find("trunkline_locker")\n'
CASES = [
    ("complete", NET + "net.|", ["connect", "serve", "resolve", "ping", "udp"]),
    ("hover", NET + "net.con|nect('a', 1)", ["connect", "host: string", "port: integer", "trunkline.net.Conn"]),
    ("complete", NET + "local c = assert(net.connect('a', 1))\nc:|", ["send", "readLine", "receive", "close"]),
    ("complete", NET + "net.resolve('a', { | })", ["timeout", "server", "noCache"]),
    ("complete", NET + "net.serve(80, function(conn) end, { max| })", ["maxClients", "maxPerAddress"]),
    ("complete", NET + "local _, code = net.connect('a', 1)\nif code == | then end",
     ['"timeout"', '"refused"', '"not_found"']),
    ("complete", LOCKER + "locker.|", ["slots", "info"]),
    ("hover", "local lock|er = peripheral.find('trunkline_locker')", ["trunkline_locker"]),
    ("hover", "local rou|ter = peripheral.find('trunkline_router')", ["trunkline_router"]),
    ("complete", "peripheral.find('trunkline_|')", ["\"trunkline_locker\"", "\"trunkline_router\""]),
    ("complete", "local p = peripheral.wrap('left') --[[@as trunkline_phone]]\np.|", ["info"]),
    ("complete", "os.pullEvent('|')", ["trunkline_link", "trunkline_readable", "key"]),
    ("hover", "local _, inter|face, up = os.pullEvent('trunkline_link')", ["string"]),
    ("hover", "local _, interface, u|p = os.pullEvent('trunkline_link')", ["boolean"]),
    ("hover", "local _, s|id = os.pullEvent('trunkline_readable')", ["integer"]),
    ("complete", "trunkline.|", ["interfaces", "configure", "apiVersion"]),
    ("complete", "fs.|", ["open", "exists", "combine", "list"]),
    ("complete", "term.|", ["setCursorPos", "getSize", "setTextColor"]),
    ("complete", "term.setTextColor(colours.|)", ["red", "lightGrey"]),
    ("complete", "shell.|", ["run", "getRunningProgram"]),
    ("complete", "textutils.|", ["serialise", "unserialise"]),
    ("hover", "sle|ep(1)", ["time: number"]),
    ("complete", "local pretty = require('cc.pretty')\npretty.|", ["pretty_print", "render"]),
    ("complete", "string.|", ["pack", "unpack"]),
    ("complete", "local ui = require('trunkline.ui')\nui.|", ["fail", "hint"]),
    ("complete", "local ledger = require('biz.ledger')\nledger.|", ["FEES"]),
    ("complete", "local members = require('accounts.members')\nmembers.|", ["loadConfig"]),
    ("complete", "local server = require('pbx.server')\nserver.|", ["new"]),
    ("complete", "local helper = require('helper')\nhelper.|", ["greet"]),  # a module next to the program
]

EVERYDAY = """
local event, side = os.pullEvent()
local _, key = os.pullEvent("key")
local _, up = os.pullEvent("trunkline_link")
local locker = peripheral.find("trunkline_locker")
if locker then print(locker.slots()) end
local wrapped = peripheral.wrap("left")
if wrapped then print(wrapped.info()) end
term.setTextColor(colours.lightGrey)
sleep(1)
print(event, side, key, up, ("%d"):format(1), string.pack(">I2", 1))
local mail = require("trunkline.mail")
print(mail.reply({ from = "a@x.mc", subject = "Tools" }, "me@x.mc").to)
print(require("trunkline.locker").contents({ items = { { name = "minecraft:apple", count = 3 } } }))
"""


@unittest.skipUnless(find_server(), "no Lua language server: install sumneko.lua or set LUA_LANGUAGE_SERVER")
class Intellisense(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        temporary = tempfile.TemporaryDirectory()
        cls.addClassCleanup(temporary.cleanup)
        scratch = Path(temporary.name).resolve()
        zipfile.ZipFile(ZIP).extractall(scratch)
        root = scratch / "trunkline-lua-types"
        (root / "helper.lua").write_text("local helper = {}\nfunction helper.greet() end\nreturn helper\n")
        cls.client = Client(find_server(), root, scratch)
        cls.addClassCleanup(cls.client.close)

    def ask(self, number, kind, code):
        before = code[:code.index("|")]
        position = {"line": before.count("\n"), "character": len(before.rsplit("\n", 1)[-1])}
        uri = self.client.open(f"case{number}.lua", code.replace("|", "", 1) + "\n")
        method = "textDocument/completion" if kind == "complete" else "textDocument/hover"
        result = self.client.request(method, {"textDocument": {"uri": uri}, "position": position})
        if kind == "hover":
            return result["contents"]["value"] if result else ""
        items = result["items"] if isinstance(result, dict) else result or []
        # Plain names: without a signature, quotes or the "?" of an optional field.
        return {item["label"].split("(")[0].strip("\"'?") for item in items}

    def test_completion_and_hover(self):
        # The first answer waits for the library to be loaded.
        end = time.time() + WAIT
        while "connect" not in self.ask(0, "complete", CASES[0][1]) and time.time() < end:
            time.sleep(1)
        for number, (kind, code, wanted) in enumerate(CASES, 1):
            with self.subTest(code.replace("\n", " ; ")):
                got = self.ask(number, kind, code)
                missing = [w for w in wanted if w.strip('"') not in got] if kind == "complete" \
                    else [w for w in wanted if w not in got]
                self.assertEqual([], missing, f"got: {sorted(got)[:40] if kind == 'complete' else got[:600]}")

    def test_a_missing_nil_check_is_only_a_hint(self):
        uri = self.client.open("careless.lua", NET + "local c = net.connect('a', 1)\nc:send('x')\n")
        self.client.pump(lambda: self.client.diagnostics.get(uri), 30)
        self.assertEqual([("need-check-nil", 4)],
                         [(d["code"], d["severity"]) for d in self.client.diagnostics.get(uri, [])])

    def test_everyday_programs_have_no_warnings(self):
        everyday = (self.client.root / "hello.lua").read_text() + EVERYDAY
        uri = self.client.open("starter.lua", everyday)
        self.client.pump(lambda: uri in self.client.diagnostics, 30)
        self.client.pump(lambda: False, 3)
        # 1 error, 2 warning; hints are not listed.
        self.assertEqual([], [d["message"] for d in self.client.diagnostics.get(uri, []) if d["severity"] <= 2])

    def test_a_folder_elsewhere_pointed_at_the_library(self):
        """The second way of the README: a computer's own folder with a copy of .luarc.json."""
        pack = self.client.root
        with tempfile.TemporaryDirectory() as temporary:
            scratch = Path(temporary).resolve()
            root = scratch / "3"
            root.mkdir()
            settings = json.loads((pack / ".luarc.json").read_text())
            settings["workspace.library"] = [str(pack / "library")]
            (root / ".luarc.json").write_text(json.dumps(settings))
            client = Client(find_server(), root, scratch)
            try:
                uri = client.open("startup.lua", NET + "net.\n")
                end, got = time.time() + WAIT, []
                while "connect" not in str(got) and time.time() < end:
                    got = client.request("textDocument/completion", {
                        "textDocument": {"uri": uri}, "position": {"line": 1, "character": 4}})
                    time.sleep(1)
                self.assertIn("connect", str(got))
            finally:
                client.close()


if __name__ == "__main__":
    unittest.main()
