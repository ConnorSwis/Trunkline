local net = require("trunkline.net")
local dns = require("trunkline.dns")
local http = require("trunkline.http")
local auth = require("trunkline.auth")

local function hash(data) return trunkline.crypto.toHex(trunkline.crypto.sha256(data)) end

local function bytes(kib)
  local block = {}
  for i = 0, 1023 do block[#block + 1] = string.char(i % 256) end
  return table.concat(block):rep(kib)
end

test("DHCP configures the client from the router", function()
  local ok = net.wait(function() return net.localAddress() ~= nil, true end, 15)
  truthy(ok, "no lease")
  local info = trunkline.interfaces().eth0
  eq(info.up, true); eq(info.mode, "dhcp"); eq(info.gateway, GW_WEST); eq(info.dns[1], RESOLVER)
  eq(info.address:match("^(.*)%."), GW_WEST:match("^(.*)%."))
end)

test("ping and trace cross the router", function()
  local reply = truthy(net.ping(WEB))
  eq(reply.from, WEB)
  local hops = truthy(net.trace(WEB))
  eq(#hops, 2); eq(hops[1].address, GW_WEST); eq(hops[2].address, WEB)
end)

test("a registered domain resolves through the recursive resolver", function()
  eq(truthy(dns.resolveHost("acme.craft")), WEB)
  local records = truthy(dns.resolve("www.acme.craft", "A"))
  eq(records[1].t, "CNAME"); eq(records[#records].a, WEB)
end)

test("delegation to a player's name server is followed", function()
  eq(truthy(dns.resolveHost("shop.corp.net")), WEB)
  eq(truthy(dns.resolve("info.corp.net", "TXT"))[1].s, "delegated zone")
  eq(truthy(dns.mx("corp.net"))[1].d, "shop.corp.net")
  eq(truthy(dns.srv("_irc._stream", "corp.net"))[1].port, 6667)
end)

test("the resolver answers its own zone and reports missing names", function()
  eq(truthy(dns.resolveHost("intranet.mc")), RESOLVER)
  local r, code = dns.resolveHost("nobody.craft")
  eq(r, nil); eq(code, "not_found")
  r, code = dns.resolveHost("nope.corp.net")
  eq(code, "not_found")
  truthy(#dns.cacheInfo() > 0)
end)

test("a page is fetched by domain name", function()
  local response = truthy(http.get("acme.craft"))
  eq(response.status, 200); eq(response.url, "http://acme.craft/")
  truthy(response.body:find("Welcome to Acme", 1, true))
  eq(response.headers["content-type"], "text/html; charset=utf-8")
  eq(truthy(http.get("http://www.acme.craft/about.html")).body, "<title>About</title><p>We make anvils.</p>")
end)

-- What http.get says about a server which sends exactly this and then closes, or keeps the connection open.
local function answered(text, open)
  local result
  local scheduler = net.scheduler(function(err) error(err, 0) end)
  local server = truthy(net.serve(91, function(conn)
    conn:receive(8192, 5)
    conn:send(text)
    if open then sleep(20) end
  end, { scheduler = scheduler }))
  scheduler:spawn(function()
    result = table.pack(http.get("http://" .. net.localAddress() .. ":91/", { timeout = 8 }))
    server:close()
    scheduler:stop()
  end)
  scheduler:run()
  return table.unpack(result, 1, result.n)
end

test("the length a server gives decides where its answer ends", function()
  local head = "HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\n"
  local cut, code = answered(head .. "12345")
  eq(cut, nil, "an answer which was cut off is no answer"); eq(code, "closed")
  eq(truthy(answered(head .. "1234567890", true)).body, "1234567890")
  eq(truthy(answered("HTTP/1.1 200 OK\r\n\r\nall of it")).body, "all of it")
end)

test("sites are chosen by Host", function()
  truthy(truthy(http.get("http://shop.corp.net/")).body:find("corp shop", 1, true))
  truthy(truthy(http.get("http://" .. WEB .. "/")).body:find("default site", 1, true))
end)

test("HEAD, missing pages and bad requests", function()
  local r = truthy(http.request({ url = "http://acme.craft/about.html", method = "HEAD" }))
  eq(r.status, 200); eq(r.body, ""); eq(r.headers["content-length"], "42")
  eq(truthy(http.get("http://acme.craft/missing")).status, 404)

  local function raw(request)
    local conn = truthy(net.connect(WEB, 80))
    truthy(conn:send(request))
    local line = conn:readLine(10)
    conn:close()
    return line
  end
  eq(raw("GET / HTTP/1.1\r\n\r\n"), "HTTP/1.1 400 Bad Request")
  eq(raw("nonsense\r\n\r\n"), "HTTP/1.1 400 Bad Request")
  eq(raw("PUT / HTTP/1.1\r\nHost: acme.craft\r\n\r\n"), "HTTP/1.1 501 Not Implemented")
  eq(raw("POST /upload HTTP/1.1\r\nHost: acme.craft\r\nContent-Length: 99999999\r\n\r\n"),
    "HTTP/1.1 413 Content Too Large")
  eq(raw("GET / HTTP/1.1\r\nHost: acme.craft\r\nX-Big: " .. ("a"):rep(20000) .. "\r\n\r\n"),
    "HTTP/1.1 431 Request Header Fields Too Large")
end)

test("keep-alive serves several requests on one connection", function()
  local conn = truthy(net.connect("acme.craft", 80))
  for _ = 1, 3 do
    truthy(conn:send("GET /about.html HTTP/1.1\r\nHost: acme.craft\r\nConnection: keep-alive\r\n\r\n"))
    eq(conn:readLine(10), "HTTP/1.1 200 OK")
    local length
    repeat
      local line = truthy(conn:readLine(10))
      length = tonumber(line:match("^Content%-Length: (%d+)")) or length
    until line == ""
    eq(#truthy(conn:readExactly(length, 10)), 42)
  end
  conn:close()
end)

test("a form POST reaches the dynamic application", function()
  local posted = truthy(http.post("http://acme.craft/guestbook", { name = "Ada <&>" }))
  eq(posted.status, 200, "redirected to the list")
  truthy(posted.body:find("<li>Ada &lt;&amp;&gt;</li>", 1, true), posted.body)
  truthy(truthy(http.get("http://acme.craft/guestbook")).body:find("Ada", 1, true), "not persisted")
end)

test("a large download arrives intact with a slow reader", function()
  local expected = bytes(200)
  local conn = truthy(net.connect("acme.craft", 80))
  truthy(conn:send("GET /big.bin HTTP/1.1\r\nHost: acme.craft\r\n\r\n"))
  sleep(3) -- the server must stall on the full window meanwhile
  eq(conn:readLine(10), "HTTP/1.1 200 OK")
  repeat until truthy(conn:readLine(10)) == ""
  local body = truthy(conn:readExactly(#expected, 60))
  eq(hash(body), hash(expected))
  conn:close()
  local response = truthy(http.request({ url = "http://acme.craft/big.bin", timeout = 60 }))
  eq(#response.body, #expected); eq(hash(response.body), hash(expected))
  local r, code = http.request({ url = "http://acme.craft/big.bin", maxBytes = 1000 })
  eq(r, nil); eq(code, "too_large")
end)

test("a large upload is held back and arrives intact", function()
  local data = bytes(200)
  local conn = truthy(net.connect("acme.craft", 80))
  truthy(conn:send("POST /upload HTTP/1.1\r\nHost: acme.craft\r\nContent-Length: " .. #data .. "\r\n\r\n"))
  -- Offer more than the window at once: the stack must take only part of it.
  local accepted = truthy(trunkline.send(conn.sid, data))
  truthy(accepted < #data, "no backpressure: " .. accepted)
  truthy(conn:send(data:sub(accepted + 1), 60))
  eq(conn:readLine(30), "HTTP/1.1 200 OK")
  repeat until truthy(conn:readLine(10)) == ""
  conn:close()
  local response = truthy(http.request({ url = "http://acme.craft/upload", method = "POST", body = data,
    timeout = 60 }))
  eq(response.body, #data .. " " .. hash(data))
end)

test("refused, unreachable and unknown destinations give distinct errors", function()
  local conn, code = net.connect(WEB, 81)
  eq(conn, nil); eq(code, "refused")
  conn, code = net.connect("10.200.0.9", 80, 15)
  eq(conn, nil); truthy(code == "no_route" or code == "unreachable", "got " .. tostring(code))
  conn, code = net.connect(GW_EAST:match("^(.*)%.") .. ".200", 80, 15)
  eq(conn, nil); truthy(code == "unreachable" or code == "host_down" or code == "timeout", "got " .. tostring(code))
  local r, httpCode = http.get("http://acme.craft:81/")
  eq(r, nil); eq(httpCode, "refused")
  r, httpCode = http.get("http://gone.acme.craft/")
  eq(r, nil); truthy(httpCode == "no_route" or httpCode == "unreachable", "got " .. tostring(httpCode))
  r, httpCode = http.get("http://no-such-name.craft/")
  eq(r, nil); eq(httpCode, "not_found")
end)

test("path traversal attempts over the wire are refused", function()
  local attempts = {
    "/../secret.txt", "/%2e%2e/%2e%2e/secret.txt", "/..%2f..%2fsecret.txt", "/a/../../../secret.txt",
    "/..\\..\\secret.txt", "/%5c..%5c..%5csecret.txt", "/....//....//secret.txt", "/.../.../secret.txt",
    "/.. /.. /secret.txt", "/%2e%2e%00/secret.txt", "/app/guestbook.lua", "/APP/guestbook.lua",
    "/%61pp/guestbook.lua", "//app//guestbook.lua", "/./app/guestbook.lua", "/app./guestbook.lua",
    "/app%20/guestbook.lua", "/..%252f..%252fsecret.txt",
  }
  for _, path in ipairs(attempts) do
    local conn = truthy(net.connect(WEB, 80))
    truthy(conn:send("GET " .. path:gsub(" ", "%%20") .. " HTTP/1.1\r\nHost: acme.craft\r\n\r\n"))
    local all = {}
    while true do
      local chunk = conn:receive(8192, 10)
      if not chunk then break end
      all[#all + 1] = chunk
    end
    conn:close()
    local text = table.concat(all)
    local status = tonumber(text:match("^HTTP/1%.1 (%d+)"))
    truthy(status == 400 or status == 403 or status == 404, path .. " gave " .. tostring(status))
    truthy(not text:find("TOPSECRET", 1, true) and not text:find("store.open", 1, true), path .. " leaked")
  end
end)

test("the registry protects ownership", function()
  local registry = require("trunkline.registry")
  eq(truthy(registry.check("acme.craft")).available, false)
  eq(truthy(registry.check("free.craft")).available, true)
  local r, code = registry.register("acme.craft")
  eq(r, nil); eq(code, "exists")
  eq(registry.loadKey("acme.craft"), nil, "a refused registration leaves no key")
  truthy(registry.register("mine.craft"))
  truthy(registry.setRecords("mine.craft", { { n = "mine.craft", t = "A", ttl = 60, a = WEB } }))
  truthy(registry.renew("mine.craft"))
  truthy(registry.release("mine.craft"))
  eq(truthy(registry.check("mine.craft")).available, true)
end)

test("challenge login helper verifies only the right password", function()
  local account = truthy(auth.register("correct horse", 1000))
  local nonce = auth.nonce()
  local proof = truthy(auth.respond("correct horse", account.salt, account.iterations, "chat", "acme", "bob", nonce))
  eq(auth.check(account.verifier, "chat", "acme", "bob", nonce, proof), true)
  eq(auth.check(account.verifier, "mail", "acme", "bob", nonce, proof), false)
  local wrong = truthy(auth.respond("wrong", account.salt, account.iterations, "chat", "acme", "bob", nonce))
  eq(auth.check(account.verifier, "chat", "acme", "bob", nonce, wrong), false)
end)

-- Run a program in a pocket-sized window and return everything it printed.
local function run(width, ...)
  local win = window.create(term.current(), 1, 1, width, 200, false)
  local old = term.redirect(win)
  local ok = shell.run(...)
  term.redirect(old)
  local out = {}
  for y = 1, 200 do out[#out + 1] = (win.getLine(y):gsub("%s+$", "")) end
  truthy(ok, "program failed")
  return table.concat(out, "\n")
end

local function contains(text, part)
  truthy(text:find(part, 1, true), "missing '" .. part .. "' in:\n" .. text:gsub("\n+$", ""))
end

test("diagnostic programs report the network", function()
  contains(run(51, "ip"), "eth0 up wired dhcp")
  contains(run(51, "ip"), GW_WEST)
  contains(run(51, "ping", "-c", "2", "acme.craft"), "2 sent, 2 received")
  contains(run(51, "traceroute", WEB), " 2 " .. WEB)
  contains(run(51, "nslookup", "www.acme.craft"), "A " .. WEB)
  contains(run(51, "route"), "0.0.0.0/0")
  contains(run(51, "netstat"), "No open sockets.")
  contains(run(51, "netstat", "-i"), "eth0 up")
  contains(run(26, "domain", "info", "acme.craft"), "expires in:")
  contains(run(26, "nslookup", "nobody.craft"), "[not_found]")
  contains(run(26, "ping", "-c", "1", "nobody.craft"), "Next:")
end)

-- Drive the browser with real input events and read its window.
local function browse(width, height, url, script)
  local win = window.create(term.current(), 1, 1, width, height, false)
  local function screen()
    local out = {}
    for y = 1, height do out[y] = win.getLine(y) end
    return table.concat(out, "\n")
  end
  local ui = {}
  function ui.waitFor(part)
    local deadline = os.clock() + 20
    while not screen():find(part, 1, true) do
      if os.clock() > deadline then error("never showed '" .. part .. "':\n" .. screen(), 0) end
      sleep(0.1)
    end
  end
  function ui.key(key)
    os.queueEvent("key", key, false)
    os.queueEvent("key_up", key)
    sleep(0.1)
  end
  function ui.type(text)
    for c in text:gmatch(".") do os.queueEvent("char", c) end
    sleep(0.1)
  end
  function ui.click(x, y)
    os.queueEvent("mouse_click", 1, x, y)
    sleep(0.1)
  end
  ui.screen = screen
  local old = term.redirect(win)
  local ok, err = pcall(parallel.waitForAny,
    function() shell.run("browser", url) end,
    function()
      script(ui)
      ui.type("q")
      sleep(5)
      error("browser did not quit", 0)
    end)
  term.redirect(old)
  if not ok then error(err, 0) end
end

test("browser: links, back and forward", function()
  browse(51, 19, "acme.craft", function(b)
    b.waitFor("Welcome to Acme")
    b.waitFor("Acme Home")
    b.key(keys.tab)
    b.waitFor("/about.html")
    b.key(keys.enter)
    b.waitFor("We make anvils.")
    b.type("b")
    b.waitFor("Welcome to Acme")
    b.type("f")
    b.waitFor("We make anvils.")
    b.click(1, 1)
    b.waitFor("Welcome to Acme")
    b.click(1, 4) -- the About link
    b.waitFor("We make anvils.")
  end)
end)

test("browser: says what it waits for, and b gives up", function()
  local net = require("trunkline.net")
  local listener = truthy(net.raw().listen(90), "listen")
  local open = #net.raw().sockets()
  browse(26, 20, net.localAddress() .. ":90", function(b)
    b.waitFor("Waiting 2s, b stops")
    b.type("b")
    b.waitFor("You gave up waiting.")
  end)
  -- The abandoned connection is closed; what the listener holds goes with it.
  truthy(#net.raw().sockets() <= open + 1, "sockets " .. #net.raw().sockets())
  net.raw().close(listener)
end)

test("browser: a phone's link says so on a computer", function()
  browse(51, 19, "acme.craft/call.html", function(b)
    b.waitFor("Ring the works")
    b.key(keys.tab)
    b.key(keys.enter)
    b.waitFor("Call 1000 from a phone.")
  end)
end)

test("browser: address bar, form and error pages on a pocket screen", function()
  browse(26, 20, "acme.craft/guestbook", function(b)
    b.waitFor("Guestbook")
    b.key(keys.tab)
    b.type("Grace bq")
    b.key(keys.backspace)
    b.key(keys.backspace)
    b.key(keys.backspace)
    b.waitFor("Name [Grace")
    b.key(keys.enter)
    b.waitFor("* Grace")
    b.type("g")
    b.key(keys.delete)
    b.type("nowhere.craft")
    b.key(keys.enter)
    b.waitFor("Server not found")
    b.type("b")
    b.waitFor("* Grace")
    b.type("g")
    b.key(keys.delete)
    b.type(WEB .. ":81")
    b.key(keys.enter)
    b.waitFor("Connection refused")
    b.type("g")
    b.key(keys.delete)
    b.type("acme.craft/missing")
    b.key(keys.enter)
    b.waitFor("404 Not Found")
  end)
end)

test("domain records are managed from the command line", function()
  local registry = require("trunkline.registry")
  run(51, "domain", "register", "tool.craft")
  run(51, "domain", "set", "tool.craft", "@", "A", WEB)
  run(51, "domain", "add", "tool.craft", "@", "MX", "5", "mail")
  run(51, "domain", "set", "tool.craft", "note", "TXT", "two", "words")
  eq(#truthy(registry.info("tool.craft")).records, 3)
  contains(run(51, "domain", "records", "tool.craft"), "note.tool.craft TXT two words")
  eq(truthy(dns.resolveHost("tool.craft")), WEB)
  run(51, "domain", "unset", "tool.craft", "note")
  eq(#truthy(registry.info("tool.craft")).records, 2)
  contains(run(51, "domain", "set", "tool.craft", "@", "A", "999.0.0.1"), "[invalid]")
  run(51, "domain", "release", "tool.craft")
  eq(truthy(registry.check("tool.craft")).available, true)
end)

test("ip renew and static route changes", function()
  contains(run(51, "ip", "renew", "eth0"), "OK")
  truthy(net.wait(function() return net.localAddress() ~= nil, true end, 15), "no lease after renew")
  contains(run(51, "route", "add", "10.77.0.0/16", GW_WEST), "OK")
  contains(run(51, "route"), "10.77.0.0/16 via " .. GW_WEST)
  contains(run(51, "route", "add", "10.77.0.0/16", GW_WEST), "[exists]")
  contains(run(51, "route", "del", "10.77.0.0/16"), "OK")
  contains(run(51, "route", "del", "10.77.0.0/16"), "[not_found]")
end)

test("several requests are served at once", function()
  local results, jobs = {}, {}
  for i = 1, 6 do
    jobs[i] = function() results[i] = truthy(http.get("http://acme.craft/about.html?n=" .. i)).status end
  end
  parallel.waitForAll(table.unpack(jobs))
  for i = 1, 6 do eq(results[i], 200) end
end)

test("webd init makes a working site and Ctrl+T stops it", function()
  run(51, "webd", "init")
  local mine = truthy(net.localAddress())
  local win = window.create(term.current(), 1, 1, 51, 19, false)
  local old = term.redirect(win)
  local page, greeting
  local ok, err = pcall(parallel.waitForAny,
    function() shell.run("webd") end,
    function()
      page = truthy(http.get("http://" .. mine .. "/"))
      greeting = truthy(http.post("http://" .. mine .. "/hello", { name = "<Bo>" }))
      os.queueEvent("terminate")
      sleep(5)
      error("webd did not stop", 0)
    end)
  term.redirect(old)
  truthy(ok, tostring(err))
  truthy(page.body:find("It works", 1, true))
  truthy(greeting.body:find("Hello &lt;Bo&gt;", 1, true), greeting.body)
  local r, code = http.get("http://" .. mine .. "/")
  eq(r, nil); eq(code, "refused")
end)

test("no sockets are left behind", function()
  sleep(1)
  eq(#trunkline.sockets(), 0, textutils.serialise(trunkline.sockets()))
end)
