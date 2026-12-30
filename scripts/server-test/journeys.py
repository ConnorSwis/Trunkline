"""Five gameplay journeys, each on a world of its own (run.py --only journeys).

Players are server players without a client (/trunklinetest, CellDriver) and, for the new phone pages and device
screens, /trunklinejourney (helper/JourneyDriver.java). Computers run journeys/*.lua and remote steps, which use
only the public Lua functions.

A failed check ends that journey, is recorded, and the next journey still runs. The rules and prices here are
the examples' own; the mod has none of them.
"""
import json
import os
import re
import shutil
import time
import zipfile

import commerce
import scenario

# Journey computers on their own worlds and beside the demonstration.
FIRST_ID = 9100
TOWN = (7000, -60, 7000)


def at(origin, relative):
    return " ".join(str(o + r) for o, r in zip(origin, relative))


class Stage:
    """One world: a server, computers which take remote steps, and stand-in players."""

    def __init__(self, h, name, jar, helper):
        self.h, self.name = h, name
        password = h.install(jar, [helper] if helper else [])
        # Server runs from 10 up, so that run.py's own cleanup (from run 3) also covers these.
        self.number = 10 + len(h.Server.started)
        self.server = h.Server(password, self.number)
        self.s = scenario.Scenario(h, self.server)
        self.s.evidence = h.REPORTS / "journeys" / name
        shutil.rmtree(self.s.evidence, ignore_errors=True)
        self.s.evidence.mkdir(parents=True)
        self.next_id = FIRST_ID
        self.story = None

    def check(self, what, ok, detail=""):
        self.h.check(f"journey {self.name}: {what}", ok, str(detail)[:600])

    def command(self, text):
        return self.s.command(text)

    def test(self, text):
        return self.command(f"trunklinetest {text}")

    def player(self, text):
        return self.command(f"trunklinejourney {text}")

    def wait(self, condition, seconds, what):
        return self.h.wait(condition, seconds, what, self.server.process)

    def forceload(self, x1, z1, x2, z2):
        self.command(f"forceload add {x1} {z1} {x2} {z2}")
        for x, z in ((x1, z1), (x2, z2)):
            self.wait(lambda: "not loaded" not in self.command(f"setblock {x} 100 {z} minecraft:air keep"), 90,
                      "chunks")

    def put(self, position, block):
        self.h.setblock(self.server.rcon, position, block)

    def restart(self):
        """Stops the server cleanly and starts it again on the same world."""
        self.command("save-all flush")
        self.server.stop()
        self.server.cleanup()
        self._start_again()

    def kill(self):
        """A power cut: SIGKILL of the server this object started, then a start on what is on disk."""
        self.server.process.kill()
        self.server.process.wait()
        self.server.rcon.socket.close()
        self.server.cleanup()
        self._start_again()

    def _start_again(self):
        self.server = self.h.Server(self.server.password, 10 + len(self.h.Server.started))
        self.s.server = self.server
        if self.story:
            self.s.wait_ready("the demonstration to come back")
        # Steps which were in flight do not run twice.
        for name in self.s.ids:
            directory = self.s.disk(name) / "remote"
            done = 0
            while (directory / f"{done + 1}.out").exists():
                done += 1
            for pending in directory.glob("*.lua"):
                if pending.stem.isdigit() and int(pending.stem) > done:
                    pending.unlink()
            self.s.sent[name] = done

    def files(self, name, files):
        directory = self.s.disk(name)
        directory.mkdir(parents=True, exist_ok=True)
        journeys = self.h.HERE / "journeys"
        shutil.copy(journeys / "lib.lua", directory / "journey.lua")
        for target, source in files.items():
            if source.endswith(".lua") and (journeys / source).is_file():
                shutil.copy(journeys / source, directory / target)
            else:
                (directory / target).write_text(source)

    def computer(self, name, position, files=None, kind="computer_advanced"):
        """A new computer which takes remote steps."""
        self.s.ids[name], self.next_id = self.next_id, self.next_id + 1
        directory = self.s.disk(name)
        (directory / "remote").mkdir(parents=True, exist_ok=True)
        shutil.copy(self.h.ROOT / "testing/lua-tests/src/test/resources/support/drive.lua",
                    directory / "remote" / "drive.lua")
        shutil.copy(self.h.HERE / "remote.lua", directory / "startup.lua")
        self.files(name, files or {})
        self.put(position, f"computercraft:{kind}{{ComputerId:{self.s.ids[name]},On:1b}}")

    def remote_tab(self, name):
        """Gives a computer which already runs a program (the exchange) a remote driver in a tab of its own."""
        directory = self.s.disk(name)
        (directory / "remote").mkdir(exist_ok=True)
        shutil.copy(self.h.ROOT / "testing/lua-tests/src/test/resources/support/drive.lua",
                    directory / "remote" / "drive.lua")
        shutil.copy(self.h.HERE / "remote.lua", directory / "remote.lua")
        self.files(name, {})
        startup = directory / "startup.lua"
        startup.write_text('shell.openTab("/remote.lua")\n' + startup.read_text())
        self.s.restart_computer(name)

    def do(self, computer, code, seconds=150):
        return self.s.do(computer, "local journey = dofile('/journey.lua')\n" + code, seconds=seconds)

    def json(self, computer, code, seconds=150):
        return json.loads(self.do(computer, code, seconds))

    def demo(self):
        """The demonstration town with its servers and businesses, installed as the scenario and commerce.py do."""
        scenario.build(self.h, self.server, self.s)
        scenario.install_services(self.s)
        self.story = commerce.Commerce(self.s)
        self.story.check = lambda what, ok, detail="": self.check(what, ok, detail)
        self.story.install()

    def customer(self, name, deposit=0):
        """A player with a phone, a number, an account at the demonstration's bank linked to the phone."""
        story, bank = self.story, self.story.domains["bank"]
        story.join(name)
        story.screen(name, "network=\\S.*address=10", f"{name}'s signal")
        story.phone(name, "signup")
        story.screen(name, "registered=true", f"{name}'s number")
        story.phone(name, "watch web")
        story.go(name, f"open https://{bank}/", "Open an account", "the bank")
        story.go(name, "click Open an account", "title=Open an account", "the sign-up page")
        story.go(name, f"form Open|name={name}|password={commerce.PASSWORD}", f"{name}: 0", "a new account")
        story.link_phone(name)
        story.phone(name, "watch web")
        if deposit:
            chest = at(scenario.ORIGIN, commerce.PLACES["counter"])
            self.command(f"item replace block {chest} container.0 with minecraft:emerald {deposit}")
            story.go(name, f"open https://{bank}/counter", "Put coins or items in the counter", "the counter")
            story.go(name, f"form Continue|code={story.counter_code()}", "Take money out", "the code")
            story.go(name, "form Put it in my account", f"Deposited {deposit}", "the deposit")

    def pay_link(self, player, link, amount, say="yes"):
        """The player opens a payment link and answers on the phone's own sheet."""
        story = self.story
        story.phone(player, "watch web")
        page = story.go(player, f"open {link}", "title=Pay|Sign in", "the payment page")
        if "title=Pay" not in page:  # a restart of the bank forgets who was signed in
            story.go(player, f"form Sign in|name={player}|password={commerce.PASSWORD}", "title=Pay", "sign in")
        story.go(player, "form Ask my phone", "Confirm on your phone", "the request")
        story.approve_on_phone(player, amount, say)
        story.phone(player, "watch web")

    def printed(self, position):
        """How many printouts lie in a printer's output slots."""
        items = self.command(f"data get block {position} Items")
        return len(re.findall(r'id: "computercraft:printed_(?:page|pages|book)"', items))

    def close(self):
        self.server.cleanup()


