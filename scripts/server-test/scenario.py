"""The scenario: a real dedicated server with nobody online.

The demonstration town is built by the operator command from the console. What the town does not bring (mail, chat,
shared accounts, the telephone exchange, a bank, a shop and a provider) is installed from examples/ as their READMEs
say, on the town's computers and on a few computers which this script places. Everything a player would do is done
by those programs, on computers, through their keyboard events and screens. The one thing no program can do,
answering a telephone or holding a cellphone, is done by the test-only mod built from common/src/servertest.

run.py imports this file and passes itself in; see run.py for the server handling.
"""
import json
import re
import shutil
import time

ORIGIN = (6000, -60, 6000)
# Passwords of this throwaway world's own accounts.
TOWN_PASSWORD, MAIL_PASSWORD, NUMBER_PASSWORD, BANK_PASSWORD = ("town-sign-in", "letters-please", "ring-two-hundred",
                                                                "business-account")
DEVICE_PASSWORD = "typed-on-a-screen"
# The town's own computers which get a remote driver.
REMOTES = ("alice", "bob", "diag", "dns-north", "dns-south")
CHAT, MAILBOX, MAILD = "/pkg/chat/irc.lua", "/pkg/mail/mailbox.lua", "/pkg/mail/maild.lua"
PBXD, MEMBERSD, IRCD = "/pkg/exchange/pbxd.lua", "/pkg/members/membersd.lua", "/pkg/chat/ircd.lua"
# Places relative to the demonstration's origin (common/src/demo/java/dev/trunkline/demo/DemoLayout.java).
BACKBONE = (0, 0, 7)
ROUTER_NORTH, ROUTER_SOUTH = (0, 0, 2), (0, 0, 12)
# What this script places beside the town: computers next to the access point and the tower, a telephone block on
# the south network with a computer next to it, and a customer's computer with its own interface on that network.
AP_CONSOLE, TOWER_CONSOLE = (11, 1, 1), (13, 1, 1)
ACCESS_POINT, TOWER = (11, 1, 2), (13, 1, 2)
PHONE, PHONE_CONSOLE = (12, 1, 12), (13, 1, 12)
# In the next chunk, because a chunk serves only so many network interfaces and the town's chunk is nearly full.
CUSTOMER_PORT, CUSTOMER = (16, 0, 11), (16, 1, 11)

# Waits until the irc screen has shown the needle; "sent" is typed lines.
IRC_SAY = "local function say(s, text) s.paste(text) s.key('enter') end\n"
# A saved server whose nick is a member's account asks for the password until one sign-in has worked: it must ask
# when nothing is saved yet, and only then.
IRC_SIGN_IN = """
local function signIn(s, password, first)
  local deadline = os.clock() + 60
  while not (s.text():find('Password of ', 1, true) or s.text():find('joined #lobby', 1, true)) do
    assert(os.clock() < deadline, 'no prompt and not joined:\\n' .. s.text())
    sleep(0.5)
  end
  local asked = s.text():find('Password of ', 1, true) ~= nil
  assert(asked == first, 'asked for the password: ' .. tostring(asked) .. ':\\n' .. s.text())
  if asked then
    s.paste(password)
    s.key('enter')
  end
  s.waitFor('joined #lobby', 60)
end
"""


def at(relative):
    return " ".join(str(o + r) for o, r in zip(ORIGIN, relative))


