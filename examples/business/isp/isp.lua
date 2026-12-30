-- An internet provider: the portal of a paid network, which sells router plans for bank payments. Customers
-- see and renew their plan; the owner's desk at /desk shows customers and changes plans.
-- Usage: isp [settings file, /etc/isp.cfg] or isp members join <domain> <code>. With no settings file it asks you. Copy this file and make it
-- yours (docs/BUSINESS.md).
--
-- The computer stands next to your router (it uses the router peripheral) and is on the router's network. Set
-- the router's default plan to closed, with this portal, and with the free addresses a customer needs to pay:
-- your name server and the bank. /etc/isp.cfg:
--   { domain = "net.craft", name = "My Net", bank = "bank.craft", account = "net", password = "router password",
--     owner = "sam", plans = { { name = "Small", price = 2, rate = 20000, allowance = 500000, minutes = 60 } } }
-- The shared modules of this example lie in biz/, one folder up (examples/README.md).
package.path = "/pkg/members/?.lua;/pkg/desk/?.lua;" .. package.path
if shell then package.path = "/" .. fs.combine(shell.getRunningProgram(), "../../?.lua") .. ";" .. package.path end
local http = require("trunkline.http")
local net = require("trunkline.net")
local secure = require("trunkline.secure")
local store = require("trunkline.store")
local registry = require("trunkline.registry")
local staff = require("biz.staff")
local layout = require("trunkline.layout")
local portal = require("accounts.portal")
local ops = require("trunkline.ops")

if (...) == "members" then
  require("trunkline.accounts").command("web", "isp", { ... })
  return
end

local e, hidden, form, input, link, note_, whole = staff.e, staff.hidden, staff.form, staff.input, staff.link,
  staff.note, staff.whole
local page = staff.page

local path = (...) or "/etc/isp.cfg"
local config = store.readTable(path) or staff.setup(path, "New internet provider", {
  { "domain", "Domain", "net.craft" }, { "name", "Name of the network", "My Net" },
  { "bank", "Bank domain", "bank.craft" }, { "account", "Bank account", "net" },
  { "owner", "Owner username" }, { "password", "Router password" } })
local domain, bank = assert(config.domain), assert(config.bank)
local unit = config.unit or "coins" -- the word for the bank's money
local router = assert(peripheral.find("trunkline_router"), "put this computer next to your router")
-- A router with a password also keeps what it knows to itself: asking who sits at an address needs it.
if config.password then assert(router.unlock(config.password), "the router refuses the password") end

