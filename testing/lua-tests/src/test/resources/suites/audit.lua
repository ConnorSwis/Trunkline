-- Regression cases for the audit findings, driven without a network.
local net = require("trunkline.net")
local dns = require("trunkline.dns")
local dnsserver = require("trunkline.dnsserver")
local json = require("trunkline.json")
local http = require("trunkline.http")
local html = require("trunkline.html")
local irc = require("chatd.irc")
local ircserver = require("chatd.server")
local auth = require("trunkline.auth")

local function contains(text, needle)
  if not text:find(needle, 1, true) then error("missing '" .. needle .. "' in:\n" .. text, 2) end
end

---------------------------------------------------------------------------- dnsd
-- A name server on a socket and a scheduler made of plain tables.
local function nameServer(config, options)
  local inbox, sent, tasks, deaths = {}, {}, {}, {}
  local socket = { close = function() end }
  function socket:send(address, port, data)
    assert(type(data) == "string", "sent " .. type(data))
    sent[#sent + 1] = { address = address, reply = json.decode(data) }
    return true
  end
  function socket:receive()
    while #inbox == 0 do coroutine.yield() end
    local message = table.remove(inbox, 1)
    return message[1], 5000, message[2]
  end
  local scheduler = { spawn = function(_, fn) tasks[#tasks + 1] = coroutine.create(fn) end }
  local udp = net.udp
  net.udp = function() return socket end
  options = options or {}
  options.scheduler = scheduler
  dnsserver.start(config, options)
  net.udp = udp

  local server = { sent = sent, deaths = deaths }
  function server.pump()
    repeat
      local before, i = #tasks + #inbox, 1
      while i <= #tasks do
        if coroutine.status(tasks[i]) ~= "dead" then
          local ok, err = coroutine.resume(tasks[i])
          if not ok then deaths[#deaths + 1] = err end
        end
        i = i + 1
      end
    until #tasks + #inbox == before
  end
  function server.receive(address, text) inbox[#inbox + 1] = { address, text } end
  function server.ask(address, id, name, rd)
    server.receive(address, json.encode({ v = 1, id = id, q = name, t = "A", rd = rd == true }))
    server.pump()
    for i = #sent, 1, -1 do
      if sent[i].address == address and sent[i].reply.id == id then return sent[i].reply end
    end
  end
  return server
end

local function ownZone()
  return truthy(dnsserver.zone("a.craft", { { name = "@", type = "A", value = "10.0.1.5" } }))
end

local BAD = "\255"

test("LUA-1: a flood of names which are not UTF-8 does not stop the name server", function()
  local server = nameServer({ zones = { ownZone() } })
  for i = 1, 160 do
    server.receive("10.0.0.66", '{"v":1,"id":' .. i .. ',"q":"' .. BAD .. '","t":"A"}')
  end
  server.receive("10.0.0.66", '{"v":1,"id":500,"q":"a.craft","t":"' .. BAD .. '"}')
  server.receive("10.0.0.66", '{"v":1,"id":1e999,"q":"a.craft","t":"A"}')
  server.pump()
  eq(#server.deaths, 0, "deaths " .. tostring(server.deaths[1]))
  local reply = truthy(server.ask("10.0.0.2", 1, "a.craft"), "no reply after the flood")
  eq(reply.rc, "ok")
end)

test("LUA-3: slow lookups for one client do not stop answers from the own zone or the cache", function()
  local resolver = dnsserver.resolver({ query = function() while true do coroutine.yield() end end })
  resolver.answers["cached.other|A"] = { rc = "ok", an = { { n = "cached.other", t = "A", ttl = 60, a = "10.9.9.9" } },
    expires = os.epoch("utc") / 1000 + 600 }
  local server = nameServer({ zones = { ownZone() }, resolver = resolver })
  for i = 1, 16 do server.ask("10.0.0.66", i, "slow" .. i .. ".other", true) end
  local refused = 0
  for _, each in ipairs(server.sent) do
    if each.reply.rc == "servfail" then refused = refused + 1 end
  end
  eq(refused, 12, "one client's lookups beyond its share")
  eq(truthy(server.ask("10.0.0.2", 100, "a.craft", true), "own zone").rc, "ok")
  eq(truthy(server.ask("10.0.0.2", 101, "cached.other", true), "cache").rc, "ok")
  -- Another client still gets a recursion slot.
  eq(server.ask("10.0.0.3", 102, "slow.other", true), nil)
  -- With the whole table busy, what needs no lookup is still answered.
  for c = 4, 8 do
    for i = 1, 4 do server.ask("10.0.0." .. c, c * 10 + i, "more" .. c .. i .. ".other", true) end
  end
  eq(truthy(server.ask("10.0.0.2", 103, "a.craft", true), "own zone when full").rc, "ok")
  eq(truthy(server.ask("10.0.0.2", 104, "cached.other", true), "cache when full").rc, "ok")
  eq(#server.deaths, 0)
end)

---------------------------------------------------------------------------- net.serve
-- net.serve over a socket table held here, so that connections can come from several addresses.
local function withServer(options, script)
  local real = _G.trunkline
  local queue, open, data, nextId = {}, {}, {}, 1
  _G.trunkline = {
    listen = function() return 0 end,
    accept = function()
      local next_ = table.remove(queue, 1)
      if not next_ then return nil, "empty" end
      return next_[1], next_[2], 1000 + next_[1]
    end,
    receive = function(sid)
      local text = data[sid]
      if text then
        data[sid] = nil
        return text
      end
      return nil, open[sid] and "empty" or "closed"
    end,
    send = function(sid, text) return open[sid] and #text or nil, "closed" end,
    shutdown = function(sid) open[sid] = false return true end,
    close = function(sid) open[sid] = false return true end,
  }
  local scheduler = net.scheduler()
  options.scheduler = scheduler
  local served = {}
  assert(net.serve(7, function(conn)
    local line = conn:readLine(60)
    if line then
      served[#served + 1] = conn.remoteAddress
      conn:send("ok\n")
    end
  end, options))
  local function connect(address, text)
    local sid = nextId
    nextId = nextId + 1
    open[sid], data[sid] = true, text
    queue[#queue + 1] = { sid, address }
    os.queueEvent("trunkline_accept", 0)
    sleep(0.1)
    return sid
  end
  local ok, err
  scheduler:spawn(function()
    ok, err = pcall(script, connect, open, served, data)
    scheduler:stop()
  end)
  scheduler:run()
  _G.trunkline = real
  if not ok then error(err, 0) end
end

test("LUA-2: one address holding idle connections cannot take a server away from others", function()
  withServer({ maxClients = 8 }, function(connect, open, served)
    local held = {}
    for i = 1, 8 do held[i] = connect("10.0.0.66") end
    local holding = 0
    for _, sid in ipairs(held) do if open[sid] then holding = holding + 1 end end
    eq(holding, 6, "connections kept for one address")
    connect("10.0.0.2", "hello\n")
    sleep(0.3)
    eq(served[1], "10.0.0.2")
  end)
end)

test("LUA-2: a full server drops the longest idle connection of the busiest address", function()
  withServer({ maxClients = 4 }, function(connect, open, served)
    local a1, a2 = connect("10.0.0.66"), connect("10.0.0.66")
    local c1, c2 = connect("10.0.0.67"), connect("10.0.0.67")
    local victim = connect("10.0.0.2", "hello\n")
    sleep(0.3)
    eq(served[1], "10.0.0.2")
    eq(open[a1], false, "the oldest was dropped")
    truthy(open[a2] and open[c1] and open[c2], "only one was dropped")
    truthy(victim)
  end)
end)

test("LUA-2: the first request line has a short deadline", function()
  local server = http.server({ default = { root = "/nothing" } })
  local asked
  server:read({ readLine = function(_, timeout) asked = asked or timeout return nil, "timeout" end }, true)
  truthy(asked and asked <= 5, "first line deadline " .. tostring(asked))
end)

---------------------------------------------------------------------------- ircd
local function chat(dir, extra)
  local config = { name = "irc.test", data = dir, floodBurst = 1000, floodRate = 1000,
    password = assert(auth.register("letmein", 100)), opers = { root = assert(auth.register("operpass", 100)) } }
  for k, v in pairs(extra or {}) do config[k] = v end
  return ircserver.new(config)
end

local function talk(server, address, ...)
  local session = server:connect(address)
  for _, line in ipairs({ ... }) do server:input(session, line .. "\r\n") end
  local out = table.concat(session.out)
  server:remove(session)
  return out
end

local function counting(body)
  local real, count = trunkline.crypto.passwordHash, 0
  trunkline.crypto.passwordHash = function(...)
    count = count + 1
    return real(...)
  end
  local ok, err = pcall(body, function() return count end)
  trunkline.crypto.passwordHash = real
  if not ok then error(err, 0) end
end

local function join(server, address, password)
  return talk(server, address, "PASS " .. password, "NICK joe", "USER joe 0 * :joe")
end

test("LUA-4: wrong server passwords from one address stop costing password hashes", function()
  counting(function(count)
    local server = chat("/t/pass")
    local start = count()
    for i = 1, 40 do talk(server, "10.0.0.66", "PASS wrong" .. i) end
    truthy(count() - start <= 6, (count() - start) .. " hashes")
    contains(join(server, "10.0.0.2", "letmein"), " 001 joe")
    -- Locked for this address, even with the right password, without hashing.
    local before = count()
    truthy(not join(server, "10.0.0.66", "letmein"):find(" 001 ", 1, true))
    eq(count(), before)
  end)
end)

test("LUA-4: a spent hash budget says try again, not wrong password", function()
  local server = chat("/t/budget")
  local real = trunkline.crypto.passwordHash
  trunkline.crypto.passwordHash = function() return nil, "rate_limited", "too many password hashes" end
  local out = join(server, "10.0.0.2", "letmein")
  local session = server:connect("10.0.0.3")
  trunkline.crypto.passwordHash = real
  server:input(session, "PASS letmein\r\nNICK ann\r\nUSER ann 0 * :ann\r\n")
  session.out = {}
  trunkline.crypto.passwordHash = function() return nil, "rate_limited", "too many password hashes" end
  server:input(session, "OPER root operpass\r\n")
  trunkline.crypto.passwordHash = real
  local oper = table.concat(session.out)
  truthy(not out:find(" 464 ", 1, true), out)
  contains(out, " 263 ")
  truthy(not oper:find(" 464 ", 1, true), oper)
  contains(oper, " 263 ")
  eq(next(server.failures), nil, "counted as a failed guess")
end)

test("LUA-5: operator guesses are locked out per address across connections", function()
  counting(function(count)
    local server = chat("/t/oper")
    local function guess(password)
      return talk(server, "10.0.0.66", "PASS letmein", "NICK g", "USER g 0 * :g", "OPER root " .. password)
    end
    for i = 1, 16 do guess("wrong" .. i) end
    local out = guess("operpass")
    truthy(not out:find(" 381 ", 1, true), "the 17th guess was accepted")
    local session = server:connect("10.0.0.2")
    server:input(session, "PASS letmein\r\nNICK adm\r\nUSER adm 0 * :adm\r\nOPER root operpass\r\n")
    contains(table.concat(session.out), " 381 ")
  end)
end)

---------------------------------------------------------------------------- html
test("LUA-6: a huge list start on a pocket screen is laid out", function()
  local nested = ("<ul><li>"):rep(6) .. '<ol start="-1.234567890123e300"><li>x</li></ol>'
  for _, width in ipairs({ 26, 8, 2, 1 }) do
    local page = html.layout(nested, width)
    truthy(#page.lines > 0 and #page.lines <= html.MAX_LINES)
  end
  local page = html.layout('<ol start="1e300"><li>x</li></ol><ol start="7"><li>y</li></ol>', 26)
  local first = page.lines[1][1].text
  truthy(#first <= 12, first)
  eq(page.lines[#page.lines][1].text, "7. ")
end)

---------------------------------------------------------------------------- irc client
test("LUA-8: malformed server lines are ignored by the chat client", function()
  local client = irc.new({ server = "irc.test", nick = "me", password = "pw" })
  for _, line in ipairs({ "JOIN #c", "PART #c", ":s AUTHCHALLENGE zz 1000 nn", ":s AUTHCHALLENGE abc 1000 nn" }) do
    client:_message(truthy(irc.parse(line)))
  end
end)

test("LUA-8: an error in handling one line does not end the chat connection", function()
  local real = _G.trunkline
  local input = { "PING a\r\nPING b\r\n" }
  _G.trunkline = {
    receive = function() return table.remove(input, 1) or nil, "empty" end,
    send = function(_, text) return #text end,
  }
  local client = irc.new({ server = "irc.test", nick = "me" })
  client.sid, client.input, client.out, client.queue, client.heard = 1, "", "", {}, os.clock()
  local seen = 0
  client._message = function() seen = seen + 1 error("boom") end
  local ok, result = pcall(client._pump, client)
  _G.trunkline = real
  truthy(ok, tostring(result))
  eq(result, nil)
  eq(seen, 2)
end)

---------------------------------------------------------------------------- cookies
test("LUA-9: the cookie jar is bounded across hosts", function()
  local jar = http.cookieJar()
  for h = 1, 100 do
    local lines = {}
    for i = 1, 8 do lines[i] = "c" .. i .. "=" .. ("x"):rep(h <= 20 and 4000 or 10) .. "; Max-Age=600" end
    jar:store("h" .. h .. ".craft", lines)
  end
  local size = #textutils.serialise(jar:export(), { compact = true })
  truthy(size <= 48 * 1024, "saved cookies take " .. size .. " bytes")
  local hosts = 0
  for _ in pairs(jar.hosts) do hosts = hosts + 1 end
  truthy(hosts <= 64, hosts .. " hosts")
  truthy(jar:header("h100.craft", "/"), "the newest host was kept")
  eq(jar:header("h1.craft", "/"), nil)
  local again = http.cookieJar()
  again:import(jar:export())
  truthy(again:header("h100.craft", "/"))
end)

---------------------------------------------------------------------------- help
test("R3: the getting started help names the blocks and is linked", function()
  local function read(path)
    local handle = truthy(fs.open(path, "r"), path)
    local text = handle.readAll()
    handle.close()
    return text
  end
  local start = read("/rom/help/trunkline-start.txt"):lower()
  for _, needle in ipairs({ "network interface", "cable", "router", "registry node", "netsetup" }) do
    contains(start, needle)
  end
  contains(read("/rom/help/trunkline.txt"), "trunkline-start")
  contains(read("/rom/help/netsetup.txt"), "trunkline-start")
end)

test("R3: netsetup without a network interface points at the help", function()
  local old = term.current()
  local win = window.create(old, 1, 1, 51, 60, false)
  term.redirect(win)
  local ran = pcall(shell.run, "netsetup")
  term.redirect(old)
  truthy(ran)
  local lines = {}
  for y = 1, 60 do lines[y] = win.getLine(y):gsub("%s+$", "") end
  truthy(table.concat(lines, "\n"):find("help trunkline-start", 1, true), table.concat(lines, "\n"))
end)