# ------------------------------------------------------------------ 1: the base alone, then an upgrade

def base_only(h, jar, helper):
    stage = Stage(h, "1-base", jar, None)
    try:
        with zipfile.ZipFile(jar) as archive:
            names = archive.namelist()
            # The examples lie on the shelf; none is found by its name before somebody installs it.
            business = [n for n in names if n.endswith((
                "programs/bank.lua", "programs/shop.lua", "programs/isp.lua", "programs/searchd.lua"))]
            copper = json.loads(archive.read("data/trunkline/recipe/copper_cable.json"))
            fibre = json.loads(archive.read("data/trunkline/recipe/fiber_cable.json"))
        stage.check("the base jar puts no business on the path", not business, business)
        stage.check("copper gives more cable than fibre for one craft",
                    copper["result"]["count"] > fibre["result"]["count"], f"{copper['result']} {fibre['result']}")
        ingredients = lambda r: {json.dumps(v, sort_keys=True) for v in (r.get("key") or {}).values()} or {
            json.dumps(v, sort_keys=True) for v in r.get("ingredients", [])}
        stage.check("a fibre run needs a part which copper does not",
                    ingredients(fibre) - ingredients(copper), f"copper {copper} fibre {fibre}")

        origin = TOWN
        stage.forceload(origin[0] - 2, origin[2] - 2, origin[0] + 10, origin[2] + 3)
        stage.put(at(origin, (0, 0, 0)), "trunkline:router")
        for x in range(1, 7):
            stage.put(at(origin, (x, 0, 0)), "trunkline:copper_cable")
        for x in (2, 4):
            stage.put(at(origin, (x, 1, 0)), "trunkline:network_interface")
        stage.put(at(origin, (7, 0, 0)), "trunkline:registry_node")
        stage.computer("web", at(origin, (2, 1, 1)), {"site.lua": "site.lua", "site.domain": "people.craft"})
        stage.computer("reader", at(origin, (4, 1, 1)))
        absent = stage.json("reader", """
            local found = {}
            for _, name in ipairs({ 'bank', 'shop', 'isp', 'hostd-shop', 'searchd' }) do
              -- "searchd" is an unlisted alias for computers from before, so it is looked for on the path.
              local path = shell.resolveProgram(name)
              if path and not path:find("trunkline-examples/", 1, true) then found[#found + 1] = name end
            end
            return journey.json(found)""")
        stage.check("a fresh install offers no business program", not absent, absent)
        stage.do("web", """
            fs.makeDir('/www')
            journey.write('/www/index.html', '<title>People</title><h1>HELLO-BASE</h1>')
            shell.openTab('/site.lua')
            for _ = 1, 240 do
              if fs.exists('/site.ready') then return 'ready' end
              sleep(0.5)
            end
            error('the site did not start')""", seconds=200)
        stage.do("reader", """
            journey.address()
            return drive({ 'browser', 'https://people.craft' }, function(s)
              s.waitFor('HELLO-BASE', 60)
              s.char('q')
            end)""")
        stage.check("a base server serves a site over https under its own name", True)
        stage.restart()
        stage.do("web", "shell.openTab('/site.lua') sleep(3) return 'ok'")
        stage.check("after a restart the domain and certificate are kept",
                    (stage.s.disk("web") / "site.domain").read_text() == "people.craft")
        stage.do("reader", """
            journey.address()
            return drive({ 'browser', 'https://people.craft' }, function(s)
              s.waitFor('HELLO-BASE', 120)
              s.char('q')
            end)""", seconds=200)
    finally:
        stage.close()


