-- Trunkline: secure connections, site certificates and signed statements (docs/protocols/secure.md).
-- Failures return nil, code, message.
local net = require("trunkline.net")
local json = require("trunkline.json")
local registry = require("trunkline.registry")
local store = require("trunkline.store")

local secure = {}

secure.PORT = 443
secure.CERT_DIR = "/.trunkline/certs"
secure.KEY_TTL = 300
-- What one server can choose from, and what an owner's computer signs for hosts elsewhere.
secure.MAX_CERTIFICATES, secure.MAX_DELEGATIONS = 32, 32
secure.DELEGATIONS = "/etc/certsign.cfg"
secure.RETRY = 3600 -- seconds before a failed signature for another computer is tried again

local function raw()
  return net.raw().secure
end

local function crypto()
  return net.raw().crypto
end

local function now() return os.epoch("utc") end

local function hostName(host)
  if type(host) ~= "string" then return nil end
  host = host:lower():gsub("%.$", "")
  if #host > 253 or host:find("..", 1, true) or host:sub(1, 1) == "." then return nil end
  if not host:match("^[a-z0-9%-%.]+%.[a-z0-9%-]+$") or net.isAddress(host) then return nil end
  return host
end

---------------------------------------------------------------------------- owner keys
local owners = {}

--- The domain whose owner key speaks for a host: its last two labels.
function secure.domainOf(host)
  local name = type(host) == "string" and hostName((host:gsub("^%*%.", "")))
  if not name then return nil, "invalid", "not a host name" end
  return name:match("([^.]+%.[^.]+)$")
end

--- The owner key of the host's domain, from the registry, kept for five minutes. Second result: true when it
-- came from the cache.
function secure.ownerKey(host, options)
  local domain, code, message = secure.domainOf(host)
  if not domain then return nil, code, message end
  local cached = owners[domain]
  if cached and not (options and options.fresh) and now() < cached.expires and now() >= cached.expires - 300000 then
    return cached.key, true
  end
  local reply
  reply, code, message = registry.info(domain, { server = registry.ANYCAST, timeout = options and options.timeout })
  if not reply then return nil, code, message end
  if type(reply.pub) ~= "string" then return nil, "invalid", "the registry sent no key" end
  local key = crypto().fromHex(reply.pub)
  if not key then return nil, "invalid", "the registry sent a bad key" end
  owners[domain] = { key = key, expires = now() + secure.KEY_TTL * 1000 }
  return key, false
end

function secure.flush() owners = {} end

---------------------------------------------------------------------------- certificates
--- Where the certificate of a host is stored. "*" cannot be part of a file name, so "_" stands for it.
function secure.certPath(host)
  return secure.CERT_DIR .. "/" .. (host:gsub("^%*", "_")) .. ".cert"
end

local function readCert(path)
  local text = store.read(path)
  local data = text and textutils.unserialise(text)
  if type(data) ~= "table" or type(data.cert) ~= "string" or type(data.key) ~= "string"
      or type(data.host) ~= "string" then return nil end
  local der, seed = crypto().fromHex(data.cert), crypto().fromHex(data.key)
  if not der or not seed then return nil end
  return { cert = der, key = seed, host = data.host, expires = tonumber(data.expires) or 0,
    life = tonumber(data.life) }
end

--- The stored certificate {cert, key, host, expires} for a host, or the wildcard one which covers it.
function secure.loadCert(host)
  local wildcard = type(host) == "string" and host:sub(1, 2) == "*."
  local name
  if wildcard then name = hostName(host:sub(3)) else name = hostName(host) end
  if not name then return nil, "invalid", "not a host name" end
  if wildcard then name = "*." .. name end
  local cert = readCert(secure.certPath(name))
  local parent = not wildcard and name:match("^[^.]+%.(.+%..+)$")
  if not cert and parent then cert = readCert(secure.certPath("*." .. parent)) end
  if not cert then return nil, "not_found", "no certificate for " .. name end
  return cert
