local store = require("trunkline.store")
local log = require("trunkline.log")

test("atomic writes survive an interrupted replace", function()
  truthy(store.writeAtomic("/d/f", "one"))
  truthy(store.writeAtomic("/d/f", "two"))
  eq(store.read("/d/f"), "two")
  eq(#fs.list("/d"), 1)
  -- A crash between the two renames leaves only the hidden backup.
  fs.move("/d/f", "/d/.f.bak")
  eq(store.read("/d/f"), "two")
end)

test("update changes a table file in one step", function()
  local seen = store.update("/u/f", function(v) v.n = v.n + 1 return v end, { n = 0 })
  eq(seen.n, 1)
  eq(store.update("/u/f", function(v) v.n = v.n + 1 return v end, { n = 100 }).n, 2)
  eq(store.readTable("/u/f").n, 2)
  local function refused(change, expected)
    local value, code = store.update("/u/f", change)
    eq(value, nil) eq(code, expected)
    eq(store.readTable("/u/f").n, 2, "nothing was written")
  end
  refused(function(v) v.n = 9 sleep(0) return v end, "invalid")
  refused(function(v) v.n = 9 coroutine.yield() return v end, "invalid")
  refused(function(v) v.n = 9 error("no") end, "invalid")
  refused(function(v) v.n = 9 return 5 end, "invalid")
  refused(function(v) v.n = 9 v.self = v return v end, "invalid")
  refused(function() return nil end, "unchanged")
  truthy(store.writeAtomic("/u/bad", "not a table"))
  local value, code = store.update("/u/bad", function() return {} end, {})
  eq(value, nil) eq(code, "invalid")
  eq(store.read("/u/bad"), "not a table")
end)

test("a move says how much of it went", function()
  local room = 3
  local slots = { from = { { name = "minecraft:apple", count = 8 } }, to = {} }
  local function chest(name)
    return { list = function() return slots[name] end }
  end
  local from, to = chest("from"), chest("to")
  from.pushItems = function(_, slot, most)
    local n = math.min(most, slots.from[slot].count, room)
    room = room - n
    slots.from[slot].count = slots.from[slot].count - n
    slots.to[1] = slots.to[1] or { name = "minecraft:apple", count = 0 }
    slots.to[1].count = slots.to[1].count + n
    return n
  end
  local wrap = peripheral.wrap
  peripheral.wrap = function(name) return name == "from" and from or name == "to" and to or nil end
  local o = require("trunkline.ops").open("/srv/move")
  local transfer = { id = "m1", from = "from", to = "to", item = "minecraft:apple", count = 7 }
  local ok, code, _, moved = o:move(transfer)
  eq(ok, nil) eq(code, "full") eq(moved, 3)
  room = 2
  ok, code, _, moved = o:move(transfer)
  eq(ok, nil) eq(code, "full") eq(moved, 5)
  room = 99
  ok, moved = o:move(transfer)
  eq(ok, true) eq(moved, 7)
  eq(slots.to[1].count, 7)
  peripheral.wrap = wrap
end)

test("items are known by name and hash, without money", function()
  local items = require("trunkline.items")
  eq(items.key("minecraft:apple"), "minecraft:apple")
  eq(items.key("minecraft:apple", "ab12"), "minecraft:apple@ab12")
  eq(items.valid("minecraft:apple@ab12"), true) eq(items.valid("apple"), false)
  eq(items.pretty("minecraft:diamond_sword"), "Diamond sword")
  local stacks = items.stacks({ list = function() return { [2] = { name = "minecraft:apple", count = 4 } } end })
  eq(stacks[1].slot, 2) eq(stacks[1].key, "minecraft:apple") eq(stacks[1].count, 4)
  eq(items.money, nil) eq(items.new, nil)
end)

test("versioned records migrate and newer ones are left alone", function()
  local s1 = store.open("/s", { version = 1 })
  truthy(s1:save("a", { n = 1 }))
  local s2 = store.open("/s", { version = 2, migrate = { [1] = function(d) d.m = d.n + 1 return d end } })
  eq(s2:load("a").m, 2)
  truthy(s2:save("a", { n = 9 }))
  local value, code = s1:load("a")
  eq(value, nil); eq(code, "invalid")
  local ok
  ok, code = s1:save("a", {})
  eq(ok, nil); eq(code, "invalid")
  eq(s2:load("a").n, 9)
end)

test("quota and names are enforced", function()
  local s = store.open("/q", { quota = 200 })
  truthy(s:save("a", ("x"):rep(100)))
  local ok, code = s:save("b", ("y"):rep(100))
  eq(ok, nil); eq(code, "limit")
  truthy(s:save("a", ("z"):rep(100)), "replacing is allowed")
  for _, bad in ipairs({ "../x", "a/b", ".hidden", "x.tmp", "" }) do
    ok, code = s:save(bad, 1)
    eq(code, "invalid", bad)
  end
end)

test("logs rotate within their bounds", function()
  local l = log.open("/l/x.log", { maxBytes = 100, keep = 2 })
  for i = 1, 60 do truthy(l:write("line " .. i .. "\nforged")) end
  truthy(fs.getSize("/l/x.log") <= 100)
  eq(fs.exists("/l/x.log.1"), true); eq(fs.exists("/l/x.log.2"), true); eq(fs.exists("/l/x.log.3"), false)
  local h = fs.open("/l/x.log", "r")
  for line in h.readLine do truthy(line:match("^line %d+%?forged$"), line) end
  h.close()
end)

test("fewer generations than before remove the older files", function()
  local first = log.open("/l/y.log", { maxBytes = 40, keep = 3 })
  for i = 1, 20 do truthy(first:write("line number " .. i)) end
  eq(fs.exists("/l/y.log.3"), true)
  local second = log.open("/l/y.log", { maxBytes = 40, keep = 1 })
  for i = 1, 10 do truthy(second:write("line number " .. i)) end
  eq(fs.exists("/l/y.log.1"), true); eq(fs.exists("/l/y.log.2"), false); eq(fs.exists("/l/y.log.3"), false)
end)

test("every program compiles and explains itself", function()
  for _, name in ipairs({ "browser", "dnsd", "domain", "ip", "netstat", "nslookup", "ping", "route",
    "traceroute", "webd" }) do
    local win = window.create(term.current(), 1, 1, 26, 20, false)
    local old = term.redirect(win)
    local ok = shell.run("/rom/programs/" .. name .. ".lua", "--help")
    term.redirect(old)
    truthy(ok, name)
    truthy(win.getLine(1):find("%S"), name .. " printed nothing")
  end
end)

-- How often a function of a library is called while body runs.
local function calls(library, name, body)
  local real, n = library[name], 0
  library[name] = function(...) n = n + 1 return real(...) end
  local ok, why = pcall(body)
  library[name] = real
  if not ok then error(why, 0) end
  return n
end

test("changing one row serialises one row, not the table", function()
  fs.delete("/srv/t-db")
  local rows = assert(require("trunkline.db").open("/srv/t-db")):table("t")
  for i = 1, 50 do assert(rows:insert({ name = "n" .. i })) end
  local n = calls(textutils, "serialise", function() assert(rows:update(7, { name = "seven" })) end)
  truthy(n <= 3, "serialised " .. n .. " times")
  assert(rows:delete(8))
  -- What another reader finds in the file is what was written.
  local again = assert(require("trunkline.db").open("/srv/t-db")):table("t")
  eq(again:get(7).name, "seven") eq(again:get(8), nil) eq(again:get(50).name, "n50")
end)

test("a task which waits is not polled when another task's timer fires", function()
  local net, polls = require("trunkline.net"), 0
  local waiting = {}
  for i = 1, 6 do
    waiting[i] = function()
      sleep(i * 0.05) -- their fallback timers fire at different moments
      net.wait(function() polls = polls + 1 return false end, 2)
    end
  end
  parallel.waitForAll(table.unpack(waiting))
  -- About one poll for each half second of each task, not one for each timer of every task.
  truthy(polls <= 6 * 8, "polled " .. polls .. " times")
end)

test("the mail queue opens a waiting message again only when it was rewritten", function()
  local mailserver = require("mailer.server")
  fs.delete("/srv/t-maild")
  local config = { data = "/srv/t-maild" }
  local function put(name, next)
    assert(store.writeAtomic("/srv/t-maild/queue/" .. name, '{"next":' .. next .. ',"from":"a@b.craft"}\n{}'))
  end
  for i = 1, 5 do put("q" .. i, 9999999999) end
  eq(#mailserver.queue(config), 5)
  eq(calls(fs, "open", function() eq(#mailserver.queue(config), 5) end), 0, "opened again")
  put("q2", 0)
  fs.delete("/srv/t-maild/queue/q3")
  local queue
  eq(calls(fs, "open", function() queue = mailserver.queue(config) end), 1)
  eq(#queue, 4) eq(queue[2].id, "q2") eq(queue[2].next, 0)
end)

test("a mail queue entry this program rewrote is read again even if the file looks the same", function()
  local mailserver = require("mailer.server")
  fs.delete("/srv/t-maild")
  local config = { data = "/srv/t-maild" }
  assert(store.writeAtomic("/srv/t-maild/queue/q1", '{"next":9999999999,"from":"a@b.craft","to":[]}\n{"to":[]}'))
  local real = fs.attributes
  fs.attributes = function() return { modified = 1, size = 1 } end
  local ok, why = pcall(function()
    eq(mailserver.queue(config)[1].next, 9999999999)
    eq(mailserver.flush(config), 1)
    eq(mailserver.queue(config)[1].next, 0)
  end)
  fs.attributes = real
  if not ok then error(why, 0) end
end)

test("an exchange looks for its stored messages with one listing", function()
  local pbx = require("pbx.server")
  fs.delete("/srv/t-pbx")
  local server = assert(pbx.new(assert(pbx.normalise({ domain = "x.craft" })), { data = "/srv/t-pbx" }))
  for i = 1, 30 do
    local key = ("%02x"):format(i)
    server.stored[key] = { number = "100" }
    assert(store.writeAtomic("/srv/t-pbx/messages/" .. key, "{}"))
  end
  fs.delete("/srv/t-pbx/messages/05")
  local n = calls(fs, "exists", function() server:_reread() end)
  truthy(n <= 5, "asked " .. n .. " times")
  eq(server.stored["05"], nil) truthy(server.stored["06"])
end)