# ------------------------------------------------------------------ 2: paid prints and calls

# The seller's side, kept in files so that every step can follow a restart.
PARTS = "package.path = '/pkg/business/?.lua;' .. package.path\n"
SELLER = """
    package.path = '/pkg/business/?.lua;' .. package.path
    local pay = journey.ok(require('biz.pay').new({ bank = journey.read('/bank'), account = 'shop',
      data = '/seller/pay' }))
    local billing = journey.ok(require('biz.billing').open('/seller/billing', { pay = pay }))
    local printing = require('trunkline.print')
    local function order(id) return billing:get(id) end
    local function handOver(crash)
      return function(invoice)
        local job, code, why = printing.submit('127.0.0.1',
          { title = 'order', text = 'ORDER ' .. tostring(invoice.id), ref = tostring(invoice.id) })
        if not job then return nil, tostring(why or code) end
        journey.write('/seller/job-' .. tostring(invoice.id), tostring(job))
        if crash then
          -- So that the step which is running does not run a second time after the restart.
          for _, name in ipairs(fs.list('/remote')) do
            if name:match('^%d+%.lua$') then fs.delete('/remote/' .. name) end
          end
          os.reboot()
        end
        return true
      end
    end
"""


def open_printer(stage):
    """printd in a tab of the seller's computer; needed again after every restart of it."""
    stage.do("diag", "shell.openTab('/pkg/print/printd.lua') sleep(3) return 'ok'")


def seller(stage, code, seconds=150):
    return stage.do("diag", SELLER + code, seconds)


def invoice(stage, amount):
    """A new invoice and its payment link."""
    made = json.loads(seller(stage, f"""
        local made = journey.ok(billing:create({{ subject = 'cora', amount = {amount}, what = 'one print' }}))
        local id = made.id or made
        return journey.json({{ id = id, link = journey.ok(billing:link(id)) }})"""))
    return made["id"], made["link"]


def settle(stage, ref):
    return seller(stage, f"""
        billing:settle({json.dumps(ref)})
        return journey.json(order({json.dumps(ref)}))""")