class Scenario:
    def __init__(self, harness, server):
        self.h = harness
        self.server = server
        self.ids = {}
        self.sent = {}
        self.evidence = harness.REPORTS / "evidence"
        self.number = 0
        self.addresses = {}
        self.remotes = REMOTES
        # Computers this script placed, by name.
        self.next_id = 100

    # ------------------------------------------------------------------ plumbing

    def command(self, text):
        return self.server.rcon.command(text)

    def save(self, name, text):
        self.number += 1
        (self.evidence / f"{self.number:02d}-{name}.txt").write_text(self.h.sanitise(text) + "\n")

    def demo_status(self):
        answer = self.command("trunkline demo status")
        # Over RCON, NeoForge ends each line of a command's answer with a newline; Fabric runs them together.
        lines = re.findall(r"(OK|FAIL) +([\w.-]+): (.*?)(?=\n|(?:OK|FAIL) {2}|$)", answer)
        return {name: (flag == "OK", detail) for flag, name, detail in lines}, answer

    def wait_ready(self, what):
        def ready():
            lines, answer = self.demo_status()
            # A computer says it is ready from its last run before its card has an address again.
            ready = lines and all(ok and "no address" not in detail for ok, detail in lines.values())
            return (lines, answer) if ready else None

        return self.h.wait(ready, 240, what, self.server.process)

    def disk(self, name):
        return self.h.disk(self.ids[name])

    def post(self, computer, code):
        number = self.sent.get(computer, 0) + 1
        self.sent[computer] = number
        directory = self.disk(computer) / "remote"
        (directory / "next").write_text(code)
        (directory / "next").rename(directory / f"{number}.lua")
        return number

    def result(self, computer, number, seconds=150):
        path = self.disk(computer) / "remote" / f"{number}.out"

        def read():
            try:
                return json.loads(path.read_text(errors="replace"))
            except (OSError, json.JSONDecodeError):
                return None

        value = self.h.wait(read, seconds, f"step {number} on {computer}", self.server.process)
        if not value["ok"]:
            self.save(f"{computer}-failed", value["value"])
            raise AssertionError(f"{computer}: {value['value']}")
        return value["value"]

    def do(self, computer, code, evidence=None, seconds=150):
        value = self.result(computer, self.post(computer, code), seconds)
        if evidence:
            self.save(f"{evidence}-{computer}", value)
        return value

    def output(self, computer, *words, evidence=None):
        arguments = ", ".join(json.dumps(word) for word in words)
        return self.do(computer, f"return output({arguments})", evidence)

    def install_remotes(self):
        for name in self.remotes:
            directory = self.disk(name)
            (directory / "remote").mkdir(parents=True, exist_ok=True)
            shutil.copy(self.h.ROOT / "testing/lua-tests/src/test/resources/support/drive.lua",
                        directory / "remote" / "drive.lua")
            shutil.copy(self.h.HERE / "remote.lua", directory / "startup.lua")
            self.restart_computer(name)

    def package(self, name, *packages):
        """Copies folders of examples/ to /pkg/ on that computer, as examples/README.md says."""
        for package in packages:
            shutil.copytree(self.h.ROOT / "examples" / package, self.disk(name) / "pkg" / package,
                            dirs_exist_ok=True)

    def block(self, position, block):
        answer = self.command(f"setblock {at(position)} {block}")
        if not answer.startswith("Changed the block"):
            raise AssertionError(f"setblock {position} {block}: {answer}")

    def place(self, name, position, *packages, interface=None):
        """A new computer of the operator's, with its own network interface below it when it needs one."""
        if interface:
            self.block(interface, "trunkline:network_interface")
        self.next_id += 1
        self.ids[name] = self.next_id
        self.disk(name).mkdir(parents=True, exist_ok=True)
        self.package(name, *packages)
        (self.disk(name) / "remote").mkdir(exist_ok=True)
        shutil.copy(self.h.ROOT / "testing/lua-tests/src/test/resources/support/drive.lua",
                    self.disk(name) / "remote" / "drive.lua")
        shutil.copy(self.h.HERE / "remote.lua", self.disk(name) / "startup.lua")
        self.block(position, f'computercraft:computer_advanced{{ComputerId:{self.next_id},Label:"{name}",On:1b}}')

    def password(self, position):
        answer = self.command(f"trunklinetest password {at(position)} {DEVICE_PASSWORD}")
        if answer != "password set":
            raise AssertionError(f"password {position}: {answer}")

    def address(self, computer):
        return self.do(computer, """
            waitUntil('an address', function() return trunkline.interfaces().eth0.address end, 90)
            return trunkline.interfaces().eth0.address""").split("/")[0]

    def fixed_address(self, computer, like, host):
        """A server needs a fixed address: the given host number on the network of `like`."""
        base = like.rsplit(".", 1)[0]
        self.do(computer, f"""
            waitUntil('a card', function() return trunkline.interfaces().eth0 end, 60)
            assert(trunkline.configure('eth0', {{ mode = 'static', address = '{base}.{host}/24',
              gateway = '{base}.1', dns = {{ '{base}.2' }} }}))""")
        self.addresses[computer] = f"{base}.{host}"
        return self.addresses[computer]

    def enable(self, computer, name, program):
        out = self.output(computer, "service", "enable", name, program, evidence="install")
        self.running(computer, name)
        return out

    def running(self, computer, name):
        self.do(computer, f"""
            local service = require('trunkline.service')
            waitUntil('{name} to run', function()
              local one = service.status().services['{name}']
              return one and one.state == 'running'
            end, 60)""")

    def record(self, computer, domain, host, *words):
        """One record, at the registry for everybody else and in the own name server for the own network."""
        for program in ("domain", "dnsd"):
            out = self.output(computer, program, "add", domain, host, *words, evidence="records")
            if "error" in out.lower() or "[" in out.split("\n")[0]:
                raise AssertionError(f"{program} add {domain} {host} {words}: {out}")

    def answers(self, computer, words, prompts, done, evidence="install"):
        """Runs a program which asks questions, answers them in order and waits for what it says when done."""
        arguments = ", ".join(json.dumps(word) for word in words)
        script = "".join(f"s.answer({json.dumps(prompt)}, {json.dumps(text)})\n" for prompt, text in prompts)
        return self.do(computer, f"""
            local seen
            drive({{ {arguments} }}, function(s)
              {script}
              s.waitFor({json.dumps(done)}, 90)
              seen = s.text()
            end)
            return seen""", evidence)

    def computer_command(self, action, name):
        answer = self.command(f"computercraft {action} #{self.ids[name]}")
        if "No computer" in answer or "Unknown" in answer or "Incorrect" in answer:
            raise AssertionError(f"computercraft {action}: {answer}")
        time.sleep(1)

    def restart_computer(self, name):
        self.computer_command("shutdown", name)
        self.computer_command("turn-on", name)

    # ------------------------------------------------------------------ programs

    def browse(self, computer, url, wanted, evidence):
        return self.do(computer, f"""
            return drive({{ 'browser', {json.dumps(url)} }}, function(s)
              s.waitFor({json.dumps(wanted)}, 40)
              s.char('q')
            end)""", evidence)

    def switch_mailbox(self, computer, address, password):
        """Logs that computer's mail program in to another box, which stays logged in."""
        self.do(computer, f"""
            return drive({{ '{MAILBOX}', '{address}' }}, function(s)
              s.waitFor('Password', 40)
              s.paste('{password}')
              s.key('enter')
              s.waitFor('Inbox', 40)
              s.char('q')
            end)""")

    def send_mail(self, subject, evidence, to=None):
        to = to or f"bob@{self.south}"
        screen = self.do("alice", f"""
            local seen
            drive({{ '{MAILBOX}' }}, function(s)
              s.waitFor('Inbox', 40)
              s.char('c')
              s.waitFor('New message')
              s.paste('{to}')
              s.key('enter')
              s.paste({json.dumps(subject)})
              s.key('enter')
              s.paste('body of {subject}')
              s.key('leftCtrl')
              s.char('s')
              s.waitFor('Sent.', 40)
              seen = s.text()
              s.char('q')
            end)
            return seen""", evidence)
        return screen

    def read_mail(self, subject, evidence):
        return self.do("bob", f"""
            local seen
            drive({{ '{MAILBOX}' }}, function(s)
              s.waitFor('Inbox', 40)
              s.key('enter')
              local deadline = os.clock() + 60
              while not s.text():find({json.dumps(subject)}, 1, true) do
                assert(os.clock() < deadline, 'not delivered:\\n' .. s.text())
                sleep(2)
                s.char('r')
              end
              -- Newest first, so it is the selected one.
              s.key('enter')
              s.waitFor('body of {subject}')
              seen = s.text()
              s.char('b')
              s.char('b')
              s.char('q')
            end)
            return seen""", evidence)

    def town_password(self, name):
        return self.readme(name, r"and mail: (\S+)", "town password")

    def chat(self, mark, evidence, first=False):
        """Two people on two computers: a channel message each way and a direct message each way."""
        joined = self.disk("alice") / "joined"
        joined.unlink(missing_ok=True)
        alice = self.post("alice", IRC_SAY + IRC_SIGN_IN + f"""
            local seen = ''
            drive({{ '{CHAT}', 'lobby' }}, function(s)
              signIn(s, '{TOWN_PASSWORD}', {"true" if first else "false"})
              fs.open('/joined', 'w').close()
              s.waitFor('bob joined', 90)
              say(s, 'channel-from-alice-{mark}')
              s.waitFor('channel-from-bob-{mark}', 40)
              seen = s.text()
              say(s, '/query bob')
              s.waitFor('direct-from-bob-{mark}', 40)
              seen = seen .. '\\n---- direct ----\\n' .. s.text()
              say(s, 'direct-from-alice-{mark}')
              -- bob leaving tells that the message reached him.
              s.waitFor('bob quit', 60)
              s.expectExit = true
              say(s, '/quit')
            end)
            return seen""")
        self.h.wait(joined.exists, 90, "alice to join", self.server.process)
        bob = self.post("bob", IRC_SAY + IRC_SIGN_IN + f"""
            local seen = ''
            drive({{ '{CHAT}', 'lobby' }}, function(s)
              signIn(s, '{TOWN_PASSWORD}', {"true" if first else "false"})
              s.waitFor('channel-from-alice-{mark}', 40)
              say(s, 'channel-from-bob-{mark}')
              seen = s.text()
              say(s, '/msg alice direct-from-bob-{mark}')
              say(s, '/query alice')
              s.waitFor('direct-from-alice-{mark}', 40)
              seen = seen .. '\\n---- direct ----\\n' .. s.text()
              s.expectExit = true
              say(s, '/quit')
            end)
            return seen""")
        for computer, number in (("alice", alice), ("bob", bob)):
            self.save(f"{evidence}-{computer}", self.result(computer, number))


