-- Trunkline: client for the domain registry (stream port 43, one JSON object per line).
local net = require("trunkline.net")
local json = require("trunkline.json")
local dns = require("trunkline.dns")
local store = require("trunkline.store")

local registry = {}

registry.ANYCAST = "10.255.0.53"
registry.PORT = 43
registry.KEY_DIR = "/.trunkline/keys"
-- This computer's key as a helper for domains of others, and what it looks after. Both are outside KEY_DIR, whose
-- files mean domains this computer owns.
registry.DELEGATE_KEY = "/.trunkline/delegate"
registry.CARE = "/.trunkline/care"
registry.CONFIG = "/etc/trunkline.cfg"

local function crypto()
  return net.raw().crypto
end

local function domainName(domain)
  local name, _, message = dns.parseName(domain)
  if not name then return nil, "invalid", message end
  return name
end

function registry.keyPath(domain)
  return fs.combine(registry.KEY_DIR, domain .. ".key")
end

--- The stored key {seed, public} (raw bytes) for a domain, or nil.
function registry.loadKey(domain)
  local name = domainName(domain)
  if not name then return nil, "invalid", "bad domain name" end
  local text = store.read("/" .. registry.keyPath(name))
  local data = text and textutils.unserialise(text)
  if type(data) ~= "table" or type(data.seed) ~= "string" or type(data.public) ~= "string" then
    return nil, "not_found", "no key for " .. name .. " on this computer"
  end
  return { seed = crypto().fromHex(data.seed), public = crypto().fromHex(data.public) }
end

--- The key for a domain, creating and saving one if there is none. Second result: true if new.
function registry.createKey(domain)
  local name, code, message = domainName(domain)
  if not name then return nil, code, message end
  local existing = registry.loadKey(name)
  if existing then return existing, false end
  local seed, public = crypto().ed25519KeyPair()
  local ok
  ok, code, message = store.writeAtomic("/" .. registry.keyPath(name),
    textutils.serialise({ seed = crypto().toHex(seed), public = crypto().toHex(public) }))
  if not ok then return nil, code, message end
  return { seed = seed, public = public }, true
end

-- Beside each key: the length of the lease the registry last granted, and which registry that was. A
-- registry which states the length (`lease`, 0 for one which never ends) is believed over the file.
local function leasePath(name)
  return fs.combine(registry.KEY_DIR, name .. ".lease")
end

local function loadLease(name)
  local data = store.read("/" .. leasePath(name))
  data = data and textutils.unserialise(data)
  return type(data) == "table" and data or {}
end

local function saveLease(name, reply, options)
  if type(reply.expiresIn) ~= "number" then return end
  store.writeAtomic("/" .. leasePath(name), textutils.serialise({
    lease = tonumber(reply.lease) or reply.expiresIn, server = options and options.server }))
end

function registry.deleteKey(domain)
  local name = domainName(domain)
  if name then
    fs.delete(registry.keyPath(name))
    fs.delete(leasePath(name))
  end
end

---------------------------------------------------------------------------- sessions
local Session = {}
Session.__index = Session

--- Options: server (address or name), timeout (10).
function registry.open(options)
  options = options or {}
  local server = options.server or settings.get("trunkline.registry") or registry.ANYCAST
  local conn, code, message = net.connect(server, options.port or registry.PORT, options.timeout or 10)
  if not conn then return nil, code, message end
  return setmetatable({ conn = conn, timeout = options.timeout or 10 }, Session)
end

function Session:request(message)
  local line = json.encode(message)
  if not line then return nil, "invalid", "request cannot be encoded" end
  if #line > 65535 then return nil, "too_large", "request too large" end
  local ok, code, reason = self.conn:send(line .. "\n", self.timeout)
  if not ok then return nil, code, reason end
  local text
  text, code, reason = self.conn:readLine(self.timeout, 65536)
  if not text then return nil, code, reason end
  local reply = json.decode(text, 65536)
  if not reply then return nil, "invalid", "malformed registry reply" end
  if reply.ok ~= true then
    return nil, tostring(reply.code or "invalid"), tostring(reply.message or "registry error")
  end
  return reply
end

function Session:close()
  self.conn:close()
end

local function with(options, work)
  local session, code, message = registry.open(options)
  if not session then return nil, code, message end
  local ok, a, b, c = pcall(work, session)
  session:close()
  if not ok then error(a, 0) end
  return a, b, c
end

local function simple(op, domain, options)
  local name, code, message = domainName(domain)
  if not name then return nil, code, message end
  return with(options, function(session)
    return session:request({ op = op, domain = name })
  end)
end

function registry.check(domain, options) return simple("check", domain, options) end
function registry.info(domain, options) return simple("info", domain, options) end