def paid_services(h, jar, helper):
    stage = Stage(h, "2-paid", jar, helper)
    try:
        stage.demo()
        stage.customer("cora", deposit=20)
        story = stage.story
        printer = at(scenario.ORIGIN, (0, 1, 11))  # beside the diagnostics computer
        stage.put(printer, "computercraft:printer[facing=north]")
        stage.command(f"item replace block {printer} container.0 with minecraft:black_dye 64")
        stage.command(f"item replace block {printer} container.1 with minecraft:paper 64")
        stage.files("diag", {"bank": story.domains["bank"]})
        stage.s.package("diag", "business", "print")
        stage.do("diag", "shell.run('/pkg/print/printd.lua', 'allow', 'all') return 'ok'")
        open_printer(stage)

        # Closing the checkout early: nothing is paid and nothing is printed.
        early, link = invoice(stage, 2)
        story.phone("cora", "watch web")
        story.go("cora", f"open {link}", "title=Sign in|title=Pay", "the payment page")
        story.phone("cora", "open trunkline:home")
        settle(stage, early)
        seller(stage, f"billing:fulfil({json.dumps(early)}, handOver(false)) return 'asked'")
        stage.check("a checkout closed early prints nothing and moves nothing",
                    stage.printed(printer) == 0 and story.balance("cora") == 20, story.balance("cora"))

        # Interrupted after the debit: the server is killed before the seller ever asks.
        debit, link = invoice(stage, 2)
        stage.pay_link("cora", link, "2 ")
        stage.wait(lambda: story.balance("cora") == 18, 60, "the debit")
        stage.command("save-all flush")
        stage.kill()
        open_printer(stage)
        story.join("cora")
        story.screen("cora", "registered=true", "cora's phone after the restart")
        settle(stage, debit)
        seller(stage, f"billing:fulfil({json.dumps(debit)}, handOver(false)) return 'ok'")
        stage.wait(lambda: stage.printed(printer) >= 1, 90, "the print")
        seller(stage, f"billing:fulfil({json.dumps(debit)}, handOver(false)) return 'again'")
        time.sleep(10)
        stage.check("killed after the debit, the order is printed once and paid once",
                    stage.printed(printer) == 1 and story.balance("cora") == 18,
                    f"{stage.printed(printer)} printouts, balance {story.balance('cora')}")

        # Interrupted during the grant: the seller's computer restarts after the job was queued, before its own
        # record says done. It may finish or ask a person, but never prints or charges again.
        crash, link = invoice(stage, 2)
        stage.pay_link("cora", link, "2 ")
        settle(stage, crash)
        number = stage.s.post("diag", "local journey = dofile('/journey.lua')\n" + SELLER
                              + f"billing:fulfil({json.dumps(crash)}, handOver(true)) return 'no reboot'")
        stage.wait(lambda: (stage.s.disk("diag") / "seller" / f"job-{crash}").exists(), 90, "the queued job")
        time.sleep(5)
        stage.s.sent["diag"] = number - 1
        open_printer(stage)
        state = json.loads(seller(stage, f"""
            billing:fulfil({json.dumps(crash)}, handOver(false))
            return journey.json({{ invoice = order({json.dumps(crash)}), review = pay:review() }})"""))
        time.sleep(15)
        stage.check("interrupted during the grant: at most one more printout, or the order waits for a person",
                    stage.printed(printer) in (1, 2) and story.balance("cora") == 16
                    and (stage.printed(printer) == 2 or state["review"]),
                    f"{stage.printed(printer)} printouts, {state}")

        # Orders at once, with the printer's output full and then the printer broken while it works.
        refs = [invoice(stage, 1) for _ in range(3)]
        for ref, link in refs[:2]:
            stage.pay_link("cora", link, "1 ")
        before = stage.printed(printer)
        for slot in range(7, 13):
            stage.command(f"item replace block {printer} container.{slot} with minecraft:stick 1")
        for ref, _ in refs:
            settle(stage, ref)
            seller(stage, f"billing:fulfil({json.dumps(ref)}, handOver(false)) return 'ok'")
        time.sleep(8)
        for slot in range(7, 13):
            stage.command(f"item replace block {printer} container.{slot} with minecraft:air")
        stage.put(printer, "minecraft:air")
        time.sleep(2)
        stage.put(printer, "computercraft:printer[facing=north]")
        stage.command(f"item replace block {printer} container.0 with minecraft:black_dye 64")
        stage.command(f"item replace block {printer} container.1 with minecraft:paper 64")
        time.sleep(20)
        unpaid = json.loads(seller(stage, f"return journey.json(order({json.dumps(refs[2][0])}))"))
        stage.check("two of three orders are paid, the third is not, and nothing is printed twice",
                    story.balance("cora") == 14 and stage.printed(printer) <= 2
                    and not (stage.s.disk("diag") / "seller" / f"job-{refs[2][0]}").exists(),
                    f"balance {story.balance('cora')}, {before} before, now {stage.printed(printer)}, {unpaid}")

        # Per-minute calls, from the public call.ended event.
        exchange = "dns-north"  # where the north exchange runs
        stage.s.package(exchange, "business")
        stage.files(exchange, {"meter.lua": "meter.lua"})
        startup = stage.s.disk(exchange) / "startup.lua"
        startup.write_text('shell.openTab("/meter.lua")\n' + startup.read_text())
        stage.s.restart_computer(exchange)
        time.sleep(15)
        story.join("dan")
        story.screen("dan", "network=\\S.*address=10", "dan's signal")
        story.phone("dan", "signup")
        dan = re.search(r"number=(\d+)", story.screen("dan", "number=\\d+ .*registered=true", "dan's number")).group(1)
        story.screen("cora", "registered=true", "cora again")
        story.phone("cora", f"dial {dan}")
        story.screen("dan", "call=\\[ringing_in", "ringing")
        story.phone("dan", "pickup")
        time.sleep(70)
        story.phone("cora", "hangup")
        seen = stage.s.disk(exchange) / "meter" / "seen"
        records = stage.wait(lambda: list(seen.glob("*")) if seen.is_dir() else None, 90, "the call's invoice")
        record = json.loads(records[0].read_text())
        stage.check("a call of 70 seconds is one invoice with its talk time",
                    len(records) == 1 and 65 <= record["talk"] <= 90, records and record)
        stage.restart()
        time.sleep(30)
        stage.check("after a restart the call is not billed again", len(list(seen.glob("*"))) == 1)
    finally:
        stage.close()


