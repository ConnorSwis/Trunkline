-- Queues, menus, pickup, phone forwards, fax routing and receipts, driven directly with a fake clock.
local pbx = require("pbx.server")
local auth = require("trunkline.auth")
local json = require("trunkline.json")

local accounts = {}
for _, name in ipairs({ "100", "101", "102", "200", "300" }) do accounts[name] = assert(auth.register("pw-" .. name, 1000)) end

local function world(extra, data)
  local config = { domain = "acme.craft", expires = 3600, accounts = {}, numbers = {}, pickup = true,
    groups = { ["600"] = { members = { "100", "101" }, mode = "order" } },
    queues = { ["800"] = { name = "Desk", members = { "100", "101" } } },
    menus = { ["500"] = { text = "1 shop, 2 bank", options = {
      ["1"] = { to = "200", label = "Shop" }, ["2"] = { to = "800", label = "Bank" } } } } }
  for name, account in pairs(accounts) do config.accounts[name], config.numbers[name] = account, { account = name } end
  for k, v in pairs(extra or {}) do config[k] = v end
  local w = { time = 1000, sent = {}, calls = 0, tokens = {} }
  w.server = assert(pbx.new(config, {
    data = data, clock = function() return w.time end,
    send = function(address, port, text)
      w.sent[#w.sent + 1] = { address = address, port = port, message = json.decode(text) }
    end,
    sign = function(purpose, payload)
      w.tokens[#w.tokens + 1] = { purpose = purpose, payload = payload }
      return "token" .. #w.tokens
    end,
    resolve = function(domain, done) done(domain == "other.craft" and { { address = "10.9.9.9", port = 5060 } } or {}) end,
  }))
  function w.send(address, message, port)
    local before = #w.sent
    w.server:datagram(address, port or 5060, json.encode(message))
    return w.sent[before + 1] and w.sent[before + 1].message
  end
  function w.id() w.calls = w.calls + 1 return ("abcdef00-%04d"):format(w.calls) end
  function w.register(number, address, features, password)
    local call = w.id()
    local first = { v = 1, m = "REGISTER", call = call, seq = 1, from = number .. "@acme.craft", account = number }
    local challenge = w.send(address, first)
    first.seq, first.nonce, first.features = 2, challenge.nonce, features
    first.proof = auth.respond(password or ("pw-" .. number), challenge.salt, challenge.iterations, "phone",
      challenge.server, number, challenge.nonce)
    return w.send(address, first)
  end
  function w.invite(address, from, to, call, seq)
    return w.send(address, { v = 1, m = "INVITE", call = call or w.id(), seq = seq or 1, from = from, to = to })
  end
  -- The last message of a method sent to an address.
  function w.last(address, method)
    for i = #w.sent, 1, -1 do
      local sent = w.sent[i]
      if sent.address == address and sent.message.m == method then return sent.message end
    end
  end
  function w.tick(seconds) w.time = w.time + (seconds or 0.5) w.server:tick() end
  return w
end

local function targets(reply)
  truthy(reply, "a reply")
  eq(reply.m, "REDIRECT", "reply " .. textutils.serialise(reply))
  return table.concat(reply.targets, " ")
end

test("a queue serves the longest waiting caller first and tells everyone their place", function()
  local w = world()
  local first, second = w.id(), w.id()
  local reply = w.invite("10.0.0.1", "ip:10.0.0.1", "800", first)
  eq(reply.m, "QUEUED"); eq(reply.position, 1); eq(reply.re, "INVITE")
  w.time = w.time + 1
  eq(w.invite("10.0.0.2", "ip:10.0.0.2", "800", second).position, 2)
  eq(w.invite("10.0.0.2", "ip:10.0.0.2", "800", second).position, 2, "a repeat keeps its place")
  w.sent = {}
  w.tick(5)
  eq(w.last("10.0.0.1", "QUEUED").position, 1, "repeated without being asked")
  w.register("101", "10.0.1.1")
  w.tick()
  eq(targets(w.last("10.0.0.1", "REDIRECT")), "ip:10.0.1.1:5060 800.again1@acme.craft")
  eq(w.last("10.0.0.2", "REDIRECT"), nil, "the only member is taken")
  eq(targets(w.invite("10.0.0.1", "ip:10.0.0.1", "800", first)), "ip:10.0.1.1:5060 800.again1@acme.craft",
    "a lost answer is given again")
  eq(w.last("10.0.0.2", "QUEUED").position, 2)
end)

test("a caller no member could take comes back to the front of the queue", function()
  local w = world()
  w.register("100", "10.0.1.0")
  w.register("101", "10.0.1.1")
  local call = w.id()
  eq(targets(w.invite("10.0.0.1", "ip:10.0.0.1", "800", call)),
    "ip:10.0.1.0:5060 ip:10.0.1.1:5060 800.again1@acme.craft")
  w.time = w.time + 1
  eq(w.invite("10.0.0.2", "ip:10.0.0.2", "800").m, "REDIRECT", "101 is still free for the next caller")
  w.time = w.time + 1
  -- Both were busy: the first caller is back, ahead of anyone who came later.
  eq(w.invite("10.0.0.3", "ip:10.0.0.3", "800").m, "QUEUED")
  eq(w.invite("10.0.0.1", "ip:10.0.0.1", "800.again1@acme.craft", call, 3).position, 1)
  w.sent = {}
  for _ = 1, 30 do
    w.tick(2)
    w.invite("10.0.0.1", "ip:10.0.0.1", "800.again1@acme.craft", call, 3)
    if w.last("10.0.0.1", "REDIRECT") then break end
  end
  truthy(targets(w.last("10.0.0.1", "REDIRECT")):find("800.again2", 1, true))
end)

test("queues are bounded, give up after their time and forget callers who left", function()
  local w = world()
  local call = w.id()
  w.invite("10.0.0.1", "ip:10.0.0.1", "800", call)
  w.invite("10.0.0.1", "ip:10.0.0.1", "800")
  eq(w.invite("10.0.0.1", "ip:10.0.0.1", "800").m, "BUSY", "two places for one address")
  eq(w.send("10.0.0.1", { v = 1, m = "CANCEL", call = call, seq = 2 }).m, "OK")
  eq(w.server:stats().holding, 1)
  for i = 1, 19 do eq(w.invite("10.0.2." .. i, "x", "800").m, "QUEUED") end
  eq(w.invite("10.0.3.1", "x", "800").m, "BUSY", "twenty wait at most")
  w.tick(30)
  eq(w.server:stats().holding, 0, "silent callers are dropped")
  local last = w.id()
  w.invite("10.0.0.1", "ip:10.0.0.1", "800", last)
  for _ = 1, 32 do
    w.invite("10.0.0.1", "ip:10.0.0.1", "800", last)
    w.tick(10)
  end
  truthy(w.last("10.0.0.1", "BUSY"), "the wait ran out")
end)

test("a menu leads to a number or a queue, by the caller's digit only", function()
  local w = world()
  w.register("200", "10.0.1.2")
  local call = w.id()
  local menu = w.invite("10.0.0.1", "ip:10.0.0.1", "500", call)
  eq(menu.m, "MENU"); eq(menu.text, "1 shop, 2 bank"); eq(menu.options[1].d, "1"); eq(menu.options[2].label, "Bank")
  eq(w.send("10.0.0.9", { v = 1, m = "DIGIT", call = call, seq = 2, d = "1" }).code, "no_call")
  local ok = w.send("10.0.0.1", { v = 1, m = "DIGIT", call = call, seq = 2, d = "1" })
  eq(ok.m, "OK"); eq(ok.re, "DIGIT")
  local redirect = w.last("10.0.0.1", "REDIRECT")
  eq(targets(redirect), "ip:10.0.1.2:5060"); eq(redirect.seq, 1); eq(redirect.re, "INVITE")
  local other = w.id()
  w.invite("10.0.0.2", "ip:10.0.0.2", "500", other)
  w.send("10.0.0.2", { v = 1, m = "DIGIT", call = other, seq = 2, d = "2" })
  eq(w.last("10.0.0.2", "QUEUED").position, 1)
  local idle = w.id()
  w.invite("10.0.0.3", "ip:10.0.0.3", "500", idle)
  for _ = 1, 13 do
    w.invite("10.0.0.3", "ip:10.0.0.3", "500", idle)
    w.tick(5)
  end
  eq(w.last("10.0.0.3", "ERROR").code, "no_answer")
end)

test("menus may not go round in circles or too deep", function()
  local config = assert(pbx.normalise({}))
  local function run(...) return pbx.admin(config, { ... }) end
  for i = 1, 4 do assert(run("menu", tostring(900 + i), "text", "menu", tostring(i))) end
  assert(run("menu", "901", "1", "902"))
  assert(run("menu", "902", "1", "903"))
  assert(run("menu", "903", "1", "904"))
  eq(run("menu", "904", "1", "901"), nil, "a circle")
  assert(run("menu", "905", "text", "five"))
  eq(run("menu", "904", "1", "905"), nil, "too deep")
  eq(config.menus["904"].options["1"], nil)
  assert(run("queue", "800", "Desk", "100", "101"))
  eq(run("add", "800"), nil); eq(run("group", "901", "100"), nil)
  assert(run("pickup", "on")); assert(run("forwards", "deny"))
  local list = table.concat(assert(run("list")), "\n")
  truthy(list:find("queue 800 Desk: 100 101", 1, true)); truthy(list:find("1 -> 902", 1, true))
  truthy(list:find("pickup on, phone forwards denied", 1, true))
  truthy(pbx.normalise(textutils.unserialise(textutils.serialise(config))))
end)

test("a colleague picks up with *8, nobody else does", function()
  local w = world()
  w.register("100", "10.0.1.0")
  w.register("101", "10.0.1.1")
  w.register("300", "10.0.1.3")
  local call = w.id()
  eq(targets(w.invite("10.0.0.1", "ip:10.0.0.1", "600", call)), "ip:10.0.1.0:5060 ip:10.0.1.1:5060")
  -- 300 is in no group with them, and an unregistered address may claim what it likes.
  eq(w.invite("10.0.1.3", "300@acme.craft", "*8600").code, "not_found")
  eq(w.invite("10.0.9.9", "101", "*8600").code, "denied")
  w.sent = {}
  eq(w.invite("10.0.1.1", "101@acme.craft", "*8600").code, "picking_up")
  w.tick(1.5)
  local redirect = w.last("10.0.0.1", "REDIRECT")
  eq(redirect.pickup, true); eq(redirect.call, call); eq(redirect.seq, 1)
  eq(targets(redirect), "ip:10.0.1.1:5060")
  eq(w.invite("10.0.1.0", "100@acme.craft", "*8600").code, "not_found", "only once")
  local off = world({ pickup = false })
  off.register("101", "10.0.1.1")
  off.invite("10.0.0.1", "ip:10.0.0.1", "600")
  eq(off.invite("10.0.1.1", "101@acme.craft", "*8600").code, "not_found")
end)

test("a phone sets its own forward; loops and the operator's settings are respected", function()
  local w = world(nil, "/t/forwards")
  w.register("200", "10.0.1.2")
  w.register("300", "10.0.1.3")
  local reply = w.register("200", "10.0.1.2", { forward = { to = "300", when = "always" } })
  eq(reply.features.forward.to, "300")
  eq(targets(w.invite("10.0.0.1", "x", "200")), "ip:10.0.1.3:5060")
  reply = w.register("300", "10.0.1.3", { forward = { to = "200", when = "fallback" } })
  eq(reply.features.refused, "loop"); eq(reply.features.forward, nil)
  eq(w.register("300", "10.0.1.3", { forward = { to = "ip:10.0.0.9", when = "always" } }).features.refused,
    "invalid")
  -- A wrong password changes nothing.
  w.register("200", "10.0.9.9", { forward = { to = "101", when = "always" } }, "guess")
  w.server:tick()
  local again = world(nil, "/t/forwards")
  eq(again.server:forwardOf("200").to, "300", "kept across a restart")
  again.server.config.phoneForwards = false
  eq(again.server:forwardOf("200"), nil)
  again.server.config.phoneForwards = true
  again.server.config.forwards["200"] = { to = "101", when = "always" }
  eq(again.server:forwardOf("200").to, "101", "the operator wins")
  eq(w.register("200", "10.0.1.2", {}).features.forward, nil)
  eq(w.server:forwardOf("200"), nil)
end)

local HASH = ("ab"):rep(32)
local function fax(from, to, id)
  return { v = 1, m = "FAX", call = "abcdef00-fax1", seq = 1, id = id or "0123456789abcdef", from = from, to = to,
    pages = 2, hash = HASH, title = "Order", sentAt = 1 }
end

test("a fax is introduced, never stored, and only for a registered sender", function()
  local w = world()
  w.register("100", "10.0.1.0")
  w.register("200", "10.0.1.2")
  local reply = w.send("10.0.1.0", fax("100@acme.craft", "200"))
  eq(targets(reply), "ip:10.0.1.2:5060"); eq(reply.re, "FAX"); eq(reply["id-token"], "token1")
  eq(w.tokens[1].purpose, "fax"); eq(w.tokens[1].payload.hash, HASH)
  eq(w.send("10.0.9.9", fax("100@acme.craft", "200")).code, "denied")
  eq(w.send("10.0.1.0", fax("100", "101")).code, "unavailable")
  eq(w.send("10.0.1.0", fax("100", "999")).code, "not_found")
  -- To another exchange: passed on, and its answer passed back.
  w.sent = {}
  w.send("10.0.1.0", fax("100", "7@other.craft"))
  local passed = w.last("10.9.9.9", "FAX")
  eq(passed.from, "100@acme.craft"); truthy(passed["id-token"])
  w.send("10.9.9.9", { v = 1, m = "REDIRECT", re = "FAX", id = passed.id, call = passed.call, seq = 1,
    targets = { "ip:10.9.0.7:5060" } })
  eq(targets(w.last("10.0.1.0", "REDIRECT")), "ip:10.9.0.7:5060")
  -- From another exchange: only from the address of that domain's exchange.
  eq(targets(w.send("10.9.9.9", fax("7@other.craft", "200"))), "ip:10.0.1.2:5060")
  eq(w.send("10.0.9.9", fax("7@other.craft", "200", "fedcba9876543210")).code, "denied")
end)

test("a receipt is signed only for the registered address of the receiving number", function()
  local w = world()
  w.register("200", "10.0.1.2")
  w.register("300", "10.0.1.3")
  local ask = { v = 1, m = "RECEIPT", call = "abcdef00-rcpt", seq = 1, id = "0123456789abcdef",
    from = "100@acme.craft", to = "200@acme.craft", hash = HASH, at = 5 }
  eq(w.send("10.0.1.3", ask).code, "denied")
  eq(w.send("10.0.9.9", ask).code, "denied")
  eq(#w.tokens, 0)
  local reply = w.send("10.0.1.2", ask)
  eq(reply.m, "OK"); eq(reply.receipt, "token1")
  eq(w.tokens[1].purpose, "fax-receipt"); eq(w.tokens[1].payload.to, "200@acme.craft")
end)