end

--- Write a certificate as loadCert reads it (also to carry it on a disk: give a path).
function secure.saveCert(cert, path)
  return store.writeAtomic(path or secure.certPath(cert.host), textutils.serialise({
    cert = crypto().toHex(cert.cert), key = crypto().toHex(cert.key), host = cert.host, expires = cert.expires,
    life = cert.life,
  }))
end

--- Make a new site key and certificate with the domain key on this computer, and save it. days: at most 30.
function secure.newCert(host, days)
  local domain, code, message = secure.domainOf(host)
  if not domain then return nil, code, message end
  host = host:lower():gsub("%.$", "")
  days = tonumber(days) or 30
  local owner
  owner, code, message = registry.loadKey(domain)
  if not owner then return nil, code, message end
  local seed, public = crypto().ed25519KeyPair()
  local der
  der, code, message = raw().issue(owner.seed, public, host, days)
  if not der then return nil, code, message end
  local life = math.floor(days * 86400000)
  local cert = { cert = der, key = seed, host = host, expires = now() + life, life = life }
  local ok
  ok, code, message = secure.saveCert(cert)
  if not ok then return nil, code, message end
  return cert
end

--- A certificate from a file, such as one carried on a disk, stored where this computer looks for it.
function secure.addCert(path)
  local cert = readCert(path)
  if not cert then return nil, "invalid", path .. " is not a certificate file" end
  local name = hostName((cert.host:gsub("^%*%.", "")))
  if not name then return nil, "invalid", path .. " names no host" end
  local ok, code, message = secure.saveCert(cert)
  if not ok then return nil, code, message end
  return cert
end

