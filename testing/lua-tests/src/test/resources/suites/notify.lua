-- The site side of web app notices: the manifest, subscriptions, account codes, signatures, counters, queues and
-- limits. The phone here is a few lines of Lua which signs as the cellphone does.
local notify = require("trunkline.notify")
local json = require("trunkline.json")

local c = trunkline.crypto
local HOST = "shop.craft"

local function phone()
  local seed, public = c.ed25519KeyPair()
  return { seed = seed, key = c.toHex(public), counter = 0, address = "10.0.0.5" }
end

local function fresh(name, options)
  fs.delete("/notify-" .. name)
  options = options or {}
  options.host, options.name = HOST, options.name or "The Shop"
  return assert(notify.new("/notify-" .. name, options))
end

local function call(n, path, method, body, address, secure)
  local response = { status = 200, headers = {} }
  function response:setHeader(k, v) self.headers[k] = v end
  function response:send(text) self.body = text end
  local request = { method = method, path = path, body = body, remoteAddress = address or "10.0.0.5",
    secure = secure ~= false }
  local handled = n:handle(request, response)
  if not handled then return nil end
  return json.decode(response.body), response.status
end

local function post(n, op, message, address)
  return call(n, notify.PATH .. op, "POST", json.encode(message), address)
end

local function subscribe(n, p, code, address)
  local text = notify.message(HOST, "subscribe", 0, (code or "") .. "\n" .. p.key)
  local reply, status = post(n, "subscribe", { code = code, key = p.key, sig = c.toHex(c.ed25519Sign(p.seed, text)) },
    address or p.address)
  if reply.ok then p.link = reply.link end
  return reply, status
end

local function signed(n, p, op, body, options)
  options = options or {}
  local text = next(body) == nil and "{}" or json.encode(body)
  local counter = options.counter
  if not counter then
    p.counter = p.counter + 1
    counter = p.counter
  end
  local sig = c.toHex(c.ed25519Sign(p.seed, notify.message(options.host or HOST, op, counter, text)))
  return post(n, op, { link = options.link or p.link, counter = counter, body = text, sig = sig }, p.address)
end

local function pending(n, p, ack)
  local reply = signed(n, p, "pending", ack and { ack = ack } or {})
  eq(reply.ok, true, "pending: " .. tostring(reply.code))
  return reply
end

