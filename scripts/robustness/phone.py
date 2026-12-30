#!/usr/bin/env python3
"""Telephone calls in progress when the path is cut, the exchange stops or the server is killed; and firewall
rules in effect, on the demonstration network."""
import json
import re
import time

import crash
import lib
from lib import h, check, note

ORIGIN = lib.scenario.ORIGIN
s = lib.scenario


def answer_call(bench):
    bench.output("alice", "phone", "dial", f"200@{bench.north}")
    h.wait(lambda: "answered" in bench.command(f"trunklinetest answer {s.at(s.PHONE_SOUTH)}"), 40,
           "the phone to ring", bench.server.process)
    h.wait(lambda: "calls=1" in bench.command("trunklinetest calls"), 30, "the call", bench.server.process)


def ended(bench, seconds=40):
    start = time.time()
    try:
        h.wait(lambda: "calls=0" in bench.command("trunklinetest calls"), seconds, "the call to end",
               bench.server.process)
        return time.time() - start
    except AssertionError:
        return None


def phone_status(bench):
    return bench.output("alice", "phone", "status").replace("\n", " | ")


def phones(bench):
    answer_call(bench)
    time.sleep(8)
    check("call: stays up while nothing is wrong", "calls=1" in bench.command("trunklinetest calls"), phone_status(bench))
    bench.command(f"setblock {s.at(s.BACKBONE)} minecraft:air")
    took = ended(bench)
    status = phone_status(bench)
    check("call: dropped when the backbone is cut", took is not None, f"after {took} s; {status}")
    note("call: seconds until the call was gone at both ends after the cut", took)
    check("call: the phone says why", re.search(r"reason|timeout|unreach|lost|route|No answer|ended", status, re.I)
          is not None, status)
    bench.command(f"setblock {s.at(s.BACKBONE)} trunkline:fiber_cable")
    time.sleep(10)
    answer_call(bench)
    check("call: a new call goes through after repair", True)

    bench.computer_command("shutdown", "pbx")
    time.sleep(20)
    note("call: exchange computer switched off during a call, after 20 s", bench.command("trunklinetest calls"))
    bench.output("alice", "phone", "hangup")
    bench.computer_command("turn-on", "pbx")

    def registered():
        lines = bench.demo_status()[0]
        return lines.get("phone-north", (False,))[0] and lines.get("phone-south", (False,))[0]

    h.wait(registered, 90, "the phones to register", bench.server.process)
    check("call: hung up with the exchange off, and both phone blocks are registered once it is back",
          ended(bench) is not None)


def break_phone(bench):
    """Last, because a phone placed again by command has no number: the demonstration set it."""
    answer_call(bench)
    bench.command(f"setblock {s.at(s.PHONE_SOUTH)} minecraft:air")
    took = ended(bench)
    check("call: breaking the answering phone block ends the call", took is not None,
          f"after {took} s; {phone_status(bench)}")
    start = time.time()
    try:
        h.wait(lambda: "In call" not in phone_status(bench), 40, "the caller to notice", bench.server.process)
        check("call: the caller is told too", True, f"{time.time() - start:.0f} s: {phone_status(bench)}")
    except AssertionError:
        check("call: the caller is told too", False, phone_status(bench))
    bench.command(f"setblock {s.at(s.PHONE_SOUTH)} trunkline:phone")
    note("call: a phone block placed again at the same place",
         bench.command(f"trunkline diagnose {s.at(s.PHONE_SOUTH)}"))


def browse_code(bench, url, needle="Welcome to"):
    return bench.do("alice", f"""
        local seen
        drive({{ 'browser', '{url}' }}, function(s)
          local deadline = os.clock() + 60
          while not (s.text():find('Code: ', 1, true) or s.text():find('{needle}', 1, true)) do
            assert(os.clock() < deadline, s.text())
            sleep(0.2)
          end
          seen = s.text()
          s.char('q')
        end)
        return seen""")


def firewall(bench):
    router = f"{ORIGIN[0]} {ORIGIN[1]} {ORIGIN[2] + 12}"
    bench.command(f"trunkline password set {router} fwpass")
    address = re.search(r"(10\.\d+\.\d+\.\d+)", bench.demo_status()[0]["web-south"][1]).group(1)

    def rules(table):
        return bench.do("diag", f"""
            local r = peripheral.find('trunkline_router')
            r.unlock('fwpass')
            local ok, code, message = r.setRules({{ firewall = {table} }})
            return tostring(ok) .. ' ' .. tostring(code) .. ' ' .. tostring(message)""")

    def ping():
        return bench.output("alice", "ping", address, "1").replace("\n", " | ")

    page = browse_code(bench, bench.south)
    check("firewall: before any rule the page loads and ping answers", "Welcome to" in page and "reply" in ping(), page)
    note("firewall: deny port 80", rules("{ { action = 'deny', proto = 'stream', port = 80 } }"))
    page = browse_code(bench, bench.south)
    check("firewall: port 80 denied stops the page and the browser says why",
          "Welcome to" not in page and "firewall" in page, page)
    check("firewall: and ping still answers", "reply" in ping(), ping())
    note("firewall: deny icmp", rules("{ { action = 'deny', proto = 'icmp' } }"))
    out = ping()
    check("firewall: icmp denied stops ping", "reply" not in out, out)
    check("firewall: and the page loads", "Welcome to" in browse_code(bench, bench.south))
    note("firewall: allow only port 80", rules("{ { action = 'allow', proto = 'stream', port = 80 }, "
                                                "{ action = 'allow', proto = 'datagram' }, { action = 'deny' } }"))
    page, out = browse_code(bench, bench.south), ping()
    check("firewall: a list ending in deny lets through only what is allowed", "Welcome to" in page and "reply" not in out,
          f"{out} | {page}")
    note("firewall: the same list with the reply ports of connections allowed too",
         rules("{ { action = 'allow', proto = 'stream', port = 80 }, "
               "{ action = 'allow', proto = 'stream', port = { 49152, 65535 } }, "
               "{ action = 'allow', proto = 'datagram' }, { action = 'deny' } }"))
    page = browse_code(bench, bench.south)
    check("firewall: with the reply ports allowed the page loads through a list ending in deny",
          "Welcome to" in page, page)


def restart_with_call(password, server, bench):
    answer_call(bench)
    server.rcon.command("save-all flush")
    lib.kill(server)
    server = h.Server(password, server.run + 1)
    bench.reset_steps(server)
    lib.forceload(server, *crash.AREA)
    for name in crash.REMOTES:
        bench.restart_computer(name)
    calls = server.rcon.command("trunklinetest calls")
    check("kill during a call: no call is left over after the restart", "calls=0" in calls, calls)
    bench.wait_ready("everything to come back")
    check("kill during a call: everything registers again", True)
    out = bench.output("alice", "ping", re.search(r"(10\.\d+\.\d+\.\d+)",
                                                  bench.demo_status()[0]["web-south"][1]).group(1), "1")
    check("firewall: rules still apply after the restart", "reply" not in out, out)
    answer_call(bench)
    bench.output("alice", "phone", "hangup")
    check("kill during a call: a new call works", ended(bench) is not None)
    break_phone(bench)
    check("phone and firewall: no errors in the server log", not lib.errors(server.text()), lib.errors(server.text())[:5])
    server.stop()


def main():
    lib.setup("phone")
    try:
        password = h.install(lib.jar(), [lib.helper()])
        server = h.Server(password, 1)
        bench = crash.demo_up(server)
        phones(bench)
        firewall(bench)
        restart_with_call(password, server, bench)
    finally:
        lib.stop_all()
        lib.finish()


if __name__ == "__main__":
    main()
