"""The business demonstration on the real dedicated server.

Players are server players without a game client. What they do with a phone goes through the same packets a
client sends: a right click with the phone in hand, then clicks on its screen. An approval can only be given that
way, on the request's sheet, by the player carrying the phone. Items are put into the chests by command, which
stands for a player dropping them in.
"""
import json
import re
import shutil
import time

from scenario import BANK_PASSWORD, at

EMERALD = "minecraft:emerald"
# Where the players stand: by the demonstration's Wi-Fi, within reach of the paid network too.
SPOT = (9, 0, 0)
PLACES = {"vault": (17, 2, 1), "counter": (17, 1, 2), "stock": (20, 2, 1), "pickup": (20, 1, 2)}
PASSWORD = "secret-emeralds"


class Commerce:
    def __init__(self, s):
        self.s = s
        self.domains = {}

    # ------------------------------------------------------------------ plumbing

    def check(self, name, ok, detail=""):
        self.s.h.check(f"business: {name}", ok, detail)

    def test(self, text):
        return self.s.command(f"trunklinetest {text}")

    def until(self, command, wanted, what, seconds=90):
        last = []

        def ask():
            answer = self.test(command)
            last[:] = [answer]
            return answer if re.search(wanted, answer) else None

        try:
            return self.s.h.wait(ask, seconds, what, self.s.server.process)
        except AssertionError:
            self.s.save("failed", f"{command}\n{last[0] if last else ''}")
            raise AssertionError(f"{what}: {last[0] if last else 'no answer'}")

    def phone(self, player, text):
        answer = self.test(f"cell {player} {text}")
        if re.match(r"refused|Unknown|Incorrect|Expected", answer):
            raise AssertionError(f"cell {player} {text}: {answer}")
        return answer

    def screen(self, player, wanted, what, seconds=90):
        return self.until(f"cell {player} screen", wanted, what, seconds)

    def page(self, player, wanted, what):
        """The page the phone ends up with."""
        return self.until(f"cell {player} page", f"loading=false.*(?:{wanted})", what)

    def go(self, player, text, wanted, what):
        """One click in the phone's browser, and the page it leads to."""
        time.sleep(1.1)  # the browser allows ten pages in ten seconds
        self.phone(player, text)
        return self.page(player, wanted, what)

    def join(self, name):
        answer = self.test(f"player {name} join {at(SPOT)}")
        if "joined" not in answer:
            raise AssertionError(f"join {name}: {answer}")
        self.phone(name, "use")

    def chest(self, name):
        """Item name to count, as the server has the chest."""
        answer = self.s.command(f"data get block {at(PLACES[name])} Items")
        found = {}
        for slot in re.findall(r"\{[^{}]*\}", answer):
            item = re.search(r'id: "([\w:]+)"', slot)
            count = re.search(r"count: (\d+)", slot)
            if item and count:
                found[item.group(1)] = found.get(item.group(1), 0) + int(count.group(1))
        return found

    def journal(self):
        return (self.s.disk("bank") / "srv" / "bank" / "journal").read_text()

    def balance(self, account):
        total = 0
        for line in self.journal().splitlines():
            entry = json.loads(line)
            total += entry["amount"] * ((entry["to"] == account) - (entry["from"] == account))
        return total

    def items(self, account):
        held = {}
        for line in self.journal().splitlines():
            for move in json.loads(line).get("items", []):
                held[move["key"]] = held.get(move["key"], 0) + move["count"] * (
                    (move["to"] == account) - (move["from"] == account))
        return held

    def counter_code(self):
        return (self.s.disk("bank") / "srv" / "bank" / "counter").read_text().strip()

    def sheet(self, player, wanted):
        """Opens the confirm sheet of the first request on the page and returns what it says."""
        self.phone(player, "confirm")
        wanted = rf"sheet=\[ready {re.escape(self.domains['bank'])} '[^']*{wanted}"
        self.screen(player, wanted, "the sheet")
        self.phone(player, "sheet")
        return self.screen(player, wanted, "the sheet on the screen")

    def answer(self, player, say):
        time.sleep(1.5)  # a yes counts only after the sheet has been up for a moment
        self.phone(player, say)
        self.screen(player, r"sheet=\[done ", "the answer to be delivered")

    def link_phone(self, player):
        """Installs the bank's app from its "Link your phone" page and confirms the link on the sheet."""
        bank = self.domains["bank"]
        self.go(player, "form More", "Link your phone", "the other things the bank does")
        self.go(player, "click Link your phone", "Link this phone", "the link page")
        self.phone(player, "install")
        self.s.h.wait(lambda: self.test(f"cell {player} take {bank}") == "installed", 60, "the bank's app",
                      self.s.server.process)
        self.sheet(player, "Link this phone to the account")
        self.answer(player, "yes")

    def approve_on_phone(self, player, amount, say):
        """From the page which waits for the answer: the list of what waits, its sheet, and the holder's tap."""
        self.go(player, "click Confirm on your phone", "Waiting for your yes", "what waits for a yes")
        asked = self.sheet(player, amount)
        self.answer(player, say)
        return asked

    def install(self):
        """The bank, the shop and the provider of examples/business, each on a computer of its own with a domain
        of its own, as their READMEs say."""
        s = self.s
        north = s.addresses["web-north"]
        for x in range(18, 21):
            s.block((x, 0, 2), "trunkline:copper_cable")
        # The bank and the shop have a chest on top and one behind; the provider stands beside the north router.
        places = {"bank": ((17, 1, 1), (17, 0, 1)), "shop": ((20, 1, 1), (20, 0, 1)), "isp": ((0, 1, 2), (1, 1, 2))}
        for name, (position, port) in places.items():
            s.place(name, position, "business", "members", "desk", interface=port)
        for name in ("vault", "counter", "stock", "pickup"):
            s.block(PLACES[name], "minecraft:chest")
        s.command(f"item replace block {at(PLACES['vault'])} container.20 with minecraft:diamond 8")
        s.command(f"item replace block {at(PLACES['stock'])} container.0 with minecraft:apple 32")

        self.domains = {name: name.replace("isp", "net") + "." + s.north.split(".", 1)[1]
                        for name in ("bank", "shop", "isp")}
        self.domains["net"] = self.domains.pop("isp")
        for name, computer, host in (("bank", "bank", 20), ("shop", "shop", 21), ("net", "isp", 22)):
            domain = self.domains[name]
            address = s.fixed_address(computer, north, host)
            s.do(computer, f"""
                local registry = require('trunkline.registry')
                waitUntil('the registry', function() return registry.register('{domain}') end, 90)
                local record = assert(require('trunkline.dnsserver').record(
                  {{ name = '@', type = 'A', value = '{address}' }}, '{domain}'))
                assert(registry.setRecords('{domain}', {{ record }}))
                assert(require('trunkline.secure').newCert('{domain}'))""")

        bank, shop = self.domains["bank"], self.domains["shop"]
        settings = {
            "bank": f"""{{ domain = "{bank}", name = "Demo Bank", unit = "emeralds", sign = "E",
                money = {{ {{ item = "{EMERALD}", value = 1 }}, {{ item = "minecraft:emerald_block", value = 9 }} }},
                vault = "top", counter = "back",
                accounts = {{ shop = "{BANK_PASSWORD}", net = "{BANK_PASSWORD}" }},
                shops = {{ shop = "{shop}" }}, opening = {{ shop = {{ ["minecraft:diamond"] = 8 }} }} }}""",
            "shop": f"""{{ domain = "{shop}", name = "Demo Shop", bank = "{bank}", account = "shop",
                unit = "emeralds", stock = "top", pickup = "back", goods = {{
                {{ item = "minecraft:diamond", name = "Diamond", count = 1, price = 5, deliver = "account" }},
                {{ item = "minecraft:apple", name = "Apples", count = 4, price = 1 }} }} }}""",
            "isp": f"""{{ domain = "{self.domains['net']}", name = "Demo Net", bank = "{bank}", account = "net",
                unit = "emeralds", password = "{self.router_password()}", plans = {{
                {{ name = "Taster", price = 1, rate = 4000, allowance = 12000, minutes = 10 }} }} }}""",
        }
        for name, text in settings.items():
            (s.disk(name) / "etc").mkdir(exist_ok=True)
            (s.disk(name) / "etc" / f"{name}.cfg").write_text(text)
            s.enable(name, name, f"/pkg/business/{name}/{name}.lua")
        self.check("the bank, the shop and the provider are installed from examples/ and run", True, self.domains)

    def router_password(self):
        """The north router's, as the sign beside it says."""
        sign = self.s.command(f"data get block {at((-1, 1, 2))} front_text")
        return re.search(r"password:[^a-z0-9]+([a-z0-9]{8})", sign).group(1)

    def close_network(self, closed):
        """The provider's router settings of examples/business/isp: closed to devices without service, with the
        portal and the addresses a customer needs to pay: the name server and the bank."""
        s = self.s
        rules = "{ open = true }"
        if closed:
            rules = (f"{{ open = false, portal = 'https://{self.domains['net']}/', free = {{ "
                     f"'{s.addresses['dns-north']}', '{s.addresses['bank']}' }} }}")
        s.do("isp", f"""
            local router = assert(peripheral.find('trunkline_router'))
            assert(router.unlock('{self.router_password()}'))
            assert(router.setRules({rules}))
            if {str(not closed).lower()} then
              -- Used up service holds on an open router too, so what was sold is taken back.
              for _, row in ipairs(assert(router.devices({{ only = 'customers' }})).devices) do
                assert(router.setDevice(row.deviceId, {{ service = false }}))
              end
            end""")

    # ------------------------------------------------------------------ the story

    def before_restart(self):
        bank, shop = self.domains["bank"], self.domains["shop"]
        self.join("cora")
        self.screen("cora", "network=Trunkline-Demo.*address=10|network=\\S.*address=10", "cora's signal")
        self.phone("cora", "signup")
        self.screen("cora", "number=1\\d{3} domain=\\S+ registered=true", "cora's number")

        # Money: real emeralds in the chest behind the bank.
        self.s.command(f"item replace block {at(PLACES['counter'])} container.0 with {EMERALD} 20")
        self.go("cora", f"open https://{bank}/", "Open an account", "the bank's page over https")
        self.go("cora", "click Open an account", "title=Open an account", "the sign-up page")
        home = self.go("cora", f"form Open|name=cora|password={PASSWORD}", "cora: 0 emeralds", "a new account")
        self.check("a player opens an account on the phone", True, home[:300])

        self.link_phone("cora")
        self.check("and links the phone to the bank with its app and a yes on the sheet", True)

        self.phone("cora", "watch web")
        def stand():
            self.go("cora", f"form Continue|code={self.counter_code()}", "Take money out", "the counter")

        self.go("cora", f"open https://{bank}/counter", "Put coins or items in the counter", "the counter")
        stand()
        page = self.go("cora", "form Put it in my account", "Deposited 20", "the deposit")
        self.check("depositing moves real items into the vault",
                   self.chest("vault").get(EMERALD) == 20 and not self.chest("counter") and self.balance("cora") == 20,
                   f"vault {self.chest('vault')} counter {self.chest('counter')}")
        self.go("cora", f"open https://{bank}/take", "Type the number|type the number", "the number again")
        real = self.counter_code()
        # Another number of the same form, so the bank compares it and does not merely reject its shape.
        wrong = f"{(int(real) + 1) % 10000:04d}"
        self.check("the counter number has four digits", re.fullmatch(r"\d{4}", real) and wrong != real, len(real))
        page = self.go("cora", f"form Continue|code={wrong}", "not the number", "a wrong counter number")
        self.check("the counter refuses somebody who cannot see its screen", self.balance("cora") == 20, page[:200])
        self.go("cora", f"form Continue|code={self.counter_code()}", "Take money out", "the counter")
        self.go("cora", "form Take out|amount=2", "Paid out 2", "a withdrawal")
        self.check("withdrawing puts items back on the counter",
                   self.chest("vault").get(EMERALD) == 18 and self.chest("counter") == {EMERALD: 2}
                   and self.balance("cora") == 18, f"vault {self.chest('vault')} counter {self.chest('counter')}")

        # Buying: the shop sends the phone to the bank, the bank asks, the player answers.
        stock = self.chest("vault")
        self.go("cora", f"open https://{shop}/", "Diamond", "the shop")
        self.go("cora", "form Buy Diamond", "title=Pay shop.*Goes into your account", "the bank's payment page")
        waiting = self.go("cora", "form Ask my phone", "Confirm on your phone", "the bank to ask")
        answer = self.test("cell cora yes")
        self.check("an approval counts only on the request's own sheet",
                   "refused" in answer and self.balance("cora") == 18, answer)
        paying = re.search(r"url=(\S+)", waiting).group(1)
        asked = self.approve_on_phone("cora", "5 emeralds", "yes")
        self.check("the sheet shows the proven domain, the amount and the payee",
                   f"sheet=[ready {bank} " in asked and "To shop" in asked, asked[-300:])
        self.s.h.wait(lambda: self.balance("shop") == 5, 30, "the bank to move the money", self.s.server.process)
        self.phone("cora", "watch web")
        self.go("cora", f"open {paying}", "Done\\.", "the paid page")
        self.go("cora", "click Continue", "Diamond is in your account", "the shop to say so")
        self.check("approving on the phone pays, and the item is the buyer's at the bank",
                   self.balance("cora") == 13 and self.items("cora").get("minecraft:diamond") == 1
                   and not self.chest("pickup") and self.chest("vault") == stock,
                   f"items {self.items('cora')} vault {self.chest('vault')}")
        self.go("cora", "reload", "handed over before", "the order again")
        self.check("a receipt hands over only once", self.items("cora").get("minecraft:diamond") == 1)

        # Declining.
        before = self.journal()
        self.go("cora", f"open https://{shop}/", "Apples", "the shop again")
        self.go("cora", "form Buy Apples", "title=Pay shop", "the payment page")
        waiting = self.go("cora", "form Ask my phone", "Confirm on your phone", "the bank to ask")
        self.approve_on_phone("cora", "1 emerald", "no")
        self.phone("cora", "watch web")
        self.go("cora", "open " + re.search(r"url=(\S+)", waiting).group(1), "Declined", "the declined page")
        self.go("cora", "click Continue", "Not paid|no payment", "the shop to refuse")
        self.check("declining moves no money and no items",
                   self.journal() == before and not self.chest("pickup"))
        self.saved = (before, self.chest("vault"), self.chest("pickup"))
        self.s.save("journal-before-restart", before)
        self.test("player cora leave")

    def after_restart(self):
        bank, shop = self.domains["bank"], self.domains["shop"]
        journal, vault, pickup = self.saved
        self.check("after a restart the ledger is as it was and matches the vault",
                   self.journal() == journal and self.chest("vault") == vault and vault.get(EMERALD) == 18
                   and self.balance("cora") + self.balance("shop") == 18 and self.chest("pickup") == pickup,
                   f"vault {self.chest('vault')} cora {self.balance('cora')} shop {self.balance('shop')}")
        self.join("cora")
        self.screen("cora", "registered=true", "cora's phone")
        self.phone("cora", "watch web")
        self.go("cora", f"open https://{bank}/", "Sign in", "the bank after the restart")
        self.go("cora", f"form Sign in|name=cora|password={PASSWORD}", "cora: 13 emeralds", "the balance")
        self.check("the bank shows the same balance", True)

        # A network which sells its service: the north router, closed to devices without it. The bank, the shop and
        # the provider are on the phone's own network; what goes through the router is what needs service.
        other = f"http://{self.s.south}/"
        provider = self.domains["net"]
        self.close_network(True)
        self.screen("cora", f"plan=https://{re.escape(provider)}/", "the plan offer")
        blocked = self.go("cora", f"open {other}", "error=(?!null)\\S+", "the other network without a plan")
        self.check("without a plan nothing goes through the closed router",
                   f"Welcome to {self.s.south}" not in blocked and "error=restricted" in blocked, blocked[:200])
        self.go("cora", f"open https://{provider}/", "Taster", "the provider's portal")
        self.go("cora", "form Buy Taster", "Sign in|title=Pay net", "the bank from the closed network")
        if "title=Pay net" not in self.phone("cora", "page"):
            self.go("cora", f"form Sign in|name=cora|password={PASSWORD}", "title=Pay net", "the payment page")
        waiting = self.go("cora", "form Ask my phone", "Confirm on your phone", "the bank to ask")
        self.approve_on_phone("cora", "1 emerald", "yes")
        self.phone("cora", "watch web")
        self.go("cora", "open " + re.search(r"url=(\S+)", waiting).group(1), "Done\\.", "the paid page")
        self.go("cora", "click Continue", "You are online", "the plan to be set")
        self.check("a plan is bought through the bank", self.balance("net") == 1 and self.balance("cora") == 12)
        self.go("cora", f"open {other}", f"Welcome to {self.s.south}", "the other network with a plan")
        self.check("with the plan the other network answers", True)
        loads = 1
        for _ in range(60):
            time.sleep(1.1)
            self.phone("cora", "reload")
            answer = self.page("cora", "title=", "a reload")
            if f"Welcome to {self.s.south}" not in answer:
                break
            loads += 1
        answer = self.go("cora", "reload", "error=restricted", "the router to say the service has ended")
        self.check("the data runs out and the router stops the traffic", loads < 55,
                   f"{loads} pages, then {answer[:160]}")

        self.close_network(False)

        # Phones: two exchanges, both with certificates.
        north, south = self.s.north, self.s.south
        self.join("dan")
        self.screen("dan", "network=\\S.*address=10", "dan's signal")
        self.phone("dan", f"exchange {south}")
        mine = self.screen("dan", f"number=2\\d{{3}} domain={re.escape(south)} registered=true", "dan's number")
        dan = re.search(r"number=(\S+)", mine).group(1)
        address = re.search(r"address=(10\.[\d.]+)", mine).group(1)
        state = self.screen("cora", "registered=true", "cora back on the exchange")
        cora = re.search(r"number=(\S+)", state).group(1)
        self.phone("dan", f"contact Cora {cora}@{north}")

        self.phone("dan", "watch messages")  # a screen lists the texts only while Messages is open
        self.phone("cora", f'send "{dan}@{south}" paid-you-back')
        got = self.screen("dan", r"text=\[[^\]]*paid-you-back", "the text")
        self.check("a text across exchanges arrives verified",
                   re.search(rf"text=\[{cora}@{re.escape(north)} verified 'paid-you-back'", got), got)
        self.phone("cora", f"dial {dan}@{south}")
        ringing = self.screen("dan", r"call=\[ringing_in", "dan's phone to ring")
        self.check("a call across exchanges rings as verified",
                   f"peer={cora}@{north} " in ringing and "verified=true" in ringing, ringing)
        self.phone("cora", "hangup")
        self.screen("dan", r"call=\[(?:idle|ended|none)?\s", "the call to end")

        # An impostor: a computer which says it is cora and rings dan directly.
        time.sleep(3)
        self.s.do("diag", f"""
            local phone = require('trunkline.phone')
            phone.hangup()
            assert(phone.configure({{ number = '{cora}', domain = '{north}' }}))
            local state, code, message = phone.dial('ip:{address}')
            assert(state, tostring(message or code))""", "impostor")
        ringing = self.screen("dan", r"call=\[ringing_in", "the impostor's call")
        self.check("an impostor with the same number is not verified", "verified=false" in ringing, ringing)
        self.s.do("diag", "require('trunkline.phone').hangup()")
        self.test("player cora leave")
        self.test("player dan leave")