# ------------------------------------------------------------------ 3: wholesale and rented coverage

# S at the origin with the web server west of it; two carriers U (north) and U2 (south); the ISP I with two
# customers east of it. Runs are laid so that no two touch.
ROUTERS = {"S": (0, 0, 0), "U": (10, 0, -6), "U2": (10, 0, 6), "I": (20, 0, 0)}

FIND = """
    local router = journey.ok(peripheral.find('trunkline_router'), 'no router here')
    journey.ok(router.unlock('journey-password'))
    -- Names of other routers are only known once heard; the side a cable leaves by is fixed here: the carriers
    -- reach I on their east side, and I reaches U to the north and U2 to the south.
    local function id(name)
      local side = ({ I = 'east', U = 'north', U2 = 'south' })[name]
      for _, n in ipairs(router.neighbours()) do
        if n.side == side then return n.id end
      end
      error('no neighbour on side ' .. side .. ': ' .. textutils.serialise(router.neighbours()))
    end
"""

# What this router sells its one customer, as JSON.
SOLD = """
    for _, n in ipairs(router.neighbours()) do
      if n.sells then return journey.json(n.sells) end
    end
    return journey.json({})
"""


def wholesale(h, jar, helper):
    stage = Stage(h, "3-wholesale", jar, helper)
    try:
        origin = (7200, -60, 7200)
        stage.forceload(origin[0] - 10, origin[2] - 8, origin[0] + 30, origin[2] + 8)
        for name, pos in ROUTERS.items():
            stage.put(at(origin, pos), "trunkline:router")
            stage.test(f"router {at(origin, pos)} name {name}")
            stage.command(f"trunkline password set {at(origin, pos)} journey-password")
        cable = lambda x, z: stage.put(at(origin, (x, 0, z)), "trunkline:fiber_cable")
        for side in (-1, 1):
            for z in range(1, 7):
                cable(0, side * z)
                cable(20, side * z)
            for x in range(1, 10):
                cable(x, side * 6)
            for x in range(11, 20):
                cable(x, side * 6)
        for x in list(range(-8, 0)) + list(range(21, 29)):
            cable(x, 0)
        for x in (-6, -3, 23, 26):
            stage.put(at(origin, (x, 1, 0)), "trunkline:network_interface")
        stage.put(at(origin, (-9, 0, 0)), "trunkline:registry_node")
        stage.computer("server", at(origin, (-6, 1, 1)))
        stage.computer("one", at(origin, (23, 1, 1)))
        stage.computer("two", at(origin, (26, 1, 1)))
        for name, (x, y, z) in ROUTERS.items():
            stage.computer(f"ctl-{name}", at(origin, (x, y + 1, z)))
        # A placed router is a home router, which makes no agreements: these are plain routed ones.
        for name in ROUTERS:
            stage.do(f"ctl-{name}", FIND + "journey.ok(router.set({ role = 'routed' })) return 'routed'")
        stage.do("server", """
            journey.address()
            fs.makeDir('/www')
            journey.write('/www/big.txt', ('x'):rep(3000))
            shell.openTab('webd', '/www')
            sleep(3)
            return 'ok'""")
        address = stage.do("server", "return journey.address()")
        fetch = f"""
            journey.address()
            local reply = require('trunkline.http').get('http://{address}/big.txt', {{ timeout = 8 }})
            if reply and reply.status == 200 then return 'ok' end
            return 'no'"""
        stage.wait(lambda: stage.do("one", fetch) == "ok", 120, "the first fetch")

        for upstream in ("U", "U2"):
            stage.do(f"ctl-{upstream}", FIND + """
                journey.ok(router.setRules({ transit = 'agreements' }))
                journey.ok(router.setNeighbour(id('I'), { sell = { name = 'ISP', down = 4000, bytes = 24000 } }))
                return 'sold'""")
        stage.check("without the buyer's acceptance the agreement carries nothing", stage.do("one", fetch) == "no")
        stage.do("ctl-I", FIND + """
            journey.ok(router.setNeighbour(id('U'), { accept = true, cost = 1 }))
            journey.ok(router.setNeighbour(id('U2'), { cost = 50 }))
            return 'accepted U'""")
        stage.check("two customers behind the ISP's router reach the server through the sold capacity",
                    stage.do("one", fetch) == "ok" and stage.do("two", fetch) == "ok")
        results = [stage.do(name, fetch) for _ in range(8) for name in ("one", "two")]
        sold = stage.json("ctl-U", FIND + SOLD)
        used = sold["used"]["up"] + sold["used"]["down"]
        stage.check("both customers share one allowance and it stops them both",
                    results[-1] == "no" and results[-2] == "no" and used <= 24000 + 4000, f"{results} {sold}")
        extended = stage.json("ctl-U", FIND + """
            local first = journey.ok(router.setNeighbour(id('I'), { sell = { addBytes = 24000 } },
              { requestId = 'order-1' }))
            local again = journey.ok(router.setNeighbour(id('I'), { sell = { addBytes = 24000 } },
              { requestId = 'order-1' }))
            return journey.json({ first = first, again = again })""")
        stage.check("a repeated extension with the same operation is applied once",
                    extended["first"]["bytes"] == extended["again"]["bytes"] and extended["again"]["repeated"], extended)
        stage.check("after the extension traffic flows again", stage.do("one", fetch) == "ok")

        stage.do("ctl-I", FIND + "journey.ok(router.setNeighbour(id('U2'), { accept = true })) return 'accepted U2'")
        stage.put(at(origin, (15, 0, -6)), "minecraft:air")
        stage.wait(lambda: stage.do("one", fetch) == "ok", 90, "the failover")
        backup = stage.json("ctl-U2", FIND + SOLD)
        stage.check("with the first carrier's fibre cut the second carries it",
                    backup["used"]["up"] + backup["used"]["down"] > 0, backup)
        stage.restart()
        stage.do("server", "journey.address() shell.openTab('webd', '/www') sleep(3) return 'ok'")
        stage.wait(lambda: stage.do("one", fetch) == "ok", 180, "traffic after the restart")
        kept = stage.json("ctl-U", FIND + """
            for _, n in ipairs(router.neighbours()) do
              if n.sells then return journey.json({ transit = router.rules().transit, sells = n.sells }) end
            end
            return journey.json({ transit = router.rules().transit })""")
        stage.check("agreements and their use are kept over a restart",
                    kept.get("sells") and kept["transit"] == "agreements", kept)
    finally:
        stage.close()
    rented_coverage(h, jar, helper)


