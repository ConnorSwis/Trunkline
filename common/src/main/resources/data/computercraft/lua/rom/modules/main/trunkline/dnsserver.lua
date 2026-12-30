-- Trunkline: authoritative zones and a caching iterative resolver (used by dnsd).
local net = require("trunkline.net")
local dns = require("trunkline.dns")
local json = require("trunkline.json")
local limit = require("trunkline.limit")

local server = {}

server.MAX_DEPTH = 8

local function fullName(name, zone)
  if name == nil or name == "@" or name == "" then return zone end
  name = name:lower()
  if name:sub(-1) == "." then return name:sub(1, -2) end
  if zone == "" then return name end
  return name .. "." .. zone
end

local function copy(rr, name)
  local out = {}
  for k, v in pairs(rr) do out[k] = v end
  if name then out.n = name end
  return out
end

--- Turn a configuration record {name, type, value, ttl?, priority?, weight?, port?} into a wire record.
-- Names without a trailing dot are relative to the zone; "@" is the zone itself.
function server.record(entry, zone)
  if type(entry) ~= "table" then return nil, "invalid", "record is not a table" end
  local kind = tostring(entry.type or ""):upper()
  local rr = { n = fullName(entry.name, zone), t = kind, ttl = entry.ttl or 300 }
  if kind == "A" then
    rr.a = entry.value
  elseif kind == "TXT" then
    rr.s = entry.value
  elseif type(entry.value) == "string" then
    rr.d = fullName(entry.value, zone)
    rr.p = tonumber(entry.priority) or (kind == "MX" and 10 or 0)
    rr.w = tonumber(entry.weight) or 0
    rr.port = tonumber(entry.port)
  end
  local clean = dns.record(rr)
  if not clean then
    return nil, "invalid", "bad " .. kind .. " record for " .. tostring(entry.name)
  end
  return clean
end

