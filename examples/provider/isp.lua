-- An internet provider for home and mobile lines: accounts, free or prepaid plans, the access protocol of
-- docs/protocols/access.md on secure port 7443, the service set on each customer's record at the access router, and the provider's
-- registration at the registry. One way among many: copy it and make it yours.
--
--   isp.lua [settings]                          run (/etc/isp.cfg)
--   isp.lua add <account> <password> [settings]
--   isp.lua credit <account> <amount> [settings]
--   isp.lua list [settings]
--   isp.lua import <file> [settings]            accounts from a table file (docs/protocols/migration.md)
--
-- The computer stands beside its access router (the router peripheral) and holds the key of its sign-in name, or
-- may register it. The settings are a table: isp.cfg beside this file.
local auth = require("trunkline.auth")
local limit = require("trunkline.limit")
local logs = require("trunkline.log")
local net = require("trunkline.net")
local store = require("trunkline.store")
local wire = require("trunkline.wire")

local args = { ... }
local command = "run"
if args[1] == "add" or args[1] == "credit" or args[1] == "list" or args[1] == "import" then
  command = table.remove(args, 1)
end
local positional = { add = 2, credit = 2, list = 0, import = 1, run = 0 }
local configPath = args[positional[command] + 1] or "/etc/isp.cfg"
local config = store.readTable(configPath)
if not config then
  printError("No settings in " .. configPath .. ". Copy isp.cfg there and change it.")
  return
end
local DATA = config.data or "/srv/provider/isp"
local STATE = fs.combine(DATA, "state")
local PORT = config.port or 7443
local MAX_ACCOUNTS, MAX_DONE = 500, 200

local log = logs.open(fs.combine(DATA, "isp.log"), { echo = true })
local function note(text, ...) log:info(text, ...) end

---------------------------------------------------------------------------- state
-- One file holds accounts and orders, so that a charge and its order are written together. It is read for each
-- request: the commands above change it while the server runs. change() must not wait.
local function load()
  local state, code, message = store.readTable("/" .. STATE, {})
  if not state then error("cannot read " .. STATE .. ": " .. tostring(message or code), 0) end
  state.accounts, state.orders, state.guests = state.accounts or {}, state.orders or {}, state.guests or {}
  return state
end

local function change(edit)
  local state = load()
  local a, b, c = edit(state)
  local ok, code, message = store.writeTable("/" .. STATE, state)
  if not ok then error("cannot save " .. STATE .. ": " .. tostring(message or code), 0) end
  return a, b, c
end

local function validAccount(name)
  return type(name) == "string" and name:match("^[%w_%-]+$") ~= nil and #name <= 32
end

local function count(map)
  local n = 0
  for _ in pairs(map) do n = n + 1 end
  return n
end

-- Makes or repasswords an account. record: what auth.register gives.
local function setAccount(state, name, record, balance, plan)
  local account = state.accounts[name]
  if not account then
    if count(state.accounts) >= MAX_ACCOUNTS then return nil, "limit", "no more accounts" end
    account = { balance = 0 }
    state.accounts[name] = account
  end
  account.salt, account.verifier, account.iterations = record.salt, record.verifier, record.iterations
  account.balance = balance or account.balance
  account.plan = plan or account.plan
  return account
end

local function planNamed(name)
  for _, plan in ipairs(config.plans or {}) do
    if plan.plan == name then return plan end
  end
end

---------------------------------------------------------------------------- commands
if command == "add" then
  local name, password = args[1], args[2]
  if not validAccount(name) or not password then return printError("isp.lua add <account> <password>") end
  local record = assert(auth.register(password))
  change(function(state) assert(setAccount(state, name, record)) end)
  return print("Account " .. name .. " saved.")
elseif command == "credit" then
  local name, amount = args[1], tonumber(args[2])
  if not name or not amount then return printError("isp.lua credit <account> <amount>") end
  local balance = change(function(state)
    local account = state.accounts[name]
    if not account then return end
    account.balance = math.max(0, account.balance + math.floor(amount))
    return account.balance
  end)
  return print(balance and (name .. " has " .. balance .. ".") or "No account " .. name .. ".")
elseif command == "list" then
  for name, account in pairs(load().accounts) do
    print(("%s  credit %d  %s %s"):format(name, account.balance, account.plan or "-", account.line or ""))
  end
  return
