-- Trunkline: stub DNS client (datagram port 53, JSON messages).
local net = require("trunkline.net")
local json = require("trunkline.json")

local dns = {}

dns.PORT = 53
dns.MAX_CHAIN = 8
dns.NEGATIVE_TTL = 30
dns.TYPES = { A = true, CNAME = true, MX = true, SRV = true, TXT = true, NS = true }

local cache = {}

local function now() return os.epoch("utc") / 1000 end

function dns.clampTtl(ttl)
  ttl = tonumber(ttl) or 300
  if ttl ~= ttl then ttl = 300 end
  return math.floor(math.max(5, math.min(86400, ttl)))
end

--- Normalise a name (lower case, no trailing dot) or fail with "invalid".
-- Options: wildcard allows "*" as the leftmost label.
function dns.parseName(name, options)
  if type(name) ~= "string" then return nil, "invalid", "name must be a string" end
  name = name:lower()
  if name:sub(-1) == "." then name = name:sub(1, -2) end
  if name == "" or #name > 253 then return nil, "invalid", "bad name length" end
  if name:sub(1, 1) == "." or name:sub(-1) == "." or name:find("..", 1, true) then
    return nil, "invalid", "empty label"
  end
  local labels = {}
  for label in name:gmatch("[^.]+") do
    local ok = #label <= 63
    if label == "*" then
      ok = ok and options ~= nil and options.wildcard == true and #labels == 0
    elseif label:sub(1, 1) == "_" then
      ok = ok and label:match("^_[a-z0-9%-]+$") ~= nil
    else
      ok = ok and label:match("^[a-z0-9%-]+$") ~= nil
    end
    if not ok then return nil, "invalid", "bad label '" .. label .. "'" end
    labels[#labels + 1] = label
  end
  return name, labels
end

local nameField = { CNAME = "d", NS = "d", MX = "d", SRV = "d" }

local function isInteger(value, min, max)
  return type(value) == "number" and value >= min and value <= max and value == math.floor(value)
end

--- A well-formed copy of a resource record, or nil.
function dns.record(rr)
  if type(rr) ~= "table" or not dns.TYPES[rr.t] then return nil end
  local name = dns.parseName(rr.n, { wildcard = true })
  if not name then return nil end
  local out = { n = name, t = rr.t, ttl = dns.clampTtl(rr.ttl) }
  if rr.t == "A" then
    if not net.isAddress(rr.a) then return nil end
    out.a = rr.a
  elseif rr.t == "TXT" then
    if type(rr.s) ~= "string" or #rr.s > 1024 then return nil end
    out.s = rr.s
  else
    out.d = dns.parseName(rr[nameField[rr.t]])
    if not out.d then return nil end
    if rr.t == "MX" then
      if not isInteger(rr.p, 0, 65535) then return nil end
      out.p = rr.p
    elseif rr.t == "SRV" then
      if not (isInteger(rr.p, 0, 65535) and isInteger(rr.w, 0, 65535) and isInteger(rr.port, 1, 65535)) then
        return nil
      end
      out.p, out.w, out.port = rr.p, rr.w, rr.port
    end
  end
  return out
end

local function records(list)
  local out = {}
  if type(list) == "table" then
    for _, rr in ipairs(list) do
      out[#out + 1] = dns.record(rr)
      if #out >= 64 then break end
    end
  end
  return out
end

--- Name servers configured on the interfaces.
function dns.servers()
  local out, seen = {}, {}
  local interfaces = net.raw().interfaces()
  local names = {}
  for name in pairs(interfaces) do names[#names + 1] = name end
  table.sort(names)
  for _, name in ipairs(names) do
    local info = interfaces[name]
    if info.up then
      for _, server in ipairs(info.dns or {}) do
        if not seen[server] then
          seen[server] = true
          out[#out + 1] = server
        end
      end
    end
  end
  return out
end

--- Send one question to one or more servers and return the first acceptable reply.
-- Options: timeout (5), rd (true), port (53).
-- @return message {rc, aa, an, ns, ar, server}, or nil, code, message
function dns.query(servers, name, type, options)
  options = options or {}
  if _G.type(servers) == "string" then servers = { servers } end
  if #servers == 0 then return nil, "unreachable", "no DNS server configured" end
  local port = options.port or dns.PORT
  local socket, code, message
  for _ = 1, 4 do
    socket, code, message = net.udp(math.random(49152, 65535))
    if socket or code ~= "in_use" then break end
  end
  if not socket then return nil, code, message end

  local id = math.random(1, 2147483646)
  local query = json.encode({ v = 1, id = id, q = name, t = type, rd = options.rd ~= false })
  local deadline = os.clock() + (options.timeout or 5)
  local asked, attempt, failure = {}, 0, nil
  local result
  while os.clock() < deadline do
    local server = servers[attempt % #servers + 1]
    attempt = attempt + 1
    local sent, sendCode, sendMessage = socket:send(server, port, query)
    if sent then
      asked[server] = true
    else
      failure = { sendCode, sendMessage }
    end
    local window = math.min(deadline, os.clock() + 1.5)
    while not result do
      local remaining = window - os.clock()
      if remaining <= 0 then break end
      local address, fromPort, data = socket:receive(remaining)
      if not address then break end
      local reply = asked[address] and fromPort == port and json.decode(data, 8192)
      -- A reply must echo the question it answers.
      if reply and reply.v == 1 and reply.id == id and reply.q == name and reply.t == type then
        result = {
          rc = reply.rc, aa = reply.aa == true, server = address,
          an = records(reply.an), ns = records(reply.ns), ar = records(reply.ar),
        }
      end
    end
    if result then break end
    if not sent then
      if attempt >= #servers and next(asked) == nil then break end
    end
  end
  socket:close()
  if result then return result end
  if failure and next(asked) == nil then return nil, failure[1], failure[2] end
  return nil, "timeout", "no reply from the DNS server"
end

local rcodes = {
  nxdomain = { "not_found", "no such name" },
  servfail = { "unreachable", "the DNS server could not complete the lookup" },
  refused = { "refused", "the DNS server refused the query" },
  format = { "invalid", "the DNS server rejected the query" },
}

function dns.flush() cache = {} end

function dns.cacheInfo()
  local out, time = {}, now()
  for key, entry in pairs(cache) do
    if entry.expires > time then
      local name, type = key:match("^(.*)|(%u+)$")
      out[#out + 1] = { name = name, type = type, ttl = math.floor(entry.expires - time),
        records = entry.records, code = entry.code }
    end
  end
  table.sort(out, function(a, b) return a.name .. a.type < b.name .. b.type end)
  return out
end

local function store(key, entry)
  local count = 0
  for _ in pairs(cache) do count = count + 1 end
  if count >= 256 then cache = {} end
  cache[key] = entry
end

-- The zone a referral delegates and the addresses of its servers, or nil. The registry and a name server which
-- does not look up for others answer a delegated name this way.
local function referral(reply, name, type)
  if reply.rc ~= "ok" or #reply.an > 0 or type == "NS" then return nil end
  local zone, hosts, addresses = nil, {}, {}
  for _, rr in ipairs(reply.ns) do
    if rr.t == "NS" and (name == rr.n or name:sub(-#rr.n - 1) == "." .. rr.n) then
      zone = zone or rr.n
      if rr.n == zone then hosts[rr.d] = true end
    end
  end
  for _, rr in ipairs(reply.ar) do
    if rr.t == "A" and hosts[rr.n] then addresses[#addresses + 1] = rr.a end
  end
  if #addresses > 0 then return zone, addresses end
end

-- One question, following referrals downwards and any CNAME chain already present in the answer.
local function lookup(name, type, options)
  local servers = options.server and { options.server } or dns.servers()
  local reply, code, message
  local zone = ""
  for _ = 0, dns.MAX_CHAIN do
    reply, code, message = dns.query(servers, name, type, options)
    if not reply then return nil, code, message end
    local child, addresses = referral(reply, name, type)
    if not child or #child <= #zone then break end
    servers, zone = addresses, child
  end
  if reply.rc ~= "ok" then
    local mapped = rcodes[reply.rc] or { "invalid", "unexpected DNS reply" }
    return nil, mapped[1], mapped[2]
  end
  return reply.an
end

--- Records of the given type (default A), including any CNAMEs passed through.
function dns.resolve(name, type, options)
  type = type or "A"
  options = options or {}
  if net.isAddress(name) then return { { n = name, t = "A", ttl = 86400, a = name } } end
  local parsed, code, message = dns.parseName(name)
  if not parsed then return nil, "invalid", code and message end
  if not dns.TYPES[type] then return nil, "invalid", "unknown record type" end

  local key = parsed .. "|" .. type
  if not options.noCache and not options.server then
    local entry = cache[key]
    if entry and entry.expires > now() then
      if entry.code then return nil, entry.code, entry.message end
      return entry.records
    end
  end

  local out, current, hops, ttl = {}, parsed, 0, 86400
  local found = false
  while not found do
    local answers
    answers, code, message = lookup(current, type, options)
    if not answers then
      if code == "not_found" and not options.server then
        store(key, { expires = now() + dns.NEGATIVE_TTL, code = code, message = message })
      end
      return nil, code, message
    end
    local advanced = false
    local progress = true
    while progress do
      progress = false
      for _, rr in ipairs(answers) do
        if rr.n == current and rr.t == type then
          out[#out + 1] = rr
          ttl = math.min(ttl, rr.ttl)
          found = true
        end
      end
      if not found and type ~= "CNAME" then
        for _, rr in ipairs(answers) do
          if rr.n == current and rr.t == "CNAME" then
            hops = hops + 1
            if hops > dns.MAX_CHAIN then return nil, "invalid", "CNAME chain too long" end
            out[#out + 1] = rr
            ttl = math.min(ttl, rr.ttl)
            current = rr.d
            progress, advanced = true, true
            break
          end
        end
      end
    end
    if not found and not advanced then
      if not options.server then
        store(key, { expires = now() + dns.NEGATIVE_TTL, code = "not_found", message = "no " .. type .. " records" })
      end
      return nil, "not_found", "no " .. type .. " records"
    end
  end
  if not options.server then store(key, { expires = now() + ttl, records = out }) end
  return out
end

--- The address of a host name, following CNAMEs. A dotted quad is returned unchanged.
function dns.resolveHost(name, options)
  if net.isAddress(name) then return name end
  local list, code, message = dns.resolve(name, "A", options)
  if not list then return nil, code, message end
  for _, rr in ipairs(list) do
    if rr.t == "A" then return rr.a end
  end
  return nil, "not_found", "no address for " .. name
end

local function only(list, type)
  local out = {}
  for _, rr in ipairs(list) do
    if rr.t == type then out[#out + 1] = rr end
  end
  return out
end

function dns.mx(domain, options)
  local list, code, message = dns.resolve(domain, "MX", options)
  if not list then return nil, code, message end
  local out = only(list, "MX")
  table.sort(out, function(a, b)
    if a.p ~= b.p then return a.p < b.p end
    return a.d < b.d
  end)
  return out
end

--- SRV records for e.g. srv("_irc._stream", "acme.craft"), ordered by priority then weighted choice.
function dns.srv(service, domain, options)
  local list, code, message = dns.resolve(service .. "." .. domain, "SRV", options)
  if not list then return nil, code, message end
  local out = only(list, "SRV")
  local order = {}
  for _, rr in ipairs(out) do order[rr] = math.random() ^ (1 / math.max(rr.w, 0.01)) end
  table.sort(out, function(a, b)
    if a.p ~= b.p then return a.p < b.p end
    return order[a] > order[b]
  end)
  return out
end

return dns
