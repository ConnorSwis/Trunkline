-- The exchange's hook (open-platform-details section 4), the identity fix, and texts handled once by the
-- phone library. Hand-written datagrams and a fake clock; the hook is a real file.
local pbx = require("pbx.server")
local auth = require("trunkline.auth")
local json = require("trunkline.json")
local store = require("trunkline.store")
local phone = require("trunkline.phone")

local accounts = { alice = assert(auth.register("alice-pw", 1000)), bob = assert(auth.register("bob-pw", 1000)) }

local function config(extra)
  local out = { domain = "acme.craft", expires = 600,
    accounts = { alice = accounts.alice, bob = accounts.bob },
    numbers = { ["200"] = { account = "alice" }, ["201"] = { account = "bob" } } }
  for k, v in pairs(extra or {}) do out[k] = v end
  return out
end

-- One datagram is one turn of the computer, as in pbxd: the time limit starts again.
local function turn()
  os.queueEvent("hook_turn")
  os.pullEvent("hook_turn")
end

local folders = 0
local function folder()
  folders = folders + 1
  local dir = "/srv/hooktest/" .. folders
  fs.delete(dir)
  fs.makeDir(dir)
  return dir
end

local function write(data, text)
  assert(store.writeAtomic(fs.combine(data, "hook.lua"), text))
end