--- The exact text a signed operation signs.
function registry.signingText(op, domain, nonce, body)
  return table.concat({ "trunkline-registry-v1", op, domain, nonce, body }, "\n")
end

local function signed(op, domain, key, body, options)
  return with(options, function(session)
    local reply, code, message = session:request({ op = "nonce" })
    if not reply then return nil, code, message end
    local nonce = tostring(reply.nonce)
    local text = json.encode(body)
    local signature = crypto().ed25519Sign(key.seed, registry.signingText(op, domain, nonce, text))
    return session:request({
      op = op, domain = domain, nonce = nonce, body = text,
      pub = crypto().toHex(key.public), sig = crypto().toHex(signature),
    })
  end)
end

local function readTable(path)
  local text = store.read(path)
  local data = text and textutils.unserialise(text)
  return type(data) == "table" and data or {}
end

-- {maintain = {[domain] = true}, manual = {[domain] = true}}
local function care()
  local data = readTable(registry.CARE)
  if type(data.maintain) ~= "table" then data.maintain = {} end
  if type(data.manual) ~= "table" then data.manual = {} end
  return data
end

local function loadDelegateKey()
  local data = readTable(registry.DELEGATE_KEY)
  if type(data.seed) ~= "string" or type(data.public) ~= "string" then return nil end
  return { seed = crypto().fromHex(data.seed), public = crypto().fromHex(data.public) }
end

local helperMay = { ["set-records"] = true, ["set-ns"] = true, renew = true }

local function owned(op, domain, body, options)
  local name, code, message = domainName(domain)
  if not name then return nil, code, message end
  local key
  key, code, message = registry.loadKey(name)
  if not key and helperMay[op] and care().maintain[name] then key = loadDelegateKey() end
  if not key then return nil, code, message end
  return signed(op, name, key, body, options)
end

local emptyObject = {}

local function setCare(field, domain, value)
  local name, code, message = domainName(domain)
  if not name then return nil, code, message end
  local data = care()
  data[field][name] = value or nil
  local ok
  ok, code, message = store.writeAtomic(registry.CARE, textutils.serialise(data))
  if not ok then return nil, code, message end
  return true
end


--- The public key (hex) this computer helps with, made on first use. A domain's owner names it with delegate().
function registry.delegateKey()
  local key = loadDelegateKey()
  if not key then
    local seed, public = crypto().ed25519KeyPair()
    local ok, code, message = store.writeAtomic(registry.DELEGATE_KEY,
      textutils.serialise({ seed = crypto().toHex(seed), public = crypto().toHex(public) }))
    if not ok then return nil, code, message end
    return crypto().toHex(public)
  end
  return crypto().toHex(key.public)
end

--- Look after a domain of another computer: autoRenew renews it, and setRecords, setNs and renew work for it, as far
-- as its owner allowed this computer's delegateKey().
function registry.maintain(domain)
  return setCare("maintain", domain, true)
end

function registry.unmaintain(domain)
  return setCare("maintain", domain, false)
end

