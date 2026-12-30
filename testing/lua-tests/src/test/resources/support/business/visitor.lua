-- A visitor's browser and phone, for the business world. on() and addresses come from the test which uses this.
local net = require("trunkline.net")
local dns = require("trunkline.dns")
local json = require("trunkline.json")
local http = require("trunkline.http")

local world = {}
local function connect(addresses) world = addresses end

--- Run code on another computer and give back what it returns.
local function on(name, code, ...)
  local conn = assert(net.connect(world[name], 9000, 5))
  conn:send(json.encode({ code = code:format(...) }) .. "\n")
  local line = conn:readLine(60, 65536)
  conn:close()
  local reply = assert(json.decode(line or "", 65536), "no answer from " .. name)
  assert(reply.ok, name .. ": " .. tostring(reply.problem))
  return reply.value, reply.more
end
---------------------------------------------------------------------------- the browser
local function visit(url, jar, fields)
  sleep(0.25) -- servers count requests
  local response, code, message = http.request({ url = url, jar = jar, timeout = 30,
    method = fields and "POST" or "GET", body = fields and http.buildQuery(fields) or nil,
    headers = fields and { ["Content-Type"] = "application/x-www-form-urlencoded" } or nil })
  assert(response, url .. ": " .. tostring(code) .. " " .. tostring(message))
  return response.body, response
end

local function token(body)
  return truthy(body:match('name="_token" value="(%x+)"'), "a form token in " .. body)
end

local function has(text, part)
  if not text:find(part, 1, true) then error("no '" .. part .. "' in: " .. text, 2) end
end

local function hasNot(text, part)
  if text:find(part, 1, true) then error("found '" .. part .. "' in: " .. text, 2) end
end

-- A person at one site: {get(path), post(path, fields)}. post takes its token from the last page seen.
local function person(site)
  local self = { jar = http.cookieJar(), site = "https://" .. site }
  local function keep(body, response)
    self.body, self.response = body, response
    self.token = body:match('name="_token" value="(%x+)"') or self.token
    return body
  end
  function self.get(path) return keep(visit(path:find("^https://") and path or self.site .. path, self.jar)) end
  function self.post(path, fields)
    fields._token = self.token
    return keep(visit(self.site .. path, self.jar, fields))
  end
  function self.signIn(name, password)
    self.get("/")
    return self.post("/", { name = name, password = password })
  end
  return self
end

---------------------------------------------------------------------------- the phone
-- What a phone does with a confirm link: fetch the text, sign it with its key for this site, post the answer.
-- What waits is listed on the page /approvals of the person's own session.
local crypto = trunkline.crypto
local function phone(someone, host)
  local seed, public = crypto.ed25519KeyPair()
  local key = crypto.toHex(public)
  local self = {}
  function self.confirm(id, word)
    local url = "https://" .. host .. "/.trunkline/confirm/" .. id
    sleep(0.25)
    local asked = json.decode(assert(http.request({ url = url, timeout = 20 })).body, 65536)
    assert(asked.ok, "nothing to confirm: " .. tostring(asked.code))
    local answer = word or "yes"
    local signed = table.concat({ "trunkline-confirm-v1", host, id, answer, ("%.0f"):format(asked.expires),
      asked.text }, "\n")
    sleep(0.25)
    local reply = json.decode(assert(http.request({ url = url, method = "POST", timeout = 20,
      body = json.encode({ v = 1, id = id, answer = answer, key = key,
        sig = crypto.toHex(crypto.ed25519Sign(seed, signed)) }) })).body, 65536)
    assert(reply.ok, "answer refused: " .. tostring(reply.code))
    sleep(1)
    return asked
  end
  -- The second value says whether the bank still holds this phone's key.
  function self.waiting()
    local known = on("bank", [[for _, one in pairs(require('trunkline.store').readTable('/srv/bank/phones/accounts').keys) do
      if one.key == '%s' then return true end end return false]], key)
    return {}, { code = not known and "unknown_link" or nil }
  end
  function self.answer(word)
    local body = visit("https://" .. host .. "/approvals", someone.jar)
    local id = truthy(body:match("trunkline:confirm%?id=(%x+)"), "nothing to approve: " .. body)
    return self.confirm(id, word)
  end
  return self
end

local function linkPhone(someone, host)
  local id = truthy(someone.get("/link"):match("trunkline:confirm%?id=(%x+)"), "a link to confirm")
  local made = phone(someone, host)
  made.confirm(id)
  return made
end

local function counter(bank)
  return on(bank, "return (require('trunkline.store').read('/srv/bank/counter'))")
end

local function traced()
  local plain = test
  test = function(name, body)
    plain(name, function()
      local ok, problem = xpcall(body, debug.traceback)
      if not ok then error(tostring(problem), 0) end
    end)
  end
end
traced()