class Cellphones:
    """Cellphones and the router's device settings. The players are server players without a client, made by
    the test mod; the exchange, web servers, computers and routers are the demonstration's own."""

    # Where the players stand: between the demonstration's two networks, within range of its Wi-Fi.
    SPOT = (9, 0, 0)

    def __init__(self, s, addresses):
        self.s = s
        self.addresses = addresses
        self.router_north = at((0, 0, 2))
        self.router_south = at((0, 0, 12))
        self.numbers = {}

    def test(self, text):
        return self.s.command(f"trunklinetest {text}")

    def until(self, command, wanted, what, seconds=90):
        def ask():
            answer = self.test(command)
            return answer if re.search(wanted, answer) else None

        return self.s.h.wait(ask, seconds, what, self.s.server.process)

    def join(self, name):
        answer = self.test(f"player {name} join {at(self.SPOT)}")
        if "joined" not in answer:
            raise AssertionError(f"join {name}: {answer}")

    def leave(self, name):
        self.test(f"player {name} leave")

    def online(self, name):
        return self.until(f"cell {name} state", "registered=true", f"{name}'s phone to register")

    def page(self, name, url, wanted):
        """Loads a page and returns what the phone ended up with."""
        answer = self.test(f"cell {name} browse {url}")
        if answer != "loading":
            raise AssertionError(f"browse {url}: {answer}")
        return self.until(f"cell {name} page", wanted, f"{url} on {name}'s phone")

    def computer_browse(self, computer, url, wanted):
        return self.s.do(computer, f"""
            local seen
            drive({{ 'browser', {json.dumps(url)} }}, function(s)
              s.waitFor({json.dumps(wanted)}, 90)
              seen = s.text()
              s.char('q')
            end)
            return seen""", "devices")

    def computer_address(self, computer):
        return self.s.do(computer, "return trunkline.interfaces().eth0.address").split("/")[0]

    def before_restart(self):
        s, check = self.s, self.s.h.check

        # A real computer signs up with the shipped program at the shipped exchange.
        out = s.output("diag", "phone", "signup", s.north, evidence="signup")
        status = s.output("diag", "phone", "status", evidence="signup")
        number = re.search(r"\b(1\d{3})\b", status)
        check("cell 1: a computer gets a number from the exchange with `phone signup`", number and "Saved" in out,
              f"{out} | {status}")

        # A cellphone does the same in one step over the demonstration's Wi-Fi, from the announced carrier.
        for name in ("vera", "wen"):
            self.join(name)
            self.until(f"cell {name} state", f"carrier={re.escape(s.north)} .*address=10", f"{name}'s signal")
            answer = self.test(f"cell {name} signup")
            if answer != "asked":
                raise AssertionError(f"signup: {answer}")
            state = self.online(name)
            self.numbers[name] = re.search(r"number=(\S+)", state).group(1)
            s.save(f"cell-{name}", state)
        check("cell 2: cellphones get numbers in one step from the carrier of the network",
              all(1000 <= int(n) <= 1999 for n in self.numbers.values()) and len(set(self.numbers.values())) == 2,
              self.numbers)

        # A text to a phone which is away waits at the exchange.
        self.leave("vera")
        self.leave("wen")
        sent = s.output("diag", "phone", "send", self.numbers["vera"], "while-you-were-out", evidence="text")
        check("cell 3a: a text to an offline phone is kept by the exchange", "Waiting at the exchange" in sent, sent)
        self.join("vera")
        self.online("vera")
        got = self.until("cell vera messages", "while-you-were-out", "the stored text")
        s.save("text-received", got)
        check("cell 3b: and is delivered when the phone returns", "[in " in got, got)
        held = s.output("diag", "phone", "send", self.numbers["wen"], "held-over-a-restart", evidence="text")
        check("cell 3c: another text is left waiting over the restart", "Waiting at the exchange" in held, held)

        page = self.page("vera", f"http://{s.south}/", "loading=false.*Welcome to")
        s.save("cell-page", page)
        check("cell 4: the cellphone loads a page from a web server computer on the other network",
              f"Welcome to {s.south}" in page and "status=200" in page, page)

        # The router screen's settings, with their effect on real traffic.
        ids = s.ids
        check("router 1: the router takes a name", "named Front desk" in
              self.test(f"router {self.router_south} name Front desk"))
        self.test(f"router {self.router_south} computer {ids['diag']} name Workbench")
        seen = s.do("diag", f"local password = '{s.router_password}'" + """
            local router = assert(peripheral.find('trunkline_router'))
            assert(router.unlock(password))
            local names = {}
            for _, row in ipairs(assert(router.devices()).devices) do
              if row.name then names[#names + 1] = row.name end
            end
            return tostring(router.info().name) .. ' | ' .. table.concat(names, ',')""", "router-names")
        check("router 2: programs see the router's and the device's names", "Front desk" in seen
              and "Workbench" in seen, seen)

        old = self.computer_address("diag")
        self.reserved = old.rsplit(".", 1)[0] + ".57"
        answer = self.test(f"router {self.router_south} computer {ids['diag']} reserve {self.reserved}")
        check("router 3a: an address is reserved for a computer", answer == "reserved", answer)
        s.h.wait(lambda: self.computer_address("diag") == self.reserved, 90, "the reserved address",
                 s.server.process)
        check("router 3b: and the computer takes it", True, f"{old} -> {self.reserved}")

        answer = self.test(f"router {self.router_south} computer {ids['bob']} block")
        check("router 4a: a computer is blocked", answer == "blocked", answer)
        screen = self.computer_browse("bob", s.north, "blocked this computer")
        check("router 4b: the blocked computer cannot reach the other network", "Welcome to" not in screen, screen)

        self.page("vera", f"http://{s.north}/", "loading=false.*Welcome to")
        answer = self.test(f"router {self.router_north} cell vera block")
        check("router 5a: a cellphone is blocked", answer == "blocked", answer)
        page = self.page("vera", f"http://{s.south}/", "loading=false.*error=\\S")
        check("router 5b: the blocked cellphone cannot load a page", f"Welcome to {s.south}" not in page
              and "error=null" not in page, page)
        answer = self.test(f"router {self.router_north} cell vera unblock")
        check("router 5c: unblocked", answer == "unblocked", answer)
        self.page("vera", f"http://{s.south}/", "loading=false.*Welcome to")
        check("router 5d: and the page loads again", True)
        self.leave("vera")

    def after_restart(self):
        s, check = self.s, self.s.h.check
        devices = self.test(f"router {self.router_south} devices")
        s.save("devices-after-restart", devices)
        check("router 6a: router name, device name, reservation and block survive a restart",
              "router='Front desk'" in devices and "name=Workbench" in devices
              and f"reserved={self.reserved}" in devices and "blocked" in devices, devices)
        check("router 6b: the reserved address is still in use", self.computer_address("diag") == self.reserved)
        screen = self.computer_browse("bob", s.north, "blocked this computer")
        check("router 6c: the blocked computer is still blocked", "Welcome to" not in screen, screen)
        answer = self.test(f"router {self.router_south} computer {s.ids['bob']} unblock")
        check("router 6d: and is unblocked", answer == "unblocked", answer)
        self.computer_browse("bob", s.north, f"Welcome to {s.north}")
        check("router 6e: after which it reaches the other network", True)

        self.join("wen")
        state = self.online("wen")
        check("cell 5a: the cellphone keeps its number over a restart", f"number={self.numbers['wen']} " in state,
              state)
        got = self.until("cell wen messages", "held-over-a-restart", "the text sent before the restart")
        s.save("text-after-restart", got)
        check("cell 5b: the text left waiting is delivered after the restart", "[in " in got, got)
        self.join("vera")
        self.online("vera")
        got = self.test("cell vera messages")
        check("cell 5c: texts received before the restart are still on the phone", "while-you-were-out" in got, got)
        page = self.page("vera", f"http://{s.south}/", "loading=false.*Welcome to")
        check("cell 5d: and the web works from the phone again", "status=200" in page, page)
        self.leave("vera")
        self.leave("wen")


