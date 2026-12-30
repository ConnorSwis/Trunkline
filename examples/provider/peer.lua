-- Peering between two providers: the protocol of docs/protocols/peering.md on port 7179. It says which public
-- blocks it can reach, takes the neighbour's, installs them on the border router with a preference, lets traffic of
-- one neighbour through to another only where the settings say so, and withdraws everything a silent peer said.
--
--   peer.lua [settings]      (/etc/peer.cfg; peer.cfg beside this file explains the fields)
--
-- The computer stands beside its border router (the router peripheral).
local limit = require("trunkline.limit")
local logs = require("trunkline.log")
local net = require("trunkline.net")
local store = require("trunkline.store")
local wire = require("trunkline.wire")

local configPath = ... or "/etc/peer.cfg"
local config = store.readTable(configPath)
if not config then
  printError("No settings in " .. configPath .. ". Copy peer.cfg there and change it.")
  return
end
local DATA = config.data or "/srv/provider/peer"
local PORT = config.port or 7179
local KEEPALIVE, SILENCE, ROUTE_TTL, INSTALLED_FOR, MAX_ROUTES = 10, 30, 3600, 90, 256
local log = logs.open(fs.combine(DATA, "peer.log"), { echo = true })
local function note(text, ...) log:info(text, ...) end

-- One line each time something starts or stops being wrong, not one for every try.
local troubles = {}
local function trouble(what, why)
  why = why and tostring(why) or nil
  if troubles[what] ~= why then
    troubles[what] = why
    if why then note("%s: %s", what, why) else note("%s: fine again", what) end
  end
end

local function wall() return os.epoch("utc") end
local function id(asn) return "as" .. asn end

local myAsn = config.asn
local ownPrefixes = config.export or {}
local peers, order = {}, {} -- asn -> {settings, routes = {prefix -> route}, live, lastRevision}
local changed = 0 -- counts changes of what may be exported