elseif command == "import" then
  local input = args[1] and store.readTable(args[1])
  if not input or type(input.accounts) ~= "table" then return printError("The file holds { accounts = {...} }.") end
  for _, entry in ipairs(input.accounts) do
    local record = entry.password and auth.register(entry.password)
      or (entry.verifier and { salt = entry.salt, verifier = entry.verifier, iterations = entry.iterations })
    if validAccount(entry.name) and record then
      change(function(state) setAccount(state, entry.name, record, entry.balance, entry.plan) end)
      print("Imported " .. entry.name)
    else
      print("Skipped " .. tostring(entry.name) .. ": a name and a password or verifier")
    end
  end
  return
end

---------------------------------------------------------------------------- the access router
local function findRouter()
  if config.router and peripheral.isPresent(config.router) then return peripheral.wrap(config.router) end
  return peripheral.find("trunkline_router")
end

local asked = false
-- A call of the router: its result, or nil, code, message. Asks its owner for the right once.
local function router(method, ...)
  local device = findRouter()
  if not device then return nil, "unavailable", "no router beside this computer" end
  if not device[method] then return nil, "unavailable", "the router has no " .. method end
  if config.routerPassword and device.unlock then pcall(device.unlock, config.routerPassword) end
  local ran, result, code, message = pcall(device[method], ...)
  if not ran then return nil, "unavailable", tostring(result) end
  if result == nil and code == "denied" and not asked and device.requestAccess then
    asked = true
    pcall(device.requestAccess, os.getComputerLabel() or "isp", { "lines", "settings" })
    note("router says denied: allow this computer on its screen, page Computers")
  end
  return result, code, message
end

-- Who is at this address: the router's record of the device. A house is its home router.
local function attachment(address)
  local result, code, message = router("device", address)
  if type(result) ~= "table" then return nil, code or "no_line", message or "no line at that address" end
  return result
end

local function limited(value)
  if value and value > 0 then return value end
  return false
end