class Provider:
    """The router's service records, on the south router. The customer is a computer
    which this script placed: it is nobody's equipment of the router's owner, so it needs service when the router
    is closed."""

    def __init__(self, s):
        self.s = s

    def router(self, code, evidence="provider"):
        """Lua run on the diagnostics computer, which stands next to the south router."""
        return self.s.do("diag", f"""
            local router = assert(peripheral.find('trunkline_router'))
            -- Once is enough until the computer restarts; wrong and repeated tries are limited.
            if not router.info().unlocked then assert(router.unlock('{self.s.router_password}')) end
            local function change(id, changes, options)
              local record, code, message = router.setDevice(id, changes, options)
              assert(record, tostring(code) .. ' ' .. tostring(message))
              return record
            end
            local function json(value) return textutils.serialiseJSON(value) end
            {code}""", evidence)

    def device(self):
        return json.loads(self.router(f"return json(assert(router.device('{self.id}')))"))

    def reaches(self):
        """(the free web server answers, a ping to an address which is not free answers)."""
        out = self.s.do("customer", f"""
            local http = require('trunkline.http')
            local reply = http.get('http://{self.free}/', {{ timeout = 6 }})
            return tostring(reply ~= nil and reply.status == 200)""")
        ping = self.s.output("customer", "ping", self.other, evidence="provider")
        return out == "true", f"reply {self.other}" in ping

    def expect(self, name, wanted):
        def ask():
            return self.reaches() == wanted

        got = None
        try:
            self.s.h.wait(ask, 30, name, self.s.server.process)
        except AssertionError:
            got = self.reaches()
        self.s.h.check(name, got is None, f"(free, other) = {got or wanted}")

    def before_restart(self):
        s, check = self.s, self.s.h.check
        self.free, self.other = s.addresses["web-north"], s.addresses["dns-north"]
        self.address = s.address("customer")
        self.expect("provider 1: on an open router the new computer reaches everything", (True, True))
        self.id = json.loads(self.router(f"return json(assert(router.device('{self.address}')))"))["deviceId"]
        self.router(f"assert(router.setRules({{ open = false, free = {{ '{self.free}' }} }}))")
        self.expect("provider 2: without service on a closed router only the free address answers", (True, False))
        device = self.device()
        check("provider 3: the router says closed", device["state"] == "closed", device)
        sale = f"""return json(change('{self.id}', {{ addBytes = 500000 }}, {{ requestId = 'sale-1' }}))"""
        first = json.loads(self.router(sale))
        check("provider 4a: setDevice with addBytes and a requestId gives service", first["bytes"] == 500000,
              first)
        self.expect("provider 4b: and the customer reaches the rest", (True, True))
        before = self.device()
        again = json.loads(self.router(sale))
        after = self.device()
        check("provider 5: the same request again answers the first result and changes nothing",
              first.pop("repeated") is False and again.pop("repeated") is True and again == first
              and after["revision"] == before["revision"] and after["bytes"] <= before["bytes"],
              f"{again} | {before} | {after}")
        self.router(f"change('{self.id}', {{ blocked = true }})")
        self.expect("provider 6: a block stops it, the free address included", (False, False))
        self.saved = self.device()

    def after_restart(self):
        check = self.s.h.check
        device = self.device()
        # The whole answer goes through textutils.serialiseJSON, which refuses a table used twice.
        rules = json.loads(self.router("return json(assert(router.rules()))", "rules-serialised"))
        receipt = self.router("return tostring(router.receipt('sale-1') ~= nil)")
        check("provider 7a: record, block, closed rules and receipt survive the restart",
              device["state"] == "blocked" and device["bytes"] == self.saved["bytes"] and rules["open"] is False
              and self.free in str(rules["free"]) and receipt == "true", f"{device} | {rules} | {receipt}")
        self.expect("provider 7b: the block still holds", (False, False))
        self.router(f"change('{self.id}', {{ blocked = false }})")
        self.expect("provider 7c: unblocked, the service bought before the restart works", (True, True))
        self.router("assert(router.setRules({ open = true, free = {} }))")


