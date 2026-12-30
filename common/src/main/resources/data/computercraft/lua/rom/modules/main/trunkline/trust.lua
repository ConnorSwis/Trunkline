-- Trunkline: who vouches for a secure site (docs/protocols/secure.md, docs/TRUST.md). A padlock proves a
-- domain. An authority you chose to trust can add a business name to it. Nothing is trusted at first.
-- Failures return nil, code, message.
local net = require("trunkline.net")
local json = require("trunkline.json")
local store = require("trunkline.store")
local secure = require("trunkline.secure")
local http = require("trunkline.http")

local trust = {}

trust.FILE = "/.trunkline/authorities"
trust.DIR = "/.trunkline/endorsements"
trust.PATH = "/.well-known/trunkline-endorsements"
trust.MAX_AUTHORITIES = 16
trust.MAX_ENDORSEMENTS = 4
trust.TTL = 600

local function crypto() return net.raw().crypto end
local function now() return os.epoch("utc") end

---------------------------------------------------------------------------- the authorities this computer trusts
--- Their domain names, sorted.
function trust.authorities()
  local out = {}
  for _, name in ipairs(store.readTable(trust.FILE, {}) or {}) do
    if type(name) == "string" and #out < trust.MAX_AUTHORITIES then out[#out + 1] = name end
  end
  table.sort(out)
  return out
end

function trust.isTrusted(authority)
  for _, name in ipairs(trust.authorities()) do
    if name == authority then return true end
  end
  return false
end

local function save(list)
  return store.writeTable(trust.FILE, list)
end

