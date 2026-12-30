-- The exchange core and the phone client helpers, driven directly with a fake clock.
local pbx = require("pbx.server")
local phone = require("trunkline.phone")
local auth = require("trunkline.auth")
local json = require("trunkline.json")

local crypto = trunkline.crypto

local function record(password)
  return assert(auth.register(password, 1000))
end

local accounts = { alice = record("alice-pw"), bob = record("bob-pw"), mallory = record("mallory-pw") }

local function config(extra)
  local out = {
    domain = "acme.craft",
    expires = 60,
    accounts = { alice = accounts.alice, bob = accounts.bob, mallory = accounts.mallory },
    numbers = { ["200"] = { account = "alice", name = "Alice" }, ["201"] = { account = "bob" },
      ["666"] = { account = "mallory" } },
  }
  for k, v in pairs(extra or {}) do out[k] = v end
  return out
end

-- A server with a fake clock and an outbox.
local function exchange(extra, data)
  local world = { time = 1000, sent = {}, calls = 0 }
  world.server = assert(pbx.new(config(extra), {
    data = data,
    clock = function() return world.time end,
    send = function(address, port, text)
      world.sent[#world.sent + 1] = { address = address, port = port, message = json.decode(text) }
    end,
  }))
  function world.send(address, message, port)
    local before = #world.sent
    world.server:datagram(address, port or 5060, type(message) == "string" and message or json.encode(message))
    return #world.sent > before and world.sent[#world.sent].message or nil
  end
  function world.id()
    world.calls = world.calls + 1
    return ("abcdef00-%04d"):format(world.calls)
  end
  --- A whole registration; returns the final reply and the two requests made.
  function world.register(address, number, account, password, port)
    local call = world.id()
    local first = { v = 1, m = "REGISTER", call = call, seq = 1, from = number .. "@acme.craft", to = "acme.craft",
      account = account }
    local challenge = world.send(address, first, port)
    if not challenge or challenge.m ~= "CHALLENGE" then return challenge end
    local second = { v = 1, m = "REGISTER", call = call, seq = 2, from = first.from, to = first.to,
      account = account, nonce = challenge.nonce,
      proof = auth.respond(password, challenge.salt, challenge.iterations, "phone", challenge.server, account,
        challenge.nonce) }
    return world.send(address, second, port), first, second, challenge
  end
  function world.invite(address, from, to)
    return world.send(address, { v = 1, m = "INVITE", call = world.id(), seq = 1, from = from, to = to })
  end
  return world
end

test("a phone which changed network leaves no registration behind", function()
  local world = exchange()
  world.register("10.0.0.3", "201", "bob", "bob-pw")
  local call = world.id()
  local first = { v = 1, m = "REGISTER", call = call, seq = 1, from = "201@acme.craft", to = "acme.craft",
    account = "bob" }
  local challenge = world.send("10.0.1.3", first)
  world.send("10.0.1.3", { v = 1, m = "REGISTER", call = call, seq = 2, from = first.from, to = first.to,
    account = "bob", nonce = challenge.nonce, was = "10.0.0.3",
    proof = auth.respond("bob-pw", challenge.salt, challenge.iterations, "phone", challenge.server, "bob",
      challenge.nonce) })
  local contacts = world.server:contacts("201")
  eq(#contacts, 1) eq(contacts[1].address, "10.0.1.3")
end)

test("a redirect introduces the caller to the phones it will ring", function()
  local told = {}
  local world = exchange()
  world.server.introduce = function(address, port, text)
    told[#told + 1] = { address = address, port = port, message = json.decode(text) }
  end
  world.register("10.0.0.3", "201", "bob", "bob-pw")
  eq(world.invite("10.0.0.9", "200@other.craft", "201").m, "REDIRECT")
  eq(#told, 1)
  eq(told[1].address, "10.0.0.3") eq(told[1].port, 5060)
  eq(told[1].message.m, "INTRODUCE") eq(told[1].message.caller, "ip:10.0.0.9:5060")
end)

local function targets(reply)
  eq(reply.m, "REDIRECT", "reply " .. textutils.serialise(reply))
  return table.concat(reply.targets, " ")
end

test("challenge login registers a number and calls are redirected to it", function()
  local w = exchange()
  local reply = w.register("10.0.0.3", "201", "bob", "bob-pw")
  eq(reply.m, "OK"); eq(reply.expires, 60); eq(reply.re, "REGISTER")
  reply = w.invite("10.0.0.2", "ip:10.0.0.2", "201")
  eq(targets(reply), "ip:10.0.0.3:5060"); eq(reply.ringSeconds, 20); eq(reply.re, "INVITE")
  eq(targets(w.invite("10.0.0.2", "ip:10.0.0.2", "201@acme.craft")), "ip:10.0.0.3:5060")
end)

test("wrong password, wrong account and a number of someone else are refused alike", function()
  local w = exchange()
  eq(w.register("10.0.0.9", "201", "bob", "nope").code, "denied")
  eq(w.register("10.0.0.9", "201", "mallory", "mallory-pw").code, "denied")
  eq(w.register("10.0.0.9", "201", "nobody", "x-password").code, "denied")
  eq(w.server:stats().registered, 0)
  eq(w.server:stats().failedLogins, 3)
end)

test("unknown accounts get a stable salt, so names cannot be probed", function()
  local w = exchange()
  local function salt(account)
    return w.send("10.0.0.9", { v = 1, m = "REGISTER", call = w.id(), seq = 1, from = "201", account = account }).salt
  end
  eq(salt("ghost"), salt("ghost"))
  truthy(salt("ghost") ~= salt("phantom"))
  eq(#salt("ghost"), #salt("bob"))
end)

test("a proof works once, only from the address and call it was issued to", function()
  local w = exchange()
  local reply, _, second = w.register("10.0.0.3", "201", "bob", "bob-pw")
  eq(reply.m, "OK")
  -- Replayed from elsewhere: there is no challenge for it.
  eq(w.send("10.0.0.9", second).code, "expired")
  eq(w.server:contacts("201")[1].address, "10.0.0.3")
  -- Retransmitted by the owner: the same answer again, without a new login.
  eq(w.send("10.0.0.3", second).m, "OK")
  w.time = w.time + 40
  eq(w.send("10.0.0.3", second).code, "expired")
end)

test("a repeated first REGISTER gets the same challenge", function()
  local w = exchange()
  local first = { v = 1, m = "REGISTER", call = w.id(), seq = 1, from = "201", account = "bob" }
  eq(w.send("10.0.0.3", first).nonce, w.send("10.0.0.3", first).nonce)
end)

test("repeated wrong passwords lock the address, not the account", function()
  local w = exchange()
  for _ = 1, 5 do eq(w.register("10.0.0.9", "201", "bob", "guess").code, "denied") end
  eq(w.register("10.0.0.9", "201", "bob", "bob-pw").code, "rate_limited")
  eq(w.register("10.0.0.3", "201", "bob", "bob-pw").m, "OK")
  w.time = w.time + 61
  eq(w.register("10.0.0.9", "666", "mallory", "mallory-pw").m, "OK")
end)

test("registrations expire", function()
  local w = exchange()
  w.register("10.0.0.3", "201", "bob", "bob-pw")
  w.time = w.time + 59
  w.server:tick()
  eq(targets(w.invite("10.0.0.2", "ip:10.0.0.2", "201")), "ip:10.0.0.3:5060")
  w.time = w.time + 2
  w.server:tick()
  eq(w.invite("10.0.0.2", "ip:10.0.0.2", "201").code, "unavailable")
  eq(w.invite("10.0.0.2", "ip:10.0.0.2", "999").code, "not_found")
  eq(w.server:stats().registered, 0)
end)

test("a caller may only claim one of our numbers from where it is registered", function()
  local w = exchange()
  w.register("10.0.0.3", "201", "bob", "bob-pw")
  w.register("10.0.0.4", "200", "alice", "alice-pw")
  eq(w.invite("10.0.0.9", "200@acme.craft", "201").code, "denied")
  eq(w.invite("10.0.0.9", "200", "201").code, "denied")
  eq(w.invite("10.0.0.9", "200@acme.craft ", "201").code, "denied")
  eq(targets(w.invite("10.0.0.4", "200@acme.craft", "201")), "ip:10.0.0.3:5060")
  eq(targets(w.invite("10.0.0.9", "200@other.craft", "201")), "ip:10.0.0.3:5060")
end)

test("several devices share a number, newest first, and a device has one number", function()
  local w = exchange()
  for i = 1, 6 do w.register("10.0.1." .. i, "201", "bob", "bob-pw") end
  local contacts = w.server:contacts("201")
  eq(#contacts, 4); eq(contacts[1].address, "10.0.1.6")
  w.register("10.0.1.6", "666", "mallory", "mallory-pw")
  eq(#w.server:contacts("201"), 3)
  -- A phone never rings itself.
  eq(w.invite("10.0.1.6", "666@acme.craft", "666").code, "unavailable")
end)

test("hunt groups list members in order or in turn", function()
  local w = exchange({ groups = { ["600"] = { members = { "200", "201", "500@other.craft" }, mode = "order",
    ring = 7 } } })
  w.register("10.0.0.3", "201", "bob", "bob-pw")
  w.register("10.0.0.4", "200", "alice", "alice-pw")
  local reply = w.invite("10.0.0.2", "ip:10.0.0.2", "600")
  eq(targets(reply), "ip:10.0.0.4:5060 ip:10.0.0.3:5060 500@other.craft"); eq(reply.ringSeconds, 7)
  assert(pbx.admin(w.server.config, { "mode", "600", "rotate" }))
  eq(targets(w.invite("10.0.0.2", "x", "600")), "ip:10.0.0.4:5060 ip:10.0.0.3:5060 500@other.craft")
  eq(targets(w.invite("10.0.0.2", "x", "600")), "ip:10.0.0.3:5060 500@other.craft ip:10.0.0.4:5060")
end)

test("forwarding always or as a fallback, and circles are reported", function()
  local w = exchange({ forwards = { ["200"] = { to = "201", when = "always" } } })
  w.register("10.0.0.3", "201", "bob", "bob-pw")
  w.register("10.0.0.4", "200", "alice", "alice-pw")
  eq(targets(w.invite("10.0.0.2", "x", "200")), "ip:10.0.0.3:5060")
  w.server.config.forwards = { ["200"] = { to = "201", when = "fallback" } }
  eq(targets(w.invite("10.0.0.2", "x", "200")), "ip:10.0.0.4:5060 ip:10.0.0.3:5060")
  w.server.config.forwards = { ["200"] = { to = "500@other.craft", when = "always" } }
  eq(targets(w.invite("10.0.0.2", "x", "200")), "500@other.craft")
  w.server.config.forwards = { ["200"] = { to = "201", when = "always" }, ["201"] = { to = "200", when = "always" } }
  eq(w.invite("10.0.0.2", "x", "200").code, "loop")
end)

test("trunks by prefix (longest wins) and by the dialled domain", function()
  local w = exchange({ trunks = { ["9"] = { domain = "other.craft", strip = true },
    ["99"] = { domain = "far.net", strip = false } }, aliases = { ["pbx.acme.craft"] = true } })
  eq(targets(w.invite("10.0.0.2", "x", "9500")), "500@other.craft")
  eq(targets(w.invite("10.0.0.2", "x", "9912")), "9912@far.net")
  eq(targets(w.invite("10.0.0.2", "x", "700@else.mc")), "700@else.mc")
  eq(w.invite("10.0.0.2", "x", "9").code, "not_found")
  eq(w.invite("10.0.0.2", "x", "700@pbx.acme.craft").code, "not_found")
end)

test("too many calls or datagrams from one address are limited", function()
  local w = exchange()
  for _ = 1, 30 do eq(w.invite("10.0.0.9", "x", "999").code, "not_found"); w.time = w.time + 0.2 end
  eq(w.invite("10.0.0.9", "x", "999").code, "rate_limited")
  eq(w.invite("10.0.0.8", "x", "999").code, "not_found")
  local answered = 0
  for _ = 1, 100 do
    if w.send("10.0.0.7", { v = 1, m = "KEEPALIVE", call = w.id(), seq = 1 }) then answered = answered + 1 end
  end
  eq(answered, 30)
  eq(w.server:stats().dropped, 70)
end)

test("stray requests are answered and malformed input is ignored", function()
  local w = exchange()
  local function ask(method)
    w.time = w.time + 1
    return w.send("10.0.0.2", { v = 1, m = method, call = w.id(), seq = 3 })
  end
  eq(ask("CANCEL").m, "OK"); eq(ask("BYE").m, "OK"); eq(ask("KEEPALIVE").code, "no_call")
  eq(ask("ACK"), nil); eq(ask("NONSENSE"), nil)
  for _, bad in ipairs({ "", "x", "[]", "{}", '{"v":1}', '{"v":1,"m":"INVITE","call":"zz","seq":1}',
    '{"v":1,"m":"INVITE","call":"abcdef00-1","seq":1.5}', '{"v":2,"m":"BYE","call":"abcdef00-1","seq":1}',
    ("{"):rep(5000) }) do
    w.time = w.time + 1
    eq(w.send("10.0.0.2", bad), nil, bad:sub(1, 60))
  end
  math.randomseed(11)
  local fields = { "from", "to", "account", "proof", "nonce" }
  local values = { 1, true, "", "200", "a@b@c", ("x"):rep(300), {}, "ip:999.1.1.1", "bob" }
  for i = 1, 600 do
    w.time = w.time + 1
    local message = { v = 1, m = i % 2 == 0 and "INVITE" or "REGISTER", call = w.id(), seq = 1 }
    for _, field in ipairs(fields) do
      if math.random() < 0.6 then message[field] = values[math.random(#values)] end
    end
    w.send("10.0.0.2", message)
  end
  eq(w.register("10.0.0.3", "201", "bob", "bob-pw").m, "OK")
end)

test("registrations survive a restart; a changed password drops them", function()
  local w = exchange(nil, "/t/pbx-state")
  w.register("10.0.0.3", "201", "bob", "bob-pw")
  w.server:tick()
  local again = exchange(nil, "/t/pbx-state")
  eq(again.server:contacts("201")[1].address, "10.0.0.3")
  local changed = config()
  changed.accounts.bob = record("new-password")
  assert(again.server:apply(changed))
  eq(#again.server:contacts("201"), 0)
end)

test("the call log holds who called whom, and no secrets", function()
  local w = exchange(nil, "/t/pbx-log")
  local _, _, second = w.register("10.0.0.3", "201", "bob", "bob-pw")
  w.invite("10.0.0.2", "ip:10.0.0.2", "201")
  w.register("10.0.0.9", "201", "bob", "guess-me")
  local function read(name)
    local h = assert(fs.open("/t/pbx-log/" .. name, "r"))
    local text = h.readAll()
    h.close()
    return text
  end
  truthy(read("calls.log"):find("CALL ip:10.0.0.2 -> 201 from 10.0.0.2: redirected (1)", 1, true))
  local events = read("pbxd.log")
  truthy(events:find("DENIED register 201", 1, true))
  for _, text in ipairs({ events, read("calls.log") }) do
    truthy(not text:find(second.proof, 1, true))
    truthy(not text:find("guess-me", 1, true))
  end
end)

test("admin commands build a working configuration", function()
  local built = assert(pbx.normalise({}))
  local function run(...) return pbx.admin(built, { ... }, function() return "secret-pw" end) end
  built.domain = "acme.craft"
  assert(run("add", "200", "alice"))
  assert(run("add", "201", "alice"))
  assert(run("add", "300"))
  eq(built.numbers["300"].account, "300")
  eq(select(2, run("add", "200", "eve")), "200 belongs to account alice (pbxd remove it first)")
  assert(run("name", "200", "Alice", "A"))
  assert(run("group", "600", "200", "201"))
  assert(run("ring", "9", "600"))
  assert(run("forward", "200", "300", "fallback"))
  assert(run("trunk", "9", "other.craft"))
  eq(run("add", "600"), nil); eq(run("group", "200", "201"), nil); eq(run("forward", "200", "a b"), nil)
  eq(run("ring", "99"), nil); eq(run("trunk", "8", "10.0.0.1"), nil); eq(run("bogus"), nil)
  truthy(pbx.normalise(built))
  truthy(table.concat(run("list"), "\n"):find("forward 200 -> 300 fallback", 1, true))
  assert(run("remove", "201"))
  truthy(built.accounts.alice, "account still used by 200")
  assert(run("remove", "300"))
  eq(built.accounts["300"], nil)
  assert(run("group", "600"))
  eq(built.groups["600"], nil)
  local directory = assert(pbx.new(built, { send = function() end })):directory()
  eq(#directory, 1); eq(directory[1].name, "Alice A")
end)

local function printed(...)
  local target = window.create(term.current(), 1, 1, 26, 200, false)
  local previous = term.redirect(target)
  shell.run(...)
  term.redirect(previous)
  local lines = {}
  for y = 1, 200 do lines[#lines + 1] = (target.getLine(y):gsub("%s+$", "")) end
  return table.concat(lines, "\n")
end

local function typed(...)
  for _, text in ipairs({ ... }) do
    os.queueEvent("paste", text)
    os.queueEvent("key", keys.enter, false)
  end
end

test("the pbxd commands write settings and hide the password", function()
  local path = "/t/cli/pbxd.cfg"
  -- Sign-up is asked about: yes, a range from 3000 and the other answers as offered.
  typed("", "3000", "3999", "")
  local shown = printed("pbxd", "init", "acme.craft", "--config", path)
  truthy(shown:find("dnsd add", 1, true), shown)
  truthy(shown:find("Sign-up open: 3000", 1, true), shown)
  local first = assert(fs.open(path, "r"))
  local offer = textutils.unserialise(first.readAll()).signup
  first.close()
  eq(offer.enabled, true); eq(offer.first, 3000); eq(offer.last, 3999); eq(offer.perAddress, 2)
  truthy(printed("pbxd", "init", "acme.craft", "--signup", "off", "--config", path):find("dnsd add", 1, true))
  truthy(printed("pbxd", "signup", "--config", path):find("Sign-up closed", 1, true))
  typed("pass-word", "pass-word")
  local out = printed("pbxd", "add", "100", "--config", path)
  truthy(out:find("Number 100", 1, true))
  truthy(not out:find("pass-word", 1, true), out)
  typed("one-pass", "two-pass")
  truthy(printed("pbxd", "add", "101", "--config", path):find("differ", 1, true))
  local h = assert(fs.open(path, "r"))
  local text = h.readAll()
  h.close()
  truthy(not text:find("pass-word", 1, true), "password stored in clear")
  eq(textutils.unserialise(text).numbers["101"], nil)
  truthy(printed("pbxd", "bogus", "--config", path):find("Next:", 1, true))
  truthy(printed("pbxd", "--help"):find("pbxd trunk", 1, true))
end)

test("before init the exchange takes the domain this computer registered", function()
  eq(pbx.defaultDomain("/t/nokeys"), "")
  local function key(name)
    local h = assert(fs.open("/t/keys/" .. name, "w"))
    h.write("x")
    h.close()
  end
  key("acme.craft.key")
  key("notes.txt")
  eq(pbx.defaultDomain("/t/keys"), "acme.craft")
  key("other.craft.key")
  eq(pbx.defaultDomain("/t/keys"), "")
end)

test("phone targets, contacts and names", function()
  for _, good in ipairs({ "201", "*9#", "201@acme.craft", "ip:10.0.0.7", "ip:10.0.0.7:5070" }) do
    truthy(phone.parseTarget(good), good)
  end
  for _, bad in ipairs({ "", "a b", "1@", "1@10.0.0.1", "ip:10.0.0.300", "ip:10.0.0.1:0", ("1"):rep(33) }) do
    eq(phone.parseTarget(bad), nil, bad)
  end
  local data = { contacts = {}, history = {}, settings = { domain = "acme.craft" } }
  assert(phone.addContact(data, "Bob", "201"))
  assert(phone.addContact(data, "bob", "202"))
  eq(#data.contacts, 1)
  eq(phone.nameFor(data, "202@acme.craft"), "Bob (202@acme.craft)")
  eq(phone.addContact(data, "x", "a b"), nil)
  eq(phone.removeContact(data, "nobody"), nil)
  assert(phone.removeContact(data, "BOB"))
end)

test("call state is worded so that nobody thinks the program can answer", function()
  local data = { contacts = {} }
  local function text(status)
    status.voice = status.voice or "ready"
    return table.concat(phone.describe(status, data), " ")
  end
  local incoming = text({ state = "ringing_in", peer = "200@acme.craft", peerAddress = "10.0.0.2" })
  truthy(incoming:find("confirm the prompt in the game", 1, true)); truthy(incoming:find("10.0.0.2", 1, true))
  truthy(text({ state = "active", awaitingConsent = true }):find("Mic CLOSED", 1, true))
  truthy(text({ state = "active", muted = true }):find("Muted", 1, true))
  truthy(text({ state = "active", voice = "no_voice_mod" }):find("silent", 1, true))
  truthy(text({ state = "ended", reason = "unavailable" }):find("nobody is registered", 1, true))
end)

test("history is built from states, also when events were missed", function()
  local history = {}
  local tracker = phone.tracker(history)
  local function at(time, state, call, reason, direction)
    return tracker:update({ state = state, call = call, reason = reason, direction = direction or "in",
      peer = "200" }, time)
  end
  truthy(at(1, "ringing_in", "a"))
  eq(at(2, "ringing_in", "a"), false)
  at(3, "active", "a"); at(68, "ended", "a", "hangup")
  eq(history[1].outcome, "answered"); eq(history[1].duration, 65)
  eq(at(69, "ended", "a", "hangup"), false)
  eq(at(75, "idle"), false)
  at(80, "ringing_in", "b"); at(90, "idle")
  eq(history[1].outcome, "missed")
  at(100, "busy", "c", "busy", "out")
  eq(history[1].outcome, "busy"); eq(#history, 3)
  local line, result = phone.historyLine(history[3], { contacts = {} })
  eq(line, "< 200 (Unverified)"); eq(result, "1:05")
  local book = { contacts = { { name = "bob", target = "200" } } }
  eq(phone.historyLine(history[3], book), "< Unverified: claims to be 200")
  history[3].verified = true
  eq(phone.historyLine(history[3], book), "< [verified] bob (200)")
  for i = 1, 80 do at(200 + i, "ended", "n" .. i, "declined", "out") end
  eq(#history, phone.MAX_HISTORY)
end)

test("the phone commands fit a pocket screen and keep contacts", function()
  local path = "/t/phone.cfg"
  truthy(printed("phone", "--help"):find("game prompt", 1, true))
  truthy(printed("phone", "add", "bob", "201", "--config", path):find("Saved bob", 1, true))
  truthy(printed("phone", "contacts", "--config", path):find("bob  201", 1, true))
  truthy(printed("phone", "add", "bad", "a@b@c", "--config", path):find("Next:", 1, true))
  truthy(printed("phone", "del", "bob", "--config", path):find("Removed", 1, true))
  truthy(printed("phone", "history", "--config", path):find("No calls", 1, true))
end)

test("an exchange on a subdomain uses the domain's key for its certificate", function()
  local registry, secure = require("trunkline.registry"), require("trunkline.secure")
  local host = "phone.subkey.craft"
  eq(pbx.canCertify(host), false, "no key at all")
  eq(pbx.certificate(host), nil)
  assert(registry.createKey("subkey.craft"))
  eq(pbx.canCertify(host), true, "init offers it")
  local first = assert(secure.newCert(host, 30))
  eq(pbx.canCertify(host), false, "it has one")
  eq(pbx.certificate(host).expires, first.expires, "not due")
  local epoch = os.epoch
  os.epoch = function(kind) return epoch(kind) + 25 * 86400000 end
  local renewed = pbx.certificate(host)
  local without
  registry.deleteKey("subkey.craft")
  os.epoch = function(kind) return epoch(kind) + 50 * 86400000 end
  without = pbx.certificate(host)
  os.epoch = epoch
  truthy(renewed and renewed.expires > first.expires, "renewed when due")
  truthy(without, "without the key the certificate stays until it runs out")
  eq(without.expires, renewed.expires)
end)
