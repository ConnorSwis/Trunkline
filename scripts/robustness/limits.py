#!/usr/bin/env python3
"""Every bounded store driven to twice its limit, twice over, then a restart: at capacity new work is refused
with a code (never a Lua error), what is kept stays within the bound, and a second round of the same load does not
make the computer's disk grow. Log, event journal and subscribers, operations, content releases, notice
codes and access grants on a computer.

Usage: limits.py [--loader fabric|neoforge]
"""
import json
import shutil
import sys

import lib
from lib import h, check, note

# Each piece of Lua drives one store and returns a table of what it found. Values are the library's defaults
# unless the code sets a smaller one. `codes` collects every refusal code.
DRIVE = """
local out = { codes = {}, errors = {} }
local function refused(value, code)
  if value == nil then out.codes[tostring(code)] = (out.codes[tostring(code)] or 0) + 1 return true end
  return false
end
local function each(n, work)
  for i = 1, n do
    local ok, why = pcall(work, i)
    if not ok then out.errors[#out.errors + 1] = tostring(why) break end
    if i % 20 == 0 then sleep(0) end
  end
end
"""

STORES = {
    "log": """
        local log = require('trunkline.log').open('/l/log/a.log', { maxBytes = 2048, keep = 2 })
        each(400, function(i) log:write(('x'):rep(40) .. i) end)
        out.files = #fs.list('/l/log')
    """,
    "events": """
        local events = require('trunkline.events').open({ dir = '/l/events' })
        each(1100, function(i) refused(events:emit('custom.review', { id = 'o' .. i })) end)
        each(32, function(i) refused(events:subscribe('http://10.0.0.1/' .. i, ('k'):rep(32), { 'custom.review' })) end)
        local list, _, gap = events:since(0, nil, 2000)
        out.kept, out.gap = #list, gap and true or false
        out.within = #list <= 512
    """,
    "ops": """
        local ops = require('trunkline.ops').open('/l/ops', { max = 20 })
        each(60, function(i)
          refused(ops:run('op' .. i, 'bench', { n = i }, {
            apply = function() return true end, verify = function() return 'done' end }))
        end)
        out.review = #ops:review()
    """,
    "content": """
        local content = require('trunkline.content').open('/l/content', { releases = 5, quota = 8192 })
        each(12, function(i)
          refused(content:put('index.html', ('v' .. i):rep(100)))
          refused(content:publish('r' .. i))
        end)
        refused(content:put('big.txt', ('x'):rep(20000)))
        out.releases = #content:releases()
        out.within = out.releases <= 5
    """,
    "notify": """
        local notify = require('trunkline.notify').new('/l/notify', { host = 'a.craft', name = 'A' })
        each(400, function(i) refused(notify:code('account' .. (i % 40))) end)
        each(200, function(i) refused(notify:broadcast({ title = 't' .. i, body = 'b', path = '/' })) end)
    """,
    "access": """
        local access = require('trunkline.access').open('/l/access')
        each(600, function(i) refused(access:grant({ subject = 's' .. i, what = 'door', uses = 1, op = 'g' .. i })) end)
    """,
}
CODES = {"denied", "invalid", "not_found", "expired", "revoked", "used_up", "full", "limit", "busy", "rate_limited",
         "storage_full", "quota", "conflict", "review", "exists"}


def bytes_of(directory):
    return sum(p.stat().st_size for p in directory.rglob("*") if p.is_file()) if directory.is_dir() else 0


def computer_stores(bench):
    sizes = {}
    for name, code in STORES.items():
        results = []
        for round_number in (1, 2):
            results.append(json.loads(bench.ask("a", DRIVE + code + "\nreturn textutils.serialiseJSON(out)",
                                                seconds=900)))
            sizes[name, round_number] = bytes_of(h.disk(bench.ids["a"]) / "l" / name)
        first, second = results
        note(f"{name}: what happened", second)
        check(f"{name}: refusals carry a code and nothing throws",
              not first["errors"] and not second["errors"] and set(second["codes"]) <= CODES,
              {"errors": [first["errors"], second["errors"]], "codes": second["codes"]})
        check(f"{name}: what is kept stays within the bound", first.get("within", True) is True
              and second.get("within", True) is True, second)
        check(f"{name}: a second round does not grow the disk",
              sizes[name, 2] <= sizes[name, 1] * 1.1 + 4096, (sizes[name, 1], sizes[name, 2]))
    return sizes


def main():
    lib.setup("limits")
    try:
        password = h.install(lib.jar(), [lib.helper()])
        server = h.Server(password, 1)
        bench = lib.Bench(server)
        lib.forceload(server, -2, -2, 4, 2)
        bench.install("a", 9310)
        bench.computer("a", 0, lib.Y, 0)
        computer_stores(bench)
        directory = h.disk(9310) / "l"
        before = bytes_of(directory)
        server.rcon.command("save-all flush")
        server.stop()
        server.cleanup()
        bench.reset_steps(h.Server(password, 2))
        lib.forceload(bench.server, -2, -2, 4, 2)
        after = json.loads(bench.ask("a", """
            local content = require('trunkline.content').open('/l/content', { releases = 5, quota = 8192 })
            local events = require('trunkline.events').open({ dir = '/l/events' })
            return textutils.serialiseJSON({ events = #events:since(0, nil, 2000), releases = #content:releases() })""",
                                     seconds=300))
        check("after a restart the stores open and hold their records", after["events"] > 0
              and after["releases"] > 0, after)
        check("a restart does not grow the stores", bytes_of(directory) <= before * 1.1 + 4096,
              (before, bytes_of(directory)))
        note("bytes on the computer's disk", {p.name: bytes_of(p) for p in directory.iterdir()})
        bench.server.stop()
        shutil.rmtree(directory, ignore_errors=True)
    finally:
        lib.stop_all()
        lib.finish()
    sys.exit(any(r["ok"] is False for r in lib.results))


if __name__ == "__main__":
    main()