def build(h, server, s):
    """Step 1: the town, built by the operator command with nobody online."""
    area = f"{ORIGIN[0] - 2} {ORIGIN[2] - 1} {ORIGIN[0] + 23} {ORIGIN[2] + 24}"
    s.command(f"forceload add {area}")
    h.wait(lambda: "not loaded" not in s.command(f"setblock {at((6, 6, 6))} minecraft:air"), 60, "chunks",
           server.process)
    built = s.command(f"trunkline demo build {at((0, 0, 0))}")
    found = re.search(r"with (\S+) and (\S+)\. ", built)
    h.check("step 1a: the operator command builds the demonstration from the console", found, built)
    s.north, s.south = found.group(1), found.group(2)
    lines, answer = s.wait_ready("the demonstration computers to set themselves up")
    s.save("status-built", answer)
    stations = ("dns-north", "web-north", "alice", "dns-south", "web-south", "bob", "diag")
    h.check("step 1b: every computer set itself up and serves, and both names are registered",
            all(name in lines for name in (*stations, "racks", s.north, s.south)), answer)
    h.check("step 1c: the access point and the tower stand and cellphones are supplied",
            lines["access-point"][0] and lines["tower"][0] and lines["supplies"][1].startswith("4 cellphones"),
            answer)
    s.ids = {name: int(re.search(r"computer (\d+)", lines[name][1]).group(1)) for name in stations}
    s.addresses = {name: lines[name][1].split()[2] for name in stations}
    h.check("the two sites are on different subnets",
            s.addresses["web-north"].rsplit(".", 1)[0] != s.addresses["web-south"].rsplit(".", 1)[0],
            f"{s.addresses['web-north']} and {s.addresses['web-south']}")
    sign = s.command(f"data get block {at((-1, 1, 12))} front_text")
    s.router_password = re.search(r'password:[^a-z0-9]+([a-z0-9]{8})', sign).group(1)
    return area


