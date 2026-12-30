"""What the slice and the 18-step scenario leave out, on a real dedicated server: every device as a peripheral and
one replaced by another, events a Lua program sees from boot, a print server with a CC: Tweaked printer, a fax
from one machine to another, the turtle upgrade, /reload, chunks which unload and come back, and a restart.

run.py imports this file and passes itself in (--only devices); the two server runs are numbers 5 and 6.
"""
import pathlib
import shutil
import sys
import time

Y = -60
# Where the small network (scripts/robustness/net.py) has room beside it.
P = (12, Y, 4)          # the computer whose neighbour is replaced
BESIDE_P = "13 -60 4"
B_PRINTER = (4, Y + 1, -1)
FAX_A, FAX_B = "1 -60 1", "7 -60 1"
CHUNKS = "-4 -4 20 8"
# Block id and the peripheral type a computer must find.
DEVICES = (("network_interface", "trunkline_nic"), ("network_switch", "trunkline_switch"),
           ("router", "trunkline_router"), ("registry_node", "trunkline_registry"),
           ("server_rack", "trunkline_rack"), ("access_point", "trunkline_access_point"),
           ("radio_tower", "trunkline_tower"), ("backbone_terminal", "trunkline_backbone"),
           ("phone", "trunkline_phone"), ("fax_machine", "trunkline_fax"))

# Every trunkline event a program sees, from the start of the computer on.
BOOT_LOG = """
local function log(text) local f = fs.open('/events.log', 'a') f.writeLine(text) f.close() end
log('boot global=' .. tostring(trunkline ~= nil))
while true do
  local e = { os.pullEvent() }
  if e[1]:find('^trunkline_') then log(tostring(e[1]) .. ' ' .. tostring(e[2]) .. ' ' .. tostring(e[3])) end
end
"""
# Records peripherals coming and going until a printer is put there, which says that the driver is done.
WATCH = """
local log, timer = {}, os.startTimer(120)
while true do
  local e = { os.pullEvent() }
  if e[1] == 'timer' and e[2] == timer then break end
  if e[1] == 'peripheral' then
    local kind = peripheral.getType(e[2])
    local id = ''
    if kind and kind:find('^trunkline_') then id = tostring((peripheral.call(e[2], 'info') or {}).deviceId ~= nil) end
    log[#log + 1] = 'attach:' .. tostring(kind) .. ':' .. id
    if kind == 'printer' then break end
  elseif e[1] == 'peripheral_detach' then
    log[#log + 1] = 'detach'
  end
end
return table.concat(log, ' ')
"""