local DATA = "/srv/isp"
local ORDERS, PLANS, CUSTOMERS = DATA .. "/orders", DATA .. "/plans", DATA .. "/customers"
local MAX_PLANS, MAX_CUSTOMERS = 10, 500
-- order id -> { device, plan = number, sold = the plan as bought, price, state = "new"|"done", at }
local orders = store.readTable(ORDERS, {}) or {}
-- Finished orders are kept up to this many: the disk is small.
local MAX_CLOSED = 500
local function save()
  local closed = {}
  for id, order in pairs(orders) do
    if order.state == "done" then closed[#closed + 1] = id end
  end
  if #closed > MAX_CLOSED then
    table.sort(closed, function(a, b) return orders[a].at < orders[b].at end)
    for i = 1, #closed - MAX_CLOSED do orders[closed[i]] = nil end
  end
  assert(store.writeTable(ORDERS, orders))
end
local plans = store.readTable(PLANS) or config.plans or { { name = "Small", price = 2, rate = 20000,
  allowance = 500000, minutes = 60 } }
-- device -> { plan, price, spent, times, since, last }
local customers = store.readTable(CUSTOMERS, {}) or {}
local function saveCustomers() assert(store.writeTable(CUSTOMERS, customers)) end

local accounts = portal.accounts(config, domain)
local desk = staff.desk({ dir = DATA, title = config.name or domain,
  owner = config.owner and config.owner:lower(), accounts = accounts })

-- Plans go to devices on this router, found by the address the request came from. The router keeps one record for
-- each device; a plan which is running is the service on it.
local function running(record)
  if not (record and record.service and record.state == "active") then return nil end
  return { name = record.name, allowance = record.bytes or nil, rate = record.down or nil,
    ["until"] = record.ends or nil }
end

local function current(device)
  return running(router.device(device))
end

local function left(plan)
  local parts = {}
  if plan.allowance then parts[#parts + 1] = math.floor(plan.allowance / 1000) .. " kB left" end
  if plan["until"] then
    parts[#parts + 1] = math.max(0, math.ceil((plan["until"] - os.epoch("utc")) / 60000)) .. " min left"
  end
  return table.concat(parts, ", ")
end

local function describe(plan)
  return tostring(math.floor((plan.allowance or 0) / 1000)) .. " kB for " .. tostring(plan.minutes) .. " minutes"
end

-- What the router is to set for a bought or given plan.
local function service(plan)
  return { name = plan.name, down = plan.rate, up = plan.rate, allow = { "data", "voice", "text" } }
end

-- Never raises: a router which is gone or refuses the password must not lose a paid order.
local function setDevice(device, changes, options)
  local ran, ok, code, why = pcall(function()
    assert(router.unlock(config.password))
    return router.setDevice(device, changes, options)
  end)
  if not ran then return nil, nil, "The router did not accept it. Ask the provider." end
  return ok, code, why
end

-- Turning a paid plan on is an operation of trunkline.ops, and the router keeps a receipt for each request: after
-- a stop in between it says whether this one is on, so it is given once.
local turns = assert(ops.open(DATA))
local function opId(id) return "isp-" .. id end

local function turnOn(id, order, plan)
  local function unlocked() assert(router.unlock(config.password), "the router refuses the password") end
  local function grant()
    unlocked()
    if router.receipt(opId(id)) then return true end
    local old = current(order.device)
    -- The same plan again comes on top of what is left; another one replaces it, in one change.
    local changes = service(plan)
    changes.addSeconds = plan.minutes * 60
    if old and old.name == plan.name and (plan.allowance or 0) > 0 then
      changes.addBytes = plan.allowance
    else
      changes.bytes = (plan.allowance or 0) > 0 and plan.allowance or false
      changes.ends = false
    end
    local ok, code, why = router.setDevice(order.device, changes, { requestId = opId(id) })
    if not ok then return false, code, why end
    return true
  end
  return turns:run(opId(id), "plan", { ref = id }, {
    -- A router which is gone or refuses is "nothing done": the next try asks it again, and it gives only once.
    apply = function()
      local ran, ok, code, why = pcall(grant)
      if not ran then return false, "denied", "The router did not accept it. Ask the provider." end
      return ok, code, why
    end,
    verify = function()
      unlocked()
      if not router.receipt(opId(id)) then return "not_done" end
      return "done"
    end,
  })
end

local function toCheck(id)
  local record = turns:get(opId(id))
  return record and record.state == "review" and record or nil
end

-- A buyer may have paid without coming back yet, so a young order is never thrown away, and an old one only when
-- the bank itself says there is no payment. Returns false when this buyer, or everyone, has too many waiting.
local KEEP, PER_BUYER, MAX_UNPAID = 3600000, 5, 200

local function room(buyer)
  local mine, all, old = 0, 0, {}
  for id, order in pairs(orders) do
    if order.state == "new" and not order.paid then
      if os.epoch("utc") - order.at >= KEEP then
        old[#old + 1] = id
      else
        all = all + 1
        if order.buyer == buyer then mine = mine + 1 end
      end
    end
  end
  table.sort(old, function(a, b) return orders[a].at < orders[b].at end)
  for i = 1, math.min(#old, 3) do
    local id = old[i]
    local reply = http.get("https://" .. bank .. "/receipt?" .. http.buildQuery({ to = config.account, order = id }))
    if reply and reply.status == 404 then
      orders[id] = nil
    elseif reply and reply.status == 200 then
      orders[id].paid = true -- kept for when the buyer comes back
    end
  end
  return mine < PER_BUYER and all < MAX_UNPAID and all + #old < 1000
end

local handlers = {}

local function myPlan(response, name, since)
  local any = false
  for device, customer in pairs(customers) do
    -- Not the devices of an earlier member who had this name.
    if customer.who == name and not portal.newer(since, customer.named or customer.last) then
      any = true
      local plan = current(device)
      response:write("<p>Device ", e(device:sub(1, 8)), ": ",
        plan and e(plan.name) .. ", " .. left(plan) or "no plan now", "</p>")
    end
  end
  if not any then response:write("<p>Buy a plan while signed in and it shows here.</p>") end
end

---------------------------------------------------------------------------- customers: the domain's one account
-- Signing in is never needed to buy. It puts a name on the order, and shows it again later.
local sessions = accounts.on and require("trunkline.web").sessions({ name = "subscriber" })

-- The signed-in customer of this visit and their session, or nil.
local function customerOf(request)
  if not sessions or not request.headers then return nil end
  local session = sessions:peek(request)
  local data = session and session.data
  if not data or not data.name then return nil end
  if data.member and not accounts:person(data.name, data.member, data.uid) then return nil end
  if not data.member and not accounts.with then return nil end
  return data.name, session
end

if accounts.on then
  local function signInPage(response, session, message)
    page(response, "Sign in", layout.note(message, true), accounts.members
      and form("/account", session.token, "Sign in", input("Name", "name"), input("Password", "password", "password"))
      or "", accounts:link(), link("/", "Back"))
  end

  local function enter(request, response, session, name, tag, since, uid)
    sessions:renew(session, request, response)
    session.data.name, session.data.member, session.data.since = name, tag, since
    session.data.uid = uid
    return response:redirect("/account")
  end

  handlers["/account"] = function(request, response)
    if not request.secure then return response:redirect("https://" .. domain .. "/account") end
    local session = sessions:get(request, response)
    if request.method == "POST" then
      if not require("trunkline.web").checkToken(session, request) then
        return signInPage(response, session, "That form was old. Try again.")
      end
      if request.form.out then
        sessions:destroy(request, response)
        return response:redirect("/")
      end
      local person, why = accounts:check((request.form.name or ""):lower(), request.form.password,
        request.remoteAddress)
      if not person then return signInPage(response, session, why) end
      return enter(request, response, session, person.name, person.tag, person.since, person.uid)
    end
    local name, current = customerOf(request)
    if not name then return signInPage(response, session) end
    page(response, "Your account") -- the foot says who
    myPlan(response, name, current.data.since)
    response:write(form("/account", session.token, "Sign out", hidden("out", "yes")), link("/", "Back"))
  end

  if accounts.with then
    handlers["/signin/go"] = function(request, response)
      return response:redirect(accounts:go(sessions:get(request, response)))
    end
    handlers["/signin/return"] = function(request, response)
      local session = sessions:get(request, response)
      local name, since, uid = accounts:accept(session, request.query.signin)
      if not name then return signInPage(response, session, "Sign-in failed.") end
      return enter(request, response, session, name, nil, since, uid)
    end
  end
end

local function staffLink()
  local host = staff.deskHost()
  if host then return link("https://" .. host .. "/desk", "Staff") end
  return desk.owner and link("/desk", "Staff") or ""
end

handlers["/"] = function(request, response)
  local found = router.device(tostring(request.remoteAddress))
  local device = found and found.deviceId
  if not device then
    return page(response, config.name or domain, "<p>Join our network first, then come back.</p>",
      accounts.on and link("/account", "Your account") or "", staffLink())
  end
  if request.method == "POST" then
    local plan = plans[tonumber(request.form.plan) or 0]
    if not plan then return page(response, "No such plan", link("/", "Plans")) end
    if not room(device) then
      save()
      return page(response, "Too many unpaid orders", "<p>Pay for one, or try again later.</p>", link("/", "Back"))
    end
    local id = _G.trunkline.crypto.toHex(_G.trunkline.crypto.randomBytes(8))
    -- A copy: the orders file cannot hold one table twice.
    local sold = { name = plan.name, price = plan.price, rate = plan.rate, allowance = plan.allowance,
      minutes = plan.minutes }
    orders[id] = { device = device, plan = tonumber(request.form.plan), price = plan.price, sold = sold,
      state = "new", at = os.epoch("utc"), buyer = device, who = customerOf(request) }
    save()
    return response:redirect("https://" .. bank .. "/pay?" .. http.buildQuery({
      to = config.account, amount = tostring(plan.price), order = id, back = "https://" .. domain .. "/done",
      what = plan.name }))
  end
  page(response, config.name or domain)
  local mine = current(device)
  local function buy(i, button)
    return '<form method="post" action="/">' .. hidden("plan", i) .. '<input type="submit" value="' .. e(button)
      .. '"></form>'
  end
  if mine then
    response:write("<p>Your plan: ", e(mine.name), "</p><p>", left(mine), "</p>")
  elseif customers[device] then
    response:write("<p>Welcome back. Your plan has ended.</p>")
  end
  for i, plan in ipairs(plans) do
    local same = mine and mine.name == plan.name
    response:write("<h2>", e(plan.name), "</h2><p>", tostring(plan.price), " ", e(plan.price == 1 and unit:gsub("s$", "") or unit), ": ", describe(plan), "</p>",
      same and "<p>Renew to add to your remaining allowance.</p>" or "", buy(i, (same and "Renew " or "Buy ") .. plan.name))
  end
  if accounts.on then response:write(link("/account", "Your account")) end
  response:write(staffLink())
end

local function paid(id, order)
  local reply = http.get("https://" .. bank .. "/receipt?" .. http.buildQuery({ to = config.account, order = id }))
  if not reply or reply.status ~= 200 then return false end
  local receipt, issuer = secure.verifySigned(reply.body, "receipt")
  return receipt ~= nil and issuer == bank and receipt.order == id and receipt.to == config.account
    and receipt.amount == order.price
end

handlers["/done"] = function(request, response)
  local id = request.query.order or ""
  local order = orders[id]
  if not order then return page(response, "No such order", link("/", "Plans")) end
  if order.state == "done" then return page(response, "Already yours", "<p>This order is already on.</p>") end
  if not paid(id, order) then
    return page(response, "Not paid", "<p>The bank has no payment for this order.</p>", link("/", "Plans"))
  end
  local plan = order.sold or plans[order.plan]
  if not plan then return page(response, "Plan unavailable", "<p>Contact the provider for a refund.</p>") end
  -- Asking took a while: it may be on already.
  if order.state == "done" then return page(response, "Already yours", "<p>This order is already on.</p>") end
  if not order.paid then
    order.paid = true -- kept even when the router does not answer
    save()
  end
  local ok, code, why = turnOn(id, order, plan)
  if not ok then
    if code == "review" then
      return page(response, "Being checked", "<p>The provider has to look at this order. Ask them.</p>",
        link("/", "Plans"))
    end
    return page(response, "Not on yet", "<p>", e(why or "The router did not answer."), "</p>",
      link("/done?order=" .. id, "Try again"))
  end
  if order.state == "done" then return page(response, "Already yours", "<p>This order is already on.</p>") end
  order.state = "done"
  save()
  turns:forget(opId(id))
  local customer = customers[order.device]
  local count = 0
  for _ in pairs(customers) do count = count + 1 end
  -- Room for a new one: the longest gone without a plan goes, so that every customer can be seen and cut off.
  if not customer and count >= MAX_CUSTOMERS then
    local oldest
    for device, one in pairs(customers) do
      if not current(device) and (not oldest or one.last < customers[oldest].last) then oldest = device end
    end
    if oldest then
      customers[oldest], count = nil, count - 1
    end
  end
  if customer or count < MAX_CUSTOMERS then
    customer = customer or { since = os.epoch("utc"), spent = 0, times = 0 }
    customer.plan, customer.last = plan.name, os.epoch("utc")
    if order.who then customer.who, customer.named = order.who, os.epoch("utc") end
    customer.spent, customer.times = customer.spent + order.price, customer.times + 1
    customers[order.device] = customer
    saveCustomers()
  end
  page(response, "You are online", "<p>", e(plan.name), " is on. Enjoy.</p>", link("/", "Plans"))
end

---------------------------------------------------------------------------- what staff can do
-- The provider's own desk pages and the owner's desk (docs/DESK.md) both call these.
local admin = {}

function admin.cut(me, device)
  if not customers[device or ""] then return nil, "No such customer." end
  assert(router.unlock(config.password))
  setDevice(device, { service = false })
  desk:log(me, "cut off " .. device:sub(1, 8))
  return "Cut off."
end

function admin.give(me, device, plan)
  if not customers[device or ""] or not plan then return nil, "No such customer or plan." end
  local changes = service(plan)
  changes.bytes = plan.allowance or false
  changes.ends = os.epoch("utc") + plan.minutes * 60000
  local ok, _, why = setDevice(device, changes)
  if not ok then return nil, why end
  desk:log(me, "gave " .. device:sub(1, 8) .. " a free " .. plan.name)
  return "Given."
end

-- What the staff found out about an order which could not be checked: the plan is on, or it is not.
function admin.decide(me, id, on)
  local order = orders[id or ""]
  if not order or not toCheck(id) then return nil, "There is nothing to decide." end
  local ok, code, message = turns:resolve(opId(id), on and "done" or "retry", me)
  if not ok then return nil, message or code end
  if on then
    order.state = "done"
    save()
    turns:forget(opId(id))
  end
  desk:log(me, (on and "marked on " or "allowed turning on again ") .. id:sub(1, 8))
  return on and "Marked as on." or "The buyer can try again."
end

local function checks()
  local out = {}
  for _, one in ipairs(turns:review() or {}) do
    local id = one.id:match("^isp%-(.+)$")
    if id and orders[id] then out[#out + 1] = { id = id, order = orders[id], evidence = one.evidence } end
  end
  return out
end

function admin.removePlan(me, i)
  if not plans[i or 0] then return nil, "No such plan." end
  desk:log(me, "removed the plan " .. plans[i].name)
  table.remove(plans, i)
  assert(store.writeTable(PLANS, plans))
  return "Removed."
end

-- rate and data in kB; i is the plan to change, or nil for a new one.
function admin.savePlan(me, i, name, price, rate, kb, minutes)
  name = (name or ""):sub(1, 20)
  if name == "" or name:find("%c") or not (price and rate and kb and minutes) then
    return nil, "Fill in every box with whole numbers."
  end
  if not plans[i or 0] and #plans >= MAX_PLANS then return nil, "That is too many plans." end
  plans[plans[i or 0] and i or #plans + 1] = { name = name, price = price, rate = rate * 1000,
    allowance = kb * 1000, minutes = minutes }
  assert(store.writeTable(PLANS, plans))
  desk:log(me, ("set the plan %s at %d"):format(name, price))
  return "Saved."
end

---------------------------------------------------------------------------- the provider's own desk
desk:mount(handlers, function(response, session, who)
  local count, spent = 0, 0
  for _, customer in pairs(customers) do count, spent = count + 1, spent + customer.spent end
  page(response, (config.name or domain) .. " desk", "<p>Signed in as ", e(who.name), "</p>",
    "<p>", tostring(count), " customers, ", tostring(spent), " ", e(unit), " so far</p>",
    link("/desk/customers", "Customers"), link("/desk/plans", "Plans"), desk:footer(session, who))
end)

handlers["/desk/customers"] = desk:guard(function(request, response, session, who)
  local note
  local f = request.form
  if request.method == "POST" then
    local done, why
    if f.order then
      done, why = admin.decide(who.name, f.order, f.on ~= nil)
    elseif f.cut then
      done, why = admin.cut(who.name, f.device)
    else
      done, why = admin.give(who.name, f.device, plans[tonumber(f.plan) or 0])
    end
    note = done or why
  end
  local devices = {}
  for device in pairs(customers) do devices[#devices + 1] = device end
  table.sort(devices, function(a, b) return customers[a].last > customers[b].last end)
  local active = {}
  for device in pairs(customers) do active[device] = current(device) end
  local first = ((whole(request.query.page, 1, 1000) or 1) - 1) * 5
  page(response, "Customers", note_(note))
  for _, check in ipairs(checks()) do
    response:write("<p>Check device ", e(check.order.device:sub(1, 8)), ": ", e(check.evidence or ""), "</p>",
      form("/desk/customers", session.token, "The plan is on", hidden("order", check.id), hidden("on", "yes")),
      form("/desk/customers", session.token, "Not on", hidden("order", check.id)))
  end
  for i = first + 1, math.min(#devices, first + 5) do
    local device, customer = devices[i], customers[devices[i]]
    local live = active[device]
    response:write("<h2>Device ", e(device:sub(1, 8)), "</h2><p>", e(customer.plan), ", bought ",
      tostring(customer.times), " times, ", tostring(customer.spent), " ", e(unit), "</p><p>",
      live and "Online: " .. left(live) or "No plan now, last " .. staff.ago(customer.last), "</p>")
    for n, plan in ipairs(plans) do
      response:write(form("/desk/customers", session.token, "Give " .. plan.name .. " free", hidden("device", device),
        hidden("plan", n)))
    end
    if live then
      response:write(form("/desk/customers", session.token, "Cut off", hidden("device", device),
        hidden("cut", "yes")))
    end
  end
  if #devices == 0 then response:write("<p>No customers yet.</p>") end
  if first + 5 < #devices then response:write(link("/desk/customers?page=" .. (first / 5 + 2), "Older")) end
  response:write(link("/desk", "Back"))
end)

handlers["/desk/plans"] = desk:guard(function(request, response, session, who)
  local note
  local f = request.form
  if request.method == "POST" then
    local done, why
    if f.remove then
      done, why = admin.removePlan(who.name, tonumber(f.i))
    else
      done, why = admin.savePlan(who.name, tonumber(f.i), f.name, whole(f.price), whole(f.rate, 1, 100000),
        whole(f.kb, 1, 1000000), whole(f.minutes, 1, 525600))
    end
    note = done or why
  end
  local function fields(plan)
    return input("Name", "name", "text", plan.name) .. input("Price", "price", "text", plan.price)
      .. input("Speed kB/s", "rate", "text", plan.rate and math.floor(plan.rate / 1000))
      .. input("Data kB", "kb", "text", plan.allowance and math.floor(plan.allowance / 1000))
      .. input("Minutes", "minutes", "text", plan.minutes)
  end
  page(response, "Plans", note_(note))
  for i, plan in ipairs(plans) do
    response:write("<h2>", e(plan.name), "</h2>",
      form("/desk/plans", session.token, "Save", hidden("i", i), fields(plan)),
      form("/desk/plans", session.token, "Remove " .. plan.name, hidden("i", i), hidden("remove", "yes")))
  end
  response:write("<h2>New plan</h2>", form("/desk/plans", session.token, "Add", fields({})), link("/desk", "Back"))
end)

---------------------------------------------------------------------------- the provider's section of the desk
local function by(ctx) return ctx.who or "console" end

local function planNamed(name)
  for i, plan in ipairs(plans) do
    if plan.name == name then return plan, i end
  end
end

local offered = { name = "plan", label = "Plan", type = "select", options = {}, required = true }

local section = require("ownerdesk.desk").section({
  id = "isp", title = "Provider",
  view = function()
    local devices, rows, forSale, names, spent = {}, {}, {}, {}, 0
    local active = {}
    for device in pairs(customers) do active[device] = current(device) end
    for device, customer in pairs(customers) do devices[#devices + 1], spent = device, spent + customer.spent end
    table.sort(devices, function(a, b) return customers[a].last > customers[b].last end)
    for i = 1, #devices do
      local device, customer = devices[i], customers[devices[i]]
      local live = active[device]
      rows[#rows + 1] = { id = device, text = customer.who or ("Device " .. device:sub(1, 8)),
        note = customer.plan .. ": " .. (live and left(live) or "ended " .. staff.ago(customer.last))
          .. ", " .. customer.spent .. " " .. unit, actions = { "give", live and "cut" or nil } }
    end
    for i, plan in ipairs(plans) do
      forSale[#forSale + 1] = { id = plan.name, text = plan.name,
        note = plan.price .. " " .. (plan.price == 1 and unit:gsub("s$", "") or unit) .. ": " .. describe(plan), actions = { "remove" } }
      names[i] = plan.name
    end
    offered.options = names
    local unsure = {}
    for _, check in ipairs(checks()) do
      unsure[#unsure + 1] = { id = check.id, text = "Device " .. check.order.device:sub(1, 8),
        note = check.evidence, actions = { "on", "off" } }
    end
    return {
      figures = { { label = "Customers", value = #devices }, { label = "Coins so far", value = spent } },
      lists = { { title = "To check", empty = "Nothing to check.", rows = unsure },
        { title = "Customers", empty = "No customers yet.", rows = rows },
        { title = "Plans", rows = forSale, actions = { "save" } } },
    }
  end,
  actions = {
    give = { label = "Give free", fields = { offered },
      run = function(values, ctx) return admin.give(by(ctx), ctx.row, (planNamed(values.plan))) end },
    cut = { label = "Cut off", confirm = "Cut this device off?",
      run = function(_, ctx) return admin.cut(by(ctx), ctx.row) end },
    on = { label = "The plan is on", run = function(_, ctx) return admin.decide(by(ctx), ctx.row, true) end },
    off = { label = "Not on", run = function(_, ctx) return admin.decide(by(ctx), ctx.row, false) end },
    remove = { label = "Remove", confirm = "Stop selling this plan?", run = function(_, ctx)
      local _, i = planNamed(ctx.row)
      return admin.removePlan(by(ctx), i)
    end },
    save = { label = "Add or change a plan", fields = {
      { name = "name", label = "Name", required = true, max = 20 },
      { name = "price", label = "Price", required = true, max = 7 },
      { name = "rate", label = "Speed kB/s", required = true, max = 6 },
      { name = "kb", label = "Data kB", required = true, max = 7 },
      { name = "minutes", label = "Minutes", required = true, max = 6 } },
      run = function(values, ctx)
        local _, i = planNamed(values.name)
        return admin.savePlan(by(ctx), i, values.name, whole(values.price), whole(values.rate, 1, 100000),
          whole(values.kb, 1, 1000000), whole(values.minutes, 1, 525600))
      end },
  },
})

if not secure.loadCert(domain) then assert(secure.newCert(domain)) end
if not accounts.members and not staff.deskHost() then staff.firstPassword(desk.users, desk.owner) end
staff.frame(handlers, config.name or domain, { { "Bank", "https://" .. bank .. "/" } }, customerOf)
local server = http.server({ default = { root = DATA .. "/www", host = domain, secure = true, redirect = true,
  handlers = handlers } })
local scheduler = net.scheduler()
assert(server:start(scheduler))
staff.publish("isp", section)
print((config.name or domain) .. " sells plans at https://" .. domain)
scheduler:spawn(function()
  while true do
    sleep(3600)
    secure.autoRenew()
    registry.autoRenew()
  end
end)
staff.run("isp", scheduler)