def install_services(s):
    """What the town does not bring, from examples/, as each folder's README says."""
    h = s.h
    north, south = s.north, s.south
    s.install_remotes()
    for name in ("alice", "bob"):
        s.package(name, "mail", "chat")
    s.package("dns-north", "mail", "exchange")
    s.package("dns-south", "mail", "exchange", "members", "chat")

    # Mail: maild, a domain with an address and an MX record, one server per domain.
    for computer, domain in (("dns-north", north), ("dns-south", south)):
        s.output(computer, MAILD, "init", domain, evidence="install")
        s.record(computer, domain, "mail", "A", s.addresses[computer])
        s.record(computer, domain, "@", "MX", "10", "mail")
    for user in ("alice", "bob"):
        s.answers("dns-north", [MAILD, "adduser", f"{user}@{north}"],
                  [("Password", MAIL_PASSWORD), ("Again", MAIL_PASSWORD)], "Added")

    # South has shared accounts (examples/members); its mail and chat servers ask them.
    # The name server answers for its own domain itself, so the accounts' name is written there as well.
    s.record("dns-south", south, "members", "A", s.addresses["dns-south"])
    s.answers("dns-south", [MEMBERSD, "init", south], [("Your name", "")], "Services join")
    s.do("dns-south", f"""
        package.path = '/pkg/members/?.lua;' .. package.path
        local members = require('accounts.members')
        local people = members.open(assert(members.loadConfig()))
        for _, name in ipairs({{ 'alice', 'bob' }}) do
          assert(people:add({{ name = name, display = name, password = '{TOWN_PASSWORD}' }}))
        end""")
    for service in ("mail", "chat"):
        s.output("dns-south", MEMBERSD, "local", service, evidence="install")
    s.enable("dns-south", "membersd", MEMBERSD)
    s.output("dns-south", IRCD, "init", f"irc.{south}", evidence="install")
    s.record("dns-south", south, "chat", "A", s.addresses["dns-south"])
    for computer in ("dns-north", "dns-south"):
        s.enable(computer, "maild", MAILD)
    s.enable("dns-south", "ircd", IRCD)
    for user, name in (("alice", "alice"), ("bob", "bob")):
        (s.disk(name) / ".trunkline").mkdir(exist_ok=True)
        (s.disk(name) / ".trunkline" / "irc.cfg").write_text(
            f'{{ servers = {{ lobby = {{ server = "chat.{south}", nick = "{user}", askLogin = true, '
            f'channels = {{ {{ "#lobby" }} }} }} }} }}')

    # The telephone exchange of each domain, on the computer which holds the domain's key.
    for computer, domain, first in (("dns-north", north, 1000), ("dns-south", south, 2000)):
        s.output(computer, PBXD, "init", domain, "--signup", "on", "--cert", "on", evidence="install")
        s.output(computer, PBXD, "signup", "range", str(first), str(first + 999), evidence="install")
        s.record(computer, domain, "ns", "A", s.addresses[computer])
        s.record(computer, domain, "_phone._datagram", "SRV", "0", "0", "5060", "ns")
    s.answers("dns-north", [PBXD, "add", "200"],
              [("Password", NUMBER_PASSWORD), ("Again", NUMBER_PASSWORD)], "200")
    for computer in ("dns-north", "dns-south"):
        s.enable(computer, "pbxd", PBXD)
        s.output(computer, "service", "restart", "dnsd", evidence="install")
        s.running(computer, "dnsd")

    # The computers this script adds: the settings of the access point and the tower, a telephone block on the
    # south network, and a customer of the provider.
    s.place("ap-console", AP_CONSOLE)
    s.place("tower-console", TOWER_CONSOLE)
    # What the owner does on the screens of the access point, the tower and a telephone block: give each a password,
    # which the computer beside it then uses.
    for computer, kind, position in (("ap-console", "trunkline_access_point", ACCESS_POINT),
                                     ("tower-console", "trunkline_tower", TOWER)):
        s.password(position)
        s.do(computer, f"""
            local base = assert(peripheral.find('{kind}'))
            assert(base.unlock('{DEVICE_PASSWORD}'))
            assert(base.set({{ carrier = '{north}' }}))
            assert(base.info().carrier == '{north}')""")
    s.block(PHONE, "trunkline:phone")
    s.password(PHONE)
    s.place("phone-console", PHONE_CONSOLE)
    s.do("phone-console", f"""
        local phone = assert(peripheral.find('trunkline_phone'))
        assert(phone.unlock('{DEVICE_PASSWORD}'))
        assert(phone.set({{ registration = {{ number = '200', domain = '{north}', exchange = '{north}', account = '200',
          password = '{NUMBER_PASSWORD}' }} }}))
        waitUntil('the phone block to register', function() return phone.info().registered end, 90)""")
    s.place("customer", CUSTOMER, interface=CUSTOMER_PORT)
    h.check("the servers from examples/ are installed and running", True)


