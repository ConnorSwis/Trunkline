-- Events, operations, payment fulfilment, the bank's side, invoices, agreed charges and access, with a power
-- cut at every step between taking money, handing over and saying so.
local events = require("trunkline.events")
local hooks = require("trunkline.hooks")
local ops = require("trunkline.ops")
local pay = require("biz.pay")
local billing = require("biz.billing")
local access = require("trunkline.access")
local checkout = require("biz.checkout")
local ledger = require("biz.ledger")
local store = require("trunkline.store")
local http = require("trunkline.http")

local KEY = "0123456789abcdef0123456789abcdef"

---------------------------------------------------------------------------- the clock and the power
local realEpoch = os.epoch
local later = 0
os.epoch = function(kind) return realEpoch(kind) + later * (kind == "utc" and 1 or 0) end
local function pass(seconds) later = later + seconds * 1000 end

-- Run body with the power going at the n-th change of the disk. Returns true when it got that far.
local function cut(n, body)
  local open, move, delete = fs.open, fs.move, fs.delete
  local count, gone = 0, false
  local function step()
    count = count + 1
    if count >= n then gone = true end
    if gone then error("power cut", 0) end
  end
  fs.open = function(path, mode)
    if mode:match("^[wa]") then step() end
    return open(path, mode)
  end
  fs.move = function(a, b) step() return move(a, b) end
  fs.delete = function(path) step() return delete(path) end
  local ok, problem = pcall(body)
  fs.open, fs.move, fs.delete = open, move, delete
  if not ok and not gone then error(problem, 0) end
  return gone
end

local function fresh(dir)
  fs.delete(dir)
  return dir
end

