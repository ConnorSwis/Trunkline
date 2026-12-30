-- The site side of confirming on the phone: texts, answers, keys, expiry, taking once, the webd and app paths and
-- the desk. The phone here is a few lines of Lua which signs as the cellphone does.
local confirm = require("trunkline.confirm")
local http = require("trunkline.http")
local json = require("trunkline.json")
local store = require("trunkline.store")

local c = trunkline.crypto
local HOST = "bank.craft"

local function phone()
  local seed, public = c.ed25519KeyPair()
  return { seed = seed, key = c.toHex(public) }
end

local function fresh(name)
  fs.delete("/confirm-" .. name)
  return assert(confirm.new("/confirm-" .. name, { host = HOST }))
end

local function exchange(handle, method, id, body, extra)
  local response = { status = 200, headers = {} }
  function response:setHeader(k, v) self.headers[k] = v end
  function response:send(text) self.body = text end
  local request = { method = method, path = confirm.PATH .. id, body = body, remoteAddress = "10.0.0.5",
    secure = true, host = HOST }
  for k, v in pairs(extra or {}) do request[k] = v end
  eq(handle(request, response), true, "handled")
  return json.decode(response.body), response.status
end

local function call(a, method, id, body, extra)
  return exchange(function(q, r) return a:handle(q, r) end, method, id, body, extra)
end

-- What the phone posts after showing `shown`; over replaces parts of what is signed or sent.
local function answer(p, id, shown, word, over)
  over = over or {}
  local message = confirm.message(over.host or HOST, over.id or id, over.answer or word, shown.expires,
    over.text or shown.text)
  return json.encode({ v = 1, id = id, answer = word, key = p.key, sig = c.toHex(c.ed25519Sign(p.seed, message)) })
end

local function get(a, id)
  local reply = call(a, "GET", id)
  eq(reply.ok, true, "get: " .. tostring(reply.code))
  return reply
end