--- The domains of others this computer looks after.
function registry.maintained()
  local out = {}
  for name in pairs(care().maintain) do out[#out + 1] = name end
  table.sort(out)
  return out
end

--- Whether autoRenew renews this domain (true unless turned off).
function registry.setAutoRenew(domain, enabled)
  return setCare("manual", domain, not enabled)
end

--- What /etc/trunkline.cfg says about renewal: {domains = boolean, certificates = boolean}, both true unless false.
function registry.autoRenewSettings()
  local data = readTable(registry.CONFIG).autoRenew
  if type(data) ~= "table" then data = {} end
  return { domains = data.domains ~= false, certificates = data.certificates ~= false }
end

function registry.register(domain, options)
  local name, code, message = domainName(domain)
  if not name then return nil, code, message end
  local key, created = registry.createKey(name)
  if not key then return nil, "limit", "cannot save the key" end
  local reply
  reply, code, message = signed("register", name, key, emptyObject, options)
  if not reply and created and code ~= "timeout" and code ~= "closed" and code ~= "reset" then
    -- Refused outright: the new key owns nothing.
    registry.deleteKey(name)
  end
  if reply then saveLease(name, reply, options) end
  return reply, code, message
end

--- Replace the hosted records (wire form: {n, t, ttl, a|d|s|p|w|port}).
function registry.setRecords(domain, records, options)
  local serial = options and options.serial or os.epoch("utc")
  return owned("set-records", domain, { serial = serial, records = json.array(records) }, options)
end

--- Delegate to name servers: list of {host, a}.
function registry.setNs(domain, servers, options)
  return owned("set-ns", domain, { ns = json.array(servers) }, options)
end

function registry.transfer(domain, newPublicHex, options)
  return owned("transfer", domain, { newPub = newPublicHex }, options)
end

function registry.renew(domain, options)
  local reply, code, message = owned("renew", domain, emptyObject, options)
  -- A helper keeps no lease file: that would sit among the keys of its own domains.
  if reply and registry.loadKey(domain) then saveLease(domainName(domain), reply, options) end
  return reply, code, message
end

--- The helpers of a domain: a list of {pub, renew, records}.
function registry.delegates(domain, options)
  local reply, code, message = registry.info(domain, options)
  if not reply then return nil, code, message end
  return type(reply.delegates) == "table" and reply.delegates or {}
end

--- Let the computer with this delegateKey() renew the domain ({renew = true}) or change its records
-- ({records = true}); with neither it is removed. Owner only, at most four.
function registry.delegate(domain, pub, rights, options)
  if type(pub) ~= "string" or not pub:match("^%x+$") or #pub ~= 64 then
    return nil, "invalid", "a helper is named by its delegateKey()"
  end
  pub = pub:lower()
  rights = rights or {}
  local current, code, message = registry.delegates(domain, options)
  if not current then return nil, code, message end
  local list = {}
  for _, delegate in ipairs(current) do
    if delegate.pub ~= pub then
      list[#list + 1] = { pub = delegate.pub, renew = delegate.renew == true, records = delegate.records == true }
    end
  end
  if rights.renew or rights.records then
    list[#list + 1] = { pub = pub, renew = rights.renew == true, records = rights.records == true }
  end
  return owned("set-delegates", domain, { delegates = json.array(list) }, options)
end

--- The domains this computer holds a key for.
function registry.owned()
  local out = {}
  local dir = "/" .. registry.KEY_DIR
  if not fs.isDir(dir) then return out end
  for _, file in ipairs(fs.list(dir)) do
    local name = file:match("^(.+)%.key$")
    if name and domainName(name) == name then out[#out + 1] = name end
  end
  return out
end

--- Renew every domain of this computer which has less than a third of its lease left. A lease of unknown
-- length is renewed once, which tells its length. Options: server, timeout.
-- Returns a list of {domain, renewed, code?} and the number of seconds after which to look again.
function registry.autoRenew(options)
  local results, again = {}, 3600
  if not registry.autoRenewSettings().domains then return results, again end
  local looked, names, helped = care(), {}, {}
  for _, name in ipairs(registry.owned()) do
    helped[name] = false
    if not looked.manual[name] then names[#names + 1] = name end
  end
  local others = {}
  for name in pairs(looked.maintain) do
    if helped[name] == nil and not looked.manual[name] and domainName(name) == name then
      others[#others + 1] = name
    end
  end
  table.sort(others)
  for _, name in ipairs(others) do
    helped[name] = true
    names[#names + 1] = name
  end
  for _, name in ipairs(names) do
    local lease = helped[name] and {} or loadLease(name)
    local use = { server = options and options.server or lease.server, timeout = options and options.timeout }
    local reply, code = registry.info(name, use)
    local result = { domain = name, renewed = false }
    local key
    if reply and not helped[name] then key = registry.loadKey(name) end
    -- A helper renews only what the registry says it may.
    local mine = false
    if reply and helped[name] then
      local own = loadDelegateKey()
      for _, delegate in ipairs(type(reply.delegates) == "table" and reply.delegates or {}) do
        if own and delegate.pub == crypto().toHex(own.public) and delegate.renew == true then mine = true end
      end
      if not mine then result.code = "denied" end
    elseif key then
      mine = reply.pub == crypto().toHex(key.public)
    end
    if not reply then
      result.code = code
      -- A name the registry does not know needs nothing; any other failure is worth another try soon.
      if code ~= "not_found" then again = math.min(again, 60) end
    elseif mine and type(reply.expiresIn) == "number" then
      local length = tonumber(reply.lease) or tonumber(lease.lease)
      if not length or reply.expiresIn < length / 3 then
        local renewed, failure = registry.renew(name, use)
        result.renewed, result.code = renewed ~= nil, failure
        length = renewed and (tonumber(renewed.lease) or renewed.expiresIn) or length
      end
      if length and length > 0 then again = math.min(again, math.max(5, math.floor(length / 8))) end
    end
    results[#results + 1] = result
    -- The registry stays unreachable for the others too.
    if not reply and (code == "timeout" or code == "unreachable" or code == "no_route" or code == "no_address") then
      break
    end
  end
  return results, again
end

function registry.release(domain, options)
  local reply, code, message = owned("release", domain, emptyObject, options)
  if reply then registry.deleteKey(domain) end
  return reply, code, message
end

return registry