def find_block(stage, origin, block, box):
    for x in box[0]:
        for y in box[1]:
            for z in box[2]:
                if "Test passed" in stage.command(f"execute if block {at(origin, (x, y, z))} {block}"):
                    return (x, y, z)
    raise AssertionError(f"no {block} found")


def free_side(stage, origin, pos):
    for dx, dy, dz in ((0, 0, -1), (0, 0, 1), (-1, 0, 0), (1, 0, 0), (0, 1, 0)):
        side = (pos[0] + dx, pos[1] + dy, pos[2] + dz)
        if "Test passed" in stage.command(f"execute if block {at(origin, side)} minecraft:air"):
            return side
    raise AssertionError(f"no room beside {pos}")


def rented_coverage(h, jar, helper):
    """The town's tower (the first carrier's) is rented to the second exchange; its subscriber roams with a SIM."""
    stage = Stage(h, "3b-coverage", jar, helper)
    try:
        stage.demo()
        origin, north, south = scenario.ORIGIN, stage.s.north, stage.s.south
        tower = find_block(stage, origin, "trunkline:radio_tower", (range(12, 15), range(0, 8), range(0, 5)))
        stage.computer("mast", at(origin, free_side(stage, origin, tower)))
        stage.test(f"password {at(origin, tower)} journey-password")  # what the owner types on its screen
        station = """
            local radio
            for _, name in ipairs(peripheral.getNames()) do
              if peripheral.getType(name):find('tower') then radio = peripheral.wrap(name) end
            end
            journey.ok(radio, 'no tower here')
            radio.unlock('journey-password')
        """
        stage.do("mast", station + f"""
            journey.ok(radio.set({{ joining = 'carriers' }}))
            journey.ok(radio.setCarrier('{south}', {{ down = 4000, bytes = 100000, announce = true }}))
            return 'leased'""")
        story = stage.story
        story.join("dan")
        story.screen("dan", "network=\\S.*address=10", "dan's signal")
        story.phone("dan", f"exchange {south}")
        dan = re.search(r"number=(\d+)", story.screen("dan", f"number=\\d+ domain={re.escape(south)} .*registered=true",
                                                      "dan's number")).group(1)
        pbx = "dns-south"  # where the second carrier's exchange runs; dan's number is there
        stage.files(pbx, {})  # steps of this journey load /journey.lua
        stage.command("item replace entity dan hotbar.1 with trunkline:sim_card")
        stage.player("sim dan insert")
        stage.wait(lambda: "inserted=true" in stage.player("view dan sim"), 30, "the blank card in")
        stage.player("sim dan move")
        sim = stage.wait(lambda: (lambda v: v if f"number={dan}" in v else None)(stage.player("view dan sim")), 60,
                         "the number on the SIM")
        stage.check("the number moves onto a SIM card", dan in sim, sim)
        story.join("eve")
        story.screen("eve", "network=\\S.*address=10", "eve's signal")
        stage.player("sim dan eject")
        stage.command("clear dan trunkline:sim_card")
        gone = stage.wait(lambda: (lambda v: v if "inserted=false" in v else None)(stage.player("view dan sim")), 30,
                          "the card out")
        stage.check("without the card the phone no longer has the number", dan not in gone, gone)
        code = stage.do(pbx, f"return output('/pkg/exchange/pbxd.lua', 'replace', '{dan}')")
        found = re.search(r"\b([A-Z0-9]{4}(?:-[A-Z0-9]{4}){2})\b", code)
        stage.check("the operator issues a replacement code", found, code)
        stage.command("item replace entity dan hotbar.1 with trunkline:sim_card")
        stage.player("sim dan insert")
        stage.player(f"sim dan activate \"{south}\" \"{found.group(1)}\"")
        stage.wait(lambda: dan in stage.player("view dan sim"), 90, "the number back on the new card")
        stage.check("a lost card is replaced and the number works on the new one", True)
        # The mast lets the card in once the exchange has signed its pass, which comes with a registration over the
        # town's Wi-Fi; only then can the tower be joined.
        served = lambda: re.search(r"registered=true network=Trunkline-Tower ", stage.test("cell dan state"))

        def joined():
            if served():
                return True
            story.phone("dan", "join Trunkline-Tower")
            time.sleep(3)

        stage.wait(joined, 180, "service on the rented tower")
        stage.check("the other carrier's subscriber is served on the rented tower", True, stage.test("cell dan state"))
        stage.do("mast", station + f"journey.ok(radio.setCarrier('{south}', {{ blocked = true }})) return 'suspended'")
        stage.wait(lambda: not served(), 120, "the lease to stop service")
        stage.check("a revoked lease ends the other carrier's service on this tower", True,
                    stage.test("cell dan state"))
        stage.do("mast", station + f"journey.ok(radio.setCarrier('{south}', {{ blocked = false }})) return 'restored'")
        stage.wait(joined, 180, "service back")
        stage.check("restoring the lease restores service", True)
    finally:
        stage.close()