--- Every stored certificate, by host name.
function secure.list()
  local out = {}
  if not fs.isDir(secure.CERT_DIR) then return out end
  for _, file in ipairs(fs.list(secure.CERT_DIR)) do
    local cert = file:match("%.cert$") and readCert(fs.combine(secure.CERT_DIR, file))
    if cert and secure.certPath(cert.host):sub(-#file) == file then out[#out + 1] = cert end
  end
  table.sort(out, function(a, b) return a.host < b.host end)
  return out
end

---------------------------------------------------------------------------- certificates for keys held elsewhere
local function requestPath(host, tag)
  return secure.CERT_DIR .. "/" .. host .. (tag and ("@" .. tag) or "") .. ".req"
end

local function exactName(host, tag)
  local name = hostName(host)
  if not name then return nil, "invalid", "not a host name" end
  if tag ~= nil and (type(tag) ~= "string" or #tag > 32 or not tag:match("^[a-z0-9%-]+$")) then
    return nil, "invalid", "a tag is small letters, digits and -"
  end
  return name
end

local function readRequest(name, tag)
  local text = store.read(requestPath(name, tag))
  local data = text and textutils.unserialise(text)
  if type(data) ~= "table" or type(data.key) ~= "string" or type(data.pub) ~= "string" then return nil end
  return data
end

--- A site key for a name whose domain key is on another computer: the key stays here, the public half is
-- returned for the owner to sign. tag keeps several keys for one name apart. The same key every time.
function secure.request(host, tag)
  local name, code, message = exactName(host, tag)
  if not name then return nil, code, message end
  local data = readRequest(name, tag)
  if data then return data.pub end
  local seed, public = crypto().ed25519KeyPair()
  local ok
  ok, code, message = store.writeAtomic(requestPath(name, tag),
    textutils.serialise({ key = crypto().toHex(seed), pub = crypto().toHex(public) }))
  if not ok then return nil, code, message end
  return crypto().toHex(public)
end

--- Sign a certificate for a site key held elsewhere, with the domain key on this computer. Returns it in hex
-- and when it runs out (milliseconds). The domain key does not leave this computer.
function secure.signFor(host, pubHex, days)
  local name, code, message = exactName(host)
  if not name then return nil, code, message end
  local public = type(pubHex) == "string" and #pubHex == 64 and crypto().fromHex(pubHex)
  if not public then return nil, "invalid", "a site key is 64 hex digits" end
  days = math.max(1, math.min(30, tonumber(days) or 30))
  local owner
  owner, code, message = registry.loadKey(secure.domainOf(name))
  if not owner then return nil, code, message end
  local der
  der, code, message = raw().issue(owner.seed, public, name, days)
  if not der then return nil, code, message end
  return crypto().toHex(der), now() + math.floor(days * 86400000)
end

--- Store a certificate signed for a key of secure.request, after checking it against the domain's owner key in
-- the registry and against that key.
function secure.installCert(host, certHex, tag)
  local name, code, message = exactName(host, tag)
  if not name then return nil, code, message end
  local der = type(certHex) == "string" and #certHex <= 4096 and #certHex % 2 == 0 and crypto().fromHex(certHex)
  if not der then return nil, "invalid", "not a certificate" end
  local data = readRequest(name, tag)
  if not data then return nil, "not_found", "no key was made for " .. name end
  local owner, cached, why = secure.ownerKey(name, { fresh = true })
  if not owner then return nil, cached, why end
  local public
  public, code, message = raw().verify(der, owner, name)
  if not public then return nil, code, message end
  if public ~= crypto().fromHex(data.pub) then return nil, "untrusted", "signed for another key" end
  local info
  info, code, message = raw().info(der)
  if not info then return nil, code, message end
  -- A wildcard stands for names nobody asked for here.
  if info.name ~= name then return nil, "untrusted", "certificate is for " .. info.name end
  local cert = { cert = der, key = crypto().fromHex(data.key), host = name, expires = info.expires,
    life = info.expires - info.notBefore }
  local ok
  ok, code, message = secure.saveCert(cert)
  if not ok then return nil, code, message end
  return cert
end

--- Forget the certificate of a name, and with a tag the key made for it.
function secure.removeCert(host, tag)
  local name, code, message = exactName(host, tag)
  if not name then return nil, code, message end
  fs.delete(secure.certPath(name))
  if tag then fs.delete(requestPath(name, tag)) end
  return true
end

---------------------------------------------------------------------------- signing for another computer
local function emit(kind, data)
  pcall(function()
    local journal = require("trunkline.events").open()
    if journal then journal:emit(kind, data) end
  end)
end

--- The names this computer signs certificates for: {host, provider, tenant, pub, expires, life}.
function secure.delegations()
  local value = store.readTable(secure.DELEGATIONS, {})
  return value and type(value.entries) == "table" and value.entries or {}
end

local function saveDelegations(entries)
  return store.writeTable(secure.DELEGATIONS, { entries = entries })
end

local function sameDelegation(a, b)
  return a.host == b.host and a.provider == b.provider and a.tenant == b.tenant
end

--- Remember to keep a certificate for another computer renewed.
function secure.delegate(entry)
  local damaged, code, message = store.readTable(secure.DELEGATIONS, {})
  if not damaged then return nil, code, message end
  local entries = secure.delegations()
  for i = #entries, 1, -1 do
    if sameDelegation(entries[i], entry) then table.remove(entries, i) end
  end
  if #entries >= secure.MAX_DELEGATIONS then return nil, "limit", "too many names are signed for" end
  entries[#entries + 1] = { host = entry.host, provider = entry.provider, tenant = entry.tenant, pub = entry.pub,
    expires = entry.expires, life = entry.life }
  return saveDelegations(entries)
end

--- Stop renewing a name (at one provider, or everywhere).
function secure.undelegate(host, provider)
  local entries, found = secure.delegations(), false
  for i = #entries, 1, -1 do
    if entries[i].host == host and (not provider or entries[i].provider == provider) then
      table.remove(entries, i)
      found = true
    end
  end
  if not found then return nil, "not_found", "nothing is signed for " .. tostring(host) end
  return saveDelegations(entries)
end

--- Sign for one delegation and hand the certificate to the provider. Sets entry.expires and entry.life.
function secure.sendCert(entry, post)
  local hex, expires, message = secure.signFor(entry.host, entry.pub, 30)
  if not hex then return nil, expires, message end
  local http = require("trunkline.http")
  local response, code
  response, code, message = (post or http.request)({ url = "https://www." .. entry.provider .. "/domain-cert",
    method = "POST", redirects = 0, timeout = 15,
    body = http.buildQuery({ domain = entry.host, tenant = entry.tenant, cert = hex }),
    headers = { ["Content-Type"] = "application/x-www-form-urlencoded" } })
  if not response then return nil, code, message end
  if response.status ~= 200 then
    return nil, "denied", (response.body:gsub("<.->", " "):gsub("%s+$", ""):sub(1, 120))
  end
  entry.expires, entry.life = expires, 30 * 86400000
  return true
end

local warned = {}

-- Renew what is signed for others; returns seconds until it is worth looking again.
local function renewDelegations(results, post)
  local entries, again, changed = secure.delegations(), 3600, false
  for _, entry in ipairs(entries) do
    local life = entry.life or 30 * 86400000
    if (entry.expires or 0) - now() < life / 3 and now() - (entry.tried or 0) >= secure.RETRY * 1000 then
      entry.tried, changed = now(), true
      local ok, code = secure.sendCert(entry, post)
      results[#results + 1] = { host = entry.host, renewed = ok == true, code = code }
      if not ok then
        again = math.min(again, secure.RETRY)
        emit("cert.expiring", { host = entry.host, expires = entry.expires })
      end
    end
  end
  if changed then
    -- The list may have been edited while a signature was on its way: only these two facts are written back.
    local current = secure.delegations()
    for _, each in ipairs(current) do
      for _, entry in ipairs(entries) do
        if sameDelegation(each, entry) then
          each.expires, each.life, each.tried = entry.expires, entry.life, entry.tried
        end
      end
    end
    saveDelegations(current)
  end
  return again
end

--- Make a new certificate for each stored one with less than a third of its life left, where the domain key is
-- on this computer. Returns a list of {host, renewed, code?} and the seconds after which to look again.
function secure.autoRenew()
  if not require("trunkline.registry").autoRenewSettings().certificates then return {}, 3600 end
  local results, again = {}, 3600
  for _, cert in ipairs(secure.list()) do
    local domain = secure.domainOf(cert.host)
    if domain and registry.loadKey(domain) then
      local life = cert.life or 30 * 86400000
      if cert.expires - now() < life / 3 then
        local renewed, code = secure.newCert(cert.host, life / 86400000)
        results[#results + 1] = { host = cert.host, renewed = renewed ~= nil, code = code }
        if not renewed then again = math.min(again, 60) end
      end
      again = math.min(again, math.max(5, math.floor(life / 8000)))
    elseif domain then
      -- Signed elsewhere: nothing to do here but say so, once for each certificate.
      local mark = cert.host .. ":" .. cert.expires
      if not warned[mark] and cert.expires - now() < (cert.life or 30 * 86400000) / 3 then
        warned[mark] = true
        emit("cert.expiring", { host = cert.host, expires = cert.expires })
      end
    end
  end
  again = math.min(again, renewDelegations(results))
  return results, again
end

---------------------------------------------------------------------------- connections
-- Wait until the handshake of a socket has finished one way or the other.
local function handshake(sid, timeout)
  return net.wait(function()
    local info, code = net.raw().socket(sid)
    if not info then return true, nil, code or "closed", "connection closed" end
    if info.secure == "open" then return true, true end
    if info.secure == "handshaking" then return false end
    -- Failed: reading reports why.
    local _, why, reason = net.raw().receive(sid, 1)
    return true, nil, why or "tls_failed", reason or "secure connection failed"
  end, timeout)
end

local function open(address, host, port, key, timeout)
  local conn, code, message = net.connect(address, port, timeout)
  if not conn then return nil, code, message end
  local ok
  ok, code, message = raw().client(conn.sid, host, key)
  if ok then ok, code, message = handshake(conn.sid, timeout) end
  if not ok then
    conn:close()
    return nil, code, message
  end
  conn.secure, conn.host = true, host
  return conn
end

--- A secure connection to a host name: looks up the address and the owner key, and only succeeds if the
-- server proves it holds a certificate that owner signed. There is no way to continue without that.
function secure.connect(host, port, timeout)
  timeout = timeout or 10
  local name = hostName(host)
  if not name then return nil, "invalid", "a secure connection needs a host name" end
  local address, code, message = net.resolve(name, { timeout = timeout })
  if not address then return nil, code, message end
  local key, cached, why = secure.ownerKey(name, { timeout = timeout })
  if not key then
    if cached == "not_found" then
      return nil, "untrusted", name .. " is not a registered name, so it cannot have a padlock"
    end
    return nil, cached, why
  end
  local conn
  conn, code, message = open(address, name, port or secure.PORT, key, timeout)
  -- The domain may have changed hands since the key was fetched.
  if not conn and code == "untrusted" and cached == true then
    key = secure.ownerKey(name, { timeout = timeout, fresh = true })
    if key then conn, code, message = open(address, name, port or secure.PORT, key, timeout) end
  end
  return conn, code, message
end

--- Turn an accepted connection (from net.serve) into a secure one, before anything is read from it.
function secure.wrapServer(conn, cert, timeout)
  if type(conn) ~= "table" or type(cert) ~= "table" then return nil, "invalid", "a connection and a certificate" end
  if conn.buffer ~= "" then return nil, "invalid", "data was already read from the connection" end
  local certificate, key, host = cert.cert, cert.key, cert.host
  if cert[1] then
    -- Several: the server side picks by the name the client asks for.
    if #cert > secure.MAX_CERTIFICATES then return nil, "limit", "too many certificates for one server" end
    local certificates, keys = {}, {}
    for i, each in ipairs(cert) do certificates[i], keys[i] = each.cert, each.key end
    certificate, key, host = table.concat(certificates), table.concat(keys), cert[1].host
  end
  local ok, code, message = raw().server(conn.sid, certificate, key)
  if ok then ok, code, message = handshake(conn.sid, timeout or 10) end
  if not ok then return nil, code, message end
  local info = net.raw().socket(conn.sid)
  conn.secure, conn.host, conn.serverName = true, host, info and info.serverName
  return conn
end

---------------------------------------------------------------------------- signed statements
--- A token which says: the holder of this certificate states payload, for this purpose, for so many seconds.
-- A wildcard certificate needs payload.iss.
function secure.sign(cert, purpose, payload, seconds)
  if type(cert) ~= "table" or type(payload) ~= "table" then return nil, "invalid", "a certificate and a table" end
  local text, code, message = "{}", nil, nil
  if next(payload) ~= nil then
    text, code, message = json.encode(payload)
    if not text then return nil, code, message end
  end
  return raw().sign(cert.key, cert.cert, purpose, text, seconds)
end

--- The payload and issuer of a token, after checking it against the issuer's owner key.
function secure.verifySigned(token, purpose)
  if type(token) ~= "string" then return nil, "invalid", "not a signed statement" end
  local issuer, code, message = raw().tokenIssuer(token)
  if not issuer then return nil, code, message end
  local key, cached, why = secure.ownerKey(issuer)
  if not key then return nil, cached, why end
  local text, second, third = raw().verifySigned(token, purpose, key)
  if not text and second == "untrusted" and cached == true then
    key = secure.ownerKey(issuer, { fresh = true })
    if key then text, second, third = raw().verifySigned(token, purpose, key) end
  end
  if not text then return nil, second, third end
  local payload = json.decode(text, 4096)
  if not payload then return nil, "invalid", "bad payload" end
  return payload, second
end

return secure
