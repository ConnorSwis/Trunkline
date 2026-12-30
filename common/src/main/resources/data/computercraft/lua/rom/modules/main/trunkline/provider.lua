-- trunkline.provider: registers a provider and its public addresses at the registry (docs/protocols/registry.md).
-- The provider's key stays on this computer. A request which got no answer is kept and sent again with the same
-- id, so it is never done twice.
--
--   local provider = require("trunkline.provider")
--   local me = provider.register("acme")          --> {asn, name, prefixes, revision, retired, player?, credits?}
--   me = provider.requestPrefix("acme", 27)        provider.releasePrefix("acme", "20.0.0.0/27")
--   provider.info(64512)  provider.info("acme")  provider.info("20.0.0.5")
--
-- Failures are nil, code, message.

local json = require("trunkline.json")
local net = require("trunkline.net")
local registry = require("trunkline.registry")
local store = require("trunkline.store")

local provider = {}

provider.DIR = "/.trunkline/provider"

local function crypto() return net.raw().crypto end

local function validName(name)
  return type(name) == "string" and #name >= 1 and #name <= 32 and name:match("^[%w][%w%-_]*$") ~= nil
end

--- The exact text a signed operation signs.
function provider.signingText(op, subject, nonce, body)
  return table.concat({ "trunkline-provider-v1", op, subject, nonce, body }, "\n")
end

local function path(name) return fs.combine(provider.DIR, name .. ".cfg") end

--- What is kept here about a provider: {seed, public (hex), asn?, pending = {}}; nil if unknown.
function provider.load(name)
  if not validName(name) then return nil, "invalid", "a provider name is letters, digits, - and _" end
  local data = store.readTable("/" .. path(name), false)
  if not data then return nil, "not_found", "no key for provider " .. name .. " on this computer" end
  data.pending = type(data.pending) == "table" and data.pending or {}
  return data
end

local function save(name, data)
  return store.writeTable("/" .. path(name), data)
end

local function newId()
  return crypto().toHex(crypto().randomBytes(8))
end

-- One signed request. what names the pending entry which keeps the id until a definite answer.
local function signed(name, data, op, subject, what, body, options)
  local id = data.pending[what]
  if not id then
    id = newId()
    data.pending[what] = id
    local ok, code, message = save(name, data)
    if not ok then return nil, code, message end
  end
  body.id = id
  local session, code, message = registry.open(options)
  if not session then return nil, code, message end
  local reply
  reply, code, message = session:request({ op = "nonce" })
  if reply then
    local nonce, text = tostring(reply.nonce), json.encode(body)
    local signature = crypto().ed25519Sign(crypto().fromHex(data.seed),
      provider.signingText(op, subject, nonce, text))
    reply, code, message = session:request({ op = op, subject = subject, nonce = nonce, body = text,
      pub = data.public, sig = crypto().toHex(signature) })
  end
  session:close()
  local unsure = not reply and (code == "timeout" or code == "closed" or code == "reset" or code == "expired")
  if not unsure then
    data.pending[what] = nil
    if reply and reply.asn then data.asn = reply.asn end
    save(name, data)
  end
  if not reply then return nil, code, message end
  return reply
end

--- Registers the name (or finds it again: the key on this computer is the owner).
function provider.register(name, options)
  local data = provider.load(name)
  if not data then
    if not validName(name) then return nil, "invalid", "a provider name is letters, digits, - and _" end
    local seed, public = crypto().ed25519KeyPair()
    data = { seed = crypto().toHex(seed), public = crypto().toHex(public), pending = {} }
    local ok, code, message = save(name, data)
    if not ok then return nil, code, message end
  end
  if data.asn then
    local reply = provider.info(data.asn, options)
    if reply and reply.name == name then return reply end
  end
  return signed(name, data, "provider.register", name, "register", { name = name }, options)
end

--- Public record by ASN (number), name, or an address or prefix.
function provider.info(what, options)
  local request = { op = "provider.info" }
  if type(what) == "number" then
    request.asn = what
  elseif net.isAddress(what) then
    request.prefix = what .. "/32"
  elseif type(what) == "string" and what:find("/", 1, true) then
    request.prefix = what
  else
    request.name = what
  end
  local session, code, message = registry.open(options)
  if not session then return nil, code, message end
  local reply
  reply, code, message = session:request(request)
  session:close()
  return reply, code, message
end

local function registered(name)
  local data, code, message = provider.load(name)
  if not data then return nil, code, message end
  if not data.asn then return nil, "invalid", "register the provider first" end
  return data
end

--- Asks for a block of 2^(32-length) public addresses, length 24..27. The second or a larger block costs credits.
function provider.requestPrefix(name, length, options)
  if length ~= nil and type(length) ~= "number" then return nil, "invalid", "a length is a number from 24 to 27" end
  local data, code, message = registered(name)
  if not data then return nil, code, message end
  length = length or 27
  return signed(name, data, "prefix.request", tostring(data.asn), "request" .. length, { length = length }, options)
end

--- Gives a block back; it stays held for 24 hours.
function provider.releasePrefix(name, prefix, options)
  if type(prefix) ~= "string" then return nil, "invalid", "give the prefix to release, such as 20.0.0.0/27" end
  local data, code, message = registered(name)
  if not data then return nil, code, message end
  return signed(name, data, "prefix.release", tostring(data.asn), "release" .. prefix, { prefix = prefix }, options)
end

function provider.retire(name, options)
  local data, code, message = registered(name)
  if not data then return nil, code, message end
  return signed(name, data, "provider.retire", tostring(data.asn), "retire", {}, options)
end

return provider