---------------------------------------------------------------------------- events
test("events are numbered, filtered and pulled, and a dropped one is a gap", function()
  local e = assert(events.open({ dir = fresh("/srv/t-events") }))
  local seen = {}
  assert(e:on("payment.*", function(event) seen[#seen + 1] = event.type end))
  local first = assert(e:emit("payment.settled", { ref = "a", amount = 1 }))
  eq((e:emit("customer.service", { plan = "p" })), first + 1)
  eq((e:emit("nonsense.thing", {})), nil)
  eq((e:emit("text.accepted", { text = "hello" })), nil, "no contents in events")
  eq(#seen, 1)
  local list, last, gap = e:since(first - 1, { "customer.*" })
  eq(#list, 1) eq(list[1].type, "customer.service") eq(last, first + 1) eq(gap, false)
  for i = 1, events.MAX_RECORDS + 20 do
    assert(e:emit("payment.settled", { ref = "r" .. i, amount = 1 }))
    if i % 50 == 0 then sleep(0) end
  end
  local stats = e:stats()
  truthy(stats.journal <= events.MAX_RECORDS)
  truthy(stats.bytes <= events.MAX_BYTES)
  truthy(stats.dropped > 0)
  local _, _, missed = e:since(first, nil, 1)
  eq(missed, true)
  -- A restart neither loses the numbers nor the mark of what was dropped.
  local again = assert(events.open({ dir = "/srv/t-events" }))
  eq(again.next, e.next)
  local _, _, stillMissed = again:since(first, nil, 1)
  eq(stillMissed, true)
  -- A half written line is dropped.
  local file = fs.open("/srv/t-events/journal", "a")
  file.write('{"v":1,"seq":')
  file.close()
  eq(assert(events.open({ dir = "/srv/t-events" })).next, e.next)
end)

test("a subscriber gets events in order, is retried, and after 7 days paused", function()
  local e = assert(events.open({ dir = fresh("/srv/t-push"), src = "shop.craft" }))
  eq((e:subscribe("http://other.craft/e", "short", { "*" })), nil)
  eq((e:subscribe("http://other.craft/e", KEY, {})), nil, "which events must be said")
  assert(e:subscribe("http://other.craft/e", KEY, { "payment.settled" }))
  for i = 1, 3 do assert(e:emit("payment.settled", { ref = "r" .. i, amount = i })) end
  local got, down = {}, false
  local receiver = events.receiver(KEY, function(event) got[#got + 1] = event.data.ref end, fresh("/srv/t-recv"))
  local last
  local function post(_, body, headers)
    if down then return nil end
    local lower = {}
    for name, value in pairs(headers) do lower[name:lower()] = value end
    local response = { setHeader = function() end }
    function response:send() end
    last = { method = "POST", body = body, headers = lower }
    receiver(last, response)
    return { status = response.status }
  end
  local _, sent, waiting = e:deliver(post)
  eq(sent, 3) eq(waiting, 0) eq((table.concat(got, ",")), "r1,r2,r3")
  local response = { setHeader = function() end }
  function response:send(body) self.body = body end
  receiver(last, response)
  eq(response.body, "seen")
  down = true
  assert(e:emit("payment.settled", { ref = "r4", amount = 4 }))
  local due
  due, sent, waiting = e:deliver(post)
  eq(sent, 0) eq(waiting, 1) truthy(due)
  for _ = 1, 10 do pass(3600) e:deliver(post) end
  eq(e:stats().paused["http://other.craft/e"], nil)
  pass(events.PAUSE_AFTER)
  e:deliver(post)
  eq(e:stats().paused["http://other.craft/e"], true)
  eq(e:stats().lag["http://other.craft/e"], 1, "kept, not thrown away")
  down = false
  assert(e:subscribe("http://other.craft/e", KEY, { "payment.settled" }))
  eq(e:stats().paused["http://other.craft/e"], nil)
  e:deliver(post)
  eq(got[#got], "r4", "what waited is sent after subscribing again")
  eq(#fs.list("/srv/t-push"), 3, "journal, subscribers and cursors: no file per event")
end)

test("events can be pulled with the key, for the types allowed", function()
  local e = assert(events.open({ dir = fresh("/srv/t-pull") }))
  local start = assert(e:emit("payment.settled", { ref = "a", amount = 1 }))
  assert(e:emit("customer.service", { plan = "p" }))
  local handler = e:handler(KEY, { "payment.*" })
  local function fetch(address, headers)
    local lower = {}
    for name, value in pairs(headers) do lower[name:lower()] = value end
    local out = { headers = {} }
    local response = { setHeader = function(_, name, value) out.headers[name:lower()] = value end }
    function response:send(body) out.body = body end
    handler({ method = "GET", headers = lower, query = http.parseQuery(address:match("%?(.*)$")) }, response)
    out.status = response.status or 200
    return out
  end
  local list, last, gap = events.pull("http://shop.craft/e", KEY, start - 1, { "payment.*", "plan.*" }, fetch)
  eq(#list, 1) eq(list[1].data.ref, "a") eq(gap, false) truthy(last >= start)
  eq((events.pull("http://shop.craft/e", KEY .. "x", 0, nil, fetch)), nil)
end)

---------------------------------------------------------------------------- operations
test("an operation happens once, whenever the power goes", function()
  local n = 0
  repeat
    n = n + 1
    local dir, given = fresh("/srv/t-ops"), 0
    local steps = { apply = function() given = given + 1 return true, "key" end,
      verify = function() return given > 0 and "done" or "not_done" end }
    sleep(0)
    local gone = cut(n, function() ops.open(dir):run("op1", "give", { ref = "x" }, steps) end)
    local ok = ops.open(dir):run("op1", "give", { ref = "x" }, steps)
    eq(ok, true, "cut " .. n)
    eq(given, 1, "cut " .. n)
    eq(ops.open(dir):get("op1").state, "done")
  until not gone
  truthy(n > 2)
end)

test("what nobody can tell goes to a person", function()
  local dir, tried = fresh("/srv/t-review"), 0
  local o = ops.open(dir)
  local broken = { apply = function() tried = tried + 1 error("jammed") end }
  local ok, code = o:run("m1", "move", { ref = "x" }, broken)
  eq(ok, nil) eq(code, "review")
  eq((select(2, o:run("m1", "move", { ref = "x" }, broken))), "review")
  eq(tried, 1)
  eq(o:review()[1].id, "m1")
  eq((select(2, o:run("m1", "other", {}, broken))), "conflict")
  eq((o:resolve("m1", "retry", "", "x")), nil, "someone has to say who")
  assert(o:resolve("m1", "retry", "sam", "nothing came out"))
  eq((o:run("m1", "move", nil, { apply = function() return true end })), true)
end)

test("unfinished operations are never thrown away, new ones are refused", function()
  local o = ops.open(fresh("/srv/t-full"), { max = 2 })
  local stuck = { apply = function() error("jam") end }
  o:run("a", "k", {}, stuck)
  o:run("b", "k", {}, stuck)
  local ok, code = o:run("c", "k", {}, { apply = function() return true end })
  eq(ok, nil) eq(code, "limit")
  eq(#o:review(), 2)
end)

local function chestOf(slots)
  return { list = function()
    local out = {}
    for slot, one in pairs(slots) do out[slot] = { name = one.name, count = one.count } end
    return out
  end, slots = slots }
end

test("items are moved once, and a part which did not fit is moved later", function()
  local room = 3
  local from, to = chestOf({ { name = "minecraft:apple", count = 8 } }), chestOf({})
  from.pushItems = function(_, slot, most)
    local n = math.min(most, from.slots[slot].count, room)
    room = room - n
    from.slots[slot].count = from.slots[slot].count - n
    to.slots[1] = to.slots[1] or { name = "minecraft:apple", count = 0 }
    to.slots[1].count = to.slots[1].count + n
    return n
  end
  local wrap = peripheral.wrap
  peripheral.wrap = function(name) return name == "from" and from or name == "to" and to or nil end
  local o = ops.open(fresh("/srv/t-move"))
  local transfer = { id = "t1", from = "from", to = "to", item = "minecraft:apple", count = 5 }
  local ok, code = o:move(transfer)
  eq(ok, nil) eq(code, "full")
  room = 99
  eq((o:move(transfer)), true)
  eq((o:move(transfer)), true)
  eq(to.slots[1].count, 5) eq(from.slots[1].count, 3)
  peripheral.wrap = wrap
end)

---------------------------------------------------------------------------- a shop's orders
local function shop(data, bank, options)
  options = options or {}
  return pay.new({ bank = "bank.craft", account = "shop", data = data, events = options.events,
    fetch = function(url)
      local ref, kind = url:match("order=(%x+)"), url:match("kind=(%a+)") or "receipt"
      local found = bank[kind .. " " .. ref]
      return found and { status = 200, body = kind .. " " .. ref } or { status = 404 }
    end,
    verify = function(body) return bank[body], "bank.craft" end })
end

local function paidOrder(data, bank)
  local own = shop(data, bank)
  local order = assert(own:request(5, { back = "https://shop.craft/paid", buyer = "me" }))
  bank["receipt " .. order.ref] = { order = order.ref, to = "shop", amount = 5 }
  return order
end

test("a link names the last moment it may be paid", function()
  local order = paidOrder(fresh("/srv/t-exp"), {})
  eq((order.url:match("v=(%d+)")), "2")
  local exp = tonumber(order.url:match("exp=(%d+)"))
  truthy(math.abs(exp - os.epoch("utc") / 1000 - pay.EXPIRES) < 5)
end)

test("a paid order is handed over once, whenever the power goes", function()
  local n = 0
  repeat
    n = n + 1
    sleep(0)
    local data, bank, given = fresh("/srv/t-fulfil"), {}, 0
    local order = paidOrder(data, bank)
    local handler = { apply = function() given = given + 1 return true end,
      verify = function() return given > 0 and "done" or "not_done" end }
    local gone = cut(n, function() shop(data, bank):fulfil(order.ref, handler) end)
    local own = shop(data, bank)
    own:fulfil(order.ref, handler)
    eq(given, 1, "cut " .. n)
    eq(own:check(order.ref).state, "done", "cut " .. n)
  until not gone
  truthy(n > 4)
end)

test("without a way to look, a stop in the middle goes to review, never twice", function()
  local n = 0
  repeat
    n = n + 1
    sleep(0)
    local data, bank, given = fresh("/srv/t-review2"), {}, 0
    local order = paidOrder(data, bank)
    local function handler() given = given + 1 return true end
    local gone = cut(n, function() shop(data, bank):fulfil(order.ref, handler) end)
    local own = shop(data, bank)
    own:fulfil(order.ref, handler)
    truthy(given <= 1, "cut " .. n .. " gave " .. given)
    local state = own:check(order.ref).state
    truthy(state == "done" and given == 1 or state == "review", "cut " .. n .. " is " .. state)
    if state == "review" then
      assert(own:resolve(order.ref, "done", "sam"))
      eq(own:check(order.ref).state, "done")
    end
  until not gone
end)

test("an order paid by a buyer who never came back is found and handed over", function()
  local data, bank, given = fresh("/srv/t-resume"), {}, 0
  local order = paidOrder(data, bank)
  local own = shop(data, bank)
  local function handler() given = given + 1 return true end
  eq((own:resume(handler)), 0, "not at once")
  pass(31)
  eq((own:resume(handler)), 1)
  eq((own:resume(handler)), 0)
  eq(given, 1)
  eq(own:check(order.ref).state, "done")
end)

test("a handler which did nothing leaves the order paid", function()
  local data, bank = fresh("/srv/t-fail"), {}
  local order = paidOrder(data, bank)
  local own = shop(data, bank)
  local ok, code = own:fulfil(order.ref, function() return false, "no stock" end)
  eq(ok, nil) eq(code, "invalid")
  eq(own:check(order.ref).state, "paid")
  truthy(own:fulfil(order.ref, function() return true end))
end)

---------------------------------------------------------------------------- the books
test("old dated lines are forgotten and a late retry is still refused", function()
  local keep = ledger.OLD_KEEP
  ledger.OLD_KEEP = 0
  local dir = fresh("/srv/t-books")
  local books = ledger.open(dir)
  books:post("top", "cash", "alex", 100, "deposit")
  local exp = math.floor(os.epoch("utc") / 1000) + 600
  assert(books:post("order-shop-aa", "alex", "shop", 5, "Order", { expires = exp }))
  assert(books:post("order-shop-bb", "alex", "shop", 5, "Old kind"))
  assert(books:addMandate({ id = "m1", from = "alex", to = "shop", cap = 20, every = 86400000 * 30, by = "alex",
    iss = "shop.craft", ref = "cc" }))
  assert(books:charge("m1", "c1", 7, exp))
  pass(8 * 86400 + 600)
  for i = 1, ledger.KEEP * 3 + 5 do
    books:post("n" .. i, "cash", "bob", 1, "deposit")
    if i % 50 == 0 then sleep(0) end
  end
  local again = ledger.open(dir)
  eq(again.done["order-shop-aa"], nil, "forgotten")
  truthy(again.done["order-shop-bb"], "a line without a date stays")
  local entry, why = again:post("order-shop-aa", "alex", "shop", 5, "Order", { expires = exp })
  eq(entry, nil) truthy(why:find("expired", 1, true))
  eq((select(2, again:charge("m1", "c1", 7, exp))), "expired")
  eq((again:balance("alex")), 100 - 17)
  eq((select(2, again:mandate("m1"))), 7, "what was taken in the period outlives its line")
  eq((select(2, again:charge("m1", "c2", 14, math.floor(os.epoch("utc") / 1000) + 600))), "cap")
  ledger.OLD_KEEP = keep
end)

test("a mandate keeps to its cap, its pace, its cancellation and its holder", function()
  local books = ledger.open(fresh("/srv/t-mandate"))
  books:post("top", "cash", "alex", 100, "deposit")
  local function exp() return math.floor(os.epoch("utc") / 1000) + 600 end
  eq((books:addMandate({ id = "m0", from = "alex", to = "shop", cap = 0, every = 3600000, ref = "a" })), nil)
  assert(books:addMandate({ id = "m1", from = "alex", to = "shop", cap = 10, every = 3600000, by = "alex",
    iss = "shop.craft", ref = "a1" }))
  local entry, fresh_ = books:charge("m1", "01", 6, exp())
  truthy(entry) eq(fresh_, true)
  eq((select(2, books:charge("m1", "01", 6, exp()))), false, "the same ref takes nothing more")
  eq((select(2, books:charge("m1", "01", 7, exp()))), "conflict")
  eq((select(2, books:charge("m1", "02", 1, exp()))), "rate_limited")
  pass(61)
  eq((select(2, books:charge("m1", "02", 5, exp()))), "cap")
  assert(books:charge("m1", "02", 4, exp()))
  pass(3600)
  assert(books:charge("m1", "03", 10, exp()))
  assert(books:cancelMandate("m1", "alex"))
  pass(3600)
  eq((select(2, books:charge("m1", "04", 1, exp()))), "cancelled")
  eq((books:balance("alex")), 80)
  assert(books:addMandate({ id = "m2", from = "alex", to = "shop", cap = 10, every = 3600000, by = "alex",
    iss = "shop.craft", ref = "a2" }))
  assert(books:bind("alex", "a1111111111111111"))
  eq((books:bind("alex", "a2222222222222222")), nil)
  eq((select(2, books:charge("m2", "05", 1, exp()))), "cancelled")
  truthy(books.settings.frozen.alex)
  books:rebind("alex", "a2222222222222222", "owner")
  eq(books.settings.frozen.alex, nil)
end)

---------------------------------------------------------------------------- a bank and a seller
local function sign(_, purpose, payload)
  return textutils.serialiseJSON({ purpose = purpose, payload = payload })
end
local function verify(token, purpose)
  local said = textutils.unserialiseJSON(token or "")
  if type(said) ~= "table" or said.purpose ~= purpose then return nil, "invalid" end
  return said.payload, said.payload.iss
end

-- A bank made from the library only, and the ways to reach it.
local function bank(dir, keep)
  local world = { asked = {}, answers = {}, who = "alex", cookies = {}, down = false }
  local books = ledger.open(keep and dir or fresh(dir))
  if not keep then
    books:post("top", "cash", "alex", 100, "deposit")
    books.settings.seen.shop = true
    books:save()
  end
  local phone = {
    ask = function(_, account, request)
      world.asked[#world.asked + 1] = { account = account, request = request }
      return "a" .. #world.asked
    end,
    result = function(_, id) return world.answers[id] or "pending" end,
  }
  local handlers, desk = assert(checkout.handlers({ ledger = books, approve = phone, cert = {}, domain = "bank.craft",
    accounts = { exists = function(_, name) return name == "alex" or name == "shop" end,
      who = function() return world.who end },
    sign = sign, verify = verify }))
  world.books, world.desk, world.handlers = books, desk, handlers

  function world.call(method, path, fields, body)
    local out = { text = "" }
    local response = { setHeader = function() end, setCookie = function() end, secure = true }
    function response.write(_, ...) out.text = out.text .. table.concat({ ... }) end
    function response.redirect(_, to) out.to = to end
    local query, form = {}, {}
    if method == "GET" then query = fields or {} else form = fields or {} end
    local answer = handlers[path]({ method = method, path = path, queryString = "", query = query, form = form,
      body = body or "", headers = {}, cookies = world.cookies, secure = true, remoteAddress = "10.0.0.2" }, response)
    out.status = response.status or 200
    if type(answer) == "string" then out.text = out.text .. answer end
    return out
  end

  -- Press the button of a page and say yes on the phone.
  function world.agree(path, fields, button)
    local shown = world.call("GET", path, fields).text
    local token = shown:match('name="_token" value="(%x+)"')
    assert(token, "no form on the page: " .. shown)
    local form = { _token = token, [button] = "yes" }
    for name, value in pairs(fields) do form[name] = value end
    local reply = world.call("POST", path, form)
    assert(reply.to, "nothing was asked: " .. reply.text)
    world.answers["a" .. #world.asked] = "approved"
    return world.call("GET", "/wait", { id = reply.to:match("id=(.+)$") })
  end

  -- What a seller's computer reaches.
  function world.post(url, body)
    if world.down then return nil end
    local reply = world.call("POST", url:match("^https://bank%.craft(/.*)$"), {}, body)
    if world.deaf then return nil end
    return { status = reply.status, body = reply.text }
  end
  function world.get(url)
    local path, query = url:match("^https://bank%.craft(/[%w/]+)%?(.*)$")
    local reply = world.call("GET", path, http.parseQuery(query))
    return { status = reply.status, body = reply.text }
  end
  return world
end

local function seller(dir, at, events_)
  local payments = pay.new({ bank = "bank.craft", account = "shop", data = dir .. "/pay", fetch = at.get,
    verify = verify, events = events_ })
  return assert(billing.open(dir .. "/billing", { pay = payments, domain = "shop.craft", cert = {}, sign = sign,
    verify = verify, post = function(url, body) return at.post(url, body) end, events = events_ }))
end

local function pageFields(url)
  return http.parseQuery(url:match("%?(.*)$"))
end

test("an invoice is paid at the bank, delivered once and refunded, with the three answers apart", function()
  local at = bank("/srv/t-bank1")
  local b = seller(fresh("/srv/t-sell1"), at)
  local invoice = assert(b:create({ subject = "u1", amount = 5, what = "A month" }))
  eq(invoice.approval, "none") eq(invoice.settlement, "open") eq(invoice.fulfillment, "none")
  eq((b:approve(invoice.id, "u2")), nil)
  eq(b:approve(invoice.id, "u1").approval, "approved")
  eq((select(2, b:fulfil(invoice.id, function() return true end))), "unpaid")
  local url = assert(b:link(invoice.id, "https://shop.craft/paid"))
  eq((b:link(invoice.id, "https://shop.craft/paid")), url, "one link which can be paid at a time")
  at.agree("/pay", pageFields(url), "pay")
  eq((at.books:balance("shop")), 5)
  eq(b:settle(invoice.id).settlement, "paid")
  local done = assert(b:fulfil(invoice.id, function() return true end))
  eq(done.fulfillment, "done")
  eq((select(2, b:fulfil(invoice.id, function() return true end))), "done")
  local back = assert(b:refundLink(invoice.id, "https://shop.craft/desk"))
  at.who = "shop"
  at.cookies = {}
  at.agree("/refund", pageFields(back), "refund")
  eq((at.books:balance("shop")), 0)
  eq(b:settle(invoice.id).settlement, "refunded")
end)

test("a late link is refused and a payment at both hand and bank is shown", function()
  local at = bank("/srv/t-bank2")
  local told = {}
  local b = seller(fresh("/srv/t-sell2"), at, { emit = function(_, kind) told[#told + 1] = kind end })
  local invoice = assert(b:create({ subject = "u1", amount = 5 }))
  local url = assert(b:link(invoice.id, "https://shop.craft/paid"))
  local fields = pageFields(url)
  at.agree("/pay", fields, "pay")
  eq(b:settleManual(invoice.id, "sam", "cash").settlement, "manual")
  truthy(b:settle(invoice.id).paidTwice)
  truthy(table.concat(told, " "):find("order.review", 1, true))
  local other = assert(b:create({ subject = "u1", amount = 6 }))
  local late = pageFields(assert(b:link(other.id, "https://shop.craft/paid")))
  pass(pay.EXPIRES + 1)
  eq(at.call("GET", "/pay", late).status, 410)
  eq((at.books:balance("shop")), 5)
end)

test("a repeated invoice has one open period and makes none up", function()
  local b = assert(billing.open(fresh("/srv/t-every")))
  local invoice = assert(b:create({ subject = "u1", amount = 3, every = 3600 }))
  pass(3601)
  b:tick()
  eq(b:get(invoice.id).period, 1, "an unpaid period stays")
  assert(b:settleManual(invoice.id, "sam"))
  assert(b:fulfil(invoice.id, function() return true end))
  pass(5 * 3600)
  b:tick()
  local now_ = b:get(invoice.id)
  eq(now_.period, 2) eq(now_.settlement, "open") eq(now_.fulfillment, "none")
  truthy(now_.next > os.epoch("utc"))
  b:tick()
  eq(b:get(invoice.id).period, 2)
  eq(b:cancel(invoice.id, "u1").every, nil)
end)

test("a customer agrees to a cap once and the seller takes up to it", function()
  local at = bank("/srv/t-bank3")
  local b = seller(fresh("/srv/t-sell3"), at)
  local url = assert(b:mandateUrl({ ref = "abc1", cap = 10, every = 86400, back = "https://shop.craft/ok" }))
  eq((select(2, b:mandate("abc1"))), "not_found")
  at.agree("/mandate", pageFields(url), "agree")
  local mandate = assert(b:mandate("abc1"))
  eq(mandate.payer, "alex") eq(mandate.cap, 10) eq(mandate.used, 0) eq(mandate.state, "live")
  eq((b:charge(mandate.mandate, "0a", 6)), "paid")
  eq((b:charge(mandate.mandate, "0a", 6)), "paid")
  eq((at.books:balance("alex")), 94)
  pass(61)
  eq((select(2, b:charge(mandate.mandate, "0b", 5))), "limit")
  -- Signed by somebody else: nothing.
  local forged = at.post("https://bank.craft/charge", sign({}, "charge", { iss = "evil.craft", aud = "bank.craft",
    mandate = mandate.mandate, to = "shop", ref = "0c", amount = 1, exp = math.floor(os.epoch("utc") / 1000) + 60 }))
  eq(forged.status, 403)
  eq((b:stopMandate(mandate.mandate)), true)
  eq((select(2, b:charge(mandate.mandate, "0d", 1))), "revoked")
  eq((at.books:balance("alex")), 94)
end)

test("a charge is taken once however the answer is lost or the power goes", function()
  local n = 0
  repeat
    n = n + 1
    sleep(0)
    local at = bank("/srv/t-bank4")
    local dir = fresh("/srv/t-sell4")
    local b = seller(dir, at)
    local url = assert(b:mandateUrl({ ref = "abc2", cap = 10, every = 86400, back = "https://shop.craft/ok" }))
    at.agree("/mandate", pageFields(url), "agree")
    local mandate = assert(b:mandate("abc2")).mandate
    local gone = cut(n, function() seller(dir, at):charge(mandate, "0a", 6) end)
    -- Both computers start again.
    local again = bank("/srv/t-bank4", true)
    eq((seller(dir, again):charge(mandate, "0a", 6)), "paid", "cut " .. n)
    eq((again.books:balance("alex")), 94, "cut " .. n)
    eq((ledger.open("/srv/t-bank4"):balance("shop")), 6, "cut " .. n)
  until not gone
  truthy(n > 3)
  local at = bank("/srv/t-bank5")
  local b = seller(fresh("/srv/t-sell5"), at)
  local url = assert(b:mandateUrl({ ref = "abc3", cap = 10, every = 86400, back = "https://shop.craft/ok" }))
  at.agree("/mandate", pageFields(url), "agree")
  local mandate = assert(b:mandate("abc3")).mandate
  at.deaf = true
  eq((select(2, b:charge(mandate, "0a", 6))), "busy")
  at.deaf = false
  pass(61)
  b:tick()
  eq((at.books:balance("alex")), 94)
  eq((b:charge(mandate, "0a", 6)), "paid")
end)

test("paid, granted and noted as delivered: once each, whenever the power goes", function()
  local n = 0
  repeat
    n = n + 1
    sleep(0)
    local dir, grants = fresh("/srv/t-grant"), "/srv/t-grant-access"
    fs.delete(grants)
    local b = assert(billing.open(dir))
    local invoice = assert(b:create({ subject = "u1", amount = 3 }))
    assert(b:settleManual(invoice.id, "sam"))
    local handler = {
      apply = function(one)
        return access.open(grants):grant({ subject = one.subject, what = "vip", seconds = 86400,
          op = one.id .. ":" .. one.period }) ~= nil
      end,
      -- Granting is idempotent by its op, so "not done" is always a safe answer.
      verify = function() return "not_done" end,
    }
    local gone = cut(n, function() billing.open(dir):fulfil(invoice.id, handler) end)
    billing.open(dir):fulfil(invoice.id, handler)
    eq(billing.open(dir):get(invoice.id).fulfillment, "done", "cut " .. n)
    local list = access.open(grants):list("u1")
    eq(#list, 1, "cut " .. n)
    truthy(list[1]["until"] <= os.epoch("utc") + 86400000, "cut " .. n)
  until not gone
  truthy(n > 4)
end)

---------------------------------------------------------------------------- access
test("access by time and by uses adds up, counts once and ends", function()
  local told = {}
  local a = access.open(fresh("/srv/t-access"), { events = { emit = function(_, kind) told[#told + 1] = kind end } })
  eq((a:grant({ subject = "u1", what = "door", seconds = 10 })), nil, "an op is needed")
  local g = assert(a:grant({ subject = "u1", what = "door", seconds = 100, op = "o1" }))
  eq(a:grant({ subject = "u1", what = "door", seconds = 100, op = "o1" })["until"], g["until"])
  local more = assert(a:grant({ subject = "u1", what = "door", seconds = 100, op = "o2" }))
  eq(more.id, g.id)
  eq(more["until"], g["until"] + 100000)
  truthy(a:check("u1", "door"))
  eq((a:use("u1", "door", "u-1")), true)
  assert(a:grant({ subject = "u1", what = "wash", uses = 2, op = "o3" }))
  eq((a:use("u1", "wash", "w1")), 1)
  eq((a:use("u1", "wash", "w1")), 1, "the same use once")
  eq((a:use("u1", "wash", "w2")), 0)
  eq((select(2, a:use("u1", "wash", "w3"))), "used_up")
  pass(201)
  eq((select(2, a:check("u1", "door"))), "expired")
  a:tick()
  a:tick()
  local expired = 0
  for _, kind in ipairs(told) do if kind == "service.expired" then expired = expired + 1 end end
  eq(expired, 1)
  local other = assert(a:grant({ subject = "u2", what = "door", seconds = 50, op = "o4" }))
  assert(a:revoke(other.id, "sam"))
  eq((select(2, a:check("u2", "door"))), "revoked")
end)

---------------------------------------------------------------------------- stops, holders and full tables
local function counted(name, count)
  local slots = count > 0 and { { name = name, count = count } } or {}
  return { list = function()
    local out = {}
    for slot, one in pairs(slots) do out[slot] = { name = one.name, count = one.count } end
    return out
  end, slots = slots }
end

-- A stock and a pickup box. push(n) is what one pushItems does; "stop" leaves the program there for good.
local function boxes()
  local world = { from = counted("minecraft:cobblestone", 10), to = counted("minecraft:cobblestone", 0) }
  function world.move(n)
    local from, to = world.from.slots[1], world.to.slots[1] or { name = "minecraft:cobblestone", count = 0 }
    from.count, to.count, world.to.slots[1] = from.count - n, to.count + n, to
  end
  world.from.pushItems = function(_, _, most)
    local stop = world.stop
    if stop == "before" then coroutine.yield() end
    world.move(most)
    if stop == "after" then coroutine.yield() end
    return most
  end
  return world
end

local function withBoxes(body)
  local world, wrap, loaded = boxes(), peripheral.wrap, package.loaded["trunkline.ops"]
  peripheral.wrap = function(name) return world[name] end
  -- A program started again knows nothing of what the one before it was doing.
  local function restarted()
    package.loaded["trunkline.ops"] = nil
    return require("trunkline.ops")
  end
  local ok, problem = pcall(body, world, restarted)
  peripheral.wrap, package.loaded["trunkline.ops"] = wrap, loaded
  if not ok then error(problem, 0) end
end

local function cobble(id) return { id = id, from = "from", to = "to", item = "minecraft:cobblestone", count = 2 } end

local function stopped(world, restarted, dir, where)
  world.stop = where
  local co = coroutine.create(function() restarted().open(dir):move(cobble("a")) end)
  assert(coroutine.resume(co))
  world.stop = nil
  eq(restarted().open(dir):get("a").state, "doing")
end

test("after a stop, another order's move of the same item sends the first one to a person", function()
  withBoxes(function(world, restarted)
    local dir = fresh("/srv/t-twice")
    stopped(world, restarted, dir, "before")
    local o = restarted().open(dir)
    eq((o:move(cobble("b"))), true)
    eq((select(2, o:move(cobble("a")))), "review", "b's items are not a's")
    eq(world.to.slots[1].count, 2)
  end)
end)

test("a move left in the middle is decided at the start, before the boxes change", function()
  withBoxes(function(world, restarted)
    local dir = fresh("/srv/t-settle")
    stopped(world, restarted, dir, "after")
    local o = restarted().open(dir)
    assert(o:settle())
    eq(o:get("a").state, "done")
    -- Taken out and filled up again: it must not look as if nothing had happened.
    world.to.slots[1].count, world.from.slots[1].count = 0, 10
    eq((o:move(cobble("a"))), true)
    eq(world.from.slots[1].count, 10)

    dir = fresh("/srv/t-settle2")
    stopped(world, restarted, dir, "before")
    o = restarted().open(dir)
    assert(o:settle())
    eq(o:get("a").state, "failed")
    eq((o:move(cobble("a"))), true)
    eq(world.from.slots[1].count, 8)
  end)
end)

test("finished work whose order says so takes no room", function()
  local o = ops.open(fresh("/srv/t-forget"), { maxDone = 1 })
  local done = { apply = function() return true end }
  eq((o:run("a", "k", {}, done)), true)
  eq((select(2, o:run("b", "k", {}, done))), "limit")
  eq((o:forget("a")), true)
  eq((o:run("b", "k", {}, done)), true)
  local data, bank = fresh("/srv/t-forget2"), {}
  local order = paidOrder(data, bank)
  local own = shop(data, bank)
  truthy(own:fulfil(order.ref, function() return true end))
  eq((own.ops:get("order:" .. order.ref)), nil)
  eq((select(2, own:fulfil(order.ref, function() error("twice") end))), "done")
end)

test("finished orders make room by bytes as well, and a full table still takes a payment", function()
  local most, room = pay.MAX_BYTES, pay.ROOM
  pay.MAX_BYTES, pay.ROOM = 8192, 2048
  local data, bank = fresh("/srv/t-bytes"), {}
  local own = shop(data, bank)
  pay.MAX_BYTES, pay.ROOM = most, room
  local n = 0
  while own.table:insert({ ref = "0" .. n, amount = 1, state = "done", info = string.rep("x", 500) }) do n = n + 1 end
  truthy(n > 8)
  pay.MAX_BYTES, pay.ROOM = 8192, 2048
  local ok, problem = pcall(function()
    local order = assert(own:request(5, { buyer = "me" }))
    bank["receipt " .. order.ref] = { order = order.ref, to = "shop", amount = 5 }
    eq(own:check(order.ref).state, "paid")
  end)
  pay.MAX_BYTES, pay.ROOM = most, room
  if not ok then error(problem, 0) end
end)

test("a table of grants which is full of bytes can still be revoked from and makes room from dead ones", function()
  local most, room = access.MAX_BYTES, access.ROOM
  access.MAX_BYTES, access.ROOM = 4096, 1024
  local ok, problem = pcall(function()
    local told = 0
    local a = access.open(fresh("/srv/t-grants"), { events = { emit = function(_, kind)
      if kind == "service.expired" then told = told + 1 end
    end } })
    local first = assert(a:grant({ subject = "u0", what = "door", seconds = 100, op = "o0" }))
    local n = 0
    repeat n = n + 1 until not a:grant({ subject = "u" .. n, what = "door", seconds = 100, op = "o" .. n })
    truthy(n > 3)
    eq((a:revoke(first.id, string.rep("s", 60))), true)
    truthy(a:grant({ subject = "z", what = "door", seconds = 100, op = "z" }), "the revoked one made room")
    pass(101)
    a:tick()
    local once = told
    truthy(once > 0)
    a:tick()
    eq(told, once)
  end)
  access.MAX_BYTES, access.ROOM = most, room
  if not ok then error(problem, 0) end
end)

test("a status event which fails is not tried again until it is due", function()
  local e = assert(events.open({ dir = fresh("/srv/t-status") }))
  assert(e:subscribe("http://gone.craft/e", KEY, { "link.*" }))
  local calls = 0
  local function post() calls = calls + 1 return nil end
  e:emit("link.down", {}, { key = "a" })
  e:emit("link.down", {}, { key = "b" })
  e:deliver(post)
  eq(calls, 1, "stopped at the first")
  e:emit("link.down", {}, { key = "c" })
  e:deliver(post)
  eq(calls, 1)
  pass(6)
  e:emit("link.down", {}, { key = "d" })
  e:deliver(post)
  eq(calls, 2)
end)

test("a critical event which finds no room leaves a gap", function()
  local e = assert(events.open({ dir = fresh("/srv/t-drop") }))
  local first = assert(e:emit("payment.settled", { ref = "a", amount = 1 }))
  local free = fs.getFreeSpace
  fs.getFreeSpace = function() return 0 end
  local ok, code = e:emit("payment.settled", { ref = "b", amount = 1 })
  fs.getFreeSpace = free
  eq(ok, nil) eq(code, "limit")
  local list, last, gap = e:since(first)
  eq(#list, 0) eq(gap, true) eq(last, first + 1)
  local again = assert(events.open({ dir = "/srv/t-drop" }))
  eq(select(3, again:since(first)), true, "also after a restart")
  eq((again:emit("payment.settled", { ref = "c", amount = 1 })), first + 2)
end)

test("a new holder of a name is not charged by the old one's agreement", function()
  local at = bank("/srv/t-holder")
  local uid = "a1111111111111111"
  local function who(name) if name == "alex" then return uid end end
  at.books:identify(who)
  local b = seller(fresh("/srv/t-holder-sell"), at)
  local url = assert(b:mandateUrl({ ref = "abc9", cap = 10, every = 86400, back = "https://shop.craft/ok" }))
  at.agree("/mandate", pageFields(url), "agree")
  local mandate = assert(b:mandate("abc9")).mandate
  eq((b:charge(mandate, "0a", 2)), "paid")
  uid = "a2222222222222222"
  pass(61)
  eq((select(2, b:charge(mandate, "0b", 2))), "revoked")
  eq((at.books:balance("alex")), 98)
  truthy(at.books.settings.frozen.alex)
  -- Money still arrives; the owner's yes makes the account the new holder's.
  assert(at.books:post("gift", "cash", "alex", 1, "deposit"))
  at.books:freeze("alex", "owner", nil)
  eq(at.books.settings.holders.alex, uid)
  eq((at.books:holds("alex")), true)
  eq(at.books.settings.frozen.alex, nil)
end)

test("the checkout's own sign-in ends when the name has another holder", function()
  local uid, there, cookies = "a1111111111111111", true, {}
  local books = ledger.open(fresh("/srv/t-signin"))
  local handlers = assert(checkout.handlers({ ledger = books, approve = {}, cert = {}, domain = "bank.craft",
    accounts = { exists = function() return there end, check = function() return true end,
      uid = function() return uid end }, sign = sign, verify = verify }))
  local function call(method, form)
    local out = { text = "" }
    local response = { setHeader = function() end, setCookie = function() end, secure = true }
    function response.write(_, ...) out.text = out.text .. table.concat({ ... }) end
    function response.redirect(_, to) out.to = to end
    handlers["/link"]({ method = method, path = "/link", queryString = "", query = {}, form = form or {}, headers = {},
      cookies = cookies, secure = true, remoteAddress = "10.0.0.2" }, response)
    return out
  end
  local function signIn()
    local token = call("GET").text:match('name="_token" value="(%x+)"')
    truthy(call("POST", { _token = token, signin = "yes", name = "ann", password = "x" }).to)
    truthy(call("GET").text:find("Link a phone", 1, true))
  end
  signIn()
  uid = "a2222222222222222"
  truthy(call("GET").text:find("Sign in at", 1, true))
  signIn()
  there = false
  truthy(call("GET").text:find("Sign in at", 1, true))
end)

test("payments to a silent bank are limited and asked about less often", function()
  local at = bank("/srv/t-outbox")
  local calls, most = 0, checkout.MAX_OUTBOX
  checkout.MAX_OUTBOX = 1
  at.desk.peers = { ["other.craft"] = { ours = "shop" } }
  at.desk.post = function() calls = calls + 1 return nil end
  local ok, problem = pcall(function()
    eq((at.desk:sendToBank("t1", "alex", "other.craft", "bob", 1)), true)
    eq((select(2, at.desk:sendToBank("t2", "alex", "other.craft", "bob", 1))), "limit")
    at.desk:tick()
    at.desk:tick()
    eq(calls, 1)
    pass(31)
    at.desk:tick()
    eq(calls, 2)
  end)
  checkout.MAX_OUTBOX = most
  if not ok then error(problem, 0) end
end)


---------------------------------------------------------------------------- audit repairs
test("what a device queued becomes an event for whoever follows", function()
  local answers = { info = { deviceId = "router-1", number = "200@acme.craft" },
    device = { deviceId = "d1", name = "home", bytes = 5, ends = 9, state = "active" },
    inbox = { { id = "f1", from = "201@acme.craft", pages = 2, hash = "h1", verified = true } } }
  local e = assert(events.open({ dir = fresh("/srv/t-device"),
    call = function(_, method) return answers[method] end }))
  local first = assert(e:device("trunkline_device", "back", { action = "service", deviceId = "d1" }))
  assert(e:device("trunkline_device", "back", { action = "neighbour", deviceId = "router-2", state = "active" }))
  assert(e:device("trunkline_device", "left", { action = "ended", carrier = "isp.craft", state = "ended" }))
  assert(e:device("trunkline_fax_received", "right", 3, "f1"))
  local list = e:since(first - 1)
  eq(#list, 4)
  eq(list[1].type, "customer.service") eq(list[1].data.name, "home") eq(list[1].data.router, "router-1")
  eq(list[1].data.bytes, 5) eq(list[1].data.device, "d1")
  eq(list[2].type, "transit.changed") eq(list[3].type, "lease.changed")
  eq(list[4].type, "fax.received") eq(list[4].data.pages, 2) eq(list[4].data.to, "200@acme.craft")
  local told = {}
  assert(e:on("*", function(event) told[#told + 1] = event.type end))
  e:device("trunkline_link_alert", "back", "north", "down")
  e:device("trunkline_link_alert", "back", "d1", "client_joined")
  eq(e:device("trunkline_device", "back", { action = "joined", deviceId = "d1" }), nil)
  eq(e:device("trunkline_link_alert", "back", "north", "clear"), nil)
  eq(e:device("key", 1, false), nil)
  eq(table.concat(told, ","), "link.down,device.changed")
end)

test("a courier delivers what another program journaled, once somebody subscribed", function()
  local dir = fresh("/srv/t-courier")
  local courier = events.courier(dir)
  local writer = assert(events.open({ dir = dir }))
  courier(function() error("nobody to send to") end)
  assert(writer:subscribe("http://other.craft/e", KEY, { "content.published" }))
  assert(writer:emit("content.published", { site = "shop.craft" }))
  local sent = 0
  courier(function() sent = sent + 1 return { status = 200 } end)
  eq(sent, 1)
end)

---------------------------------------------------------------------------- one delivery loop, and eventd
local function accepted() return { status = 200 } end

test("a journal is delivered by one loop at a time", function()
  local dir = fresh("/srv/t-one")
  local first = assert(events.open({ dir = dir }))
  local second = assert(events.open({ dir = dir }))
  assert(first:subscribe("http://other.craft/e", KEY, { "payment.settled" }))
  assert(first:emit("payment.settled", { ref = "a", amount = 1 }))
  local sent, other = 0, nil
  first:deliver(function()
    other = { second:deliver(function() error("a second loop sent") end) }
    sent = sent + 1
    return accepted()
  end)
  eq(sent, 1) eq(other[2], 0)
  second:deliver(function() error("sent twice") end)
end)

test("while eventd keeps a journal the others send only their own status events", function()
  local dir = fresh("/srv/t-keep")
  local keeper = assert(events.open({ dir = dir }))
  local server = assert(events.open({ dir = dir }))
  assert(keeper:keep())
  local again, code = server:keep()
  eq(again, nil) eq(code, "in_use")
  assert(keeper:subscribe("http://other.craft/e", KEY, { "payment.settled", "link.*" }))
  assert(server:emit("payment.settled", { ref = "a", amount = 1 }))
  server:emit("link.down", {}, { key = "a" })
  local kinds = {}
  local function post(_, _, headers)
    kinds[#kinds + 1] = headers["X-Trunkline-Event"]
    return accepted()
  end
  server:deliver(post)
  eq(table.concat(kinds, ","), "link.down")
  keeper:deliver(post)
  eq(table.concat(kinds, ","), "link.down,payment.settled")
  keeper:leave()
  assert(server:emit("payment.settled", { ref = "b", amount = 1 }))
  server:deliver(post)
  eq(#kinds, 3, "alone again, it delivers")
end)

test("eventd feeds device events to the journal and gives the journal back", function()
  local dir, config = fresh("/srv/t-eventd"), fresh("/etc/t-eventd.cfg")
  local call, present = peripheral.call, peripheral.isPresent
  local unlocked
  peripheral.isPresent = function(name) return name == "back" end
  peripheral.call = function(_, method, password)
    if method == "unlock" then unlocked = password return true end
    if method == "info" then return { deviceId = "router-1" } end
    return {}
  end
  local file = fs.open(config, "w")
  file.write(textutils.serialise({ unlock = { back = "open sesame" } }))
  file.close()
  local types, other = {}, assert(events.open({ dir = dir }))
  local ok, problem = pcall(parallel.waitForAny,
    function() shell.run("eventd", "--data", dir, "--config", config) end,
    function()
      sleep(1)
      eq(unlocked, "open sesame")
      eq((other:keep()), nil, "eventd has the journal")
      os.queueEvent("trunkline_device", "back", { action = "neighbour", deviceId = "router-2", state = "active" })
      sleep(1)
      for _, event in ipairs(other:since(0)) do types[#types + 1] = event.type end
      os.queueEvent("char", "q")
      sleep(10)
    end)
  peripheral.call, peripheral.isPresent = call, present
  if not ok then error(problem, 0) end
  eq(table.concat(types, ","), "transit.changed")
  assert(other:keep())
  other:leave()
end)

test("a charge over what a person may spend is refused for good, not asked again", function()
  local books = ledger.open(fresh("/srv/t-limit"))
  books:post("top", "cash", "acme", 100, "deposit")
  books.settings.business.acme = { people = { bob = { limit = 3 } } }
  books:save()
  assert(books:addMandate({ id = "m1", from = "acme", to = "shop", cap = 10, every = 3600000, by = "bob",
    iss = "shop.craft", ref = "a1" }))
  local entry, word = books:charge("m1", "01", 5, math.floor(os.epoch("utc") / 1000) + 600)
  eq(entry, nil) eq(word, "cap")
end)

test("a second payment of an invoice is found and left to a person", function()
  local at = bank("/srv/t-twice")
  local b = seller(fresh("/srv/t-twice-sell"), at)
  local invoice = assert(b:create({ subject = "u1", amount = 5, what = "A month" }))
  local url = assert(b:link(invoice.id, "https://shop.craft/back"))
  eq(b:link(invoice.id, "https://shop.craft/back"), url, "one link while it can be paid")
  local refs = b:_invoice(invoice.id).refs
  local other = assert(b.pay:request(5, { buyer = "u1" }))
  refs[#refs + 1] = other.ref
  assert(b:_change(b:_invoice(invoice.id), { refs = refs }))
  local check = b.pay.check
  b.pay.check = function(_, ref) return { ref = ref, state = "paid" } end
  b.pay.claim = function() return true end
  b.pay._refunded = function() return false end
  local now_ = b:settle(invoice.id)
  b.pay.check = check
  eq(now_.settlement, "paid") eq(now_.ref, refs[1]) eq(now_.paidTwice, other.ref)
end)

test("an old order is asked about once after a start, and no order is taken without room to note it", function()
  local data, known = fresh("/srv/t-old"), {}
  local order = paidOrder(data, known)
  pass(40 * 86400)
  local own = shop(data, known)
  local _, asked = own:resume()
  eq(asked, 1) eq(own:_row(order.ref).state, "paid")
  local _, again = own:resume()
  eq(again, 0)
  own.ops.max = 0
  eq((select(2, own:request(5, { buyer = "me" }))), "limit")
end)

os.epoch = realEpoch
