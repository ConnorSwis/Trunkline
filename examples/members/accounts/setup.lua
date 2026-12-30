-- Trunkline: "Set up this phone" (docs/MEMBERS.md, platform contract section 6).
--
-- A signed-in member asks for a code; the phone exchanges it, once, over https for a password of its own for the
-- phone exchange. The member's own password never leaves membersd. Such a password works only for the exchange,
-- ends with a suspension and can be taken back on the account page.
local net = require("trunkline.net")
local auth = require("trunkline.auth")
local limit = require("trunkline.limit")

local setup = {}

setup.SECONDS = 600
setup.MAX_DEVICES = 5
setup.MAX_CODES = 100
setup.LENGTH = 12

-- No 0, O, 1 or I: they are read wrongly.
local LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

local function crypto() return net.raw().crypto end
local function seconds() return math.floor(os.epoch("utc") / 1000) end
local function hex(bytes) return crypto().toHex(bytes) end
local function digest(text) return hex(crypto().sha256(text)) end

-- Wrong codes only. Kept here, not in the Db, which a web page makes anew for each visit.
local guesses = limit.new(5, setup.SECONDS)
local allGuesses = limit.new(60, setup.SECONDS)

local function live(list)
  local time = seconds()
  for key, entry in pairs(list) do
    if entry.expires <= time then list[key] = nil end
  end
  return list
end

local function active(db, name)
  local person = db:get(name)
  if person and person.state == "active" and person.verifier then return person end
  return nil, "denied", "This account may not sign in."
end

--- A single-use code for this member, good for 10 minutes. It replaces the one before.
function setup.code(db, name)
  local person, why, message = active(db, name)
  if not person then return nil, why, message end
  local codes, count = live(db.data:load("setup") or {}), 0
  for key, entry in pairs(codes) do
    if entry.name == name then codes[key] = nil else count = count + 1 end
  end
  if count >= setup.MAX_CODES then return nil, "limit", "Too many codes are waiting. Try again later." end
  local bytes, out = crypto().randomBytes(setup.LENGTH), {}
  for i = 1, setup.LENGTH do
    local at = bytes:byte(i) % #LETTERS + 1
    out[i] = LETTERS:sub(at, at)
  end
  local text = table.concat(out)
  codes[digest(text)] = { name = name, expires = seconds() + setup.SECONDS }
  local ok
  ok, why, message = db.data:save("setup", codes)
  if not ok then return nil, why, message end
  return text
end

local function find(db, text, address)
  if type(text) ~= "string" or #text > 32 then return nil, "code", "That code is not valid." end
  local codes = live(db.data:load("setup") or {})
  local key = digest(text:upper())
  local entry = codes[key]
  if not entry then
    if not guesses:take(tostring(address)) or not allGuesses:take("all") then
      return nil, "rate_limited", "Too many tries. Wait a few minutes."
    end
    return nil, "code", "That code is not valid (any more)."
  end
  local person, why, message = active(db, entry.name)
  if not person then return nil, why, message end
  return person, codes, key
end

-- What there is to add: only what a service which has joined can give.
local function offer(db, person)
  local joined = {}
  for _, each in pairs(db:keys()) do joined[each.service] = true end
  local domain = db.config.domain
  return {
    ok = true, domain = domain, name = person.name,
    number = person.services.phone and joined.phone and person.number or nil,
    full = #(person.devices or {}) >= setup.MAX_DEVICES,
  }
end

--- What the code would set up. The code stays.
function setup.look(db, text, address)
  local person, why, message = find(db, text, address)
  if not person then return nil, why, message end
  return offer(db, person)
end

--- Use the code. want = {number?}. Returns
-- {domain, name, number? = {number, account, password}}.
function setup.take(db, text, want, address)
  local person, codes, key = find(db, text, address)
  if not person then return nil, codes, key end
  local there = offer(db, person)
  local number = want.number and there.number
  -- Checked before the code is spent, so that the person can free a place and try again.
  if number and there.full then
    return nil, "limit", "You have 5 phones already. Remove one on your account page."
  end
  codes[key] = nil
  local ok, why, message = db.data:save("setup", codes)
  if not ok then return nil, why, message end
  local out = { ok = true, domain = there.domain, name = person.name }
  if number then
    local device = { id = hex(crypto().randomBytes(8)), created = seconds() }
    local password = hex(crypto().randomBytes(16))
    local verifier = auth.verifier(password, crypto().fromHex(person.salt), person.iterations)
    if verifier then
      device.phone = hex(verifier)
      out.number = { number = number, account = person.name, password = password }
    end
    person.devices = person.devices or {}
    person.devices[#person.devices + 1] = device
    ok, why, message = db:_save(person, person.name, "set up a phone for " .. person.name)
    if not ok then return nil, why, message end
  end
  return out
end

--- The phones set up for a member: {id, created}.
function setup.devices(db, name)
  local person = db:get(name)
  local out = {}
  for _, device in ipairs(person and person.devices or {}) do
    out[#out + 1] = { id = device.id, created = device.created }
  end
  return out
end

--- Take back one phone's passwords, or all of them when id is nil. Services sign the member out within a minute.
function setup.revoke(db, name, id)
  local person, why, message = db:get(name)
  if not person then return nil, why, message end
  local kept = {}
  for _, device in ipairs(person.devices or {}) do
    if id and device.id ~= id then kept[#kept + 1] = device end
  end
  if #kept == #(person.devices or {}) then return true end
  person.devices = #kept > 0 and kept or nil
  person.tag = hex(crypto().randomBytes(8))
  return db:_save(person, name, "removed a phone of " .. name)
end

return setup