# The bank's vault and counter, moved onto a wired network: two chests as one vault, on a full block modem
# west of the bank's computer.
MODEM, NET_A, NET_B, NET_COUNTER = (16, 1, 1), (16, 2, 1), (15, 1, 1), (16, 1, 2)


def networked(story):
    s, bank = story.s, story.domains["bank"]

    def chest(position):
        return s.command(f"data get block {at(position)} Items")

    s.computer_command("shutdown", "bank")
    # What stands there now is put aside, and back at the end, so that the demonstration can still be removed.
    used = (NET_A, NET_B, NET_COUNTER, MODEM, PLACES["vault"])
    for x, y, z in used:
        s.command(f"clone {at((x, y, z))} {at((x, y, z))} {at((x, y + 20, z))}")
    for position in (NET_A, NET_B, NET_COUNTER):
        s.command(f"setblock {at(position)} minecraft:chest")
    # The old vault, contents and all, becomes the second chest; a marker in each tells the names apart.
    s.command(f"clone {at(PLACES['vault'])} {at(PLACES['vault'])} {at(NET_B)} replace move")
    s.command(f"item replace block {at(NET_A)} container.26 with minecraft:stick 1")
    s.command(f"item replace block {at(NET_COUNTER)} container.26 with minecraft:stick 3")
    s.command(f"item replace block {at(NET_B)} container.26 with minecraft:stick 2")
    s.command(f"setblock {at(MODEM)} computercraft:wired_modem_full[modem=false,peripheral=true]")
    directory = s.disk("bank")
    startup = (directory / "startup.lua").read_text()
    shutil.copy(s.h.ROOT / "testing/lua-tests/src/test/resources/support/drive.lua",
                directory / "remote_drive.lua")
    (directory / "startup.lua").write_text("""
local out, at = {}, {}
for _, name in ipairs(peripheral.getNames()) do
  out[#out + 1] = name
  local inventory = peripheral.wrap(name)
  if inventory.list and name:find("_%d+$") then
    local mark = inventory.list()[27]
    if mark then at[mark.count] = name end
  end
end
local ok, why = pcall(function() return peripheral.wrap(at[3]).pushItems(at[1], 1, 0) end)
local side = peripheral.getType("left") or "none"
local file = fs.open("/probe", "w")
file.write(textutils.serialiseJSON({ names = out, at = { at[1] or "", at[2] or "", at[3] or "" },
  push = ok, why = tostring(why), side = side }))
file.close()
""")
    (directory / "probe").unlink(missing_ok=True)
    s.computer_command("turn-on", "bank")
    s.h.wait(lambda: (directory / "probe").exists(), 60, "the probe of the wired network", s.server.process)
    time.sleep(0.5)
    probe = json.loads((directory / "probe").read_text())
    s.save("wired-probe", json.dumps(probe))
    first, second, counter = probe["at"]
    story.check("the wired network shows both vault chests and the counter", all(probe["at"]) and probe["push"], probe)
    for position in (NET_A, NET_B, NET_COUNTER):
        s.command(f"item replace block {at(position)} container.26 with minecraft:air")

    s.computer_command("shutdown", "bank")
    config = (directory / "etc" / "bank.cfg").read_text()
    changed = re.sub(r'vault\s*=\s*"[^"]*"', f'vault = {{ "{first}", "{second}" }}', config)
    changed = re.sub(r'counter\s*=\s*"[^"]*"', f'counter = "{counter}"', changed)
    story.check("the bank's settings name its chests", changed.count(first) == 1 and counter in changed, changed)
    (directory / "etc" / "bank.cfg").write_text(changed)
    (directory / "startup.lua").write_text(startup)
    (directory / "counter").unlink(missing_ok=True)
    (directory / "srv" / "bank" / "counter").unlink(missing_ok=True)
    s.computer_command("turn-on", "bank")
    s.h.wait(lambda: (directory / "srv" / "bank" / "counter").exists(), 90, "the bank to be back", s.server.process)

    sword = ("minecraft:diamond_sword[custom_name='\"Stinger\"',"
             "enchantments={levels:{\"minecraft:sharpness\":3}}] 1")
    story.join("cora")
    story.screen("cora", "registered=true", "cora's phone")
    story.phone("cora", "watch web")
    home = story.go("cora", f"open https://{bank}/", "Sign in|Lately", "the bank")
    if "Lately" not in home:
        story.go("cora", f"form Sign in|name=cora|password={PASSWORD}", "Lately", "signing in")
    s.command(f"item replace block {at(NET_COUNTER)} container.0 with {EMERALD} 9")
    s.command(f"item replace block {at(NET_COUNTER)} container.1 with {sword}")
    before = story.balance("cora")
    story.go("cora", f"open https://{bank}/counter", "Put coins or items in the counter", "the counter")
    page = story.go("cora", f"form Continue|code={story.counter_code()}", "Take money out", "the counter's content")
    story.check("the bank shows the named, enchanted item", "Stinger" in page and "Sharpness" in page, page[:400])
    story.go("cora", "form Put it in my account", "Deposited 9 emeralds, 1 x Stinger", "the deposit")
    held = [key for key, count in story.items("cora").items()
            if key.startswith("minecraft:diamond_sword@") and count == 1]
    story.check("coins and an enchanted, named item go into two networked chests",
                len(held) == 1 and story.balance("cora") == before + 9 and "Stinger" in chest(NET_A)
                and "diamond_sword" not in chest(NET_COUNTER), f"{story.items('cora')} {chest(NET_A)}")

    story.go("cora", f"open https://{bank}/items", "Stinger", "her items")
    story.go("cora", "click 1 x Stinger", "You have 1", "the item's page")
    story.go("cora", "form Take out", "Stand at the bank|number", "the number again")
    story.go("cora", f"form Continue|code={story.counter_code()}", "Take out", "the take out page")
    story.go("cora", "form Take out|count=1", "Handed out 1 x Stinger", "the item coming out")
    taken = chest(NET_COUNTER)
    story.check("the very item comes back, name and enchantment and all",
                "Stinger" in taken and "sharpness" in taken and "Stinger" not in chest(NET_A), taken)

    held = story.balance("cora")
    story.go("cora", f"open https://{bank}/take", "number", "the number again")
    story.go("cora", f"form Continue|code={story.counter_code()}", "Take money out|How much", "the money page")
    story.go("cora", f"form Take out|amount={held}", f"Paid out {held} emeralds", "all the money")
    story.check("a withdrawal takes coins from both chests of the vault",
                story.balance("cora") == 0 and held > 9, f"{held}: {chest(NET_COUNTER)} / {chest(NET_A)} {chest(NET_B)}")
    story.test("player cora leave")
    s.computer_command("shutdown", "bank")
    for x, y, z in used:
        s.command(f"clone {at((x, y + 20, z))} {at((x, y + 20, z))} {at((x, y, z))} replace move")


def run(h, server):
    """This part alone, on a new world (run.py --only commerce)."""
    import shutil

    from scenario import Scenario, build, install_services

    s = Scenario(h, server)
    shutil.rmtree(s.evidence, ignore_errors=True)
    s.evidence.mkdir(parents=True)
    area = build(h, server, s)
    install_services(s)

    story = Commerce(s)
    story.install()
    story.before_restart()
    s.command("save-all flush")
    server.stop()
    server.cleanup()
    server = h.Server(server.password, server.run + 1)
    s.server = server
    s.wait_ready("the demonstration to come back")
    story.after_restart()
    networked(story)
    removed = s.command("trunkline demo remove")
    h.check("the demonstration is removed cleanly", "Removed" in removed and "Left" not in removed, removed)
    s.command(f"forceload remove {area}")
    return server
