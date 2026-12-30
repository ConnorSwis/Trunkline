#!/usr/bin/env python3
"""Ordinary CC: Tweaked programs on the same world, once with Trunkline installed and once without it: rednet
over wireless and wired modems, gps, a startup file on a disk, a turtle, a monitor, the shell's program list."""
import json
import time

import lib
from lib import h, check, note

Y = lib.Y

LISTENER = """
local modem = peripheral.find('modem')
rednet.open(peripheral.getName(modem))
rednet.host('%s', 'box')
while true do
  local from, message = rednet.receive('%s')
  rednet.send(from, 'echo ' .. tostring(message), '%s')
end
"""
ASK = """
    local modem = peripheral.find('modem', function(_, m) return m.isWireless() == %s end)
    rednet.open(peripheral.getName(modem))
    local id = rednet.lookup('%s', 'box')
    if not id then return 'not found' end
    rednet.send(id, 'hi', '%s')
    local _, reply = rednet.receive('%s', 5)
    rednet.broadcast('all', 'x')
    rednet.close()
    return tostring(reply)"""


def ask(wireless, protocol):
    return ASK % (str(wireless).lower(), protocol, protocol, protocol)


def world(server, bench):
    lib.forceload(server, -20, -20, 40, 40)
    # Rednet over wireless modems: a modem on top of each computer.
    for name, x in (("radio", 0), ("echo", 6)):
        bench.computer(name, x, Y, 0)
        lib.put(server, x, Y + 1, 0, "computercraft:wireless_modem_advanced[facing=down]")
    # Wired modems and network cable between two computers.
    for x in range(0, 7):
        lib.put(server, x, Y, 8, "computercraft:cable[cable=true]")
    for name, x in (("wired", 0), ("wecho", 6)):
        lib.put(server, x, Y + 1, 8, "computercraft:wired_modem_full")
        bench.computer(name, x, Y + 1, 9)
    # Four GPS hosts, not in one plane.
    hosts = [(20, 10, 20), (30, 10, 20), (20, 10, 30), (20, 20, 20)]
    for index, (x, y, z) in enumerate(hosts):
        name = f"gps{index}"
        lib.put(server, x, y + 1, z, "computercraft:wireless_modem_advanced[facing=down]")
        (h.disk(bench.ids[name]) / "startup.lua").write_text(f"shell.run('gps', 'host', '{x}', '{y}', '{z}')\n")
        bench.computer(name, x, y, z)
    # A disk drive with a disk whose startup file runs when the computer beside it boots.
    lib.put(server, 12, Y, 0, "computercraft:disk_drive")
    (h.SERVER / "world/computercraft/disk/5").mkdir(parents=True, exist_ok=True)
    (h.SERVER / "world/computercraft/disk/5/startup.lua").write_text("local f = fs.open('/from_disk', 'a') f.write('x') f.close()\n")
    server.rcon.command(f"item replace block 12 {Y} 0 container.0 with computercraft:disk[computercraft:disk_id=5]")
    bench.computer("disky", 13, Y, 0)
    bench.computer("turtle", 2, Y, 3, kind="turtle_advanced", extra=",Fuel:1000")
    lib.put(server, 4, Y, 3, "computercraft:monitor_advanced")
    bench.computer("screen", 5, Y, 3)