-- A hook which records what it is told in _G.seen and answers with _G.answer.
local recording = [[
return {
  ask = function(q) _G.seen.asked[#_G.seen.asked + 1] = q if _G.answer then return _G.answer(q) end end,
  used = function(u) _G.seen.used[#_G.seen.used + 1] = u end,
}]]

local function reset()
  _G.seen, _G.answer = { asked = {}, used = {} }, nil
end

local function exchange(extra, data, records)
  local world = { time = 1000, sent = {}, n = 0, signed = {} }
  world.server = assert(pbx.new(config(extra), {
    data = data, records = records,
    clock = function() return world.time end,
    send = function(address, port, text)
      world.sent[#world.sent + 1] = { address = address, port = port, message = json.decode(text) }
    end,
    sign = function(purpose, payload) world.signed[#world.signed + 1] = { purpose = purpose, payload = payload }
      return "token" end,
  }))
  function world.id()
    world.n = world.n + 1
    return ("abcdef00-%04x-%04x"):format(folders, world.n)
  end
  function world.first(address, message, port)
    turn()
    local before = #world.sent
    world.server:datagram(address, port or 5060, json.encode(message))
    local found = world.sent[before + 1]
    for i = before + 1, #world.sent do
      if world.sent[i].address == address then found = world.sent[i] break end
    end
    return found and found.message
  end
  function world.tick(seconds)
    for _ = 1, math.floor((seconds or 0.5) * 2) do
      turn()
      world.time = world.time + 0.5
      world.server:tick()
    end
  end
  function world.register(address, number, account, password, use)
    local first = { v = 1, m = "REGISTER", call = world.id(), seq = 1, from = number .. "@acme.craft",
      account = account, use = use }
    local challenge = world.first(address, first)
    first.seq, first.nonce = 2, challenge.nonce
    first.proof = auth.respond(password, challenge.salt, challenge.iterations, "phone", challenge.server,
      account, challenge.nonce)
    return world.first(address, first)
  end
  function world.both()
    eq(world.register("10.0.0.1", "200", "alice", "alice-pw").m, "OK")
    eq(world.register("10.0.0.2", "201", "bob", "bob-pw").m, "OK")
  end
  function world.invite(address, from, to, extraFields)
    local message = { v = 1, m = "INVITE", call = world.id(), seq = 1, from = from, to = to }
    for k, v in pairs(extraFields or {}) do message[k] = v end
    return world.first(address, message), message
  end
  function world.text(address, from, to, body, id)
    local message = { v = 1, m = "MESSAGE", call = world.id(), seq = 1, id = id or world.id(), from = from,
      to = to, text = body or "hello" }
    return world.first(address, message), message
  end
  return world
end

local function kinds(wanted)
  local out = {}
  for _, record in ipairs(_G.seen.used) do
    if record.kind == wanted then out[#out + 1] = record end
  end
  return out
end

test("without a hook nothing is asked, limited or written", function()
  local data = folder()
  local world = exchange(nil, data)
  world.both()
  local answer = world.invite("10.0.0.1", "200@acme.craft", "201", { maxSeconds = 5 })
  eq(answer.m, "REDIRECT")
  eq(answer.maxSeconds, nil, "a caller cannot put a limit on the reply")
  eq(world.signed[#world.signed].payload.maxSeconds, nil)
  eq(world.text("10.0.0.1", "200@acme.craft", "201").m, "MESSAGE", "delivered to 201")
  world.tick(2)
  truthy(not fs.exists(data .. "/used") and not fs.exists(data .. "/hooked"), "no new files")
  eq(world.server:stats().hook, nil)
end)

test("ask refuses with a reason, or allows with a longest time in the reply and the claim", function()
  reset()
  local data = folder()
  write(data, recording)
  local world = exchange(nil, data)
  world.both()
  _G.answer = function() return false, "no credit left" end
  local answer, sent = world.invite("10.0.0.1", "200@acme.craft", "201")
  eq(answer.m, "ERROR") eq(answer.code, "denied") eq(answer.message, "no credit left")
  local q = _G.seen.asked[1]
  eq(q.kind, "call") eq(q.from, "200") eq(q.claimed, "200@acme.craft") eq(q.to, "201") eq(q["local"], true)
  eq(q.address, "10.0.0.1")
  eq(world.first("10.0.0.1", sent).code, "denied")
  eq(#_G.seen.asked, 1, "a repeat of the INVITE is not asked again")
  _G.answer = function() return { maxSeconds = 90 } end
  answer = world.invite("10.0.0.1", "200@acme.craft", "500@other.craft", { maxSeconds = 5000 })
  eq(answer.m, "REDIRECT") eq(answer.maxSeconds, 90)
  eq(world.signed[#world.signed].payload.maxSeconds, 90)
  eq(_G.seen.asked[2].to, "500@other.craft") eq(_G.seen.asked[2]["local"], false)
  _G.answer = function() return { allow = false, reason = ("x"):rep(80) } end
  eq(#world.invite("10.0.0.1", "200@acme.craft", "201").message, 60)
  _G.answer = function() return true end
  eq(world.invite("10.0.0.1", "200@acme.craft", "201").m, "REDIRECT")
end)

test("a text is asked about once, and refused before it is taken", function()
  reset()
  local data = folder()
  write(data, recording)
  local world = exchange(nil, data)
  world.both()
  _G.answer = function() return false, "no credit left" end
  local answer = world.text("10.0.0.1", "200@acme.craft", "201")
  eq(answer.m, "ERROR") eq(answer.code, "denied") eq(answer.message, "no credit left")
  eq(world.server:stats().waiting, 0)
  _G.answer = nil
  local _, sent = world.text("10.0.0.1", "200@acme.craft", "201", "hi")
  eq(world.server:stats().waiting, 1)
  local asked = #_G.seen.asked
  world.first("10.0.0.1", sent)
  eq(#_G.seen.asked, asked, "a repeat is not asked again")
  local q = _G.seen.asked[asked]
  eq(q.kind, "text") eq(q.from, "200") eq(q.to, "201") eq(q["local"], true)
  world.tick(1)
  eq(#kinds("text"), 1)
  eq(kinds("text")[1].id, sent.id) eq(kinds("text")[1].from, "200") eq(kinds("text")[1].to, "201")
end)

test("ip: and foreign forms from a registered address do not escape suspension, counts or the hook", function()
  reset()
  local data = folder()
  write(data, recording)
  local world = exchange(nil, data)
  world.both()
  eq(world.invite("10.0.0.1", "ip:10.0.0.1", "201").m, "REDIRECT")
  eq(_G.seen.asked[1].from, "200") eq(_G.seen.asked[1].claimed, "ip:10.0.0.1")
  eq(world.invite("10.0.0.1", "9@other.craft", "201").m, "REDIRECT")
  eq(_G.seen.asked[2].from, "200")
  eq(world.server.counts["200"].calls, 2)
  -- A stranger is nobody.
  eq(world.invite("10.0.0.9", "ip:10.0.0.9", "201").m, "REDIRECT")
  eq(_G.seen.asked[3].from, nil)
  assert(world.server:apply(config({ suspended = { ["200"] = true } })))
  local before = #_G.seen.asked
  eq(world.invite("10.0.0.1", "ip:10.0.0.1", "201").code, "denied")
  eq(world.invite("10.0.0.1", "9@other.craft", "201").code, "denied")
  eq(world.text("10.0.0.1", "200@acme.craft", "201").code, "denied")
  eq(#_G.seen.asked, before, "suspension wins: the hook is not asked")
  eq(world.invite("10.0.0.9", "ip:10.0.0.9", "201").m, "REDIRECT")
end)

test("a queue is asked for the dialled number, and its limit holds when a member answers", function()
  reset()
  local data = folder()
  write(data, recording)
  local world = exchange({ queues = { ["800"] = { members = { "201" } } } }, data)
  world.both()
  _G.answer = function() return { maxSeconds = 30 } end
  world.invite("10.0.0.1", "200@acme.craft", "800")
  local redirect
  for _, out in ipairs(world.sent) do
    if out.message.m == "REDIRECT" then redirect = out.message end
  end
  eq(truthy(redirect, "a redirect").maxSeconds, 30)
  eq(#_G.seen.asked, 1) eq(_G.seen.asked[1].to, "800")
end)

test("an error, a wait, a bad answer or a file which does not load follow hookFail", function()
  for _, body in ipairs({
    "return { ask = function() error('boom') end }",
    "return { ask = function() os.sleep(1) return true end }",
    "return { ask = function() return 5 end }",
    "return { ask = function() return { maxSeconds = 0 } end }",
    "return {",
  }) do
    for _, policy in ipairs({ "allow", "refuse" }) do
      local data = folder()
      write(data, body)
      local world = exchange({ hookFail = policy }, data)
      world.both()
      local answer = world.invite("10.0.0.1", "200@acme.craft", "201")
      eq(answer.m, policy == "allow" and "REDIRECT" or "ERROR", body .. " " .. policy)
      eq(world.server:stats().hook, "HOOK failing", body)
    end
  end
end)

test("the file is read again when it changes, and failures are logged once a minute", function()
  local data = folder()
  write(data, "return { ask = function() error('first') end }")
  local world = exchange({ hookFail = "refuse" }, data)
  world.both()
  for _ = 1, 3 do eq(world.invite("10.0.0.1", "200@acme.craft", "201").code, "denied") end
  local _, lines = store.read(data .. "/pbxd.log"):gsub("HOOK", "")
  eq(lines, 1)
  write(data, "return { ask = function() return true end }")
  world.tick(0.5)
  eq(world.invite("10.0.0.1", "200@acme.craft", "201").m, "REDIRECT")
  eq(world.server:stats().hook, nil)
  fs.delete(data .. "/hook.lua")
  world.tick(0.5)
  eq(world.invite("10.0.0.1", "200@acme.craft", "201").m, "REDIRECT")
end)

local function slowHook(body)
  return "return { ask = function() _G.seen.asked[#_G.seen.asked + 1] = true " .. body .. " return false end }"
end

test("three slow answers switch the hook off until the file changes", function()
  reset()
  local data = folder()
  write(data, slowHook("local till = os.epoch('utc') + 600 while os.epoch('utc') < till do end"))
  local world = exchange(nil, data)
  world.both()
  for _ = 1, 3 do eq(world.invite("10.0.0.1", "200@acme.craft", "201").code, "denied") end
  eq(world.invite("10.0.0.1", "200@acme.craft", "201").m, "REDIRECT")
  eq(#_G.seen.asked, 3)
  eq(world.server:stats().hook, "HOOK failing")
  write(data, "return { ask = function() return false end }")
  world.tick(0.5)
  eq(world.invite("10.0.0.1", "200@acme.craft", "201").code, "denied")
end)

test("an endless loop is ended by the computer's time limit, three times, and the exchange goes on", function()
  reset()
  local data = folder()
  write(data, slowHook("while true do end"))
  local world = exchange(nil, data)
  world.both()
  for i = 1, 3 do
    eq(world.invite("10.0.0.1", "200@acme.craft", "201").m, "REDIRECT", "loop " .. i)
  end
  eq(world.invite("10.0.0.1", "200@acme.craft", "201").m, "REDIRECT")
  eq(#_G.seen.asked, 3)
  eq(world.server:stats().hook, "HOOK failing")
end)

test("a loop which catches its own errors is ended too, and two loops in one turn do not stop the computer", function()
  for _, body in ipairs({ "while true do pcall(function() while true do end end) end", "while true do end" }) do
    reset()
    local data = folder()
    write(data, slowHook(body))
    local world = exchange(nil, data)
    turn()
    -- As when several texts from another exchange are taken on after one name lookup: no yield in between.
    for i = 1, 4 do eq(world.server.hook:ask({}), true, "answer " .. i) end
    eq(#_G.seen.asked, 3, body)
  end
end)

test("errors and tables which run code when looked at do no harm", function()
  local trap = "setmetatable({}, { __index = function() error('trap') end, __tostring = function() error('trap') end })"
  for _, body in ipairs({
    "return { ask = function() error(" .. trap .. ") end }",
    "return { ask = function() return " .. trap .. " end }",
    "return " .. trap,
  }) do
    local data = folder()
    write(data, body)
    local world = exchange(nil, data)
    world.both()
    eq(world.invite("10.0.0.1", "200@acme.craft", "201").m, "REDIRECT", body)
    world.tick(1)
  end
end)

test("used() is told of numbers and addresses, only when they change", function()
  reset()
  local data = folder()
  write(data, recording)
  local world = exchange(nil, data)
  world.tick(1)
  eq(#kinds("number"), 2)
  eq(kinds("number")[1].state, "assigned")
  world.both()
  world.tick(1)
  eq(#kinds("online"), 2)
  world.register("10.0.0.1", "200", "alice", "alice-pw")
  world.tick(1)
  eq(#kinds("online"), 2, "the same address again")
  world.register("10.0.0.7", "200", "alice", "alice-pw")
  world.tick(1)
  eq(kinds("online")[3].number, "200") eq(kinds("online")[3].address, "10.0.0.7")
  assert(world.server:apply(config({ numbers = { ["200"] = { account = "alice" } } })))
  world.tick(1)
  eq(#kinds("number"), 3)
  eq(kinds("number")[3].number, "201") eq(kinds("number")[3].state, "released")
  -- After a restart nothing is told again.
  exchange({ numbers = { ["200"] = { account = "alice" } } }, data).tick(1)
  eq(#kinds("number"), 3)
end)

test("used() is told the connected seconds of a call, from the phones' call records", function()
  reset()
  local data = folder()
  write(data, recording)
  local at = 1000
  local records = assert(require("pbx.cdr").open(data .. "/records", { clock = function() return at end }))
  local world = exchange(nil, data, records)
  world.both()
  world.tick(1)
  local _, sent = world.invite("10.0.0.1", "ip:10.0.0.1", "201")
  at = 1100
  assert(records:report({ call = sent.call, from = "200@acme.craft", peer = "201", side = "out", state = "ended",
    talk = 40, held = 2 }, "200"))
  at = 1200
  records:tick()
  world.tick(1)
  local calls = kinds("call")
  eq(#calls, 1)
  eq(calls[1].id, sent.call) eq(calls[1].from, "200") eq(calls[1].to, "201") eq(calls[1].seconds, 42)
end)

test("what used() did not take is kept, survives a restart, and overflow drops the oldest", function()
  reset()
  local data = folder()
  write(data, "return { used = function() error('not now') end }")
  local world = exchange(nil, data)
  world.both()
  world.text("10.0.0.1", "200@acme.craft", "201")
  world.tick(2)
  local kept = textutils.unserialise(store.read(data .. "/used"))
  eq(#kept, 5) -- two numbers, two addresses, one text
  write(data, recording)
  local after = exchange(nil, data)
  after.tick(1)
  eq(#_G.seen.used, 5)
  eq(#textutils.unserialise(store.read(data .. "/used")), 0)
  write(data, "return { used = function() error('no') end }")
  after.tick(0.5)
  for i = 1, 300 do after.server.hook:used({ id = tostring(i), kind = "text" }) end
  kept = textutils.unserialise(store.read(data .. "/used"))
  eq(#kept, 256)
  truthy(store.read(data .. "/pbxd.log"):find("44 records dropped", 1, true), "the count is logged")
end)

-- used() may wait, so the computer's events have to reach it, as pbxd passes them on.
local function events(world, seconds)
  local stop = os.startTimer(seconds)
  while true do
    local event = table.pack(os.pullEvent())
    if event[1] == "timer" and event[2] == stop then return end
    world.server.hook:event(table.unpack(event, 1, event.n))
  end
end

test("used() may wait: the exchange goes on, one record after another is told, and waiting is not slowness", function()
  reset()
  local data = folder()
  write(data, [[return {
    ask = function() return true end,
    used = function(u)
      _G.seen.used[#_G.seen.used + 1] = "start " .. u.kind
      os.sleep(0.6) -- longer than a slow answer may take
      _G.seen.used[#_G.seen.used + 1] = "end " .. u.kind
    end,
  }]])
  local world = exchange(nil, data)
  world.tick(0.5) -- two numbers: the first is waiting
  eq(#_G.seen.used, 1)
  eq(world.invite("10.0.0.9", "ip:10.0.0.9", "201").m ~= nil, true, "answered while used() waits")
  world.server:tick()
  eq(#_G.seen.used, 1, "one record at a time")
  eq(#textutils.unserialise(store.read(data .. "/used")), 2, "kept until used() returns")
  events(world, 2)
  eq(table.concat(_G.seen.used, ","), "start number,end number,start number,end number")
  eq(#textutils.unserialise(store.read(data .. "/used")), 0)
  eq(world.server:stats().hook, nil, "not switched off")
end)

test("used() which waits too long or loops is ended, and the record is told again", function()
  local hooks = require("pbx.hook")
  local used, limit = hooks.USED_MS, hooks.LIMIT_MS
  hooks.USED_MS, hooks.LIMIT_MS = 600, 300
  local ok, problem = pcall(function()
    for _, body in ipairs({ "os.pullEvent('never')", "while true do end",
        "while true do pcall(os.sleep, 0.05) end" }) do
      reset()
      local data = folder()
      write(data, "return { used = function() " .. body .. " end }")
      local world = exchange({ numbers = { ["200"] = { account = "alice" } } }, data)
      world.tick(0.5)
      events(world, 1)
      world.server:tick()
      eq(world.server:stats().hook, "HOOK failing", body)
      eq(#textutils.unserialise(store.read(data .. "/used")), 1, body .. ": kept")
      write(data, recording)
      world.tick(0.5)
      events(world, 1)
      world.tick(0.5)
      eq(#_G.seen.used, 1, body .. ": told again")
    end
  end)
  hooks.USED_MS, hooks.LIMIT_MS = used, limit
  assert(ok, problem)
end)

test("a fax is asked about as kind fax, and a refusal stops it", function()
  reset()
  local data = folder()
  write(data, recording)
  local world = exchange(nil, data)
  world.both()
  local function fax(from, to, id)
    local message = { v = 1, m = "FAX", call = world.id(), seq = 1, id = id or world.id(), from = from, to = to,
      pages = 1, hash = ("a"):rep(64), sentAt = 1 }
    return world.first("10.0.0.1", message), message
  end
  local answer, sent = fax("200@acme.craft", "201")
  eq(answer.m, "REDIRECT")
  eq(#_G.seen.asked, 1)
  local q = _G.seen.asked[1]
  eq(q.kind, "fax") eq(q.from, "200") eq(q.to, "201") eq(q["local"], true)
  world.first("10.0.0.1", sent)
  eq(#_G.seen.asked, 1, "a repeat is not asked again")
  _G.answer = function() return false, "no credit left" end
  answer = fax("200@acme.craft", "201")
  eq(answer.m, "ERROR") eq(answer.code, "denied") eq(answer.message, "no credit left")
end)

test("a suspended number cannot fax under its own domain's name", function()
  reset()
  local data = folder()
  write(data, recording)
  local world = exchange(nil, data)
  world.both()
  assert(world.server:apply(config({ suspended = { ["200"] = true } })))
  for _, from in ipairs({ "200@acme.craft", "7@own.craft" }) do
    local answer = world.first("10.0.0.1", { v = 1, m = "FAX", call = world.id(), seq = 1, id = world.id(),
      from = from, to = "201", pages = 1, hash = ("a"):rep(64), sentAt = 1 })
    eq(answer.code, "denied", from)
    eq(answer.message, "your number is suspended", from)
  end
  eq(#_G.seen.asked, 0, "suspension wins")
end)

---------------------------------------------------------------------------- the phone library
-- A pretend network: datagrams from the exchange are queued, what the phone sends is collected.
local function network(incoming)
  local net = { sent = {} }
  local socket = {
    send = function(_, _, _, text)
      local message = json.decode(text)
      net.sent[#net.sent + 1] = message
      if message.m == "REGISTER" then
        table.insert(incoming, 1, { v = 1, m = "OK", call = message.call, seq = message.seq, expires = 120 })
      elseif message.m == "MESSAGE" then
        table.insert(incoming, 1, { v = 1, m = "OK", call = message.call, seq = message.seq, state = "delivered" })
      end
      return true
    end,
    receive = function()
      local message = table.remove(incoming, 1)
      if message then return "10.0.0.1", 5060, json.encode(message) end
      return nil, "timeout"
    end,
    close = function() end,
  }
  net.udp = function() return socket end
  net.resolve = function() return "10.0.0.1" end
  net.isAddress = function() return true end
  net.localAddress = function() return "10.0.0.2" end
  return net
end

local function text(id, from)
  return { v = 1, m = "MESSAGE", call = "c0ffee00-0001", seq = 1, id = id, from = from or "200@acme.craft",
    to = "201@acme.craft", text = "ping" }
end

local function receive(incoming, onText)
  local net = network(incoming)
  local before = package.loaded["trunkline.net"]
  package.loaded["trunkline.net"] = net
  local ok, problem = pcall(phone.receiveTexts, { number = "201", domain = "acme.craft", exchange = "10.0.0.1" },
    "pw", onText, function() return #incoming == 0 end)
  package.loaded["trunkline.net"] = before
  assert(ok, problem)
  local acks, texts = 0, {}
  for _, message in ipairs(net.sent) do
    if message.m == "OK" then acks = acks + 1 end
    if message.m == "MESSAGE" then texts[#texts + 1] = message end
  end
  return acks, texts
end

test("a refused text does not log the computer in for calls", function()
  local incoming = {}
  local net = network(incoming)
  local socket = net.udp()
  local send = socket.send
  socket.send = function(self, address, port, text)
    local message = json.decode(text)
    if message.m ~= "MESSAGE" then return send(self, address, port, text) end
    net.sent[#net.sent + 1] = message
    incoming[#incoming + 1] = { v = 1, m = "ERROR", call = message.call, seq = message.seq, code = "denied",
      message = "no credit left" }
    return true
  end
  local before = package.loaded["trunkline.net"]
  package.loaded["trunkline.net"] = net
  local ran, state, code, why = pcall(phone.sendText, { number = "201", domain = "acme.craft", exchange = "10.0.0.1" },
    "200", "hi", { password = "pw" })
  package.loaded["trunkline.net"] = before
  assert(ran, state)
  eq(state, nil) eq(code, "denied") eq(why, "no credit left")
  eq(#net.sent, 1, "one MESSAGE and no REGISTER")
end)

test("a repeated text is acknowledged without a second run, also in a later call", function()
  local runs = 0
  local function onText() runs = runs + 1 return true end
  local id = "aaaaaaaa-0001"
  eq(receive({ text(id), text(id), text(id) }, onText), 3)
  eq(receive({ text(id) }, onText), 1)
  eq(runs, 1)
end)

test("a handler which fails three times leaves the text to the exchange and logs it", function()
  fs.delete(phone.LOG)
  local runs = 0
  local id = "aaaaaaaa-0002"
  local acks = receive({ text(id), text(id), text(id), text(id), text(id) }, function()
    runs = runs + 1
    error("broken")
  end)
  eq(runs, 3) eq(acks, 0)
  truthy(store.read(phone.LOG):find("broken", 1, true), "logged")
end)

test("reply() answers the sender, at most three times a minute", function()
  local results = {}
  local incoming = {}
  for i = 1, 5 do incoming[i] = text("bbbbbbbb-000" .. i) end
  local _, sent = receive(incoming, function(_, reply)
    local state, code = reply("pong")
    results[#results + 1] = state or code
    return true
  end)
  eq(table.concat(results, " "), "delivered delivered delivered rate_limited rate_limited")
  eq(#sent, 3) eq(sent[1].to, "200@acme.craft") eq(sent[1].text, "pong")
end)

fs.delete("/srv/hooktest")
_G.seen, _G.answer = nil, nil
