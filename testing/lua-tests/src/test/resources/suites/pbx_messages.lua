-- Sign-up and text messages of the exchange core, with a fake clock and hand-written datagrams as the
-- contract (ui.md section 4) describes them. No phone library is used for the wire.
local pbx = require("pbx.server")
local auth = require("trunkline.auth")
local json = require("trunkline.json")

local accounts = { alice = assert(auth.register("alice-pw", 1000)), bob = assert(auth.register("bob-pw", 1000)) }
local secret = assert(auth.register("device-secret", 1000))

local function config(extra)
  local out = {
    domain = "acme.craft",
    expires = 600,
    accounts = { alice = accounts.alice, bob = accounts.bob },
    numbers = { ["200"] = { account = "alice" }, ["201"] = { account = "bob" } },
    signup = { enabled = true, first = 1000, last = 1999, perAddress = 2 },
  }
  for k, v in pairs(extra or {}) do out[k] = v end
  return out
end

-- A server with a fake clock, an outbox and a fake name service for other exchanges.
local function exchange(extra, data, names, clock)
  local world = { time = clock or 1000, sent = {}, n = 0, names = names or {}, asked = {}, told = {} }
  world.server = assert(pbx.new(config(extra), {
    data = data,
    events = { emit = function(_, kind, event) world.told[#world.told + 1] = { kind = kind, data = event } end },
    clock = function() return world.time end,
    send = function(address, port, text)
      world.sent[#world.sent + 1] = { address = address, port = port, message = json.decode(text), text = text }
    end,
    resolve = function(domain, done)
      world.asked[#world.asked + 1] = domain
      if world.hold then
        world.held = function() done(world.names[domain] or {}) end
        world.queue = world.queue or {}
        world.queue[#world.queue + 1] = world.held
      else
        done(world.names[domain] or {})
      end
    end,
  }))
  function world.id()
    world.n = world.n + 1
    return ("abcdef00-%04x-%04x"):format(math.floor(clock or 0) % 65536, world.n)
  end
  --- Sends a datagram; returns what the server sent because of it.
  function world.send(address, message, port)
    local before = #world.sent
    world.server:datagram(address, port or 5060, type(message) == "string" and message or json.encode(message))
    local out = {}
    for i = before + 1, #world.sent do out[#out + 1] = world.sent[i] end
    return out
  end
  function world.first(address, message, port)
    local out = world.send(address, message, port)
    return out[1] and out[1].message
  end
  function world.tick(seconds)
    local before = #world.sent
    for _ = 1, math.floor(seconds * 2) do
      world.time = world.time + 0.5
      world.server:tick()
    end
    local out = {}
    for i = before + 1, #world.sent do out[#out + 1] = world.sent[i] end
    return out
  end
  function world.signup(address, extraFields, record)
    record = record or secret
    local message = { v = 1, m = "SIGNUP", call = world.id(), seq = 1, salt = record.salt,
      iterations = record.iterations, verifier = record.verifier }
    for k, v in pairs(extraFields or {}) do message[k] = v end
    return world.first(address, message), message
  end
  function world.register(address, number, account, password, port, use)
    local call = world.id()
    local first = { v = 1, m = "REGISTER", call = call, seq = 1, from = number .. "@acme.craft", account = account,
      use = use }
    local challenge = world.first(address, first, port)
    if challenge.m ~= "CHALLENGE" then return challenge end
    first.seq, first.nonce = 2, challenge.nonce
    first.proof = auth.respond(password, challenge.salt, challenge.iterations, "phone", challenge.server, account,
      challenge.nonce)
    local out = world.send(address, first, port)
    return out[1].message, out
  end
  function world.text(address, from, to, text, id, port)
    local message = { v = 1, m = "MESSAGE", call = world.id(), seq = 1, id = id or world.id(), from = from,
      to = to, text = text, sentAt = 5 }
    return world.send(address, message, port), message
  end
  function world.ok(packet, port)
    return world.send(packet.address, { v = 1, m = "OK", call = packet.message.call, seq = packet.message.seq,
      id = packet.message.id }, port or packet.port)
  end
  return world
end

local function registered(extra, data, names, clock)
  local w = exchange(extra, data, names, clock)
  eq(w.register("10.0.0.2", "200", "alice", "alice-pw").m, "OK")
  eq(w.register("10.0.0.3", "201", "bob", "bob-pw").m, "OK")
  return w
end

---------------------------------------------------------------------------- sign-up
test("sign-up gives numbers in turn and the number then logs in", function()
  local w = exchange()
  local reply = w.signup("10.0.0.9", { name = "Carol" })
  eq(reply.m, "OK"); eq(reply.number, "1000"); eq(reply.account, "1000"); eq(reply.domain, "acme.craft")
  eq(reply.re, "SIGNUP")
  eq(w.signup("10.0.0.8").number, "1001")
  eq(w.register("10.0.0.9", "1000", "1000", "device-secret").m, "OK")
  eq(w.register("10.0.0.9", "1000", "1000", "guess").code, "denied")
  eq(w.server:stats().signups, 2)
  eq(w.server:directory()[1].name, "Carol")
end)

test("sign-up is closed unless the operator opens it", function()
  local w = exchange({ signup = { enabled = false } })
  eq(w.signup("10.0.0.9").code, "closed")
  eq(exchange({ signup = false }).signup("10.0.0.9").code, "closed")
end)

test("limits per address, attempts per minute, a full range and a taken account", function()
  local w = exchange({ signup = { enabled = true, first = 200, last = 203, perAddress = 2 } })
  local other = assert(auth.register("another-secret", 1000))
  local third = assert(auth.register("third-secret", 1000))
  -- 200 and 201 belong to the operator.
  eq(w.signup("10.0.0.9").number, "202")
  eq(w.signup("10.0.0.9", nil, other).number, "203")
  eq(w.signup("10.0.0.9", nil, third).code, "rate_limited")
  eq(w.signup("10.0.0.8", nil, third).code, "full")
  eq(w.signup("10.0.0.8", { account = "alice" }, third).code, "exists")
  eq(w.signup("10.0.0.7").code, "full")
  local flood = exchange()
  for i = 1, 4 do flood.signup("10.0.0.9", nil, assert(auth.register("password" .. i, 1000))) end
  eq(flood.signup("10.0.0.9").code, "rate_limited")
  eq(flood.server:stats().signups, 2)
end)

test("asking again with the same secret gives the same number", function()
  local w = exchange()
  local first, message = w.signup("10.0.0.9")
  -- A retransmission of the same request, and the same request anew.
  eq(w.first("10.0.0.9", message).number, first.number)
  eq(w.signup("10.0.0.9").number, first.number)
  eq(w.server:stats().signups, 1)
end)

test("unusable sign-ups are refused", function()
  local w = exchange()
  local bad = { { salt = "zz" }, { verifier = "12" }, { iterations = 0 }, { iterations = 1000000 },
    { iterations = "many" }, { account = "a b" }, { account = 5 } }
  for i, fields in ipairs(bad) do
    eq(w.signup("10.0.1." .. i, fields).code, "invalid")
  end
  eq(w.server:stats().signups, 0)
  -- A name which cannot be listed is left out rather than refused.
  eq(w.signup("10.0.2.1", { name = ("x"):rep(40) }).m, "OK")
  eq(#w.server:directory(), 0)
end)

test("sign-ups survive a restart, and removing one revokes it", function()
  local data = "/t/signup-state"
  local w = exchange(nil, data)
  local number = w.signup("10.0.0.9").number
  eq(w.register("10.0.0.9", number, number, "device-secret").m, "OK")
  w.server:tick()
  local again = exchange(nil, data)
  eq(again.register("10.0.0.9", number, number, "device-secret").m, "OK")
  eq(again.signup("10.0.0.8").number, tostring(tonumber(number) + 1))

  local settings = assert(pbx.normalise(config()))
  local function admin(...) return pbx.admin(settings, { ... }, nil, { data = data }) end
  truthy(table.concat(assert(admin("signups")), "\n"):find(number .. " 10.0.0.9", 1, true))
  eq(admin("add", number), nil)
  eq(admin("group", number, "200"), nil)
  truthy(admin("remove", number)[1]:find("Removed self-registered", 1, true))
  again.server:tick()
  eq(#again.server:contacts(number), 0)
  eq(again.register("10.0.0.9", number, number, "device-secret").code, "denied")
  -- The removed number is not handed straight to the next one who asks.
  truthy(again.signup("10.0.0.7").number ~= number)
end)

---------------------------------------------------------------------------- messages
test("a text is told of as accepted and delivered, never what it says", function()
  local w = registered()
  local out, message = w.text("10.0.0.2", "200@acme.craft", "201@acme.craft", "hi bob")
  eq(#w.told, 1) eq(w.told[1].kind, "text.accepted")
  eq(w.told[1].data.bytes, 6) eq(w.told[1].data.text, nil)
  w.ok(out[1])
  eq(#w.told, 2) eq(w.told[2].kind, "text.delivered")
  w.send("10.0.0.2", message)
  eq(#w.told, 2, "a repeat is not told again")
end)

test("a message is delivered and the sender is told", function()
  local w = registered()
  local out, message = w.text("10.0.0.2", "200@acme.craft", "201@acme.craft", "hi bob")
  eq(#out, 1)
  local got = out[1]
  eq(got.address, "10.0.0.3"); eq(got.message.m, "MESSAGE"); eq(got.message.text, "hi bob")
  eq(got.message.from, "200@acme.craft"); eq(got.message.id, message.id); eq(got.message.sentAt, 5)
  local reply = w.ok(got)[1]
  eq(reply.address, "10.0.0.2"); eq(reply.message.m, "OK"); eq(reply.message.state, "delivered")
  eq(reply.message.id, message.id)
  eq(w.server:stats().waiting, 0)
  -- A retransmission is answered again and not delivered twice.
  local repeated = w.send("10.0.0.2", message)
  eq(#repeated, 1); eq(repeated[1].message.state, "delivered")
end)

test("an unanswered delivery is retransmitted, then the sender hears it is stored", function()
  local w = registered()
  local _, message = w.text("10.0.0.2", "200", "201", "are you there")
  local out = w.tick(3.5)
  eq(#out, 3, "retransmissions")
  eq(out[1].message.m, "MESSAGE")
  -- A retransmission by the sender starts no second delivery.
  eq(#w.send("10.0.0.2", message), 0)
  out = w.tick(1)
  eq(out[#out].address, "10.0.0.2"); eq(out[#out].message.state, "stored")
  w.tick(20)
  eq(w.server:stats().waiting, 1)
  eq(#w.tick(5), 0, "gave up")
  eq(w.send("10.0.0.2", message)[1].message.state, "stored")
end)

test("a phone which takes no texts is not asked again and the message waits", function()
  local w = registered()
  local out = w.text("10.0.0.2", "200", "201", "for a computer")
  local replies = w.send("10.0.0.3", { v = 1, m = "ERROR", call = out[1].message.id, seq = 1,
    id = out[1].message.id, code = "unsupported" })
  eq(#replies, 1); eq(replies[1].address, "10.0.0.2"); eq(replies[1].message.state, "stored")
  eq(#w.tick(20), 0)
  eq(w.server:stats().waiting, 1)
end)

test("messages wait for an absent recipient and arrive in order on registration", function()
  local w = exchange(nil, "/t/store-order")
  w.register("10.0.0.2", "200", "alice", "alice-pw")
  for i = 1, 3 do
    eq(w.text("10.0.0.2", "200", "201", "number " .. i)[1].message.state, "stored")
  end
  -- A restart keeps them.
  local again = exchange(nil, "/t/store-order", nil, 1100)
  eq(again.server:stats().waiting, 3)
  local _, out = again.register("10.0.0.3", "201", "bob", "bob-pw")
  eq(out[1].message.m, "OK")
  eq(out[2].message.text, "number 1")
  local nextOne = again.ok(out[2])
  eq(nextOne[1].message.text, "number 2")
  eq(again.ok(nextOne[1])[1].message.text, "number 3")
  eq(#again.ok(again.sent[#again.sent]), 0)
  eq(again.server:stats().waiting, 0)
  eq(#fs.list("/t/store-order/messages"), 0)
end)

test("a message still being tried elsewhere reaches a phone which logs in meanwhile", function()
  local w = registered()
  local out = w.text("10.0.0.2", "200", "201", "catch up")
  eq(out[1].port, 5060)
  local _, packets = w.register("10.0.0.3", "201", "bob", "bob-pw", 50001, "messages")
  eq(packets[2].message.text, "catch up"); eq(packets[2].port, 50001)
  eq(w.ok(packets[2])[1].message.state, "delivered")
  eq(#w.tick(20), 0)
end)

test("a phone program registers for messages only and is never rung", function()
  local w = registered()
  eq(w.register("10.0.0.3", "201", "bob", "bob-pw", 50000, "messages").m, "OK")
  local reply = w.first("10.0.0.2", { v = 1, m = "INVITE", call = w.id(), seq = 1, from = "200", to = "201" })
  eq(table.concat(reply.targets, " "), "ip:10.0.0.3:5060")
  local out = w.text("10.0.0.2", "200", "201", "to the program")
  eq(#out, 1); eq(out[1].port, 50000)
end)

test("a sender must be registered at the address it sends from", function()
  local w = registered()
  for _, from in ipairs({ "200", "200@acme.craft", "201", "999" }) do
    eq(w.text("10.0.0.9", from, "201", "forged")[1].message.code, "denied", from)
  end
  eq(w.text("10.0.0.3", "200", "201", "bob as alice")[1].message.code, "denied")
  eq(w.text("10.0.0.9", "200@other.craft", "201", "no such name")[1].message.code, "denied")
  eq(w.server:stats().waiting, 0)
  -- An expired registration no longer counts.
  w.time = w.time + 601
  w.server:tick()
  eq(w.text("10.0.0.2", "200", "201", "late")[1].message.code, "denied")
end)

test("a forger cannot acknowledge someone else's message", function()
  local w = registered()
  local out = w.text("10.0.0.2", "200", "201", "secret")
  eq(#w.send("10.0.0.9", { v = 1, m = "OK", id = out[1].message.id }), 0)
  eq(w.server:stats().waiting, 1)
end)

test("bad messages are refused or ignored", function()
  local w = registered()
  eq(w.text("10.0.0.2", "200", "999", "x")[1].message.code, "not_found")
  eq(w.text("10.0.0.2", "200", "201", ("x"):rep(501))[1].message.code, "too_large")
  eq(w.text("10.0.0.2", "200", "201", "")[1].message.code, "invalid")
  -- Bytes which are not UTF-8 cannot be written by an encoder, so they are put on the wire by hand.
  local raw = '{"v":1,"m":"MESSAGE","id":"abcdef00-bad","from":"200","to":"201","text":"\255\254"}'
  eq(w.send("10.0.0.2", raw)[1].message.code, "invalid")
  eq(w.text("10.0.0.2", "200", "201", "x", "UPPER")[1].message.code, "invalid")
  eq(w.text("10.0.0.2", "200", "ip:10.0.0.3", "x")[1].message.code, "invalid")
  eq(w.text("10.0.0.2", "200", "201", 7)[1].message.code, "invalid")
  for _, text in ipairs({ "a\0b", "bell\7", "tab\there" }) do
    eq(w.text("10.0.0.2", "200", "201", text)[1].message.code, "invalid")
  end
  math.randomseed(5)
  local values = { 1, true, "", "200", "a@b@c", ("x"):rep(600), {}, "abcdef00-1" }
  for _ = 1, 300 do
    w.time = w.time + 1
    local message = { v = 1, m = math.random() < 0.5 and "MESSAGE" or "SIGNUP" }
    for _, field in ipairs({ "id", "from", "to", "text", "sentAt", "call", "seq", "salt", "verifier", "account" }) do
      if math.random() < 0.7 then message[field] = values[math.random(#values)] end
    end
    w.send("10.0.0.2", message)
  end
  -- 500 bytes of multibyte text are accepted whole.
  local text = ("\195\169"):rep(250)
  local out = w.text("10.0.0.2", "200", "201", text)
  eq(out[1].message.m, "MESSAGE")
end)

test("a flooding sender is limited and others are still served", function()
  local w = registered()
  local refused = 0
  for i = 1, 60 do
    w.time = w.time + 0.2
    local out = w.text("10.0.0.2", "200", "201", "spam " .. i)
    for _, packet in ipairs(out) do
      if packet.message.code == "rate_limited" then refused = refused + 1
      elseif packet.message.m == "MESSAGE" then w.ok(packet) end
    end
  end
  eq(refused, 40)
  local out = w.text("10.0.0.3", "201", "200", "still here")
  eq(out[1].message.text, "still here")
  -- A burst of datagrams is dropped without an answer.
  local answered = 0
  for _ = 1, 200 do answered = answered + #w.text("10.0.0.9", "200", "201", "x") end
  eq(answered, 30)
end)

test("storage limits: per number, per sender and in all", function()
  local numbers, accountsOf = {}, { alice = accounts.alice }
  for i = 1, 12 do numbers[tostring(300 + i)] = { account = "alice" } end
  for i = 1, 8 do numbers[tostring(400 + i)] = { account = "alice" } end
  local w = exchange({ accounts = accountsOf, numbers = numbers })
  local function fill(sender, to, count)
    local stored, why = 0, nil
    eq(w.register("10.0.4." .. sender % 100, tostring(sender), "alice", "alice-pw").m, "OK")
    for i = 1, count do
      w.time = w.time + 4
      local reply = w.text("10.0.4." .. sender % 100, tostring(sender), tostring(to(i)), "m" .. i)[1].message
      if reply.state == "stored" then stored = stored + 1 else why = reply.code end
    end
    return stored, why
  end
  -- 50 per number, from two senders.
  eq(fill(401, function() return 301 end, 30), 30)
  local stored, why = fill(402, function() return 301 end, 30)
  eq(stored, 20); eq(why, "full")
  -- 100 per sender.
  stored, why = fill(403, function(i) return 302 + i % 3 end, 110)
  eq(stored, 100); eq(why, "full")
  -- 400 in all: 150 so far.
  for i = 4, 5 do eq(fill(400 + i, function(n) return 305 + (i - 4) * 2 + n % 2 end, 100), 100) end
  eq(fill(406, function(i) return 309 + i % 2 end, 50), 50)
  stored, why = fill(407, function() return 312 end, 10)
  eq(stored, 0); eq(why, "full")
  eq(w.server:stats().waiting, 400)
end)

test("stored messages are dropped after seven days", function()
  local data = "/t/store-expiry"
  local w = exchange(nil, data)
  w.register("10.0.0.2", "200", "alice", "alice-pw")
  w.text("10.0.0.2", "200", "201", "old news")
  w.time = w.time + 7 * 86400 - 1
  w.server:tick()
  eq(w.server:stats().waiting, 1)
  w.time = w.time + 2
  w.server:tick()
  eq(w.server:stats().waiting, 0)
  eq(#fs.list(data .. "/messages"), 0)
end)

test("the owner lists and removes waiting messages without seeing them", function()
  local data = "/t/store-admin"
  local w = exchange(nil, data)
  w.register("10.0.0.2", "200", "alice", "alice-pw")
  w.text("10.0.0.2", "200", "201", "very private words")
  w.text("10.0.0.2", "200", "201", "more of them")
  local settings = assert(pbx.normalise(config()))
  local function admin(...) return pbx.admin(settings, { ... }, nil, { data = data }) end
  local lines = assert(admin("messages"))
  eq(#lines, 2)
  truthy(lines[1]:find("200@acme.craft > 201 (18 B)", 1, true), lines[1])
  truthy(not table.concat(lines):find("private", 1, true))
  eq(admin("messages", "delete", "zzzz"), nil)
  assert(admin("messages", "delete", lines[1]:match("^%x+")))
  w.server:tick()
  eq(w.server:stats().waiting, 1)
  eq(admin("messages", "clear", "201")[1], "Removed 1 messages")
  w.server:tick()
  eq(w.server:stats().waiting, 0)
  eq(admin("messages")[1], "No messages are waiting.")
  -- Removing a number takes its messages with it.
  w.text("10.0.0.2", "200", "201", "again")
  assert(admin("remove", "201"))
  w.server:apply(settings)
  eq(w.server:stats().waiting, 0)
  eq(#fs.list(data .. "/messages"), 0)
end)

test("the signup command changes what is offered", function()
  local settings = assert(pbx.normalise({}))
  local function admin(...) return pbx.admin(settings, { "signup", ... }) end
  eq(admin()[1], "Sign-up closed")
  eq(admin("on")[1], "Sign-up open")
  eq(admin("range", "5000", "5009")[2], "Numbers 5000 to 5009")
  eq(admin("limit", "3")[3], "3 per computer")
  eq(admin("range", "9", "1"), nil); eq(admin("limit", "0"), nil); eq(admin("sideways"), nil)
  eq(pbx.normalise({ signup = { first = 5, last = 1 } }), nil)
end)

test("emoji survive the CraftOS JSON reader", function()
  local w = registered()
  local smile = "\240\159\153\130"
  local out = w.text("10.0.0.2", "200", "201", "hi " .. smile)
  eq(require("trunkline.phone").joinSurrogates(out[1].message.text), "hi " .. smile)
  -- 125 of them are 500 bytes, 126 too many; half of a pair is not text.
  eq(w.text("10.0.0.2", "200", "201", smile:rep(125))[1].message.m, "MESSAGE")
  eq(w.text("10.0.0.2", "200", "201", smile:rep(126))[1].message.code, "too_large")
  local half = '{"v":1,"m":"MESSAGE","id":"abcdef00-half","from":"200","to":"201","text":"\\ud83d"}'
  eq(w.send("10.0.0.2", half)[1].message.code, "invalid")
end)

---------------------------------------------------------------------------- other exchanges
local OTHER = { ["other.craft"] = { { address = "10.9.0.1", port = 5060 } } }

test("a message to another domain goes to its exchange and reports what it says", function()
  local w = registered(nil, nil, OTHER)
  local out, message = w.text("10.0.0.2", "200@acme.craft", "500@other.craft", "far away")
  eq(w.asked[1], "other.craft")
  eq(out[1].address, "10.9.0.1"); eq(out[1].message.from, "200@acme.craft"); eq(out[1].message.to, "500@other.craft")
  local reply = w.first("10.9.0.1", { v = 1, m = "OK", id = message.id, state = "stored" })
  eq(reply.state, "stored"); eq(w.sent[#w.sent].address, "10.0.0.2")
  -- A refusal there is passed back, and an exchange which is silent or unknown is reported.
  local second = w.text("10.0.0.2", "200", "999@other.craft", "nobody")
  eq(w.first("10.9.0.1", { v = 1, m = "ERROR", id = second[1].message.id, code = "not_found" }).code, "not_found")
  w.text("10.0.0.2", "200", "501@other.craft", "silence")
  local late = w.tick(11)
  eq(late[#late].message.code, "unreachable")
  eq(w.text("10.0.0.2", "200", "1@nowhere.craft", "lost")[1].message.code, "unreachable")
  eq(w.server:stats().waiting, 0)
end)

test("a trunk prefix carries messages too", function()
  local w = registered({ trunks = { ["9"] = { domain = "other.craft", strip = true } } }, nil, OTHER)
  local out = w.text("10.0.0.2", "200", "9500", "by prefix")
  eq(out[1].message.to, "500@other.craft")
end)

test("another domain is believed only from its own exchange, and is never relayed onwards", function()
  local w = registered(nil, nil, OTHER)
  eq(w.text("10.0.0.9", "500@other.craft", "201", "forged")[1].message.code, "denied")
  eq(w.text("10.0.0.2", "500@other.craft", "201", "forged by a neighbour")[1].message.code, "denied")
  local out = w.text("10.9.0.1", "500@other.craft", "201", "genuine")
  eq(out[1].address, "10.0.0.3"); eq(out[1].message.from, "500@other.craft")
  eq(w.text("10.9.0.1", "500@other.craft", "1@third.craft", "relay")[1].message.code, "denied")
  -- While the name is still being looked up, a retransmission waits with the first.
  w.hold = true
  local _, message = w.text("10.9.0.1", "500@other.craft", "201", "slow lookup")
  local asked = #w.asked
  eq(#w.send("10.9.0.1", message), 0)
  eq(#w.asked, asked)
  w.hold = false
  local before = #w.sent
  w.held()
  eq(w.sent[before + 1].message.text, "slow lookup")
end)

---------------------------------------------------------------------------- abuse and recovery
local function secretOf(i) return assert(auth.register("secret number " .. i, 1)) end

local function adminOf(data, extra)
  local settings = assert(pbx.normalise(config(extra)))
  return function(...) return pbx.admin(settings, { ... }, nil, { data = data }) end, settings
end

test("a call field which is not text cannot stop housekeeping", function()
  local w = registered()
  local raw = '{"v":1,"m":"MESSAGE","call":"\255","seq":1,"id":"abcdef00-0bad","from":"200","to":"201","text":"x"}'
  eq(w.send("10.0.0.2", raw)[1].message.m, "MESSAGE")
  local out = w.tick(5)
  eq(out[#out].message.state, "stored")
end)

test("one id sent to two numbers elsewhere leaves no delivery job behind", function()
  local w = registered(nil, nil, OTHER)
  w.text("10.0.0.2", "200", "1@other.craft", "first", "abcdef00-5a1e")
  local out = w.text("10.0.0.2", "200", "2@other.craft", "second", "abcdef00-5a1e")
  eq(out[1].message.code, "rate_limited")
  w.tick(20)
  eq(w.server.jobCount, 0)
end)

test("claims from slow domains do not use up the lookups others need", function()
  local w = registered(nil, nil, OTHER)
  w.hold = true
  for i = 1, 12 do
    w.time = w.time + 1
    w.text("10.0.0.9", "1@slow" .. i .. ".craft", "201", "noise")
    w.text("10.0.0.8", "1@slow.craft", "201", "noise " .. i)
  end
  w.hold = false
  local out = w.text("10.9.0.1", "500@other.craft", "201", "genuine")
  eq(out[1].message.text, "genuine")
  out = w.text("10.0.0.2", "200", "500@other.craft", "outwards")
  eq(out[1].address, "10.9.0.1")
  for _, held in ipairs(w.queue) do held() end
  eq(w.server.lookups, 0)
  eq(w.server.checks, 0)
end)

test("messages claiming one domain share one lookup", function()
  local w = registered(nil, nil, OTHER)
  w.hold = true
  w.text("10.9.0.1", "500@other.craft", "201", "one")
  w.text("10.9.0.1", "501@other.craft", "201", "two")
  eq(#w.asked, 1)
  local before = #w.sent
  w.held()
  eq(w.sent[before + 1].message.text, "one")
  eq(w.server.checks, 0)
  eq(w.server:stats().waiting, 2)
end)

test("a self-registered account can be seen and removed by its name", function()
  local data = "/t/squat"
  local w = exchange(nil, data)
  eq(w.signup("10.0.0.9", { account = "200" }).code, "exists")
  eq(w.signup("10.0.0.9", { account = "100" }).number, "1000")
  local admin = adminOf(data)
  truthy(table.concat(assert(admin("signups")), "\n"):find("account 100", 1, true))
  eq(admin("add", "100"), nil)
  truthy(admin("remove", "100"))
  eq(admin("signups")[1], "Nobody has signed up.")
end)

local function fill(w, used)
  for i = 1, pbx.limits.signups do
    local address = "10.1." .. math.floor(i / 250) .. "." .. (i % 250)
    local reply = w.signup(address, nil, secretOf(i))
    eq(reply.m, "OK")
    if used then eq(w.register(address, reply.number, reply.number, "secret number " .. i).m, "OK") end
  end
end

test("numbers nobody ever logged in to do not stay taken", function()
  local w = exchange(nil, "/t/unused")
  fill(w)
  eq(w.signup("10.2.0.1").code, "full")
  w.time = w.time + 601
  eq(w.signup("10.2.0.2").m, "OK")
  eq(w.server:stats().signups, pbx.limits.signups)
  w.time = w.time + 86401
  w.server:tick()
  eq(w.server:stats().signups, 0)
end)

test("numbers idle for long expire, and the operator can clear them at once", function()
  local data = "/t/idle"
  local w = exchange(nil, data)
  local number = w.signup("10.0.0.9").number
  eq(w.register("10.0.0.9", number, number, "device-secret").m, "OK")
  w.time = w.time + 30 * 86400
  w.server:tick()
  eq(w.server:stats().signups, 1)
  w.time = w.time + 61 * 86400
  w.server:tick()
  eq(w.server:stats().signups, 0)
  w.signup("10.0.0.8", nil, secretOf(1))
  local used = w.signup("10.0.0.7", nil, secretOf(2)).number
  eq(w.register("10.0.0.7", used, used, "secret number 2").m, "OK")
  local admin = adminOf(data)
  eq(admin("signups", "clear", "unused")[1], "Removed 1 self-registered numbers")
  eq(admin("signups", "clear", "all")[1], "Removed 1 self-registered numbers")
  eq(admin("signups", "clear"), nil)
end)

test("an address which is reused or a phone which was reset can sign up again", function()
  local w = exchange(nil, "/t/reuse")
  for i = 1, 2 do
    local number = w.signup("10.0.1.20", nil, secretOf(i)).number
    eq(w.register("10.0.1.20", number, number, "secret number " .. i).m, "OK")
  end
  eq(w.signup("10.0.1.20", nil, secretOf(3)).code, "rate_limited")
  w.time = w.time + 86401
  eq(w.signup("10.0.1.20", nil, secretOf(4)).m, "OK")
  -- Answers which never arrived: the numbers nobody used are given up.
  eq(w.signup("10.0.1.30", nil, secretOf(5)).m, "OK")
  eq(w.signup("10.0.1.30", nil, secretOf(6)).m, "OK")
  local total = w.server:stats().signups
  w.time = w.time + 61
  eq(w.signup("10.0.1.30", nil, secretOf(7)).m, "OK")
  eq(w.server:stats().signups, total)
end)

test("one other exchange cannot fill the message store", function()
  local numbers = { ["200"] = { account = "alice" }, ["201"] = { account = "bob" } }
  for i = 1, 8 do numbers[tostring(300 + i)] = { account = "alice" } end
  local w = registered({ numbers = numbers }, nil,
    { ["evil.craft"] = { { address = "10.9.9.9", port = 5060 } } })
  for sender = 1, 4 do
    for i = 1, 100 do
      w.time = w.time + 1
      w.text("10.9.9.9", sender .. "@evil.craft", tostring(301 + i % 8), "spam")
    end
  end
  truthy(w.server:stats().waiting <= 100, w.server:stats().waiting)
  w.server.registrations["201"] = nil
  eq(w.text("10.0.0.2", "200", "201", "ordinary")[1].message.state, "stored")
end)

test("the owner can name and forward a self-registered number", function()
  local data = "/t/name-signup"
  local w = exchange(nil, data)
  eq(w.signup("10.0.0.9").number, "1000")
  local admin, settings = adminOf(data)
  truthy(admin("name", "1000", "Bob"))
  truthy(admin("forward", "1000", "200"))
  w.server:apply(settings)
  w.server:tick()
  eq(w.server:directory()[1].name, "Bob")
  eq(w.server.config.forwards["1000"].to, "200")
end)

test("a trunk at the start of the sign-up range does not make it full", function()
  local w = exchange({ signup = { enabled = true, first = 10000, last = 99999, perAddress = 2 },
    trunks = { ["1"] = { domain = "other.craft", strip = true } } })
  eq(w.signup("10.0.0.9").number, "20000")
  local covered = exchange({ signup = { enabled = true, first = 100, last = 199, perAddress = 2 },
    trunks = { ["1"] = { domain = "other.craft", strip = true } } })
  eq(covered.signup("10.0.0.9").code, "full")
end)

---------------------------------------------------------------------------- the phone program in two tabs
local function tab(args, stubs)
  local real = require("trunkline.phone")
  local ui = require("trunkline.ui")
  local modules = {
    ["trunkline.ui"] = setmetatable({ requireNetwork = function() return true end }, { __index = ui }),
    ["trunkline.phone"] = setmetatable(stubs, { __index = real }),
    ["trunkline.net"] = require("trunkline.net"),
  }
  local env = setmetatable({ require = function(name) return modules[name] end, parallel = parallel,
    shell = shell }, { __index = _G })
  local program = assert(loadfile("/rom/programs/phone.lua", nil, env))
  program(table.unpack(args))
end

local function otherTab(path, entry)
  local real = require("trunkline.phone")
  local data = assert(real.load(path))
  real.addText(data, entry)
  assert(real.save(data, path))
end

local function textsIn(path)
  local out = {}
  for _, entry in ipairs(assert(require("trunkline.phone").load(path)).texts) do out[#out + 1] = entry.text end
  table.sort(out)
  return table.concat(out, ",")
end

local function phoneFile(path)
  assert(require("trunkline.phone").save({ contacts = {}, history = {}, texts = {},
    settings = { number = "200", domain = "acme.craft", password = "pw" } }, path))
end

local idle = { configure = function() return true end, state = function() return { state = "idle" } end }

test("a text received while another tab sends is kept", function()
  local path = "/t/tabs-send.cfg"
  phoneFile(path)
  tab({ "send", "201", "hi", "--config", path }, { configure = idle.configure, state = idle.state,
    sendText = function()
      otherTab(path, { id = "abcdef00-in", peer = "201", text = "incoming", time = 1, direction = "in" })
      return "delivered"
    end })
  eq(textsIn(path), "hi,incoming")
end)

test("the open phone screen does not overwrite what another tab sent", function()
  local path = "/t/tabs-screen.cfg"
  phoneFile(path)
  tab({ "--config", path }, { configure = idle.configure, state = idle.state,
    receiveTexts = function(_, _, onText)
      otherTab(path, { id = "abcdef00-out", peer = "201", text = "hi", time = 1, direction = "out" })
      onText({ id = "abcdef00-in", peer = "201", text = "incoming", time = 2, direction = "in", unread = true })
      os.queueEvent("char", "q")
      os.sleep(5)
    end })
  eq(textsIn(path), "hi,incoming")
end)

test("the phone program names its old address after a change of network", function()
  local net = require("trunkline.net")
  local json = require("trunkline.json")
  local udp, localAddress = net.udp, net.localAddress
  local here, sent, replies = "10.0.0.3", {}, {}
  net.localAddress = function() return here end
  net.udp = function()
    return {
      send = function(_, _, _, text)
        local message = json.decode(text)
        sent[#sent + 1] = message
        replies[#replies + 1] = json.encode({ v = 1, m = "OK", call = message.call, seq = message.seq, expires = 0 })
        return true
      end,
      receive = function()
        local data = table.remove(replies, 1)
        if data then return "10.0.0.1", 5060, data end
        os.sleep(1)
        return nil, "timeout"
      end,
      close = function() end,
    }
  end
  local ok, problem = pcall(require("trunkline.phone").receiveTexts,
    { number = "200", exchange = "10.0.0.1" }, "pw", function() return true end,
    function() return #sent >= 3 end,
    function() if #sent == 1 then here = "10.0.1.7" end end)
  net.udp, net.localAddress = udp, localAddress
  assert(ok, problem)
  eq(sent[1].was, nil)
  eq(sent[2].was, "10.0.0.3")
  eq(sent[3].was, nil)
end)

---------------------------------------------------------------------------- suspension and counts
local function invite(w, address, from, to)
  return w.first(address, { v = 1, m = "INVITE", call = w.id(), seq = 1, from = from, to = to })
end

test("a suspended number makes and takes no calls or texts until resumed", function()
  local data = "/t/suspended"
  local w = registered({ suspended = { ["200"] = true },
    groups = { ["600"] = { members = { "200", "201" }, mode = "order" } } }, data)
  eq(invite(w, "10.0.0.2", "200@acme.craft", "201").code, "denied")
  eq(invite(w, "10.0.0.3", "201@acme.craft", "200").code, "unavailable")
  eq(table.concat(invite(w, "10.0.0.9", "x", "600").targets, " "), "ip:10.0.0.3:5060")
  eq(w.text("10.0.0.2", "200@acme.craft", "201@acme.craft", "hi")[1].message.code, "denied")
  eq(w.text("10.0.0.3", "201@acme.craft", "200@acme.craft", "hi")[1].message.code, "unavailable")
  local resumed = config()
  assert(w.server:apply(resumed))
  eq(invite(w, "10.0.0.2", "200@acme.craft", "201").m, "REDIRECT")
end)

test("calls and texts are counted for each number and kept", function()
  local data = "/t/counted"
  local w = registered(nil, data)
  eq(invite(w, "10.0.0.2", "200@acme.craft", "201").m, "REDIRECT")
  eq(invite(w, "10.0.0.2", "200@acme.craft", "201").m, "REDIRECT")
  invite(w, "10.0.0.2", "200@acme.craft", "999") -- refused, not counted
  local id = w.id()
  w.text("10.0.0.3", "201@acme.craft", "200@acme.craft", "one", id)
  w.text("10.0.0.3", "201@acme.craft", "200@acme.craft", "one", id) -- the same text again
  w.tick(1)
  local counts = pbx.loadCounts(data)
  eq(counts["200"].calls, 2); eq(counts["200"].texts, 0)
  eq(counts["201"].texts, 1); eq(counts["201"].calls, 0)
  eq(exchange(nil, data).server.counts["200"].calls, 2)
end)

test("pbxd suspend, resume and counts", function()
  local data = "/t/admin-suspend"
  local c = assert(pbx.normalise(config()))
  local function run(...) return pbx.admin(c, { ... }, nil, { data = data }) end
  truthy(run("suspend", "200")[1]:find("suspended", 1, true))
  eq(c.suspended["200"], true)
  truthy(table.concat(run("list"), "\n"):find("200 (alice)  (suspended)", 1, true))
  run("resume", "200")
  eq(c.suspended["200"], nil)
  eq(run("suspend", "999"), nil)
  eq(run("counts")[1], "Nothing counted yet.")
  run("suspend", "200")
  run("remove", "200")
  eq(c.suspended["200"], nil, "removing a number forgets its suspension")
end)

---------------------------------------------------------------------------- activation codes and SIM passes
local simRecord = assert(auth.register("sim-secret-one", 1000))
local newRecord = assert(auth.register("sim-secret-two", 1000))

local function codeFor(data, settings, command, number)
  local lines = assert(pbx.admin(settings, { command, number }, nil, { data = data }))
  local code = lines[2]
  truthy(code:match("^%w%w%w%w%-%w%w%w%w%-%w%w%w%w$"), "a code: " .. tostring(code))
  return "#" .. code:gsub("%-", "")
end

test("an activation code puts a number on a SIM once, even with sign-up closed", function()
  local data = "/t/sim-activate"
  local closed = { signup = { enabled = false } }
  local w = exchange(closed, data)
  local settings = assert(pbx.normalise(config(closed)))
  local code = codeFor(data, settings, "code", "1500")
  eq(w.signup("10.0.0.9", { account = "#AAAAAAAAAAAA" }, simRecord).code, "not_found")
  local reply = w.signup("10.0.0.9", { account = code }, simRecord)
  eq(reply.m, "OK"); eq(reply.number, "1500"); eq(reply.account, "sim.1500"); eq(reply.domain, "acme.craft")
  -- The answer was lost: asking again with the same secret gives the same number.
  eq(w.signup("10.0.0.9", { account = code }, simRecord).number, "1500")
  -- Somebody else cannot use the code again.
  eq(w.signup("10.0.0.8", { account = code }, newRecord).code, "not_found")
  eq(w.register("10.0.0.9", "1500", "sim.1500", "sim-secret-one").m, "OK")
end)

test("replacing a SIM ends the old one at once and survives a restart", function()
  local data = "/t/sim-replace"
  local w = exchange(nil, data)
  local settings = assert(pbx.normalise(config()))
  -- The number of an operator account moves onto a SIM.
  local code = codeFor(data, settings, "code", "200")
  eq(w.signup("10.0.0.9", { account = code }, simRecord).number, "200")
  eq(w.register("10.0.0.9", "200", "sim.200", "sim-secret-one").m, "OK")
  eq(w.register("10.0.0.2", "200", "alice", "alice-pw").code, "denied")
  local again = codeFor(data, settings, "replace", "200")
  w.server:tick()
  eq(#w.server:contacts("200"), 0)
  eq(w.register("10.0.0.9", "200", "sim.200", "sim-secret-one").code, "denied")
  eq(w.signup("10.0.0.7", { account = again }, newRecord).number, "200")
  local restarted = exchange(nil, data)
  eq(restarted.register("10.0.0.7", "200", "sim.200", "sim-secret-two").m, "OK")
  eq(restarted.register("10.0.0.9", "200", "sim.200", "sim-secret-one").code, "denied")
end)

test("a number given out again is another subscriber, a replaced SIM the same one", function()
  local data = "/t/sim-holder"
  local w = exchange(nil, data)
  local settings = assert(pbx.normalise(config()))
  local function give(command, address, record)
    local code = codeFor(data, settings, command, "1500")
    eq(w.signup(address, { account = code }, record).m, "OK")
    return w.server:_holder("1500")
  end
  local first = give("code", "10.0.0.9", simRecord)
  eq(give("replace", "10.0.0.7", newRecord), first)
  assert(pbx.admin(settings, { "remove", "1500" }, nil, { data = data }))
  truthy(give("code", "10.0.0.8", simRecord) ~= first)
end)

test("codes expire, are guarded against guessing, and keep their number from sign-up", function()
  local data = "/t/sim-guard"
  local w = exchange({ signup = { enabled = true, first = 1500, last = 1501, perAddress = 2 } }, data)
  local settings = assert(pbx.normalise(config()))
  local code = codeFor(data, settings, "code", "1500")
  w.server:tick()
  eq(w.signup("10.0.0.8").number, "1501", "1500 is promised")
  w.time = os.epoch("utc") / 1000 + 8 * 86400
  eq(w.signup("10.0.0.9", { account = code }, simRecord).code, "expired")
  local guesser = exchange(nil, data)
  for _ = 1, 4 do guesser.signup("10.0.0.6", { account = "#BBBBBBBBBBBB" }, simRecord) end
  eq(guesser.signup("10.0.0.6", { account = "#BBBBBBBBBBBB" }, simRecord).code, "rate_limited")
  eq(pbx.admin(settings, { "replace", "999" }, nil, { data = data }), nil)
end)

test("a registration which names a SIM is answered with the carrier's pass", function()
  local w = exchange()
  local asked = {}
  w.server.sign = function(purpose, payload, seconds)
    asked[#asked + 1] = { purpose = purpose, sim = payload.sim, number = payload.number, seconds = seconds }
    return "token" .. #asked
  end
  local function register(sim)
    local call = w.id()
    local first = { v = 1, m = "REGISTER", call = call, seq = 1, from = "200@acme.craft", account = "alice", sim = sim }
    local challenge = w.first("10.0.0.2", first)
    first.seq, first.nonce = 2, challenge.nonce
    first.proof = auth.respond("alice-pw", challenge.salt, challenge.iterations, "phone", challenge.server, "alice",
      challenge.nonce)
    return w.first("10.0.0.2", first)
  end
  eq(register(nil).pass, nil)
  eq(register("0a1b-2c3d").pass, "token1")
  eq(asked[1].purpose, "sim"); eq(asked[1].number, "200"); eq(asked[1].seconds, 72 * 3600)
  eq(register("0a1b-2c3d").pass, "token1", "signed again only after an hour")
  w.time = w.time + 3600
  eq(register("0a1b-2c3d").pass, "token2")
  eq(register("not a sim").pass, nil)
  w.server.config.suspended["200"] = true
  eq(register("0a1b-2c3d").pass, nil)
end)

test("a signups file from before activation codes still loads", function()
  local data = "/t/sim-old"
  local store = require("trunkline.store")
  assert(store.writeTable(fs.combine(data, "signups"), { numbers = {}, next = 1003 }))
  local loaded = assert(pbx.loadSignups(data))
  eq(next(loaded.sims), nil); eq(next(loaded.codes), nil); eq(loaded.next, 1003)
end)