# ------------------------------------------------------------------ 4: a site designer and an app

def designer(h, jar, helper):
    stage = Stage(h, "4-designer", jar, helper)
    try:
        stage.demo()
        story = stage.story
        stage.files("diag", {"site.lua": "site.lua", "site.domain": "club.craft", "site.apps": "1"})
        stage.do("diag", """
            shell.openTab('/site.lua')
            for _ = 1, 240 do
              if fs.exists('/site.ready') then return 'ready' end
              sleep(0.5)
            end
            error('the site did not start')""", seconds=200)
        content = "local content = journey.ok(require('trunkline.content').open('/content', {}))\n"
        notify = ("local notify = journey.ok(require('trunkline.notify').new('/notify', "
                  "{ host = 'club.craft', name = 'Club' }))\n")
        granted = json.loads(stage.do("diag", content + """
            local code = journey.ok(content:grant('editor', 'designer'))
            local token = journey.ok(content:redeem(code))
            local again = content:redeem(code)
            journey.ok(content:put('index.html', '<title>Club</title><h1>RELEASE-ONE</h1>'))
            local one = journey.ok(content:publish('first'))
            journey.ok(content:put('index.html', '<title>Club</title><h1>RELEASE-TWO</h1>'))
            local two = journey.ok(content:publish('second'))
            local script = content:put('steal.lua', 'os.shutdown()')
            return journey.json({ token = token, again = again ~= nil, one = one, two = two,
              script = script ~= nil, role = content:role(token) })"""))
        stage.check("a hired designer redeems a one-time code once and cannot upload programs",
                    granted["role"] == "editor" and not granted["again"] and not granted["script"], granted)
        story.join("cora")
        story.screen("cora", "network=\\S.*address=10", "cora's signal")
        story.phone("cora", "signup")
        story.screen("cora", "registered=true", "cora's number")
        story.phone("cora", "watch web")
        story.go("cora", "open https://club.craft/", "RELEASE-TWO", "the published page")
        stage.do("diag", content + f"journey.ok(content:rollback({granted['one']})) return 'back'")
        story.go("cora", "reload", "RELEASE-ONE", "the earlier release")
        stage.check("a release is published and rolled back", True)
        removed = stage.do("diag", content + f"""
            for _, grant in ipairs(content:grants()) do
              if grant.label == 'designer' then journey.ok(content:revoke(grant.id)) end
            end
            local code = journey.ok(content:grant('viewer', 'designer'))
            journey.ok(content:redeem(code))
            return tostring(content:role({json.dumps(granted['token'])}))""")
        stage.check("removed access stays removed, also when the same label is granted again", removed == "nil",
                    removed)

        stage.player("apps cora look \"https://club.craft/\"")
        stage.wait(lambda: "host=club.craft" in stage.player("view cora apps"), 60, "the install offer")
        stage.player("apps cora take club.craft true")
        app = stage.wait(lambda: (lambda v: v if "host=club.craft" in v else None)(stage.player("view cora apps")),
                         60, "the installed app")
        stage.check("the site is installed on the phone", "id=" in app, app)
        # A notice goes to who has subscribed by then, which the phone does by itself shortly after installing.
        stage.wait(lambda: stage.do("diag", notify + "return tostring(#notify:subscribers())") != "0", 90,
                   "the phone to subscribe")
        stage.do("diag", notify + """
            journey.ok(notify:broadcast({ title = 'MEETING', body = 'Tonight', path = '/' }))
            return 'sent'""")
        stage.wait(lambda: "MEETING" in stage.player("view cora apps"), 180, "the notice")
        stage.check("a notice reaches the phone", True)
        identity = re.search(r"App\[id=([^,\]]+)", app)
        stage.check("the app has an id", identity, app)
        stage.do("diag", notify + """
            for _, subscriber in ipairs(notify:subscribers()) do
              journey.ok(notify:revoke(subscriber.id or subscriber.account))
            end
            notify:broadcast({ title = 'AFTER-REVOKE', body = 'no', path = '/' })
            return 'revoked'""")
        time.sleep(90)
        stage.check("a revoked phone receives nothing more", "AFTER-REVOKE" not in stage.player("view cora apps"))

        # The domain passes to somebody else: the installed app and its permission do not pass with it. The new
        # owner's key is made here, and the site then runs with a certificate made with it.
        stage.do("diag", """
            local registry = require('trunkline.registry')
            local key = journey.ok(registry.createKey('heir.craft'))
            journey.ok(registry.transfer('club.craft', trunkline.crypto.toHex(key.public)))
            fs.delete('/.trunkline/keys/club.craft.key')
            fs.copy('/.trunkline/keys/heir.craft.key', '/.trunkline/keys/club.craft.key')
            journey.ok(require('trunkline.secure').newCert('club.craft'))
            fs.delete('/site.ready')
            return 'transferred'""")
        stage.s.restart_computer("diag")
        stage.do("diag", """
            journey.address()
            shell.openTab('/site.lua')
            waitUntil('the site to run again', function() return fs.exists('/site.ready') end, 120)""", seconds=200)
        # The phone learns of the new key when it next visits the site.
        story.phone("cora", "watch web")
        story.go("cora", "open https://club.craft/", "RELEASE-ONE", "the site under its new owner")
        owned = []

        def look():
            stage.player("apps cora look \"https://club.craft/\"")
            time.sleep(10)  # a phone may look ten times in a minute
            owned[:] = [stage.player("view cora apps")]
            return "newOwner=true" in owned[0] or "host=club.craft, name=Club, wantsNotify=true, icon=, from=club.craft, installed=false" in owned[0]

        try:
            stage.wait(look, 180, "the phone to see the new owner")
        except AssertionError:
            pass
        stage.check("after the domain changes hands the old permission does not carry over", look(), owned[0])
    finally:
        stage.close()


