-- trunkline.id: identifiers of accounts, members and operations (internet contract section 2).
-- A uid is "a" and 16 hex digits. It is given out once and never again, so that what was stored for one holder
-- of a name never passes to the next. Outside its own server a uid is written uid@issuer.
-- Failures return nil, code, message.
local id = {}

-- The longest an operation id which expires may live.
id.MAX_OP_SECONDS = 30 * 86400

local UID = "^a" .. ("[0-9a-f]"):rep(16) .. "$"

local function crypto()
  local api = _G.trunkline
  if not api then error("Trunkline is not available on this computer", 3) end
  return api.crypto
end

local function random(bytes)
  local c = crypto()
  return c.toHex(c.randomBytes(bytes))
end

--- A new uid: "a" and 16 hex digits.
function id.new()
  return "a" .. random(8)
end

--- True for a uid.
function id.isUid(text)
  return type(text) == "string" and text:match(UID) ~= nil
end

local function isIssuer(text)
  return type(text) == "string" and #text >= 1 and #text <= 253 and text:match("^[a-z0-9%-%.]+$") ~= nil
end

--- uid@issuer.
function id.global(uid, issuer)
  if not id.isUid(uid) or not isIssuer(issuer) then return nil, "invalid", "a uid and a host name" end
  return uid .. "@" .. issuer
end

--- uid, issuer from a global id (issuer nil for a local one).
function id.parse(text)
  if id.isUid(text) then return text end
  if type(text) == "string" then
    local uid, issuer = text:match("^([^@]+)@([^@]+)$")
    if uid and id.isUid(uid) and isIssuer(issuer) then return uid, issuer end
  end
  return nil, "invalid", "not a uid"
end

--- A new operation id of 32 hex digits. With expSeconds (1 to 30 days) it is one which expires: the first 8
-- digits are the time it lapses, in seconds, and that time is the second result.
function id.op(expSeconds)
  if expSeconds == nil then return random(16) end
  if type(expSeconds) ~= "number" or expSeconds % 1 ~= 0 or expSeconds < 1 or expSeconds > id.MAX_OP_SECONDS then
    return nil, "invalid", "1 to " .. id.MAX_OP_SECONDS .. " seconds"
  end
  local at = math.floor(os.epoch("utc") / 1000) + expSeconds
  return ("%08x"):format(at) .. random(12), at
end

return id