def run(h, server):
    """`server` has just started on a fresh world with the helper mod; returns the last server."""
    sys.modules.setdefault("run", h)  # the robustness helpers must share this harness, not load a second copy
    sys.path.insert(0, str(h.ROOT / "scripts" / "robustness"))
    import lib
    import net

    # This network stands at the world's spawn, whose chunks would otherwise never unload.
    server.rcon.command("gamerule spawnChunkRadius 0")
    bench = lib.Bench(server)
    bench.evidence = h.REPORTS / "evidence-devices"
    shutil.rmtree(bench.evidence, ignore_errors=True)
    bench.evidence.mkdir(parents=True)
    small = net.Small(server, bench).build()
    address = {name: small.address(name) for name in ("a", "b")}

    def command(text):
        return bench.server.rcon.command(text)

    def ping(label):
        answer = bench.until("a", f"return output('ping', '{address['b']}', '1')",
                             lambda text: "1 sent, 1 received" in text or "1/1" in text or "ms" in text, 90,
                             "a ping")
        h.check(f"devices: a reaches b {label}", "ms" in answer, answer.replace("\n", " | "))

    ping("over the copper run")

    # Lua boot events: a computer with a startup file of its own, on the network.
    lib.put(bench.server, 6, Y + 1, 0, "trunkline:network_interface")
    bench.install("e", 103, {"startup.lua": BOOT_LOG})
    bench.computer("e", 6, Y + 1, -1)
    events = bench.disk("e") / "events.log"

    def boot_log(boots):
        def read():
            text = events.read_text() if events.exists() else ""
            last = text.split("boot ")[-1]
            return text if text.count("boot ") >= boots and "trunkline_link eth0 true" in last else None

        return h.wait(read, 90, f"boot {boots} and its link event", bench.server.process)

    text = boot_log(1)
    h.check("devices: a startup file finds the trunkline API and gets the link event",
            "boot global=true" in text, text.replace("\n", " | "))

    # Peripheral finding and replacement.
    lib.forceload(bench.server, -4, -4, 20, 8)
    bench.install("p", 102)
    bench.computer("p", *P)
    bench.ask("p", "return 'up'")
    watch = bench.post("p", WATCH)
    time.sleep(2)
    for block, _ in DEVICES:
        command(f"setblock {BESIDE_P} trunkline:{block}")
        time.sleep(1)
    command(f"setblock {BESIDE_P} computercraft:printer")
    seen = bench.result("p", watch, 180)
    bench.save("peripheral-events", seen)
    attached = [part for part in seen.split() if part.startswith("attach:")]
    wanted = [f"attach:{kind}:true" for _, kind in DEVICES] + ["attach:printer:"]
    h.check("devices: every device is found as its peripheral when it replaces another", attached == wanted, seen)
    h.check("devices: each replaced peripheral was detached", seen.split().count("detach") >= len(DEVICES), seen)
    command(f"setblock {BESIDE_P} trunkline:router")
    command(f"data get block {BESIDE_P}")
    again = bench.until("p", "return tostring(peripheral.find('trunkline_router') ~= nil)",
                        lambda a: a == "true", 30, "the router again")
    h.check("devices: a device put back where others were is found", again == "true", again)

    # Printing: a print server with a printer beside computer b, a client on computer a.
    x, y, z = B_PRINTER
    lib.put(bench.server, x, y, z, "computercraft:printer")
    command(f"item replace block {x} {y} {z} container.0 with minecraft:black_dye 4")
    command(f"item replace block {x} {y} {z} container.1 with minecraft:paper 8")
    # The print server is an example; lpr is the mod's.
    shutil.copytree(h.ROOT / "examples" / "print", bench.disk("b") / "pkg" / "print", dirs_exist_ok=True)
    bench.ask("b", "shell.run('/pkg/print/printd.lua', 'name', 'Office', 'printer') "
                   "shell.openTab('/pkg/print/printd.lua') return 'ok'")

    def print_page(text, label):
        bench.ask("a", f"local f = fs.open('/notes.txt', 'w') f.write('{text}') f.close() return 'ok'")
        answer = bench.until("a", f"return output('lpr', '{address['b']}', '/notes.txt')",
                             lambda a: "rror" not in a and "fail" not in a.lower() and a != "", 90, "lpr")
        h.wait(lambda: "computercraft:printed_page" in command(f"data get block {x} {y} {z} Items"), 90,
               "the printed page", bench.server.process)
        h.check(f"devices: a page sent over the network comes out of the printer {label}", True,
                answer.replace("\n", " | "))

    print_page("Printed over the wire", "")

    # Fax: from one machine to the other.
    for position in (FAX_A, FAX_B):
        lib.put(bench.server, *position.split(), "trunkline:fax_machine")
    command(f"item replace block {FAX_A} container.0 with minecraft:written_book[written_book_content="
            "{title:\"Hello\",author:\"someone\",pages:['\"Across the wire\"']}]")
    command(f"item replace block {FAX_B} container.1 with minecraft:paper 4")
    command(f"item replace block {FAX_B} container.2 with minecraft:black_dye 4")
    command(f"trunklinetest player fred join 1 -60 2")

    def fax_address():
        found = command(f"trunklinetest fax {FAX_B} address")
        return found.split("=", 1)[1] if found.startswith("address=") else None

    target = h.wait(fax_address, 60, "an address for the fax machine", bench.server.process)
    time.sleep(5)
    sent = command(f"trunklinetest fax {FAX_A} send fred ip:{target}:5060")
    h.check("devices: the fax machine takes the send packet", sent == "sent", sent)
    h.wait(lambda: "Across the wire" in command(f"data get block {FAX_B} Items"), 90, "the fax to print",
           bench.server.process)
    h.check("devices: the fax is printed at the other machine", "trunkline:fax_page" in
            command(f"data get block {FAX_B} Items"))
    command("trunklinetest player fred leave")

    # The turtle upgrade.
    def turtle(name, computer_id, x, z):
        bench.install(name, computer_id)
        bench.computer(name, x, Y, z, kind="turtle_advanced",
                       extra=',Fuel:100,LeftUpgrade:{id:"trunkline:wireless_nic"}')
        kind = bench.ask(name, "return tostring(peripheral.getType('left'))")
        h.check(f"devices: the turtle {name} has the wireless upgrade", kind == "trunkline_nic", kind)

    turtle("t1", 104, 15, 0)

    # Data packs are reloaded: recipes, upgrades, programs and running computers.
    command("reload")
    time.sleep(10)
    command("trunklinetest player fred join 1 -60 2")
    given = command("recipe give fred trunkline:router")
    h.check("devices: after /reload the recipes are there", "Unlocked 1" in given, given)
    command("trunklinetest player fred leave")
    turtle("t2", 105, 16, 0)
    old = bench.ask("t1", "return tostring(peripheral.getType('left'))")
    h.check("devices: after /reload the older turtle keeps its upgrade", old == "trunkline_nic", old)
    found = bench.ask("p", "return tostring(shell.resolveProgram('ip')) .. ' ' .. "
                           "tostring(peripheral.find('trunkline_router') ~= nil)")
    h.check("devices: after /reload programs and peripherals are there", found.endswith("ip.lua true"), found)
    ping("after /reload")

    # Chunks unload and come back.
    command("trunkline rack disable 3 -60 1")
    command(f"forceload remove {CHUNKS}")
    h.wait(lambda: "not loaded" in command("setblock 6 -50 6 minecraft:air keep"), 90, "the chunk to unload",
           bench.server.process)
    time.sleep(3)
    for name in ("a", "b", "e", "p"):
        bench.reset_steps(bench.server)
    lib.forceload(bench.server, -4, -4, 20, 8)
    command("trunkline rack enable 3 -60 1")
    h.check("devices: after a chunk reload the address is the same", small.address("a", 90) == address["a"])
    ping("after a chunk reload")
    boot_log(2)
    h.check("devices: after a chunk reload the computer boots and gets the link event again", True)

    # A restart.
    command("save-all flush")
    bench.server.stop()
    bench.server.cleanup()
    server = h.Server(bench.server.password, bench.server.run + 1)
    lib.forceload(server, -4, -4, 20, 8)
    bench.reset_steps(server)
    h.check("devices: after a restart the addresses are the same",
            all(small.address(name, 120) == address[name] for name in ("a", "b")))
    ping("after a restart")
    boot_log(3)
    h.check("devices: after a restart the computer boots and gets the link event again", True)
    h.check("devices: after a restart the printed page and the received fax are still there",
            "computercraft:printed_page" in command(f"data get block {x} {y} {z} Items")
            and "Across the wire" in command(f"data get block {FAX_B} Items"))
    found = bench.until("p", "return tostring(peripheral.find('trunkline_router') ~= nil)",
                        lambda a: a == "true", 60, "the router")
    h.check("devices: after a restart the peripheral is found", found == "true", found)
    turtle_kind = bench.until("t1", "return tostring(peripheral.getType('left'))", lambda a: a != "", 60, "t1")
    h.check("devices: after a restart the turtle keeps its upgrade", turtle_kind == "trunkline_nic", turtle_kind)
    return server