# ------------------------------------------------------------------ 5: a cancelled order

def cancelled_order(h, jar, helper):
    stage = Stage(h, "5-cancelled", jar, helper)
    try:
        origin = (7400, -60, 7400)
        stage.forceload(origin[0] - 4, origin[2] - 4, origin[0] + 12, origin[2] + 4)
        for x in range(-1, 9):
            stage.put(at(origin, (x, -1, 0)), "minecraft:stone")
        stage.computer("depot", at(origin, (5, 0, 0)))
        stage.s.package("depot", "business")

        # A stale approval: an invoice which was cancelled cannot be handed over, however it is settled.
        stale = stage.do("depot", PARTS + """
            local billing = journey.ok(require('biz.billing').open('/depot/billing', {}))
            local made = journey.ok(billing:create({ subject = 'cora', amount = 1, what = 'late order' }))
            local id = made.id or made
            journey.ok(billing:cancel(id, 'seller'))
            local approved = billing:approve(id, 'cora')
            local settled = billing:settleManual(id, 'seller', 'cash')
            local handed = billing:fulfil(id, function() return true end)
            return tostring(approved and true or false) .. ' ' .. tostring(settled and true or false) .. ' ' ..
              tostring(handed and true or false)""")
        stage.check("a cancelled order takes no approval and hands nothing over", stale == "false false false", stale)
    finally:
        stage.close()


JOURNEYS = (("1", base_only), ("2", paid_services), ("3", wholesale), ("4", designer), ("5", cancelled_order))


def run_all(h, jar, helper, only=None):
    failed = []
    # TRUNKLINE_JOURNEYS=23 runs only those, for a repair.
    only = only or os.environ.get("TRUNKLINE_JOURNEYS")
    for number, journey in JOURNEYS:
        if only and number not in only:
            continue
        h.log(f"=== journey {number}")
        try:
            journey(h, jar, helper)
        except Exception as error:  # one journey's failure does not hide the others
            failed.append(number)
            h.log(f"journey {number} failed: {type(error).__name__}: {error}")
        finally:
            for server in h.Server.started:
                server.cleanup()
    if failed:
        raise AssertionError(f"journeys {', '.join(failed)} failed")