for _, each in ipairs(config.peers or {}) do
  peers[each.asn] = { settings = each, routes = {} }
  order[#order + 1] = each.asn
end

---------------------------------------------------------------------------- the border router
local function findRouter()
  if config.router and peripheral.isPresent(config.router) then return peripheral.wrap(config.router) end
  return peripheral.find("trunkline_router")
end

local asked = false
local function router(method, ...)
  local device = findRouter()
  if not device then return nil, "unavailable", "no router beside this computer" end
  if not device[method] then return nil, "unavailable", "the router has no " .. method end
  if config.routerPassword and device.unlock then pcall(device.unlock, config.routerPassword) end
  local ran, result, code, message = pcall(device[method], ...)
  if not ran then return nil, "unavailable", tostring(result) end
  -- "no provider" is also "denied", but no right is missing: the router has not been told its number yet.
  if result == nil and code == "denied" and not asked and device.requestAccess
      and not tostring(message):find("no provider", 1, true) then
    asked = true
    pcall(device.requestAccess, os.getComputerLabel() or "peering", { "routes", "settings" })
    note("router says denied: allow this computer on its screen, page Computers")
  end
  return result, code, message
end

local revision = 0
local function nextRevision()
  revision = math.max(revision + 1, wall())
  return revision
end

-- How long the last table stays on the backup link while a lost connection is made again.
local HELD_FOR = 60

-- One whole set for the router, over one link. routes may be nil: then only the way to the peering computer.
local function set(asn, peerId, link, routes, limitUntil)
  local s = peers[asn].settings
  local untilAt, entries, seen = math.min(wall() + INSTALLED_FOR * 1000, limitUntil or math.huge), {}, {}
  local function add(prefix, originAsn, path, expires)
    if seen[prefix] then return end
    seen[prefix] = true
    entries[#entries + 1] = { prefix = prefix, nextHop = link.nextHop, port = link.port, originAsn = originAsn,
      path = path, preference = link.preference, ["until"] = math.min(untilAt, expires or untilAt) }
  end
  local prefixes = {}
  for prefix, route in pairs(routes or {}) do
    if route.expires > wall() then prefixes[#prefixes + 1] = prefix end
  end
  table.sort(prefixes)
  for _, prefix in ipairs(prefixes) do
    local route = routes[prefix]
    add(prefix, route.originAsn, route.path, route.expires)
  end
  if s.address and s.bootstrap ~= false then
    -- The way to the neighbour's peering computer keeps its full time.
    untilAt = wall() + INSTALLED_FOR * 1000
    add(s.address .. "/32", asn, { asn })
  end
  local done, code, message = router("replaceRoutes", peerId, nextRevision(), entries)
  if done then
    trouble("routes of " .. peerId)
  else
    trouble("routes of " .. peerId, message or code)
  end
end

-- Replaces what the router holds for one neighbour: the way to its peering computer, which is needed before
-- anything can be said, and what it announced on a live connection. A route the router holds ends by itself when
-- this program stops refreshing it. With a backup link the same routes go in a second time, under "as<asn>-b" (one
-- set cannot hold a prefix twice): the router passes over a route whose link is down, so the backup takes over.
local function install(asn)
  local peer = peers[asn]
  local s = peer.settings
  if not (s.port and s.nextHop) then return end
  local current = peer.live and not peer.syncing and peer.routes or nil
  set(asn, id(asn), { port = s.port, nextHop = s.nextHop, preference = s.preference or 100 }, current)
  local backup = s.backup
  if not (backup and backup.port and backup.nextHop) then return end
  local routes, limitUntil = current, nil
  if not routes and peer.held and peer.held.expires > wall() then
    routes, limitUntil = peer.held.routes, peer.held.expires
  end
  set(asn, id(asn) .. "-b", { port = backup.port, nextHop = backup.nextHop, preference = backup.preference or 50 },
    routes, limitUntil)
end

-- Who may pass from one neighbour to another. Traffic to or from this provider's own blocks needs no rule. A rule
-- covers a neighbour's backup link too.
local function policy()
  local function ids(asn)
    local out = { id(asn) }
    if peers[asn] and peers[asn].settings.backup then out[2] = id(asn) .. "-b" end
    return out
  end
  local rules = {}
  for i, rule in ipairs(config.transit or {}) do
    local n = 0
    for _, from in ipairs(ids(rule.from)) do
      for _, to in ipairs(ids(rule.to)) do
        n = n + 1
        rules[#rules + 1] = { id = "t" .. i .. "." .. n, fromPeer = from, toPeer = to,
          prefixes = rule.prefixes or { "0.0.0.0/0" }, rate = rule.rate or 0, ["until"] = rule["until"] or 0,
          bothWays = rule.bothWays == true }
      end
    end
  end
  local done, code, message = router("setRules", { transit = { revision = nextRevision(), rules = rules } })
  if done then trouble("transit rules") else trouble("transit rules", message or code) end
  return done ~= nil
end

-- The router is told which provider it belongs to; nothing it is told about routes counts before that.
local numbered = false
local function number()
  local done, code, message = router("set", { provider = myAsn })
  if done then trouble("provider number") else trouble("provider number", message or code) end
  numbered = done ~= nil
end

-- May traffic of neighbour `from` go on to neighbour `to`?
local function carries(from, to)
  for _, rule in ipairs(config.transit or {}) do
    if rule.from == from and rule.to == to or rule.bothWays and rule.from == to and rule.to == from then
      return true
    end
  end
  return false
end

---------------------------------------------------------------------------- what is announced to a neighbour
local function holds(path, asn)
  for _, each in ipairs(path) do
    if each == asn then return true end
  end
  return false
end

local function exports(asn)
  local out = {}
  local own = peers[asn].settings.export or ownPrefixes
  for _, prefix in ipairs(own) do out[prefix] = { prefix = prefix, originAsn = myAsn, path = { myAsn } } end
  for _, other in ipairs(order) do
    local source = peers[other]
    if other ~= asn and source.live and carries(asn, other) then
      for prefix, route in pairs(source.routes) do
        if not out[prefix] and not holds(route.path, asn) and #route.path < 16 and route.expires > wall() then
          out[prefix] = { prefix = prefix, originAsn = route.originAsn, path = { myAsn, table.unpack(route.path) } }
        end
      end
    end
  end
  return out
end

local function key(route) return route.originAsn .. " " .. table.concat(route.path, " ") end

---------------------------------------------------------------------------- a connection
local function proof(secret, role, asn, nonce)
  local crypto = _G.trunkline.crypto
  return crypto.toHex(crypto.hmacSha256(secret, table.concat({ "trunkline-peer-v1", role, tostring(asn), nonce }, "\n")))
end

local function newNonce()
  local crypto = _G.trunkline.crypto
  return crypto.toHex(crypto.randomBytes(16))
end

local function same(a, b)
  local crypto = _G.trunkline.crypto
  return type(a) == "string" and #a == 64 and a:match("^%x+$") ~= nil and crypto.equals(crypto.fromHex(a), crypto.fromHex(b))
end

local function say(link, op, fields)
  fields = fields or {}
  fields.op, fields.id = op, wire.newId()
  return link:send(fields)
end

local function expect(link, op)
  local message, code, reason = link:receive(10)
  if not message then return nil, code, reason end
  if message.op == "error" then return nil, tostring(message.code), tostring(message.message) end
  if message.op ~= op then return nil, "bad_request", "expected " .. op end
  return message
end

local function asNumber(value)
  return type(value) == "number" and value == math.floor(value) and value >= 1 and value < 2 ^ 32
end

local function prefixText(value)
  if type(value) ~= "string" or #value > 18 then return false end
  local address, length = value:match("^([%d%.]+)/(%d%d?)$")
  return address ~= nil and net.isAddress(address) and tonumber(length) <= 32
end

local function goodRoute(route)
  if type(route) ~= "table" or not prefixText(route.prefix) or not asNumber(route.originAsn)
      or type(route.path) ~= "table" or #route.path < 1 or #route.path > 16 then return false end
  for _, each in ipairs(route.path) do
    if not asNumber(each) then return false end
  end
  return route.ttl == nil or type(route.ttl) == "number" and route.ttl >= 60 and route.ttl <= 86400
end

-- Runs an agreed connection until it ends. conn belongs to the caller.
local function run(link, asn, session, scheduler)
  local peer = peers[asn]
  local seqOut, seqIn, alive = 0, 0, true
  local function send(op, fields)
    seqOut = seqOut + 1
    fields = fields or {}
    fields.session, fields.seq = session, seqOut
    return say(link, op, fields)
  end
  if peer.live and peer.settings.backup and not peer.syncing then
    peer.held = { routes = peer.routes, expires = wall() + HELD_FOR * 1000 }
  end
  peer.live, peer.routes, peer.link, peer.syncing = true, {}, link, true
  local snapshot = {}
  changed = changed + 1
  note("%s is up", id(asn))

  scheduler:spawn(function()
    local sent, seen, spoke, full = {}, -1, 0, 0
    while alive and peer.link == link do
      if seen ~= changed or os.clock() >= full then
        local now, fresh, gone = exports(asn), {}, {}
        local whole = os.clock() >= full
        for prefix, route in pairs(now) do
          if whole or sent[prefix] ~= key(route) then
            fresh[#fresh + 1] = { prefix = prefix, originAsn = route.originAsn, path = route.path, ttl = ROUTE_TTL }
          end
        end
        for prefix in pairs(sent) do
          if not now[prefix] then gone[#gone + 1] = prefix end
        end
        if #gone > 0 and not send("withdraw", { prefixes = gone }) then break end
        -- The first announcement is the whole table, in pages; the last page says more = false.
        local first, after = full == 0, 0
        while #fresh > 0 or first do
          local page, nextAfter = wire.page(fresh, after, 32)
          if not send("announce", { routes = require("trunkline.json").array(page), snapshot = first or nil,
              more = nextAfter ~= nil }) then
            break
          end
          if not nextAfter then break end
          after = nextAfter
        end
        sent = {}
        for prefix, route in pairs(now) do sent[prefix] = key(route) end
        seen, spoke = changed, os.clock()
        if whole then full = os.clock() + ROUTE_TTL / 2 end
      elseif os.clock() - spoke >= KEEPALIVE then
        if not send("keepalive") then break end
        spoke = os.clock()
      end
      sleep(1)
    end
  end)

  local why
  while alive and peer.link == link do
    local message, code, reason = link:receive(SILENCE)
    if not message then
      why = code == "timeout" and "silent for " .. SILENCE .. " seconds" or reason or code
      break
    end
    if message.op == "error" or message.op == "close" then
      why = "peer said " .. tostring(message.code or message.reason)
      break
    end
    seqIn = seqIn + 1
    if message.session ~= session or message.seq ~= seqIn then
      why = "messages out of order"
      say(link, "error", { code = "sequence", message = why })
      break
    end
    if message.op == "announce" or message.op == "withdraw" then
      if message.op == "announce" then
        local routes = type(message.routes) == "table" and message.routes or {}
        local bad = false
        for _, route in ipairs(routes) do
          if not goodRoute(route) then bad = true
          elseif not holds(route.path, myAsn) and route.originAsn ~= myAsn then
            local into = snapshot or peer.routes
            into[route.prefix] = { originAsn = route.originAsn, path = route.path,
              expires = wall() + (route.ttl or ROUTE_TTL) * 1000 }
          end
        end
        local count = 0
        for _ in pairs(snapshot or peer.routes) do count = count + 1 end
        if bad or count > MAX_ROUTES then
          why = bad and "bad route" or "too many routes"
          say(link, "error", { code = bad and "bad_request" or "limit", message = why })
          break
        end
        -- Nothing of the first table is used before all of it has arrived.
        if snapshot and message.more ~= true then
          peer.routes, snapshot = snapshot, nil
          peer.syncing, peer.held = false, nil
        end
      else
        for _, prefix in ipairs(type(message.prefixes) == "table" and message.prefixes or {}) do
          peer.routes[prefix] = nil
          if snapshot then snapshot[prefix] = nil end
        end
      end
      if not snapshot then
        changed = changed + 1
        install(asn)
      end
    elseif message.op ~= "keepalive" then
      why = "unknown operation " .. tostring(message.op)
      say(link, "error", { code = "unknown_op", message = why })
      break
    end
  end

  alive = false
  if peer.link == link then
    -- With a backup link the last whole table stays on it for a while: a broken main link must not take it away.
    if peer.settings.backup and not peer.syncing then
      peer.held = { routes = peer.routes, expires = wall() + HELD_FOR * 1000 }
    end
    peer.live, peer.routes, peer.link, peer.syncing = false, {}, nil, false
    changed = changed + 1
    install(asn) -- withdraws what it announced
    note("%s is down: %s", id(asn), tostring(why or "replaced by a new connection"))
  end
end

---------------------------------------------------------------------------- meeting
local function hello(extra)
  extra.asn, extra.name = myAsn, config.name or id(myAsn)
  return extra
end

local guesses = limit.new(10, 60)

local function answer(conn, scheduler)
  local link = wire.new(conn)
  if not guesses:take(conn.remoteAddress) then return end
  local first = expect(link, "hello")
  if not first then return end
  local peer = peers[first.asn]
  if not peer or type(first.nonce) ~= "string" or #first.nonce > 64 then
    return say(link, "error", { code = "denied", message = "no agreement with you" })
  end
  local nonce = newNonce()
  say(link, "hello", hello({ nonce = nonce, proof = proof(peer.settings.secret, "listen", myAsn, first.nonce) }))
  local open = expect(link, "open")
  if not open then return end
  if not same(open.proof, proof(peer.settings.secret, "dial", first.asn, nonce)) or type(open.session) ~= "string" then
    return say(link, "error", { code = "denied", message = "the proof is wrong" })
  end
  say(link, "accept", { session = open.session })
  run(link, first.asn, open.session, scheduler)
end

local function dial(asn, scheduler)
  local peer = peers[asn]
  local conn, code, message = net.connect(peer.settings.address, peer.settings.peerPort or 7179, 10)
  if not conn then return nil, code, message end
  local link, nonce = wire.new(conn), newNonce()
  say(link, "hello", hello({ nonce = nonce }))
  local reply
  reply, code, message = expect(link, "hello")
  if reply and (reply.asn ~= asn or type(reply.nonce) ~= "string"
      or not same(reply.proof, proof(peer.settings.secret, "listen", asn, nonce))) then
    say(link, "error", { code = "denied", message = "the proof is wrong" })
    reply, code, message = nil, "denied", "it is not the agreed peer"
  end
  if reply then
    local session = wire.newId()
    say(link, "open", { proof = proof(peer.settings.secret, "dial", myAsn, reply.nonce), session = session })
    reply, code, message = expect(link, "accept")
    if reply then
      trouble("connection to " .. id(asn))
      run(link, asn, session, scheduler)
    end
  end
  conn:close()
  if not reply then return nil, code, message end
  return true
end

---------------------------------------------------------------------------- start
local scheduler = net.scheduler(function(problem) note("error: %s", tostring(problem)) end)

local function begin()
  if not myAsn or #ownPrefixes == 0 then
    local me, code, message = require("trunkline.provider").info(myAsn or config.provider)
    if not me then return nil, message or code end
    myAsn = me.asn
    if #ownPrefixes == 0 then ownPrefixes = me.prefixes or {} end
    if #ownPrefixes == 0 then return nil, "the provider has no address block yet" end
  end
  local server, _, message = net.serve(PORT, function(conn) answer(conn, scheduler) end,
    { scheduler = scheduler, maxClients = 8, idleTimeout = SILENCE })
  if not server then return nil, message end
  return true
end

scheduler:spawn(function()
  while true do
    local ran, ok, why = pcall(begin)
    if ran and ok then break end
    trouble("starting", ran and why or ok)
    sleep(15)
  end
  trouble("starting")
  number()
  -- The way to the neighbours first: without it neither side can speak.
  for _, asn in ipairs(order) do install(asn) end
  note("AS%d announces %s", myAsn, table.concat(ownPrefixes, " "))
  for _, asn in ipairs(order) do
    -- Of the two, the lower number calls; the other listens.
    if myAsn < asn and peers[asn].settings.address then
      scheduler:spawn(function()
        local peer, wait = peers[asn], 5
        while true do
          local ran, ok, code, message = pcall(dial, asn, scheduler)
          if ran and ok then wait = 5
          else
            trouble("connection to " .. id(asn), ran and (message or code) or ok)
            wait = math.min(peer.settings.backup and 5 or 60, wait * 2)
          end
          sleep(wait)
        end
      end)
    end
  end
end)

scheduler:spawn(function()
  local applied = false
  while true do
    local ran, problem = pcall(function()
      if myAsn and not numbered then number() end
      if not applied then applied = policy() end
      for _, asn in ipairs(order) do install(asn) end
    end)
    if not ran then note("refresh: %s", tostring(problem)) end
    sleep(30)
  end
end)

scheduler:run()
