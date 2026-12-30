-- Trunkline: running an authority, a business which vouches for other domains (docs/protocols/secure.md).
-- Used by certd. A request is proved with a TXT record and then waits for the operator's yes.
-- Failures return nil, code, message.
local net = require("trunkline.net")
local json = require("trunkline.json")
local dns = require("trunkline.dns")
local store = require("trunkline.store")
local secure = require("trunkline.secure")
local trust = require("trunkline.trust")

local authority = {}

authority.RECORD = "_trunkline-endorse."
authority.DAYS = 90
authority.MAX_REQUESTS = 100
authority.PER_DOMAIN = 3

local DAY = 86400000
local function now() return os.epoch("utc") end

local Authority = {}
Authority.__index = Authority

--- The authority run on this computer: host is its own name, dir where it keeps its requests.
function authority.new(host, dir)
  return setmetatable({ host = host:lower(), dir = dir or "/srv/certd" }, Authority)
end

-- The requests as stored, without those nobody needs any more. Read for every operation, since the server and
-- the operator's commands run apart.
function Authority:_load()
  local all = store.readTable(self.dir .. "/requests", {}) or {}
  for id, request in pairs(all) do
    if type(request) ~= "table" or (request.expires or 0) < now() then all[id] = nil end
  end
  return all
end

function Authority:_save(all)
  return store.writeTable(self.dir .. "/requests", all)
end

function Authority:start(domain, name, note)
  domain = type(domain) == "string" and dns.parseName(domain)
  if not domain or secure.domainOf(domain) ~= domain then return nil, "invalid", "give a domain like shop.craft" end
  name = trust.cleanName(name)
  if not name then return nil, "invalid", "give the business name" end
  local all = self:_load()
  local count, same, oldest = 0, {}, nil
  for id, request in pairs(all) do
    count = count + 1
    -- Proved ones wait for the operator: a flood of unproved names cannot push them out.
    local waiting = request.state == "open" or request.state == "refused"
    if waiting and (not oldest or request.created < all[oldest].created) then oldest = id end
    if request.domain == domain and request.state == "open" then same[#same + 1] = id end
  end
  if #same >= authority.PER_DOMAIN then
    table.sort(same, function(a, b) return all[a].created < all[b].created end)
    all[same[1]] = nil
  elseif count >= authority.MAX_REQUESTS then
    if not oldest then return nil, "limit", "this authority takes no more requests" end
    all[oldest] = nil
  end
  local random = net.raw().crypto
  local id = random.toHex(random.randomBytes(4))
  local value = random.toHex(random.randomBytes(16))
  all[id] = { id = id, domain = domain, name = name, note = trust.cleanName(note, 120), value = value,
    state = "open", created = now(), expires = now() + DAY }
  local ok, code, message = self:_save(all)
  if not ok then return nil, code, message end
  return { id = id, record = authority.RECORD .. domain, value = value }
end

local function proved(request)
  local records = dns.resolve(authority.RECORD .. request.domain, "TXT", { noCache = true, timeout = 5 })
  for _, rr in ipairs(records or {}) do
    if rr.t == "TXT" and rr.s == request.value then return true end
  end
  return false
end

function Authority:_find(id)
  local all = self:_load()
  local request = type(id) == "string" and all[id]
  if not request then return nil, "not_found", "no request " .. tostring(id) end
  return request, all
end

--- Look for the TXT record; with it, the request waits for the operator.
function Authority:check(id)
  local request, code, message = self:_find(id)
  if not request then return nil, code, message end
  if request.state == "open" then
    if not proved(request) then return nil, "not_found", "the TXT record is not there yet" end
    local all
    request, all = self:_find(id)
    if not request then return nil, "not_found", "the request is gone" end
    request.state, request.expires = "proved", now() + 7 * DAY
    local ok
    ok, code, message = self:_save(all)
    if not ok then return nil, code, message end
  end
  return request.state
end

function Authority:status(id)
  local request, code, message = self:_find(id)
  if not request then return nil, code, message end
  return { state = request.state, token = request.state == "approved" and request.token or nil }
end

--- Every request, oldest first.
function Authority:list()
  local out = {}
  for _, request in pairs(self:_load()) do out[#out + 1] = request end
  table.sort(out, function(a, b) return a.created < b.created end)
  return out
end

--- The operator's yes: sign the endorsement. The proof is checked once more.
function Authority:approve(id)
  local request, code, message = self:_find(id)
  if not request then return nil, code, message end
  if request.state ~= "proved" then return nil, "invalid", "request " .. id .. " is " .. request.state end
  if not proved(request) then return nil, "denied", "the TXT record is gone" end
  local key, _, why = secure.ownerKey(request.domain, { fresh = true })
  if not key then return nil, "not_found", why end
  local cert
  cert, code, message = secure.loadCert(self.host)
  if not cert then return nil, code, message end
  local token
  token, code, message = secure.sign(cert, "endorse", {
    iss = self.host, id = id, domain = request.domain, name = request.name, note = request.note,
    pub = net.raw().crypto.toHex(key),
  }, authority.DAYS * 86400)
  if not token then return nil, code, message end
  local all
  request, all = self:_find(id)
  if not request then return nil, "not_found", "the request is gone" end
  request.state, request.token, request.expires = "approved", token, now() + authority.DAYS * DAY
  local ok
  ok, code, message = self:_save(all)
  if not ok then return nil, code, message end
  return request
end

local function close(self, id, from, to)
  local request, all, message = self:_find(id)
  if not request then return nil, all, message end
  if not from[request.state] then return nil, "invalid", "request " .. id .. " is " .. request.state end
  request.state = to
  return self:_save(all)
end

function Authority:refuse(id) return close(self, id, { open = true, proved = true }, "refused") end

--- Withdraw an endorsement. It stays listed until it would have run out.
function Authority:revoke(id) return close(self, id, { approved = true }, "revoked") end

function Authority:revoked()
  local out = {}
  for _, request in ipairs(self:list()) do
    if request.state == "revoked" then out[#out + 1] = request.id end
  end
  return out
end

--- The pages of the authority's web server: POST /request and GET /revoked.
function Authority:handlers()
  local function answer(response, status, value)
    response.status = status
    response:setHeader("Content-Type", "application/json")
    response:send(textutils.serialiseJSON(value, { unicode_strings = true }))
  end
  return {
    ["/request"] = function(request, response)
      local body = request.method == "POST" and request.secure and json.decode(request.body, 4096)
      if not body then return answer(response, 400, { error = "send a request with cert request" }) end
      local result, code, message
      if body.op == "start" then
        result, code, message = self:start(body.domain, body.name, body.note)
      elseif body.op == "check" then
        local state
        state, code, message = self:check(body.id)
        result = state and { state = state }
      elseif body.op == "status" then
        result, code, message = self:status(body.id)
      else
        code, message = "invalid", "unknown request"
      end
      if not result then return answer(response, 400, { code = code, error = message }) end
      answer(response, 200, result)
    end,
    ["/revoked"] = function(_, response)
      local list = self:revoked()
      response:setHeader("Content-Type", "application/json")
      response:send(#list == 0 and "[]" or textutils.serialiseJSON(list))
    end,
  }
end

return authority