def measure(label, install_trunkline):
    h.SERVER = lib.directory(f"vanilla-{label}")
    password = h.install(lib.jar())
    if not install_trunkline:
        (h.SERVER / "mods" / lib.jar().name).unlink()
    server = h.Server(password, 1 if install_trunkline else 2)
    check(f"{label}: Trunkline is {'loaded' if install_trunkline else 'absent'}",
          ("trunkline" in h.loaded_mods(server)) == install_trunkline)
    bench = lib.Bench(server)
    names = ["radio", "echo", "wired", "wecho", "disky", "turtle", "screen", "gps0", "gps1", "gps2", "gps3"]
    for number, name in enumerate(names, 300):
        bench.install(name, number)
    for name, protocol in (("echo", "air"), ("wecho", "wire")):
        (h.disk(bench.ids[name]) / "startup.lua").write_text(LISTENER % (protocol, protocol, protocol))
    world(server, bench)
    # Restarted now that every modem and the disk are in place.
    for name in ("echo", "disky"):
        bench.computer_command("shutdown", name)
        bench.computer_command("turn-on", name)
    time.sleep(3)
    out = {}

    def step(key, name, code):
        try:
            out[key] = bench.ask(name, code, seconds=60)
        except AssertionError as e:
            out[key] = "ERROR " + str(e)[:300]

    step("rednet wireless", "radio", ask(True, "air"))
    step("rednet wired", "wired", ask(False, "wire"))
    step("wired peripherals", "wired", "local t = peripheral.getNames() table.sort(t) return table.concat(t, ' ')")
    step("gps", "radio", "local x, y, z = gps.locate(5) return tostring(x) .. ' ' .. tostring(y) .. ' ' .. tostring(z)")
    # The disk's startup file runs instead of the computer's own, so the remote is not there to ask.
    out["disk"] = str((h.disk(bench.ids["disky"]) / "from_disk").exists())
    step("turtle", "turtle", "local a = turtle.up() local b = turtle.down() local c = turtle.forward() local d = turtle.back() "
                             "turtle.turnLeft() turtle.turnRight() return table.concat({tostring(a), tostring(b), tostring(c), tostring(d), turtle.getFuelLevel()}, ' ')")
    step("monitor", "screen", "local m = peripheral.find('monitor') m.setTextScale(1) m.clear() m.setCursorPos(1, 1) m.write('hello') "
                              "local w, h = m.getSize() local x = m.getCursorPos() return w .. 'x' .. h .. ' cursor ' .. x .. ' colour ' .. tostring(m.isColour())")
    step("programs", "radio", "local t = shell.programs() return table.concat(t, ' ')")
    step("aliases", "radio", "local t = {} for k, v in pairs(shell.aliases()) do t[#t + 1] = k .. '=' .. v end table.sort(t) return table.concat(t, ' ')")
    step("globals", "radio", "local t = {} for k in pairs(_G) do t[#t + 1] = k end table.sort(t) return table.concat(t, ' ')")
    step("shell path", "radio", "return shell.path()")
    step("tabs", "radio", "return tostring(multishell and multishell.getCount())")
    step("startup files", "radio", "return tostring(settings.get('shell.allow_disk_startup')) .. ' ' .. table.concat(fs.list('/'), ' ')")
    step("events", "radio", "os.queueEvent('mine', 1, 'two') local e, a, b = os.pullEvent('mine') return e .. a .. b")
    check(f"{label}: no errors in the server log", not lib.errors(server.text()), lib.errors(server.text())[:5])
    server.stop()
    server.cleanup()
    return out


def main():
    lib.setup("vanilla")
    reports = h.REPORTS
    try:
        with_mod = measure("installed", True)
        without = measure("absent", False)
        (reports / "installed.json").write_text(json.dumps(with_mod, indent=2) + "\n")
        (reports / "absent.json").write_text(json.dumps(without, indent=2) + "\n")
        for key in without:
            a, b = with_mod.get(key), without[key]
            if key in ("programs", "globals"):
                added, gone = set(a.split()) - set(b.split()), set(b.split()) - set(a.split())
                check(f"{key}: nothing CC has is missing with Trunkline installed", not gone, sorted(gone))
                note(f"{key}: added by Trunkline", sorted(added))
            elif key == "shell path":
                # The one intended difference: what `pkg` installs is found, after CC's own (docs/SHARING.md).
                check("shell path: CC's own, then /pkg/bin", a == b + ":/pkg/bin" and not str(b).startswith("ERROR"),
                      f"installed: {a} | absent: {b}")
            else:
                check(f"{key}: same with and without Trunkline", a == b and not str(a).startswith("ERROR"),
                      f"installed: {a} | absent: {b}")
        for key, wanted in (("rednet wireless", "echo hi"), ("rednet wired", "echo hi"), ("gps", "0 -60 0"),
                            ("disk", "True")):
            check(f"{key} works with Trunkline installed", with_mod.get(key) == wanted, with_mod.get(key))
    finally:
        lib.stop_all()
        lib.finish()


if __name__ == "__main__":
    main()