--- Build a zone from configuration records. The zone "." is a root zone.
function server.zone(name, entries)
  local zone
  if name == "." then
    zone = ""
  else
    local parsed, _, message = dns.parseName(name)
    if not parsed then return nil, "invalid", message end
    zone = parsed
  end
  local byName, names = {}, {}
  for _, entry in ipairs(entries or {}) do
    local rr, code, message = server.record(entry, zone)
    if not rr then return nil, code, message end
    if not byName[rr.n] then
      byName[rr.n] = {}
      names[#names + 1] = rr.n
    end
    table.insert(byName[rr.n], rr)
  end
  return { name = zone, records = byName, names = names }
end

local function within(name, zone)
  return zone == "" or name == zone or name:sub(-#zone - 1) == "." .. zone
end
server.within = within

local function parent(name)
  return name:match("^[^.]+%.(.*)$") or ""
end

--- The zone with the longest suffix match, or nil.
function server.findZone(zones, name)
  local best
  for _, zone in ipairs(zones) do
    if within(name, zone.name) and (not best or #zone.name > #best.name) then best = zone end
  end
  return best
end

local function ofType(list, type)
  local out = {}
  for _, rr in ipairs(list or {}) do
    if rr.t == type then out[#out + 1] = copy(rr) end
  end
  return out
end

local function glue(zone, list, into)
  for _, rr in ipairs(list) do
    if rr.d then
      for _, a in ipairs(ofType(zone.records[rr.d], "A")) do into[#into + 1] = a end
    end
  end
end

-- The highest delegation between the zone apex (exclusive) and name (inclusive).
local function delegation(zone, name)
  local chain = {}
  local current = name
  while current ~= zone.name and current ~= "" do
    table.insert(chain, 1, current)
    current = parent(current)
  end
  for _, candidate in ipairs(chain) do
    local ns = ofType(zone.records[candidate], "NS")
    if #ns > 0 then return ns end
  end
end

local function exists(zone, name)
  if zone.records[name] or name == zone.name then return true end
  local suffix = "." .. name
  for _, other in ipairs(zone.names) do
    if other:sub(-#suffix) == suffix then return true end
  end
  return false
end

local function node(zone, name)
  local found = zone.records[name]
  if found then return found, true end
  if exists(zone, name) then return {}, true end
  local current = name
  while current ~= zone.name and current ~= "" do
    current = parent(current)
    local wildcard = current == "" and "*" or "*." .. current
    if zone.records[wildcard] then
      local out = {}
      for i, rr in ipairs(zone.records[wildcard]) do out[i] = copy(rr, name) end
      return out, true
    end
    if exists(zone, current) then break end
  end
  return {}, false
end

--- Answer a question from one zone.
-- @return {rc, aa, an, ns, ar, referral?, cname?}; cname names a target outside the zone still to be found
function server.lookup(zone, name, type)
  local result = { rc = "ok", aa = true, an = {}, ns = {}, ar = {} }
  local current = name
  for _ = 0, dns.MAX_CHAIN do
    local ns = delegation(zone, current)
    if ns then
      if #result.an == 0 then result.aa = false end
      result.ns, result.referral = ns, true
      glue(zone, ns, result.ar)
      return result
    end
    local found, present = node(zone, current)
    if not present then
      result.rc = "nxdomain"
      return result
    end
    local cname = ofType(found, "CNAME")[1]
    if cname and type ~= "CNAME" then
      result.an[#result.an + 1] = cname
      current = cname.d
      if not within(current, zone.name) then
        result.cname = current
        return result
      end
    else
      local matches = ofType(found, type)
      for _, rr in ipairs(matches) do result.an[#result.an + 1] = rr end
      glue(zone, matches, result.ar)
      return result
    end
  end
  return { rc = "servfail", aa = false, an = {}, ns = {}, ar = {} }
end

---------------------------------------------------------------------------- recursive resolver
local Resolver = {}
Resolver.__index = Resolver

--- Options: roots (server addresses), timeout per upstream query (3), query (replaces dns.query), clock.
function server.resolver(options)
  options = options or {}
  return setmetatable({
    roots = options.roots or { "10.255.0.53" },
    timeout = options.timeout or 3,
    query = options.query or dns.query,
    clock = options.clock or function() return os.epoch("utc") / 1000 end,
    answers = {}, delegations = {}, entries = 0,
  }, Resolver)
end

function Resolver:flush()
  self.answers, self.delegations, self.entries = {}, {}, 0
end

function Resolver:_remember(bucket, key, entry)
  if self.entries >= 1024 then self:flush() end
  if not self[bucket][key] then self.entries = self.entries + 1 end
  self[bucket][key] = entry
end

--- Note the servers of a delegated zone, as when this server's own zone delegates it.
function Resolver:delegate(zone, addresses, ttl)
  self:_remember("delegations", zone, { addresses = addresses, expires = self.clock() + ttl })
end

function Resolver:_servers(name)
  local current = name
  while current ~= "" do
    local entry = self.delegations[current]
    if entry and entry.expires > self.clock() then return entry.addresses, current end
    current = parent(current)
  end
  return self.roots, ""
end

local function failure(rc)
  return { rc = rc, an = {} }
end

--- @return {rc="ok"|"nxdomain"|"servfail", an={records}}
function Resolver:resolve(name, type, depth)
  depth = depth or 0
  if depth > server.MAX_DEPTH then return failure("servfail") end
  local key = name .. "|" .. type
  local cached = self:cached(name, type)
  if cached then return cached end

  local function finish(rc, an, ttl)
    self:_remember("answers", key, { rc = rc, an = an, expires = self.clock() + ttl })
    return { rc = rc, an = an }
  end

  local servers, zone = self:_servers(name)
  for _ = 1, server.MAX_DEPTH do
    local reply = self.query(servers, name, type, { rd = false, timeout = self.timeout })
    if not reply or (reply.rc ~= "ok" and reply.rc ~= "nxdomain") then return failure("servfail") end

    -- Only records on the CNAME chain of the question are believed.
    local chain, current, final, ttl = {}, name, false, 86400
    for _ = 0, dns.MAX_CHAIN do
      local cname
      for _, rr in ipairs(reply.an) do
        if rr.n == current then
          if rr.t == type then
            chain[#chain + 1] = rr
            ttl = math.min(ttl, rr.ttl)
            final = true
          elseif rr.t == "CNAME" then
            cname = rr
          end
        end
      end
      if final or not cname then break end
      chain[#chain + 1] = cname
      ttl = math.min(ttl, cname.ttl)
      current = cname.d
    end

    if final then return finish("ok", chain, ttl) end
    if reply.rc == "nxdomain" then return finish("nxdomain", chain, dns.NEGATIVE_TTL) end
    if current ~= name then
      local rest = self:resolve(current, type, depth + 1)
      if rest.rc == "servfail" then return rest end
      for _, rr in ipairs(rest.an) do
        chain[#chain + 1] = rr
        ttl = math.min(ttl, rr.ttl)
      end
      return finish(rest.rc, chain, ttl)
    end

    -- A referral must lead strictly downwards towards the question.
    local child = reply.ns[1] and reply.ns[1].n
    if not child or child == zone or not within(name, child) or not within(child, zone) then
      return finish("ok", {}, dns.NEGATIVE_TTL)
    end
    local addresses, targets, nsTtl = {}, {}, 86400
    for _, ns in ipairs(reply.ns) do
      if ns.t == "NS" and ns.n == child then
        targets[ns.d] = true
        nsTtl = math.min(nsTtl, ns.ttl)
      end
    end
    for _, rr in ipairs(reply.ar) do
      if rr.t == "A" and targets[rr.n] then addresses[#addresses + 1] = rr.a end
    end
    if #addresses == 0 then
      for target in pairs(targets) do
        if not within(target, child) then
          for _, rr in ipairs(self:resolve(target, "A", depth + 1).an) do
            if rr.t == "A" then addresses[#addresses + 1] = rr.a end
          end
        end
        if #addresses > 0 then break end
      end
    end
    if #addresses == 0 then return failure("servfail") end
    self:_remember("delegations", child, { addresses = addresses, expires = self.clock() + nsTtl })
    servers, zone = addresses, child
  end
  return failure("servfail")
end

--- A copy of the cached answer to a question, or nil.
function Resolver:cached(name, type)
  local cached = self.answers[name .. "|" .. type]
  if not cached or cached.expires <= self.clock() then return nil end
  local an = {}
  for i, rr in ipairs(cached.an) do
    an[i] = copy(rr)
    an[i].ttl = math.max(1, math.floor(cached.expires - self.clock()))
  end
  return { rc = cached.rc, an = an }
end

---------------------------------------------------------------------------- the server
--- Answer one decoded query. config = {zones = {zone...}, resolver = resolver or nil}
function server.answer(config, query)
  local name = dns.parseName(query.q)
  if not name or not dns.TYPES[query.t] then
    return { rc = "format", aa = false, an = {}, ns = {}, ar = {} }
  end
  local recurse = query.rd == true and config.resolver ~= nil
  local zone = server.findZone(config.zones, name)
  if zone then
    local result = server.lookup(zone, name, query.t)
    if recurse and result.rc == "ok" and (result.referral or result.cname) then
      -- Our own delegation is followed to the servers it names, not searched for from the root.
      if result.referral then
        local addresses = {}
        for _, rr in ipairs(result.ar) do addresses[#addresses + 1] = rr.a end
        if #addresses == 0 then
          for _, ns in ipairs(result.ns) do
            for _, rr in ipairs(config.resolver:resolve(ns.d, "A").an) do
              if rr.t == "A" then addresses[#addresses + 1] = rr.a end
            end
          end
        end
        if #addresses > 0 then config.resolver:delegate(result.ns[1].n, addresses, result.ns[1].ttl) end
      end
      local target = result.cname or (#result.an > 0 and result.an[#result.an].d) or name
      local rest = config.resolver:resolve(target, query.t)
      local an = result.an
      for _, rr in ipairs(rest.an) do an[#an + 1] = rr end
      return { rc = rest.rc, aa = false, an = an, ns = {}, ar = {} }
    end
    return result
  end
  if recurse then
    local result = config.resolver:resolve(name, query.t)
    return { rc = result.rc, aa = false, an = result.an, ns = {}, ar = {} }
  end
  return { rc = "refused", aa = false, an = {}, ns = {}, ar = {} }
end

-- Whether answering may mean asking another server, which holds a coroutine until it replies.
local function mayWait(config, query)
  local resolver = config.resolver
  if query.rd ~= true or not resolver then return false end
  local name = dns.parseName(query.q)
  if not name or not dns.TYPES[query.t] then return false end
  local zone = server.findZone(config.zones, name)
  if not zone then return not (resolver.cached and resolver:cached(name, query.t)) end
  local result = server.lookup(zone, name, query.t)
  if result.rc ~= "ok" then return false end
  if result.referral then return true end
  if result.cname then return not (resolver.cached and resolver:cached(result.cname, query.t)) end
  return false
end

local function encodeReply(query, result)
  local reply = {
    v = 1, id = query.id, q = query.q, t = type(query.t) == "string" and #query.t <= 16 and query.t or nil, rc = result.rc, aa = result.aa == true,
    an = json.array(result.an), ns = json.array(result.ns), ar = json.array(result.ar),
  }
  local text = json.encode(reply)
  while text and #text > 8192 do
    local list = (#result.ar > 0 and result.ar) or (#result.ns > 0 and result.ns) or result.an
    if #list == 0 then return nil end
    table.remove(list)
    reply.an, reply.ns, reply.ar = json.array(result.an), json.array(result.ns), json.array(result.ar)
    text = json.encode(reply)
  end
  return text
end

-- Whether a router lets this computer reach only its free addresses (the registry is one).
local function restricted()
  for _, info in pairs(net.raw().interfaces()) do
    if info.up and info.restricted then return true end
  end
  return false
end

--- Serve queries on a scheduler. Options: scheduler (required), port (53), log(line), maxPending (16),
-- maxPendingPerClient (4), rate = {queries = 100, per = 10} for each client address (false switches it off).
-- The two pending limits apply only to questions which need another server; what the own zones or the cache
-- answer is always answered. config.zones and config.resolver are read for every query, so they can be
-- replaced while serving.
function server.start(config, options)
  local scheduler = options.scheduler
  local socket, code, message = net.udp(options.port or dns.PORT)
  if not socket then return nil, code, message end
  local pending, maxPending = 0, options.maxPending or 16
  local perClient, maxPerClient = {}, options.maxPendingPerClient or 4
  local limiter
  if options.rate ~= false then
    local rate = options.rate or {}
    limiter = limit.new(rate.queries or 100, rate.per or 10)
  end

  local function send(address, port, query, result)
    local text = encodeReply(query, result)
    if text then socket:send(address, port, text) end
  end

  local function respond(address, port, query)
    local ok, result = pcall(server.answer, config, query)
    if not ok then
      if options.log then options.log("error: " .. tostring(result)) end
      result = { rc = "servfail", aa = false, an = {}, ns = {}, ar = {} }
    end
    send(address, port, query, result)
    if options.log then
      local line = ("%s %s %s %s"):format(address, tostring(query.t), tostring(query.q), result.rc)
      if result.rc == "servfail" and restricted() then
        line = line .. ": this computer has no service on its router, which drops its questions to other name servers"
      end
      options.log(line)
    end
  end

  -- Text which cannot be echoed back as JSON is dropped: there is no reply which could match it.
  local function printable(value)
    return type(value) == "string" and utf8.len(value) ~= nil
  end

  local function handle(address, port, data)
    local query = json.decode(data, 8192)
    if not (query and query.v == 1 and type(query.id) == "number" and printable(query.q) and #query.q <= 260)
        or (type(query.t) == "string" and not printable(query.t)) then
      return
    end
    if limiter and not limiter:take(address) then
      return send(address, port, query, { rc = "refused", an = {}, ns = {}, ar = {} })
    end
    if not mayWait(config, query) then return respond(address, port, query) end
    local mine = perClient[address] or 0
    if pending >= maxPending or mine >= maxPerClient then
      return send(address, port, query, { rc = "servfail", an = {}, ns = {}, ar = {} })
    end
    pending, perClient[address] = pending + 1, mine + 1
    scheduler:spawn(function()
      local ok, err = pcall(respond, address, port, query)
      pending = pending - 1
      perClient[address] = perClient[address] > 1 and perClient[address] - 1 or nil
      if not ok and options.log then options.log("error: " .. tostring(err)) end
    end)
  end

  scheduler:spawn(function()
    while true do
      local address, port, data = socket:receive()
      if not address then
        if port == "closed" then return end
        if port ~= "timeout" then
          if options.log then options.log("receive failed: " .. tostring(port)) end
          return
        end
      else
        -- One bad datagram must never end the only task which receives them.
        local ok, err = pcall(handle, address, port, data)
        if not ok and options.log then options.log("error: " .. tostring(err)) end
      end
    end
  end)
  return { close = function() socket:close() end }
end

return server