---------------------------------------------------------------------------- orders
-- An order is written down, with its price taken, before the router is asked, and keeps one request id until the
-- router answers. Asked twice, the router installs it once.
local function finish(id, state, reason)
  change(function(data)
    local order = data.orders[id]
    if not order or order.state ~= "pending" then return end
    order.state, order.reason = state, reason
    local account = order.account and data.accounts[order.account]
    if state == "done" and account then
      account.plan, account.line = order.plan, order.line
    elseif state == "done" then
      data.guests[order.line] = order.plan
    elseif state == "failed" and account then
      account.balance = account.balance + (order.cost or 0)
    end
    local done = {}
    for key, each in pairs(data.orders) do
      if each.state ~= "pending" then done[#done + 1] = key end
    end
    if #done > MAX_DONE then
      table.sort(done, function(a, b) return data.orders[a].at < data.orders[b].at end)
      for i = 1, #done - MAX_DONE do data.orders[done[i]] = nil end
    end
  end)
end

local LATER = { unavailable = true, denied = true, limit = true, rate_limited = true, storage_full = true }

-- true when the order is on; otherwise nil, code, message ("pending" stays and is tried again).
local function apply(id)
  local order = load().orders[id]
  if not order then return nil, "not_found", "no such order" end
  if order.state == "done" then return true end
  if order.state == "failed" then return nil, order.reason or "conflict", "that order failed; make a new one" end
  -- The order id is the request id: asked twice, the router sets the service once.
  local receipt, code, message = router("setDevice", order.line, order.change, { requestId = id })
  if receipt or code == "conflict" then
    finish(id, "done")
    note("order %s on: %s %s", id, order.account or "guest", order.plan)
    return true
  end
  if LATER[code] and os.epoch("utc") - order.at < 86400000 then
    return nil, "pending", "waiting: " .. tostring(message or code)
  end
  finish(id, "failed", code)
  note("order %s failed: %s", id, tostring(message or code))
  return nil, code or "unavailable", message or "the router refused it"
end

local function order(id, account, att, plan, renew)
  local existing = load().orders[id]
  if existing then
    if existing.account ~= account or existing.plan ~= plan.plan or (not account and existing.line ~= att.deviceId) then
      return nil, "conflict", "that order id was used for something else"
    end
    return apply(id)
  end
  local price = plan.price or 0
  local running = att.service and att.state == "active"
  local ok, code, message = change(function(data)
    local person = account and data.accounts[account]
    if price > 0 then
      if not person then return nil, "denied", "sign in first" end
      if person.balance < price then return nil, "no_funds", "not enough credit" end
      person.balance = person.balance - price
    end
    local same = renew or (person and person.plan == plan.plan) or (not person and data.guests[att.deviceId] == plan.plan)
    local allow = {}
    if plan.data ~= false then allow[#allow + 1] = "data" end
    if plan.voice ~= false then allow[#allow + 1] = "voice" end
    if plan.text ~= false then allow[#allow + 1] = "text" end
    local changes = { name = account or "guest", down = limited(plan.downRate), up = limited(plan.upRate),
      allow = allow }
    if same and running then
      -- The same plan again: data and time come on top of what is left.
      if (plan.bytes or 0) > 0 then changes.addBytes = plan.bytes end
    else
      changes.bytes, changes.ends = limited(plan.bytes), false
    end
    if (plan.seconds or 0) > 0 then changes.addSeconds = plan.seconds end
    data.orders[id] = { account = account, line = att.deviceId, plan = plan.plan, cost = price, state = "pending",
      at = os.epoch("utc"), change = changes }
    return true
  end)
  if not ok then return nil, code, message end
  return apply(id)
end

---------------------------------------------------------------------------- the protocol
local function statusOf(account, att)
  local person = account and load().accounts[account]
  local record = router("device", att.deviceId)
  local reply = { line = att.deviceId, session = att.deviceId, active = false,
    balance = person and person.balance or nil }
  if record and record.state == "active" and record.service then
    local allow = {}
    for _, kind in ipairs(record.allow) do allow[kind] = true end
    reply.active, reply.plan = true, person and person.plan or load().guests[att.deviceId]
    reply.remaining, reply["until"] = record.bytes or -1, record.ends or 0
    reply.downRate, reply.upRate = record.down or 0, record.up or 0
    reply.data, reply.voice, reply.text = allow.data == true, allow.voice == true, allow.text == true
  end
  return reply
end

local tries, signups = limit.new(5, 300), limit.new(3, 600)

local function offers(account)
  local out = {}
  for _, plan in ipairs(config.plans or {}) do
    out[#out + 1] = { plan = plan.plan, name = plan.name, price = plan.price or 0, downRate = plan.downRate or 0,
      upRate = plan.upRate or 0, bytes = plan.bytes or 0, seconds = plan.seconds or 0, data = plan.data ~= false,
      voice = plan.voice ~= false, text = plan.text ~= false }
  end
  return out
end

local ops = {}

function ops.hello(peer, request, session, att)
  return peer:reply(request, { provider = config.name or config.domain, server = config.domain, line = att.deviceId,
    session = att.deviceId, terms = config.terms, register = config.signup == true, guests = config.guests == true })
end

function ops.challenge(peer, request, session)
  local name = request.account
  local account = validAccount(name) and load().accounts[name]
  if not account then return peer:fail(request, "not_found", "no such account") end
  session.challenge = { account = name, nonce = auth.nonce(), at = os.clock() }
  return peer:reply(request, { account = name, nonce = session.challenge.nonce, salt = account.salt,
    iterations = account.iterations })
end

function ops.proof(peer, request, session, att)
  local challenge = session.challenge
  session.challenge = nil
  if not challenge or challenge.account ~= request.account or os.clock() - challenge.at > 60 then
    return peer:fail(request, "expired", "ask for a new challenge")
  end
  if not tries:take(att.deviceId .. " " .. challenge.account) then
    return peer:fail(request, "rate_limited", "too many tries; wait a few minutes")
  end
  local account = load().accounts[challenge.account]
  if not account or not auth.check(account.verifier, "access", config.domain, challenge.account, challenge.nonce,
      request.proof) then
    return peer:fail(request, "denied", "wrong account or password")
  end
  session.account = challenge.account
  return peer:reply(request, { account = session.account })
end

function ops.register(peer, request, session, att)
  if not config.signup then return peer:fail(request, "denied", "ask the provider for an account") end
  local function hexed(value, length)
    return type(value) == "string" and #value == length and value:match("^%x+$") ~= nil
  end
  local rounds = request.iterations
  if not validAccount(request.account) or not hexed(request.salt, 32) or not hexed(request.verifier, 64)
      or type(rounds) ~= "number" or rounds ~= math.floor(rounds) or rounds < 1 or rounds > 50000 then
    return peer:fail(request, "bad_request", "account, salt, verifier and iterations")
  end
  if load().accounts[request.account] then return peer:fail(request, "conflict", "that name is taken") end
  if not signups:take(att.deviceId) then return peer:fail(request, "rate_limited", "try again later") end
  local made, code, message = change(function(state)
    return setAccount(state, request.account,
      { salt = request.salt, verifier = request.verifier, iterations = rounds })
  end)
  if not made then return peer:fail(request, code, message) end
  note("new account %s", request.account)
  return peer:reply(request, { account = request.account })
end

function ops.offer(peer, request, session)
  local person = session.account and load().accounts[session.account]
  return peer:reply(request, { plans = offers(session.account), balance = person and person.balance or nil })
end

local function buy(peer, request, session, att, renew)
  if not session.account and not config.guests then return peer:fail(request, "denied", "sign in first") end
  if type(request.order) ~= "string" or not request.order:match("^%x+$") or #request.order > 32 then
    return peer:fail(request, "bad_request", "order is up to 32 hex characters")
  end
  local name = request.plan
  if renew and not name then
    local person = session.account and load().accounts[session.account]
    name = person and person.plan or load().guests[att.deviceId]
  end
  local plan = planNamed(name)
  if not plan then return peer:fail(request, "unknown_plan", "no such plan") end
  local ok, code, message = order(request.order, session.account, att, plan, renew)
  if not ok then return peer:fail(request, code, message) end
  local reply = statusOf(session.account, att)
  reply.order = request.order
  return peer:reply(request, reply)
end

function ops.activate(peer, request, session, att) return buy(peer, request, session, att, false) end
function ops.renew(peer, request, session, att) return buy(peer, request, session, att, true) end

function ops.status(peer, request, session, att)
  return peer:reply(request, statusOf(session.account, att))
end

function ops.release(peer, request, session, att)
  if not session.account and not config.guests then return peer:fail(request, "denied", "sign in first") end
  local record = router("device", att.deviceId)
  if not record or not record.service then return peer:fail(request, "not_found", "no service on this line") end
  local ok, code, message = router("setDevice", att.deviceId, { service = false })
  if not ok then return peer:fail(request, code or "unavailable", message) end
  note("released %s", att.deviceId)
  return peer:reply(request, { line = att.deviceId, released = true })
end

local function serve(conn, cert)
  local secure = require("trunkline.secure")
  if not secure.wrapServer(conn, cert) then return end
  local peer, session = wire.new(conn, { timeout = 30 }), {}
  for _ = 1, 40 do
    local request, code, message = peer:receive(60)
    if not request then
      if code == "bad_request" or code == "unsupported_version" then peer:refuse(code, message) end
      return
    end
    local handler = ops[request.op]
    if not handler then
      peer:fail(request, "unknown_op", "no operation " .. tostring(request.op))
    else
      -- Where the request comes from says which line it is; nothing the customer sends does.
      local att, why, text = attachment(conn.remoteAddress)
      if not att then
        peer:fail(request, why == "unavailable" and why or "no_line", text)
      else
        -- A connection stays with the line it signed in on.
        if session.line and session.line ~= att.deviceId then session = {} end
        session.line = att.deviceId
        handler(peer, request, session, att)
      end
    end
  end
end

---------------------------------------------------------------------------- phones
-- mobilePlan names a free plan which every phone on this router's towers gets by itself, as a guest: nothing to
-- sign. Only a phone without any service is touched, never a home line and never an account's line.
local refused = false

local function mobilePlan()
  local plan = planNamed(config.mobilePlan)
  if plan and (plan.price or 0) == 0 then return plan end
  if not refused then
    refused = true
    note("mobilePlan %s is not used: it has to be one of the plans, with price 0", tostring(config.mobilePlan))
  end
end

-- Devices which an account holds or has an order for: theirs to decide.
local function taken(data, device)
  for _, account in pairs(data.accounts) do
    if account.line == device then return true end
  end
  for _, each in pairs(data.orders) do
    if each.line == device and each.state == "pending" then return true end
  end
  return false
end

local function serveMobiles(plan)
  local page = router("devices", { only = "online" })
  if type(page) ~= "table" then return end
  for _, att in ipairs(page.devices) do
    if (att.kind == "wireless" or att.kind == "phone") and not att.service and not taken(load(), att.deviceId) then
      local ok, code, message = order(wire.newId(), nil, att, plan, false)
      if not ok then note("phone %s: %s", att.deviceId, tostring(message or code)) end
    end
  end
end

local function mobiles()
  local plan = config.mobilePlan and mobilePlan()
  if not plan then return end
  while true do
    local ran, problem = pcall(serveMobiles, plan)
    if not ran then note("phones: %s", tostring(problem)) end
    -- Sooner when the router says that a device joined.
    local timer = os.startTimer(3)
    repeat
      local event, value, change = os.pullEvent()
    until event == "timer" and value == timer
      or event == "trunkline_device" and type(change) == "table" and change.action == "joined"
  end
end

---------------------------------------------------------------------------- setting up
-- Each step is retried until it works, so that the order in which the world's computers start does not matter.
local function until_(what, work)
  local told
  while true do
    local ran, ok, code, message = pcall(work)
    if ran and ok then return ok end
    local why = tostring(ran and (message or code) or ok)
    if why ~= told then
      told = why
      note("waiting for %s: %s", what, why)
    end
    sleep(15)
  end
end

local function certificate()
  local secure = require("trunkline.secure")
  local registry = require("trunkline.registry")
  local domain = assert(config.domain, "domain is missing in the settings")
  local address, code, message = net.localAddress()
  if not address then return nil, code, message end
  -- The key of acme.craft speaks for net.acme.craft too.
  local owned = secure.domainOf(domain)
  if not registry.loadKey(owned) then
    local made, why, text = registry.register(owned)
    if not made then return nil, why, text end
  end
  if config.publish ~= false then
    local info, why, text = registry.info(owned)
    if not info then return nil, why, text end
    local records, found = {}, false
    for _, record in ipairs(info.records or {}) do
      if record.n == domain and record.t == "A" then
        found = record.a == address
      else
        records[#records + 1] = record
      end
    end
    if not found then
      records[#records + 1] = { n = domain, t = "A", ttl = 60, a = address }
      local ok, failed, said = registry.setRecords(owned, records)
      if not ok then return nil, failed, said end
    end
  end
  local cert = secure.loadCert(domain)
  if cert and (cert.expires or 0) > os.epoch("utc") + 86400000 then return cert end
  local made, why, text = secure.newCert(domain)
  if not made then return nil, why, text end
  return secure.loadCert(domain)
end

local function announce()
  if not config.provider then return end
  local provider = require("trunkline.provider")
  local me = until_("the registry", function() return provider.register(config.provider) end)
  if config.prefixLength and #(me.prefixes or {}) == 0 then
    me = until_("an address block", function()
      return provider.requestPrefix(config.provider, config.prefixLength)
    end)
  end
  note("provider %s is AS%s, addresses %s", config.provider, tostring(me.asn),
    table.concat(me.prefixes or {}, " "))
  -- The router learns whose it is, so that it may use the public block.
  until_("the router to take the provider number", function() return router("set", { provider = me.asn }) end)
end

-- Devices without service learn where to sign in from the router's rules.
local function portal()
  if config.setPortal == false then return end
  local wanted = "https://" .. config.domain .. "/"
  local told = false
  while true do
    local rules = router("rules")
    if type(rules) == "table" and not rules.open and rules.portal == wanted then return end
    if type(rules) == "table" and router("setRules", { open = false, portal = wanted, free = config.free }) then
      return note("devices without service now sign in at %s", config.domain)
    end
    if not told then
      told = true
      note("set the router to sign-in page only, portal %s", wanted)
    end
    sleep(60)
  end
end

local scheduler = net.scheduler(function(problem) note("error: %s", tostring(problem)) end)
scheduler:spawn(function()
  local cert = until_("a certificate", certificate)
  local server = until_("port " .. PORT, function()
    return net.serve(PORT, function(conn) serve(conn, cert) end, { scheduler = scheduler, maxClients = 8 })
  end)
  note("selling on %s:%d", config.domain, server.port)
  while true do
    sleep(3600)
    cert = certificate() or cert
  end
end)
scheduler:spawn(portal)
scheduler:spawn(mobiles)
scheduler:spawn(announce)
scheduler:spawn(function()
  while true do
    local ran, problem = pcall(function()
      for id, each in pairs(load().orders) do
        if each.state == "pending" then apply(id) end
      end
    end)
    if not ran then note("retry: %s", tostring(problem)) end
    sleep(10)
  end
end)
scheduler:run()