test("the manifest says what the app is, and only over https", function()
  local n = fresh("manifest", { version = "1.2", icon = "/i.nfp", start = "/app" })
  local m, status = call(n, notify.MANIFEST, "GET", "")
  eq(status, 200)
  eq(m.manifest, 1)
  eq(m.name, "The Shop")
  eq(m.version, "1.2")
  eq(m.icon, "/i.nfp")
  eq(m.start, "/app")
  eq(m.permissions[1], "notify")
  eq(select(2, call(n, notify.MANIFEST, "GET", "", nil, false)), 403)
  eq(call(n, "/other", "GET", ""), nil, "not ours")
  local quiet = fresh("quiet", { notices = false })
  eq(#call(quiet, notify.MANIFEST, "GET", "").permissions, 0)
  eq(subscribe(quiet, phone()).code, "denied")
end)

test("an app may ask for calls, texts and contacts besides notices", function()
  local asks = { "calls", "texts", "contacts" }
  local n = fresh("phone", { version = "1", permissions = asks })
  local m = call(n, notify.MANIFEST, "GET", "")
  -- The file which the phone's own parser reads in PhoneToolsTest: the same fields and values.
  local expected = json.decode(MANIFEST)
  for key, value in pairs(expected) do
    if key ~= "permissions" then eq(m[key], value, key) end
  end
  for key in pairs(m) do truthy(expected[key] ~= nil, "unexpected field " .. key) end
  eq(table.concat(m.permissions, " "), table.concat(expected.permissions, " "))
  -- A name given twice is asked once; without notices only the phone's permissions are asked.
  local quiet = fresh("phonequiet", { notices = false, permissions = { "texts", "texts" } })
  eq(table.concat(call(quiet, notify.MANIFEST, "GET", "").permissions, " "), "texts")
  for i, bad in ipairs({ "calls", { "notify" }, { "notices" }, { "camera" }, { calls = true }, { "calls", 1 } }) do
    local made, code = notify.new("/notify-bad" .. i, { host = HOST, permissions = bad })
    eq(made, nil, "bad " .. i)
    eq(code, "invalid", "bad " .. i)
  end
end)

test("bad options are refused", function()
  for _, options in ipairs({ { host = "10.0.0.1" }, { host = HOST, name = ("x"):rep(25) },
      { host = HOST, icon = "//evil/i.nfp" }, { host = HOST, start = "http://x" } }) do
    eq((notify.new("/notify-bad", options)), nil)
  end
end)

test("anyone may subscribe for broadcasts, and only new ones arrive", function()
  local n = fresh("broadcast")
  assert(n:broadcast({ title = "Before" }))
  local p = phone()
  eq(subscribe(n, p).ok, true)
  eq(#pending(n, p).notices, 0, "nothing from before")
  local id = assert(n:broadcast({ title = "Sale", body = "Today", path = "/sale" }))
  local reply = pending(n, p)
  eq(#reply.notices, 1)
  eq(reply.notices[1].seq, id)
  eq(reply.notices[1].title, "Sale")
  eq(reply.notices[1].path, "/sale")
  eq(#pending(n, p).notices, 1, "until acknowledged")
  eq(#pending(n, p, id).notices, 0)
end)

test("a code ties a phone to an account", function()
  local n, p, other = fresh("code"), phone(), phone()
  other.address = "10.0.0.6"
  local code = assert(n:code("a0000000000000001"))
  truthy(code:match("^[A-HJ-NP-Z2-9]+$") and #code == 8, "code")
  eq(subscribe(n, p, code).ok, true)
  eq(subscribe(n, other, code).code, "code", "used up")
  eq(subscribe(n, other).ok, true, "without a code")
  local accounts = 0
  for _, sub in ipairs(n:subscribers()) do
    if sub.account then
      eq(sub.account, "a0000000000000001")
      accounts = accounts + 1
    end
  end
  eq(accounts, 1)
  local id = assert(n:send("a0000000000000001", { title = "Ready" }))
  eq(#pending(n, p).notices, 1)
  eq(#pending(n, other).notices, 0)
  eq(pending(n, p).notices[1].seq, id)
  eq(select(2, n:send("nobody", { title = "x" })), "not_found")
end)

test("an existing subscription takes a code, and loses what was for another account", function()
  local n, p = fresh("account"), phone()
  subscribe(n, p, assert(n:code("alex")))
  assert(n:send("alex", { title = "For alex" }))
  eq(signed(n, p, "subscribe", { code = assert(n:code("sam")) }).ok, true)
  eq(n:subscribers()[1].account, "sam")
  eq(#pending(n, p).notices, 0)
end)

test("a wrong signature or a repeated counter is refused", function()
  local n, p = fresh("replay"), phone()
  subscribe(n, p)
  eq(signed(n, p, "pending", {}, { counter = 10 }).ok, true)
  eq(signed(n, p, "pending", {}, { counter = 10 }).code, "replay")
  eq(signed(n, p, "pending", {}, { counter = 11, host = "evil.craft" }).code, "bad_signature")
  local thief = phone()
  thief.link = p.link
  eq(signed(n, thief, "pending", {}, { counter = 11 }).code, "bad_signature")
  local bad = phone()
  local reply = post(n, "subscribe", { key = bad.key, sig = string.rep("0", 128) }, bad.address)
  eq(reply.code, "bad_signature")
end)

test("unsubscribing and revoking end it", function()
  local seen = {}
  local events = { emit = function(_, kind, data) seen[#seen + 1] = kind .. ":" .. tostring(data.reason) end }
  local n, p, q = fresh("end", { events = events }), phone(), phone()
  q.address = "10.0.0.7"
  subscribe(n, p, assert(n:code("alex")))
  subscribe(n, q)
  eq(signed(n, q, "unsubscribe", {}).ok, true)
  eq(n:revoke("alex"), 1)
  local reply, status = signed(n, p, "pending", {})
  eq(reply.code, "revoked")
  eq(status, 403)
  eq(select(2, n:revoke("alex")), "not_found")
  eq(table.concat(seen, " "),
    "app.subscribed:nil app.subscribed:nil app.unsubscribed:phone app.unsubscribed:revoked")
end)

test("state survives a restart", function()
  local n, p = fresh("restart"), phone()
  subscribe(n, p, assert(n:code("alex")))
  local id = assert(n:send("alex", { title = "Kept" }))
  local again = assert(notify.new("/notify-restart", { host = HOST }))
  eq(pending(again, p).notices[1].seq, id)
  truthy(assert(again:send("alex", { title = "Next" })) > id, "numbers only grow")
end)

test("a damaged state is left alone", function()
  fs.delete("/notify-damaged")
  local handle = fs.open("/notify-damaged/state", "w")
  handle.write("not a table")
  handle.close()
  eq(select(2, notify.new("/notify-damaged", { host = HOST })), "invalid")
  eq(fs.getSize("/notify-damaged/state"), 11)
end)

test("eight waiting notices for a phone, none dropped", function()
  local n, p = fresh("full"), phone()
  subscribe(n, p, assert(n:code("alex")))
  n.perSubscriber = require("trunkline.limit").new(100, 60)
  for i = 1, 8 do assert(n:send("alex", { title = "n" .. i })) end
  eq(select(2, n:send("alex", { title = "n9" })), "limit")
  local reply = pending(n, p)
  eq(#reply.notices, 8)
  eq(reply.notices[1].title, "n1")
  eq(reply.more, false)
  pending(n, p, reply.notices[8].seq)
  truthy(n:send("alex", { title = "n9" }))
end)

test("rates: ten sends a minute to a phone, three broadcasts an hour", function()
  local n, p = fresh("rate"), phone()
  subscribe(n, p, assert(n:code("alex")))
  local last = 0
  for _ = 1, 10 do
    local id = assert(n:send("alex", { title = "x" }))
    pending(n, p, id)
    last = id
  end
  eq(select(2, n:send("alex", { title = "x" })), "rate_limited")
  for _ = 1, 3 do assert(n:broadcast({ title = "b" })) end
  eq(select(2, n:broadcast({ title = "b" })), "rate_limited")
end)

test("the oldest broadcast gives way, and replies hold eight", function()
  local n, p = fresh("rotate"), phone()
  subscribe(n, p)
  n.broadcasts = require("trunkline.limit").new(100, 3600)
  for i = 1, 22 do assert(n:broadcast({ title = "b" .. i })) end
  local reply = pending(n, p)
  eq(#reply.notices, 8)
  eq(reply.notices[1].title, "b3")
  eq(reply.more, true)
end)

test("expired notices are gone", function()
  local n, p = fresh("expiry"), phone()
  subscribe(n, p, assert(n:code("alex")))
  assert(n:send("alex", { title = "Short", ttl = 1 }))
  for _, sub in pairs(n.state.subs) do sub.queue[1].expires = os.epoch("utc") - 1 end
  eq(#pending(n, p).notices, 0)
end)

test("what a notice may hold", function()
  local n = fresh("notice")
  for _, notice in ipairs({ { title = "" }, { title = "   " }, { title = ("x"):rep(41) },
      { title = "a", body = ("x"):rep(121) }, { title = "a", path = "//evil.craft/" },
      { title = "a", path = "http://evil.craft" }, { title = "a", ttl = 700000 }, { title = "a\nb" } }) do
    eq(select(2, n:broadcast(notice)), "invalid", textutils.serialise(notice))
  end
end)

test("a full house makes room only from the long silent", function()
  local n = fresh("house")
  local time = os.epoch("utc")
  for i = 1, notify.MAX_SUBSCRIBERS do
    n.state.subs["s" .. i] = { key = "00", since = time, seen = time, sinceSeq = 0, acked = 0, counter = 0, queue = {} }
  end
  local p = phone()
  eq(subscribe(n, p).code, "limit")
  n.state.subs.s7.seen = time - (notify.STALE_SECONDS + 1) * 1000
  eq(subscribe(n, p).ok, true)
  eq(n.state.subs.s7, nil)
end)

test("two objects on one folder keep each other's subscribers and codes", function()
  local one = fresh("twice")
  local two = assert(notify.new("/notify-twice", { host = HOST }))
  local p, q = phone(), phone()
  q.address = "10.0.0.8"
  local code = assert(one:code("alex"))
  eq(subscribe(two, p, code).ok, true, "a code of the other object")
  eq(subscribe(one, q).ok, true)
  eq(#two:subscribers(), 2)
  local id = assert(two:send("alex", { title = "Hi" }))
  eq(pending(one, p).notices[1].seq, id)
  assert(one:broadcast({ title = "All" }))
  eq(#pending(two, q).notices, 1)
  eq(two:revoke("alex"), 1)
  eq(#one:subscribers(), 1)
end)

test("a counter is not taken twice, also when the other object wrote in between", function()
  local one = fresh("counter")
  local two = assert(notify.new("/notify-counter", { host = HOST }))
  local p = phone()
  subscribe(one, p)
  eq(signed(one, p, "pending", {}, { counter = 5 }).ok, true)
  eq(signed(one, p, "pending", {}, { counter = 6 }).ok, true)
  assert(two:broadcast({ title = "x" }))
  eq(signed(one, p, "pending", {}, { counter = 6 }).code, "replay")
end)

test("mount puts the manifest and the three calls on a server of your own", function()
  local n = fresh("mounted")
  local handlers = n:mount({})
  for _, path in ipairs({ notify.MANIFEST, notify.PATH .. "subscribe", notify.PATH .. "pending",
      notify.PATH .. "unsubscribe" }) do truthy(handlers[path], path) end
end)