def services_running(s):
    for computer, names in (("dns-north", ("dnsd", "maild", "pbxd")),
                            ("dns-south", ("dnsd", "membersd", "maild", "ircd", "pbxd"))):
        for name in names:
            s.running(computer, name)


def mail_running(s, computer):
    return "running" in next((line for line in s.output(computer, "service", "status").split("\n")
                              if line.startswith("maild")), "")


def run(h, server):
    """The steps, and the business demonstration (commerce.py) over the same restart. `server` has just started on a
    fresh world with the helper mod; returns the last server."""
    s = Scenario(h, server)
    shutil.rmtree(s.evidence, ignore_errors=True)
    s.evidence.mkdir(parents=True)
    check = h.check
    from commerce import Commerce

    area = build(h, server, s)
    addresses = s.addresses
    install_services(s)

    # 2: DNS across the networks, through each network's own name server.
    web = s.output("bob", "nslookup", s.north, evidence="dns")
    mx = s.output("alice", "nslookup", s.south, "MX", evidence="dns")
    check("step 2: DNS resolves names of the other network (A and MX)",
          addresses["web-north"] in web and f"mail.{s.south}" in mx, f"{web} | {mx}")

    # 3: two domains, two owners.
    keys = []
    for domain in (s.north, s.south):
        info = s.output("diag", "domain", "info", domain, evidence="domain")
        keys.append(re.search(r"pub: ?\s*([0-9a-f\s]{64,80})", info).group(1).replace("\n", "").strip())
    check("step 3: two domains are registered, to different keys", keys[0] != keys[1])

    # 4: pages across the router, both ways, by name.
    s.browse("bob", s.north, f"Welcome to {s.north}", "page")
    s.browse("alice", s.south, f"Welcome to {s.south}", "page")
    check("step 4: the browser loads each network's page from the other network, by domain name", True)

    # 5: a form on the dynamic site.
    s.do("alice", f"""
        return drive({{ 'browser', '{s.south}/guestbook' }}, function(s)
          s.waitFor('Guestbook', 40)
          s.key('tab')
          s.paste('alice')
          s.key('tab')
          s.paste('signed-from-north')
          s.key('tab')
          s.key('enter')
          s.waitFor('alice: signed-from-north', 40)
          s.char('q')
        end)""", "form")
    stored = (s.disk("web-south") / "srv" / "guestbook.txt").read_text(errors="replace")
    check("step 5: a form submitted in the browser is stored on the web server and shown",
          "signed-from-north" in stored, stored)

    # 6 and 7: chat.
    s.chat("one", "chat", first=True)
    check("step 6: two users on two computers exchange channel messages", True)
    check("step 7: and direct messages, both ways", True)

    # 8: mail within one domain, then between the two: bob's computer is logged in to his box on the south
    # network's server for the rest.
    s.switch_mailbox("alice", f"alice@{s.north}", MAIL_PASSWORD)
    s.switch_mailbox("bob", f"bob@{s.north}", MAIL_PASSWORD)
    s.send_mail("home-letter", "mail-home-sent", to=f"bob@{s.north}")
    s.read_mail("home-letter", "mail-home-read")
    check("step 8a: mail within one domain is read", True)
    s.switch_mailbox("bob", f"bob@{s.south}", TOWN_PASSWORD)
    s.send_mail("first-letter", "mail-sent")
    s.read_mail("first-letter", "mail-read")
    check("step 8b: mail written at one domain is read at the other", True)

    # 9: the recipient's computer is off; then the recipient's mail server is down.
    s.computer_command("shutdown", "bob")
    s.send_mail("while-bob-was-off", "offline-sent")
    s.computer_command("turn-on", "bob")
    s.read_mail("while-bob-was-off", "offline-read")
    check("step 9a: mail for a recipient whose computer is off waits in the mailbox", True)
    s.output("dns-south", "service", "stop", "maild")
    h.wait(lambda: not mail_running(s, "dns-south"), 40, "maild to stop", server.process)
    s.send_mail("queued-for-the-server", "queued-sent")
    queue = h.wait(lambda: (lambda q: q if "tries 1" in q else None)(s.output("dns-north", MAILD, "queue")), 60,
                   "the message to be queued", server.process)
    s.save("queue", queue)
    check("step 9b: with the other mail server down the message stays in the sender's server queue",
          f"bob@{s.south}" in queue, queue)
    s.output("dns-south", "service", "start", "maild")
    s.running("dns-south", "maild")
    s.output("dns-north", MAILD, "flush")
    s.read_mail("queued-for-the-server", "queued-read")
    check("step 9c: and is delivered once that server is back", True)

    # 10: a telephone call, set up and ended.
    dial = s.output("alice", "phone", "dial", f"200@{s.north}", evidence="phone")
    h.wait(lambda: "answered" in s.command(f"trunklinetest answer {at(PHONE)}"), 40, "the phone to ring",
           server.process)
    active = h.wait(lambda: (lambda c: c if "calls=1" in c else None)(s.command("trunklinetest calls")), 30,
                    "the call to be active", server.process)
    talking = s.output("alice", "phone", "status", evidence="phone")
    check("step 10a: a call from a computer on one network rings a phone block on the other, through the "
          "exchange, and is active once answered (signalling only, no audio)", "In call with" in talking,
          f"{dial} | {talking} | {active}")
    check("the dialling program could not open a microphone",
          "consented=false" in active and "Mic CLOSED" in talking, active)
    s.output("alice", "phone", "hangup")
    h.wait(lambda: "calls=0" in s.command("trunklinetest calls"), 30, "the call to end", server.process)
    check("step 10b: hanging up ends the call", True, s.output("alice", "phone", "status", evidence="phone"))

    # 11 and 12: the backbone is cut and repaired.
    answer = s.command(f"setblock {at(BACKBONE)} minecraft:air")
    check("step 11a: a backbone block is removed", answer.startswith("Changed the block"), answer)
    broken = s.do("bob", f"""
        local seen
        drive({{ 'browser', '{s.north}' }}, function(s)
          s.waitFor('Code: ', 90)
          seen = s.text()
          s.char('q')
        end)
        return seen""", "cut")
    check("step 11b: the browser reports the cut with an error code",
          "Code: " in broken and "Welcome to" not in broken, broken)
    diagnosis = s.output("diag", "diagnose", s.north, evidence="cut")
    check("step 11c: the diagnostics station reports a failing check", "FAIL" in diagnosis.upper()
          or "no route" in diagnosis.lower(), diagnosis)
    answer = s.command(f"setblock {at(BACKBONE)} trunkline:fiber_cable")
    check("the backbone block is put back", answer.startswith("Changed the block"), answer)
    s.do("bob", f"""
        local http = require('trunkline.http')
        waitUntil('the route to be back', function()
          local reply = http.get('http://{s.north}/', {{ timeout = 5 }})
          return reply ~= nil and reply.status == 200
        end, 60)""")
    s.browse("bob", s.north, f"Welcome to {s.north}", "repaired")
    check("step 12: after repair the page loads again", True)

    # 13: somebody else's domain.
    s.output("bob", "domain", "set", s.north, "@", "A", "10.9.9.9", evidence="refused-domain")
    s.output("bob", "domain", "key", s.north)
    refused = s.output("bob", "domain", "set", s.north, "@", "A", "10.9.9.9", evidence="refused-domain")
    (s.disk("bob") / ".trunkline" / "keys" / f"{s.north}.key").unlink()
    unchanged = s.output("alice", "nslookup", s.north, evidence="refused-domain")
    check("step 13: the registry refuses a change to a domain from a computer without its key",
          "[denied]" in refused.replace("\n", "") and "10.9.9.9" not in unchanged, f"{refused} | {unchanged}")

    # 14: somebody else's mailbox.
    screen = s.do("bob", f"""
        local seen
        drive({{ '{MAILBOX}', 'alice@{s.north}' }}, function(s)
          s.waitFor('Password', 40)
          s.paste('not-the-password')
          s.key('enter')
          s.waitFor('denied', 40)
          seen = s.text()
          s.key('tab', 4)
          s.key('enter')
        end)
        return seen""", "refused-mailbox")
    check("step 14: a wrong password does not open somebody else's mailbox", "Inbox" not in screen, screen)

    # 15: somebody else's router.
    router = s.do("diag", f"""
        local router = assert(peripheral.find('trunkline_router'))
        local _, code = router.setRules({{ firewall = {{ {{ action = 'deny' }} }} }})
        local _, unlock = router.unlock('not-the-password')
        assert(router.unlock('{s.router_password}'))
        return tostring(code) .. ' ' .. tostring(unlock) .. ' rules=' .. #router.rules().firewall""", "refused-router")
    check("step 15: a router refuses changes from a computer which does not know its password",
          router == "denied denied rules=0", router)

    cellphones = Cellphones(s, addresses)
    cellphones.before_restart()
    business = Commerce(s)
    business.install()
    business.before_restart()
    provider = Provider(s)
    provider.before_restart()

    lines, _ = s.demo_status()
    before = {name: detail for name, (_, detail) in lines.items()}
    records = s.output("diag", "nslookup", s.south, "MX", evidence="before-restart")

    # 16: a clean stop.
    s.command("save-all flush")
    server.stop()
    server.cleanup()
    check("step 16: the server stops cleanly", True)

    # 17 and 18: start again and touch nothing.
    server = h.Server(server.password, server.run + 1)
    s.server = server
    lines, answer = s.wait_ready("the demonstration to come back")
    s.save("status-after-restart", answer)
    after = {name: detail for name, (_, detail) in lines.items()}
    moved = {name: (before[name], after.get(name)) for name in before
             if name != "blocks" and before[name].split()[:3] != after.get(name, "").split()[:3]}
    services_running(s)
    provider.after_restart()
    cellphones.s = s
    cellphones.after_restart()
    business.after_restart()
    check("step 17a: computers, addresses, domains and phones are as before", not moved, moved)
    check("step 17b: DNS records persisted",
          s.output("diag", "nslookup", s.south, "MX", evidence="after-restart").split(" (")[0]
          == records.split(" (")[0])
    s.browse("bob", f"{s.south}/guestbook", "alice: signed-from-north", "after-restart")
    check("step 17c: the guestbook entry persisted", True)
    s.read_mail("queued-for-the-server", "after-restart")
    check("step 17d: mail persisted", True)
    check("step 18a: the services run again by themselves", all(ok for ok, _ in lines.values()), answer)
    s.chat("two", "after-restart-chat")
    s.send_mail("after-the-restart", "after-restart-sent")
    s.read_mail("after-the-restart", "after-restart-read")
    s.browse("alice", s.north, f"Welcome to {s.north}", "after-restart")
    check("step 18b: web, chat and mail work again without any repair", True)

    removed = s.command("trunkline demo remove")
    check("the demonstration is removed cleanly from the console", "Removed" in removed and "Left" not in removed,
          removed)
    s.command(f"forceload remove {area}")
    return server