test("the signed bytes are the ones the phone signs (the vector shared with the phone)", function()
  local proof = { host = "bank.craft", id = "0123456789abcdef0123456789abcdef", answer = "yes",
    expires = 1798300800000, text = "Pay 25 to shop.craft\nFrom account: alex\nNote: caf\195\169, 3 \226\130\172",
    key = "03a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b8",
    sig = "19efa8142b6b8cb66bd5b044075aed504cfa12dd42644dac5343e9afff89a64c074bc34d8021e37b97ab86cc05089cd8729a86d26f368224156f4ea092317306" }
  local bytes = confirm.message(proof.host, proof.id, proof.answer, proof.expires, proof.text)
  eq(c.toHex(bytes), "7472756e6b6c696e652d636f6e6669726d2d76310a62616e6b2e63726166740a303132333435363738396162636465663031"
    .. "32333435363738396162636465660a7965730a313739383330303830303030300a50617920323520746f2073686f702e6372616674"
    .. "0a46726f6d206163636f756e743a20616c65780a4e6f74653a20636166c3a92c203320e282ac")
  local seed = {}
  for i = 0, 31 do seed[#seed + 1] = string.char(i) end
  eq(c.toHex(c.ed25519Sign(table.concat(seed), bytes)), proof.sig)
  eq(confirm.verify(proof), true)
  eq(confirm.verify(proof, proof.key), true)
  eq(select(2, confirm.verify(proof, ("0"):rep(64))), "wrong_key")
  proof.answer = "no"
  eq(select(2, confirm.verify(proof)), "bad_signature")
end)

test("a text is refused, never cleaned", function()
  local good = { "x", ("\195\169"):rep(500), ("\n"):rep(11), "Caf\195\169 \226\130\172 \240\159\152\128" }
  for i, text in ipairs(good) do eq(confirm.checkText(text), true, "good " .. i) end
  local bad = { "", ("x"):rep(501), ("\n"):rep(12), "a\tb", "a\rb", "a\0b", "a\127", "a\194\133", "\194\167c",
    "a\226\128\139b", "a\226\128\174b", "a\226\129\166b", "\239\187\191a", "a\226\128\168b", "a\239\184\143",
    "a\243\160\129\129", "\255" }
  local a = fresh("text")
  for i, text in ipairs(bad) do
    eq(confirm.checkText(text), nil, "bad " .. i)
    eq(select(2, a:ask(text)), "invalid", "ask " .. i)
  end
  for _, options in ipairs({ { key = "ab" }, { seconds = 9 }, { seconds = 601 }, { next = "//evil.craft" },
      { next = "http://evil.craft" }, { next = "/a b" } }) do
    eq(select(2, a:ask("x", options)), "invalid", textutils.serialise(options))
  end
end)

test("asked, shown as written, answered once and taken once", function()
  local a, p = fresh("ask"), phone()
  local text = "Pay 5\ncaf\195\169 \240\159\152\128"
  local id, link = a:ask(text, { next = "/done" })
  eq(#id, 32); eq(link, "trunkline:confirm?id=" .. id)
  eq((a:result(id)), "pending")
  eq(select(2, a:take(id)), "pending")
  -- Outside the basic plane the JSON is a surrogate pair, which the phone reads; computers do not join it.
  local response = { headers = {}, setHeader = function() end, send = function(self, body) self.body = body end }
  a:handle({ method = "GET", path = confirm.PATH .. id, secure = true, remoteAddress = "10.0.0.5" }, response)
  truthy(response.body:lower():find("\\ud83d\\ude00", 1, true), response.body)
  local shown = get(a, id)
  shown.text = text
  eq(shown.v, 1); eq(shown.id, id)
  truthy(shown.expires > os.epoch("utc") + 290000 and shown.expires <= os.epoch("utc") + 300000, "five minutes")
  local body = answer(p, id, shown, "yes")
  local reply = call(a, "POST", id, body)
  eq(reply.ok, true, tostring(reply.code)); eq(reply.next, "/done")
  local again, status = call(a, "POST", id, body)
  eq(again.code, "answered", "replayed"); eq(status, 409)
  eq(call(a, "POST", id, answer(phone(), id, shown, "no")).code, "answered")
  eq(call(a, "GET", id).code, "answered")
  local state, proof = a:result(id)
  eq(state, "yes"); eq(proof.host, HOST); eq(proof.text, text); eq(proof.key, p.key)
  eq(confirm.verify(proof, p.key), true)
  eq(a:take(id).sig, proof.sig)
  eq(select(2, a:take(id)), "used_up")
  eq(select(2, assert(confirm.new("/confirm-ask", { host = HOST })):take(id)), "used_up", "also another object")
end)

test("no is kept, and is never taken", function()
  local a, p = fresh("no"), phone()
  local id = a:ask("Open the door?")
  eq(call(a, "POST", id, answer(p, id, get(a, id), "no")).ok, true)
  eq((a:result(id)), "no")
  eq(select(2, a:take(id)), "no")
end)

test("a signature over anything else is refused", function()
  local a, p = fresh("sig"), phone()
  local id = a:ask("Pay 1")
  local shown = get(a, id)
  for _, over in ipairs({ { text = "Pay 9" }, { host = "evil.craft" }, { answer = "no" }, { id = ("0"):rep(32) } }) do
    eq(call(a, "POST", id, answer(p, id, shown, "yes", over)).code, "bad_signature", textutils.serialise(over))
  end
  local other = a:ask("Pay 1")
  eq(call(a, "POST", other, answer(p, id, shown, "yes")).code, "invalid", "another request's answer")
  eq((a:result(id)), "pending")
end)

test("with a key only that phone can answer", function()
  local a, mine, thief = fresh("key"), phone(), phone()
  local id = a:ask("Pay", { key = mine.key })
  local shown = get(a, id)
  local reply, status = call(a, "POST", id, answer(thief, id, shown, "yes"))
  eq(reply.code, "wrong_key"); eq(status, 403)
  eq(call(a, "POST", id, answer(mine, id, shown, "yes")).ok, true)
end)

test("expired requests take no answer, and are forgotten after an hour", function()
  local a, p = fresh("late"), phone()
  local id = a:ask("Pay", { seconds = 10 })
  local shown = get(a, id)
  local record = store.readTable("/confirm-late/" .. id)
  record.expires = os.epoch("utc") - 1
  store.writeTable("/confirm-late/" .. id, record)
  eq(call(a, "GET", id).code, "expired")
  eq(call(a, "POST", id, answer(p, id, shown, "yes")).code, "expired")
  eq((a:result(id)), "expired")
  eq((a:result(("0"):rep(32))), "expired")
  eq((a:result("../x")), "expired")
  record.expires = os.epoch("utc") - (confirm.KEEP_SECONDS + 1) * 1000
  store.writeTable("/confirm-late/" .. id, record)
  a:ask("next")
  eq(fs.exists("/confirm-late/" .. id), false)
end)

test("what nobody answered goes at the next ask, an answer stays", function()
  local a, p = fresh("sweep"), phone()
  local left, answered = a:ask("Pay", { seconds = 10 }), a:ask("Pay", { seconds = 10 })
  eq(call(a, "POST", answered, answer(p, answered, get(a, answered), "yes")).ok, true)
  for _, id in ipairs({ left, answered }) do
    local record = store.readTable("/confirm-sweep/" .. id)
    record.expires = os.epoch("utc") - 1
    store.writeTable("/confirm-sweep/" .. id, record)
  end
  a:ask("next")
  eq(fs.exists("/confirm-sweep/" .. left), false)
  eq((a:result(answered)), "yes")
end)

test("eight wait for one key, 256 in all", function()
  local a, key = fresh("many"), ("a"):rep(64)
  for _ = 1, confirm.PER_KEY do truthy(a:ask("x", { key = key })) end
  eq(select(2, a:ask("x", { key = key })), "limit")
  for _ = confirm.PER_KEY + 1, confirm.MAX_PENDING do assert(a:ask("x")) end
  eq(select(2, a:ask("x")), "limit")
end)

test("256 answered are kept, the oldest go first, never an untaken yes of the last hour", function()
  local a = fresh("cap")
  local now = os.epoch("utc")
  local function put(n, state, at, taken)
    local id = ("%032x"):format(n)
    assert(store.writeTable("/confirm-cap/" .. id, { state = state, text = "x", expires = at + 300000, answered = at,
      taken = taken }))
    return id
  end
  local untaken = put(1, "yes", now - 60000)
  local taken = put(2, "yes", now - 50000, true)
  local no = put(3, "no", now - 40000)
  for n = 4, confirm.MAX_ANSWERED + 1 do put(n, "no", now - 1000) end
  a:ask("next")
  eq(fs.exists("/confirm-cap/" .. untaken), true, "the oldest of all, but a yes nobody has taken")
  eq(fs.exists("/confirm-cap/" .. taken), false, "the oldest which may go")
  eq(fs.exists("/confirm-cap/" .. no), true)
  eq(#fs.list("/confirm-cap"), confirm.MAX_ANSWERED + 1, "256 answered and the new request")
  -- An answer itself makes room too.
  local p, id = phone(), a:ask("one more")
  eq(call(a, "POST", id, answer(p, id, get(a, id), "no")).ok, true)
  eq(fs.exists("/confirm-cap/" .. no), false)
  eq((a:result(id)), "no")
  eq((a:result(untaken)), "yes")
end)

test("only https, only GET and POST, only its own paths, not too often", function()
  local a = fresh("paths")
  local id = a:ask("x")
  eq(a:handle({ path = "/", method = "GET" }, {}), false)
  eq(select(2, call(a, "GET", id, nil, { secure = false })), 403)
  eq(select(2, call(a, "PUT", id)), 405)
  eq(select(2, call(a, "GET", "nothing")), 404)
  eq(call(a, "POST", id, "junk").code, "invalid")
  local last
  for _ = 1, 40 do last = call(a, "GET", id) end
  eq(last.code, "rate_limited")
  eq(select(2, confirm.new("/x", { host = "10.0.0.1" })), "invalid")
  eq(select(2, confirm.new("/x")), "invalid")
end)

local function write(path, text)
  local h = fs.open(path, "w")
  h.write(text)
  h.close()
end

local function ask(site, method, path, body, secure)
  local request = { method = method, path = path, body = body or "", queryString = "", headers = {},
    host = HOST, secure = secure ~= false or nil, remoteAddress = "10.0.0.5" }
  return site:process(request)
end

local function server(root, extra)
  local config = { root = root, secure = true }
  for k, v in pairs(extra or {}) do config[k] = v end
  local site = http.server({ sites = { [HOST] = config }, rate = false })
  -- No certificate is stored here: the site is served as a secure one.
  site.certName = nil
  return site
end

test("webd gives the phone's calls to app/confirm.lua or app/_site.lua, and a missing manifest too", function()
  fs.makeDir("/w1/app")
  write("/w1/app/confirm.lua", [[return function(request, response) response:write("confirm ", request.path) end]])
  write("/w1/app/notify.lua", [[return function(request, response) response:write("notify ", request.path) end]])
  local site = server("/w1")
  local id = ("a"):rep(32)
  eq(ask(site, "GET", confirm.PATH .. id).body, "confirm " .. confirm.PATH .. id)
  eq(ask(site, "POST", confirm.PATH .. id, "{}").body, "confirm " .. confirm.PATH .. id)
  eq(ask(site, "GET", "/.well-known/trunkline-app.json").body, "notify /.well-known/trunkline-app.json")
  eq(ask(site, "GET", "/.trunkline/confirm/../secret").status, 403, "nothing else hidden opens")
  eq(ask(site, "GET", "/.trunkline/approve/link").status, 403)
  fs.makeDir("/w2/app")
  write("/w2/app/_site.lua", [[return function(request, response) response:write("all ", request.path) end]])
  eq(ask(server("/w2"), "GET", "/.well-known/trunkline-app.json").body, "all /.well-known/trunkline-app.json")
  write("/w2/trunkline-app.json", "{}")
  eq(ask(server("/w2"), "GET", "/.well-known/trunkline-app.json").body, "{}", "a file comes first")
  fs.makeDir("/w3")
  eq(ask(server("/w3"), "GET", "/.well-known/trunkline-app.json").status, 404)
end)

test("mount puts the calls on a server of your own", function()
  local a, p = fresh("mount"), phone()
  local site = server("/w3", { handlers = a:mount({}) })
  local id = a:ask("x")
  local shown = json.decode(ask(site, "GET", confirm.PATH .. id).body)
  eq(shown.text, "x")
  eq(json.decode(ask(site, "POST", confirm.PATH .. id, answer(p, id, shown, "yes")).body).ok, true)
  eq((a:result(id)), "yes")
end)

test("a trunkline.app answers the phone itself, without a session or form token", function()
  fs.makeDir("/w4/app")
  write("/w4/app/_site.lua", [[
    local app = require("trunkline.app").new({ name = "c4", data = "/srv/c4", members = false })
    app:get("/ask", function(c) return (select(2, c.app:confirm():ask("Vote for Ada?"))) end)
    return app:handler()]])
  local site, p = server("/w4"), phone()
  local link = ask(site, "GET", "/ask").body
  local id = link:match("^trunkline:confirm%?id=(%x+)$")
  truthy(id, link)
  local shown = json.decode(ask(site, "GET", confirm.PATH .. id).body)
  eq(shown.text, "Vote for Ada?")
  eq(json.decode(ask(site, "POST", confirm.PATH .. id, answer(p, id, shown, "yes")).body).ok, true)
  local state, proof = confirm.new("/srv/c4/confirm", { host = HOST }):result(id)
  eq(state, "yes"); eq(proof.host, HOST)
end)

test("the desk confirms on the phone, keeps the key for the person and fails closed", function()
  local pages = require("ownerdesk.deskpages")
  local desk = require("ownerdesk.desk")
  local web = require("trunkline.web")
  assert(store.writeTable("/etc/desk.cfg", { remote = true, approvals = true, data = "/srv/cdesk" }))
  assert(web.users("/srv/cdesk/users"):register("boss", "secret99"))
  local done = 0
  desk.publish({ id = "toy", title = "Toy", view = function()
    return { lists = { { actions = { "wipe" }, rows = {} } } }
  end, actions = { wipe = { label = "Wipe", confirm = "Sure?", run = function() done = done + 1 return "Wiped." end } } })
  local cookies, last = {}, nil
  local function visit(method, path, form)
    local out = { body = "", status = 200, headers = {} }
    local response = { secure = true,
      setCookie = function(_, name, value) cookies[name] = value end,
      setHeader = function(_, name, value) out.headers[name] = value end,
      write = function(_, ...) out.body = out.body .. table.concat({ ... }) end,
      send = function(_, text) out.body = text end,
      redirect = function(_, to) out.to = to end }
    local request = { method = method, path = path, secure = true, host = HOST, query = {}, form = form or {},
      cookies = cookies, remoteAddress = "10.0.0.5", body = "" }
    pages.handle(request, response)
    last = out
    return out
  end
  local token = visit("GET", "/desk").body:match('name="_token" value="(%x+)"')
  visit("POST", "/desk/signin", { _token = token, name = "boss", password = "secret99" })
  token = visit("GET", "/desk/phone").body and last.body:match('name="_token" value="(%x+)"')
  token = token or visit("GET", "/desk/s/toy").body:match('name="_token" value="(%x+)"')
  local function wipe()
    token = visit("GET", "/desk/s/toy/wipe").body:match('name="_token" value="(%x+)"')
    eq(visit("POST", "/desk/s/toy/wipe", { _token = token }).to, "/desk/wait")
    return visit("GET", "/desk/wait").body:match("trunkline:confirm%?id=(%x+)")
  end
  local function tap(p, id)
    local serve = function(q, r) pages.confirm(q, r) return true end
    local shown = exchange(serve, "GET", id)
    truthy(shown.text:find("Wipe?\nToy", 1, true), shown.text)
    return (exchange(serve, "POST", id, answer(p, id, shown, "yes")))
  end
  local mine, other = phone(), phone()
  local id = wipe()
  truthy(last.body:find("Open the desk app on your phone", 1, true))
  eq(done, 0, "nothing without the phone")
  local reply = tap(mine, id)
  eq(reply.ok, true); eq(reply.next, "/desk/wait")
  eq(visit("GET", "/desk/wait").to, "/desk/s/toy")
  eq(done, 1)
  id = wipe()
  eq(tap(other, id).code, "wrong_key")
  eq(tap(mine, id).ok, true)
  visit("GET", "/desk/wait")
  eq(done, 2)
  local keys = store.readTable("/srv/cdesk/keys")
  keys["desk:boss"].uid = "a0000000000000009"
  store.writeTable("/srv/cdesk/keys", keys)
  id = wipe()
  eq(tap(other, id).ok, true, "a successor to the name has no key: theirs is new")
  visit("GET", "/desk/wait")
  eq(store.readTable("/srv/cdesk/keys")["desk:boss"].key, other.key)
  -- The password alone does not take the phone away while the phone confirms.
  local page = visit("GET", "/desk/phone").body
  eq(page:find("Forget my phone", 1, true), nil)
  token = page:match('name="_token" value="(%x+)"') or token
  visit("POST", "/desk/phone", { _token = token, forget = "1" })
  eq(store.readTable("/srv/cdesk/keys")["desk:boss"].key, other.key)
  assert(store.writeTable("/etc/desk.cfg", { remote = true, data = "/srv/cdesk" }))
  token = visit("GET", "/desk/phone").body:match('name="_token" value="(%x+)"')
  visit("POST", "/desk/phone", { _token = token, forget = "1" })
  eq(store.readTable("/srv/cdesk/keys")["desk:boss"], nil, "at the console approvals off, then forgotten")
  desk.unpublish("toy")
  fs.delete("/etc/desk.cfg")
end)

test("the values typed at the desk are on the sheet, long ones visibly cut, and what does not fit is not done", function()
  local pages = require("ownerdesk.deskpages")
  local desk = require("ownerdesk.desk")
  local web = require("trunkline.web")
  assert(store.writeTable("/etc/desk.cfg", { remote = true, approvals = true, data = "/srv/vdesk" }))
  assert(web.users("/srv/vdesk/users"):register("boss", "secret99"))
  local got
  local fields = { { name = "amount", label = "Amount" }, { name = "note", label = "Note", max = 400 },
    { name = "pw", label = "Password", type = "password" } }
  for i = 1, 6 do fields[#fields + 1] = { name = "extra" .. i, label = "Extra " .. i, max = 100 } end
  desk.publish({ id = "till", title = "Till", view = function() return { lists = { { actions = { "pay" }, rows = {} } } } end,
    actions = { pay = { label = "Pay", confirm = "Pay?", fields = fields, run = function(values) got = values return "Paid." end } } })
  local cookies = {}
  local function visit(method, path, form)
    local out = { body = "" }
    local response = { setCookie = function(_, name, value) cookies[name] = value end,
      setHeader = function() end,
      write = function(_, ...) out.body = out.body .. table.concat({ ... }) end,
      send = function(_, text) out.body = text end,
      redirect = function(_, to) out.to = to end }
    pages.handle({ method = method, path = path, secure = true, host = HOST, query = {}, form = form or {},
      cookies = cookies, remoteAddress = "10.0.0.5", body = "" }, response)
    return out
  end
  local token = visit("GET", "/desk").body:match('name="_token" value="(%x+)"')
  visit("POST", "/desk/signin", { _token = token, name = "boss", password = "secret99" })
  token = visit("GET", "/desk/s/till/pay").body:match('name="_token" value="(%x+)"')
  local function pay(form)
    form._token = token
    return visit("POST", "/desk/s/till/pay", form).to
  end
  eq(pay({ amount = "25", note = ("n"):rep(300), pw = "hunter22" }), "/desk/wait")
  local id = visit("GET", "/desk/wait").body:match("trunkline:confirm%?id=(%x+)")
  local serve = function(q, r) pages.confirm(q, r) return true end
  local text = exchange(serve, "GET", id).text
  truthy(text:find("Pay?\nTill\nAmount: 25\nNote: " .. ("n"):rep(70) .. "... [300 characters in all]\n", 1, true), text)
  truthy(text:find("Password: (not shown)", 1, true), text)
  eq(text:find("hunter22", 1, true), nil)
  local form = { amount = "1" }
  for i = 1, 6 do form["extra" .. i] = ("e"):rep(100) end
  eq(pay(form), "/desk/s/till")
  local page = visit("GET", "/desk/s/till").body
  truthy(page:find("does not fit", 1, true), page)
  eq(got, nil, "nothing was done")
  desk.unpublish("till")
  fs.delete("/etc/desk.cfg")
end)

test("mounting the desk makes what a phone needs to install it", function()
  local made = assert(require("ownerdesk.deskpages").mount("/w5"))
  eq(#made, 3)
  eq(json.decode(ask(server("/w5"), "GET", "/.well-known/trunkline-app.json").body).start, "/desk")
  eq(#assert(require("ownerdesk.deskpages").mount("/w5")), 0)
end)