--- Trust an authority. A person does this from the browser's padlock page.
function trust.add(authority)
  if not secure.domainOf(authority) or authority:sub(1, 1) == "*" then return nil, "invalid", "not a host name" end
  authority = authority:lower()
  if trust.isTrusted(authority) then return true end
  local list = trust.authorities()
  if #list >= trust.MAX_AUTHORITIES then return nil, "limit", "too many authorities" end
  list[#list + 1] = authority
  return save(list)
end

function trust.remove(authority)
  local list = trust.authorities()
  for i = #list, 1, -1 do
    if list[i] == authority then table.remove(list, i) end
  end
  return save(list)
end

---------------------------------------------------------------------------- what a site keeps about itself
local function storedPath(domain)
  return trust.DIR .. "/" .. domain
end

--- The endorsement tokens this computer serves for a host.
function trust.stored(host)
  local domain = secure.domainOf(host)
  local out = {}
  for _, token in ipairs(domain and store.readTable(storedPath(domain), {}) or {}) do
    if type(token) == "string" and #out < trust.MAX_ENDORSEMENTS then out[#out + 1] = token end
  end
  return out
end

--- Keep an endorsement for a domain: one per authority, four at most, newest first.
function trust.saveEndorsement(domain, token)
  local issuer, code, message = net.raw().secure.tokenIssuer(token)
  if not issuer then return nil, code, message end
  if not secure.domainOf(domain) then return nil, "invalid", "not a domain" end
  local list = { token }
  for _, old in ipairs(trust.stored(domain)) do
    if #list < trust.MAX_ENDORSEMENTS and net.raw().secure.tokenIssuer(old) ~= issuer then list[#list + 1] = old end
  end
  return store.writeTable(storedPath(secure.domainOf(domain)), list)
end

---------------------------------------------------------------------------- what a visitor checks
-- A business name as it is shown: printable, short, and without brackets, which mark the domain beside it.
local function cleanName(text, max)
  if type(text) ~= "string" then return nil end
  text = text:gsub("[%z\1-\31\127%(%)]", " "):gsub("%s+", " "):match("^%s*(.-)%s*$")
  text = text:sub(1, max or 60):gsub("[\194-\244][\128-\191]*$", function(tail)
    local b = tail:byte()
    local length = b >= 240 and 4 or b >= 224 and 3 or 2
    return #tail < length and "" or tail
  end)
  if text == "" then return nil end
  return text
end
trust.cleanName = cleanName

--- What one endorsement says about a host, after checking the authority's signature and that it still fits the
-- domain's owner: {name, note?, domain, authority, id, expires}. It does not say the authority is trusted.
function trust.check(token, host)
  local payload, issuer, message = secure.verifySigned(token, "endorse")
  if not payload then return nil, issuer, message end
  local domain = secure.domainOf(host)
  local name = cleanName(payload.name)
  if not domain or payload.domain ~= domain or not name or type(payload.id) ~= "string" then
    return nil, "invalid", "the endorsement is for something else"
  end
  local key, cached, why = secure.ownerKey(domain)
  if not key then return nil, cached, why end
  if payload.pub ~= crypto().toHex(key) and cached == true then key = secure.ownerKey(domain, { fresh = true }) end
  if not key or payload.pub ~= crypto().toHex(key) then
    return nil, "untrusted", "the domain has a new owner since the endorsement"
  end
  return { name = name, note = cleanName(payload.note, 120), domain = domain, authority = issuer,
    id = payload.id, expires = payload.exp }
end

local function getList(url)
  local response, code, message = http.request({ url = url, timeout = 8, maxBytes = 65536, redirects = 0 })
  if not response then return nil, code, message end
  if response.status == 404 then return {} end
  local list = response.status == 200 and json.decode(response.body, 65536)
  if not list then return nil, "invalid", "no list at " .. url end
  local out = {}
  for _, item in ipairs(list) do
    if type(item) == "string" and #item <= 4096 and #out < 2048 then out[#out + 1] = item end
  end
  return out
end

local revoked, served = {}, {}

function trust.flush() revoked, served = {}, {} end

local function cached(cache, key, fresh, load)
  local entry = cache[key]
  if not fresh and entry and now() < entry.expires and now() >= entry.expires - trust.TTL * 1000 then
    return entry.value
  end
  local value, code, message = load()
  if not value then return nil, code, message end
  cache[key] = { value = value, expires = now() + trust.TTL * 1000 }
  return value
end

--- The ids an authority has withdrawn, asked at most every ten minutes.
function trust.revoked(authority, fresh)
  return cached(revoked, authority, fresh, function()
    local list, code, message = getList("https://" .. authority .. "/revoked")
    if not list then return nil, code, message end
    local set = {}
    for _, id in ipairs(list) do set[id] = true end
    return set
  end)
end

--- The endorsement tokens a secure site serves.
function trust.fetch(host, port, fresh)
  local url = "https://" .. host .. ((port and port ~= 443) and (":" .. port) or "") .. trust.PATH
  return cached(served, url, fresh, function()
    local list, code, message = getList(url)
    if not list then return nil, code, message end
    while #list > trust.MAX_ENDORSEMENTS do table.remove(list) end
    return list
  end)
end

--- Every valid endorsement a site shows, each with trusted (by this computer) and withdrawn (true, false, or
-- nil when the authority could not be asked). options: fresh, trustedOnly.
function trust.inspect(host, port, options)
  options = options or {}
  local list, code, message = trust.fetch(host, port, options.fresh)
  if not list then return nil, code, message end
  local out = {}
  for _, token in ipairs(list) do
    local issuer = net.raw().secure.tokenIssuer(token)
    local trusted = issuer and trust.isTrusted(issuer) or false
    local entry = issuer and (trusted or not options.trustedOnly) and trust.check(token, host)
    if entry then
      entry.trusted = trusted
      if trusted then
        local set = trust.revoked(entry.authority, options.fresh)
        if set then entry.withdrawn = set[entry.id] == true end
      end
      out[#out + 1] = entry
    end
  end
  return out
end

--- The business name to show beside the padlock, from an authority this computer trusts: the entry, or nil.
function trust.identity(host, port)
  if #trust.authorities() == 0 then return nil end
  for _, entry in ipairs(trust.inspect(host, port, { trustedOnly = true }) or {}) do
    if entry.trusted and entry.withdrawn == false then return entry end
  end
end

return trust
