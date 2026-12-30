-- Chat protocol parsing and the server core, driven directly with byte strings.
local irc = require("chatd.irc")
local ircserver = require("chatd.server")
local auth = require("trunkline.auth")

test("lines are parsed, and nonsense is rejected", function()
  local m = irc.parse(":a!acct@10.0.0.2 PRIVMSG #c :hello : world")
  eq(m.nick, "a"); eq(m.user, "acct"); eq(m.host, "10.0.0.2"); eq(m.command, "PRIVMSG")
  eq(m.params[1], "#c"); eq(m.params[2], "hello : world")
  eq(irc.parse("ping x").command, "PING")
  eq(#irc.parse("MODE #c +o bob").params, 3)
  for _, bad in ipairs({ "", ":", ":x", "   ", "!!!", "PRIV#MSG", "a\0b", "a\nb" }) do
    eq(irc.parse(bad), nil, "parse " .. textutils.serialise(bad))
  end
end)

test("output fits 512 bytes and never splits a character", function()
  local euro = "\226\130\172"
  local line = irc.format("srv", "PRIVMSG", { "#c" }, euro:rep(400))
  truthy(#line <= 510)
  eq((#line - #":srv PRIVMSG #c :") % 3, 0)
  local pieces = irc.split(("word "):rep(300))
  truthy(#pieces > 1)
  for _, piece in ipairs(pieces) do truthy(#piece <= irc.MAX_TEXT) end
  eq(irc.format(nil, "NICK", { "a b\r\nQUIT" }), "NICK a_b__QUIT")
end)

test("ban masks", function()
  eq(ircserver.mask("bob"), "bob!*@*")
  eq(ircserver.mask("10.0.3.*"), "*!*@10.0.3.*")
  eq(ircserver.mask("*!eve@*"), "*!eve@*")
  eq(ircserver.mask("a b"), nil)
  eq(ircserver.mask(("x"):rep(65)), nil)
  truthy(ircserver.matches("b?b!*@*", "Bob!-@10.0.0.1"))
  truthy(not ircserver.matches("bob!*@*", "bobby!-@10.0.0.1"))
  truthy(ircserver.matches("*a*a*a*a*b", ("a"):rep(40) .. "b"))
  truthy(not ircserver.matches("*a*a*a*a*b", ("a"):rep(60)))
end)

local function fresh(dir, extra)
  local config = { name = "irc.test", data = dir, floodBurst = 1000, floodRate = 1000 }
  for k, v in pairs(extra or {}) do config[k] = v end
  return ircserver.new(config)
end

local function output(session)
  local text = table.concat(session.out)
  session.out, session.outBytes = {}, 0
  return text
end

local function user(server, nick, address)
  local session = server:connect(address or "10.0.0.2")
  server:input(session, "NICK " .. nick .. "\r\nUSER " .. nick .. " 0 * :" .. nick .. "\r\n")
  truthy(output(session):find(" 001 " .. nick, 1, true), nick .. " not welcomed")
  return session
end

local function says(server, session, line)
  server:input(session, line .. "\r\n")
  return output(session)
end

test("malformed and random input never raises and the server keeps working", function()
  local server = fresh("/t/fuzz", { maxSendQueue = 1000000 })
  local session = user(server, "fuzz")
  math.randomseed(7)
  local words = { "NICK", "USER", "JOIN", "PART", "MODE", "KICK", "TOPIC", "PRIVMSG", "WHO", "WHOIS", "AUTH",
    "AUTHPROOF", "REGISTER", "INVITE", "OPER", "LIST", "NAMES", "CHANNEL", "AWAY", "#a", "#b", "+b", "+o",
    "-k", "+l", "fuzz", "*!*@*", ":", "::", ",,,", "-1", "1e999", "nan", ("x"):rep(80), "" }
  for _ = 1, 1500 do
    local parts = {}
    for i = 1, math.random(1, 6) do parts[i] = words[math.random(#words)] end
    if session.closing then
      server:remove(session)
      session = user(server, "fuzz")
    end
    server:input(session, table.concat(parts, " ") .. "\r\n")
    session.out, session.outBytes = {}, 0
  end
  for _ = 1, 200 do
    local bytes = {}
    for i = 1, math.random(1, 700) do bytes[i] = string.char(math.random(0, 255)) end
    if session.closing then
      server:remove(session)
      session = user(server, "fuzz")
    end
    server:input(session, table.concat(bytes))
    session.out, session.outBytes = {}, 0
  end
  server:remove(session)
  local other = user(server, "after")
  truthy(says(server, other, "PING abc"):find("PONG irc.test :abc", 1, true))
end)

test("an overlong line is reported and skipped, even in pieces", function()
  local server = fresh("/t/long")
  local session = user(server, "a")
  server:input(session, ("y"):rep(2000))
  truthy(output(session):find(" 417 ", 1, true))
  server:input(session, ("y"):rep(2000) .. "\r\nPING ok\r\n")
  local text = output(session)
  truthy(text:find("PONG irc.test :ok", 1, true), text)
  truthy(not text:find(" 421 ", 1, true), "the tail of the long line was run")
end)

test("flooding is throttled, then disconnected", function()
  local server = fresh("/t/flood", { floodBurst = 5, floodRate = 1 })
  local session = user(server, "a")
  session.tokens = 5
  server:input(session, ("PING x\r\n"):rep(12))
  local _, answered = output(session):gsub("PONG", "")
  eq(answered, 5, "answered at once")
  truthy(not session.closing)
  server:input(session, ("PING x\r\n"):rep(40))
  truthy(session.closing)
  truthy(output(session):find("Excess flood", 1, true))
end)

test("a client which does not read is dropped without breaking the channel", function()
  local server = fresh("/t/sendq", { maxSendQueue = 2000 })
  local slow, fast = user(server, "slow"), user(server, "fast", "10.0.0.3")
  says(server, slow, "JOIN #a")
  says(server, fast, "JOIN #a")
  for _ = 1, 20 do says(server, fast, "PRIVMSG #a :" .. ("z"):rep(200)) end
  truthy(slow.closing)
  truthy(table.concat(slow.out):find("SendQ exceeded", 1, true))
  truthy(not fast.closing)
  truthy(not says(server, fast, "NAMES #a"):find("slow", 1, true))
end)

test("connection, channel and account limits", function()
  local server = fresh("/t/limits", { maxClients = 3, maxPerAddress = 2, maxChannelsPerUser = 2,
    maxAccounts = 1, maxChannels = 3, maxBans = 2 })
  local a, b = user(server, "a"), user(server, "b")
  local c = server:connect("10.0.0.2")
  truthy(c.closing and output(c):find("Too many connections", 1, true))
  server:remove(c)
  local d = user(server, "d", "10.0.0.4")
  local e = server:connect("10.0.0.5")
  truthy(e.closing and output(e):find("server is full", 1, true))
  says(server, a, "JOIN #1,#2")
  truthy(says(server, a, "JOIN #3"):find(" 405 ", 1, true))
  says(server, b, "JOIN #3")
  truthy(says(server, d, "JOIN #4"):find(" 405 ", 1, true))
  says(server, a, "MODE #1 +b one")
  says(server, a, "MODE #1 +b two")
  truthy(says(server, a, "MODE #1 +b three"):find(" 478 ", 1, true))
  local record = assert(auth.register("password", 1000))
  local line = "REGISTER 1000 " .. record.salt .. " " .. record.verifier
  truthy(says(server, a, line):find(" 900 ", 1, true))
  truthy(says(server, b, line):find("no room", 1, true))
end)

test("a full disk refuses the change instead of losing data", function()
  local server = fresh("/t/quota", { quota = 700 })
  local record = assert(auth.register("password", 1000))
  local line = "REGISTER 1000 " .. record.salt .. " " .. record.verifier
  local kept, refused = {}, nil
  for i = 1, 6 do
    local s = user(server, "u" .. i, "10.0.1." .. i)
    local text = says(server, s, line)
    if text:find(" 900 ", 1, true) then kept[#kept + 1] = "u" .. i
    else refused = refused or text end
  end
  truthy(#kept >= 1 and refused and refused:find("storage full", 1, true))
  local again = fresh("/t/quota", { quota = 700 })
  eq(again:stats().accounts, #kept)
end)

test("damaged or newer data is refused and left alone", function()
  fs.makeDir("/t/damaged")
  local h = fs.open("/t/damaged/accounts", "w")
  h.write("{ not a table")
  h.close()
  local server, code = fresh("/t/damaged")
  eq(server, nil); eq(code, "invalid")
  h = fs.open("/t/damaged/accounts", "r")
  eq(h.readAll(), "{ not a table")
  h.close()
end)

test("account login proofs are single use", function()
  local server = fresh("/t/auth")
  local record = assert(auth.register("password", 1000))
  local a = user(server, "alice")
  says(server, a, "REGISTER 1000 " .. record.salt .. " " .. record.verifier)
  server:remove(a)
  local s = server:connect("10.0.0.9")
  truthy(says(server, s, "NICK Alice"):find(" 433 ", 1, true), "registered nick taken without login")
  local nonce = says(server, s, "AUTH alice"):match("AUTHCHALLENGE %x+ 1000 (%x+)")
  local proof = assert(auth.respond("password", record.salt, 1000, "irc", "irc.test", "alice", nonce))
  local wrongServer = assert(auth.respond("password", record.salt, 1000, "irc", "irc.evil", "alice", nonce))
  truthy(says(server, s, "AUTHPROOF " .. wrongServer):find(" 904 ", 1, true))
  truthy(says(server, s, "AUTHPROOF " .. proof):find(" 904 ", 1, true), "nonce reused")
  nonce = says(server, s, "AUTH alice"):match("AUTHCHALLENGE %x+ 1000 (%x+)")
  proof = assert(auth.respond("password", record.salt, 1000, "irc", "irc.test", "alice", nonce))
  truthy(says(server, s, "AUTHPROOF " .. proof):find(" 900 ", 1, true))
end)

test("a server password is required before anything else", function()
  local record = assert(auth.register("letmein", 1000))
  local server = fresh("/t/pass", { password = record })
  local a = server:connect("10.0.0.2")
  truthy(says(server, a, "NICK a\r\nUSER a 0 * :a"):find(" 464 ", 1, true))
  truthy(a.closing)
  local b = server:connect("10.0.0.3")
  truthy(says(server, b, "PASS letmein\r\nNICK b\r\nUSER b 0 * :b"):find(" 001 ", 1, true))
end)

test("discovery uses an address as it is", function()
  local places = assert(irc.discover("10.1.2.3"))
  eq(places[1].host, "10.1.2.3"); eq(places[1].port, 6667)
  eq(assert(irc.discover("10.1.2.3", 7000))[1].port, 7000)
end)

test("a mistyped login keeps the working one, and registering never takes another nick", function()
  local client = irc.new({ server = "10.0.0.1", nick = "ann", password = "right" })
  client.sid, client.state = 1, "ready"
  client:login("wrong", "ann")
  client:_message(assert(irc.parse(":s 904 ann :No such account or wrong password")))
  eq(client.password, "right")
  client = irc.new({ server = "10.0.0.1", nick = "ann", password = "pw12", register = true })
  client.sid, client.state = 1, "registering"
  client:_message(assert(irc.parse(":s 433 * ann :That nickname is registered")))
  eq(client.failure.code, "in_use")
  eq(client.nick, "ann")
end)

test("the owner of an account takes its nick back from a stale connection", function()
  local server = fresh("/t/ghost")
  local record = assert(auth.register("password", 1000))
  local old = user(server, "alice")
  says(server, old, "REGISTER 1000 " .. record.salt .. " " .. record.verifier)
  says(server, old, "JOIN #a")
  local new = server:connect("10.0.0.3")
  local nonce = says(server, new, "AUTH alice"):match("AUTHCHALLENGE %x+ 1000 (%x+)")
  says(server, new, "AUTHPROOF " .. assert(auth.respond("password", record.salt, 1000, "irc", "irc.test", "alice", nonce)))
  truthy(says(server, new, "NICK alice\r\nUSER alice 0 * :a"):find(" 001 alice", 1, true))
  truthy(old.closing)
  truthy(table.concat(old.out):find("Replaced by a new login", 1, true))
  truthy(says(server, new, "JOIN #a"):find("JOIN #a", 1, true))
end)

local function printed(...)
  local target = window.create(term.current(), 1, 1, 26, 200, false)
  local previous = term.redirect(target)
  local ok = shell.run(...)
  term.redirect(previous)
  local lines = {}
  for y = 1, 200 do lines[#lines + 1] = (target.getLine(y):gsub("%s+$", "")) end
  return table.concat(lines, "\n"), ok
end

local function typed(...)
  for _, text in ipairs({ ... }) do
    os.queueEvent("paste", text)
    os.queueEvent("key", keys.enter, false)
  end
end

local function readTable(path)
  local h = assert(fs.open(path, "r"))
  local value = textutils.unserialise(h.readAll())
  h.close()
  return value
end

test("the ircd setup commands write usable settings", function()
  local config = "/t/cli/ircd.cfg"
  truthy(printed("ircd", "init", "irc.acme.craft", "--config", config):find("irc.acme.craft", 1, true))
  eq(readTable(config).name, "irc.acme.craft")
  typed("opensesame", "opensesame")
  printed("ircd", "password", "--config", config)
  typed("toor", "toor")
  printed("ircd", "oper", "root", "--config", config)
  local written = readTable(config)
  local server = fresh("/t/cli/server", { password = written.password })
  local s = server:connect("10.0.0.2")
  truthy(says(server, s, "PASS opensesame\r\nNICK a\r\nUSER a 0 * :a"):find(" 001 ", 1, true))
  truthy(written.opers.root.verifier)
  typed("one", "two")
  truthy(printed("ircd", "oper", "x", "--config", config):find("differ", 1, true))
  eq(readTable(config).opers.x, nil)
  typed("", "")
  printed("ircd", "password", "--config", config)
  eq(readTable(config).password, nil)
  truthy(printed("ircd", "bogus", "--config", config):find("Next:", 1, true))
end)

test("ircd lists and drops accounts", function()
  local config = "/t/cli2.cfg"
  local h = fs.open(config, "w")
  h.write(textutils.serialise({ name = "irc.test", data = "/t/cli2" }))
  h.close()
  local server = fresh("/t/cli2")
  local record = assert(auth.register("password", 1000))
  local a = user(server, "Alice")
  says(server, a, "REGISTER 1000 " .. record.salt .. " " .. record.verifier)
  says(server, a, "JOIN #mine")
  says(server, a, "CHANNEL REGISTER #mine")
  eq(server:stats().registered, 1)
  truthy(printed("ircd", "accounts", "--config", config):find("Alice", 1, true))
  printed("ircd", "drop", "alice", "--config", config)
  local again = fresh("/t/cli2")
  eq(again:stats().accounts, 0)
  eq(again:stats().registered, 0)
end)

test("help fits a pocket computer and irc forgets saved servers", function()
  truthy(printed("ircd", "--help"):find("ircd oper", 1, true))
  truthy(printed("irc", "--help"):find("--register", 1, true))
  truthy(printed("irc", "servers"):find("/server save", 1, true))
  truthy(printed("irc", "forget", "nothing"):find("Next:", 1, true))
end)
