-- Trunkline: check an email address or phone number by sending it a short code (docs/LUA_API.md, "verify").
--
-- start() sends 6 digits by this computer's own mail account or phone number; check() says whether what was typed
-- back is that code. A right answer shows that the person could read messages to that address or number at that
-- moment, and nothing else. It never approves a payment: ask with trunkline.confirm for that.
--
-- Everything is kept in one small file, read and written afresh by every call, so it survives a restart and all
-- programs of this computer share the limits. Codes are stored only as salted hashes and are never logged.
-- Failures return nil, code, message.
local net = require("trunkline.net")
local mail = require("trunkline.mail")
local phone = require("trunkline.phone")
local store = require("trunkline.store")

local verify = {}

verify.DIR = "/.trunkline/verify"
verify.DIGITS = 6
verify.CODE_SECONDS = 600
verify.TRIES = 5            -- wrong answers for one code
verify.RESEND_SECONDS = 60  -- between two codes for one address or number
verify.PERIOD = 3600
verify.PER_TARGET = 5       -- codes for one address or number in a PERIOD
verify.TOTAL = 60           -- codes from this computer in a PERIOD
-- The three limits above are counted twice, apart: once for codes asked with options.signIn and once for the rest,
-- so that whoever uses up the codes of a public program leaves those of a sign-in alone.

local function crypto() return net.raw().crypto end
local function now() return os.epoch("utc") end
local function hex(bytes) return crypto().toHex(bytes) end

local function path() return fs.combine(verify.DIR, "state") end

-- The requests and the recent sends. What has run out is dropped here, so both stay small: nothing is ever more
-- than the sends of one PERIOD.
local function load()
  local state, code, message = store.readTable(path(), { v = 1, requests = {}, sent = {} })
  if not state then return nil, code, message end
  if state.v ~= 1 or type(state.requests) ~= "table" or type(state.sent) ~= "table" then
    return nil, "invalid", path() .. " is damaged or newer than this computer"
  end
  local time = now()
  local sent = {}
  for _, one in ipairs(state.sent) do
    if one.at + verify.PERIOD * 1000 > time then sent[#sent + 1] = one end
  end
  state.sent = sent
  for id, request in pairs(state.requests) do
    if request.at + verify.PERIOD * 1000 <= time then state.requests[id] = nil end
  end
  return state
end

local function save(state)
  return store.writeTable(path(), state)
end

-- 6 digits from the secure random source, each value as likely as any other.
local function newCode()
  local span = 10 ^ verify.DIGITS
  local bound = math.floor(2 ^ 32 / span) * span
  while true do
    local a, b, c, d = crypto().randomBytes(4):byte(1, 4)
    local n = a * 16777216 + b * 65536 + c * 256 + d
    if n < bound then return ("%0" .. verify.DIGITS .. "d"):format(n % span) end
  end
end

local function digest(salt, code)
  return crypto().hmacSha256(salt, code)
end

-- What submit refuses with only after it has found the recipient, and "no such user" itself: none is passed on, or
-- a sender over its limit would learn which addresses exist.
local UNTOLD_BY_MAIL = { not_found = true, limit = true, rate_limited = true }

local function sendMail(target, options, subject, body)
  local account = options.mail or mail.loadAccount()
  local secret = account and (account.login or options.password)
  if not secret then
    return nil, "not_found", "no mail account to send from: run 'mail login' here"
  end
  local session, code, message = mail.open(account.address, { server = account.server })
  if not session then return nil, code, message end
  local login
  login, code, message = session:login(secret)
  if not login then
    session:close()
    return nil, code, message
  end
  local reply
  reply, code, message = session:submit({ to = target, subject = subject, body = body })
  -- Not kept in the sent folder: the code has no business lying around.
  if reply and reply.uid then
    session:delete("sent", reply.uid)
    session:delete("trash", reply.uid)
  end
  session:close()
  if not reply and not UNTOLD_BY_MAIL[code] then return nil, code, message end
  return true
end

-- What an exchange says about the number written to, as against what is wrong with this computer. rate_limited is
-- among them: the exchange says it only of a number it knows.
local ABOUT_THE_NUMBER = { not_found = true, unavailable = true, full = true, unreachable = true,
  rate_limited = true }

local function sendText(settings, target, options, text)
  -- This computer's own exchange first, so that not finding it is told apart from not finding the number.
  local spec = settings.exchange or settings.domain
  if not spec then return nil, "not_found", "this computer's phone has no exchange" end
  local host = phone.exchangeHost(spec, 5)
  local address, code, message = net.resolve(host, { timeout = 5 })
  if not address then return nil, code, message end
  local state
  state, code, message = phone.sendText(settings, target, text, { password = options.password })
  if not state and not ABOUT_THE_NUMBER[code] then return nil, code, message end
  return true
end

-- "mail" or "phone" and the address or number in one spelling, so that the limits count it once.
local function destination(target, options)
  local bad = "an email address or a phone number"
  if type(target) ~= "string" or #target > 200 then return nil, "invalid", bad end
  target = target:match("^%s*(.-)%s*$")
  local by = options.by
  if by ~= nil and by ~= "mail" and by ~= "phone" then return nil, "invalid", "options.by: mail or phone" end
  if not by then
    local name = target:match("^([^@]*)@")
    if name then
      by = name:match("^[%d%*#%+]+$") and "phone" or "mail"
    elseif target:match("^[%d%*#%+]+$") then
      by = "phone"
    else
      return nil, "invalid", bad
    end
  end
  if by == "mail" then
    local address = mail.parseAddress(target)
    if not address then return nil, "invalid", bad end
    return by, address
  end
  local parsed = phone.parseTarget(target)
  if not parsed or parsed.ip then return nil, "invalid", bad end
  local settings = options.phone
  if not settings then
    local data, code, message = phone.load()
    if not data then return nil, code, message end
    settings = data.settings
  end
  if not settings or not settings.number then
    return nil, "not_found", "no phone number to send from: set one up with 'phone' here"
  end
  local domain = parsed.domain or settings.domain
  return by, domain and (parsed.number .. "@" .. domain) or parsed.number, settings
end

local function validName(name)
  if type(name) ~= "string" or name:find("%c") or name:find("\194\167", 1, true) then return false end
  local length = utf8.len(name)
  return length ~= nil and length <= 40 and name:match("%S") ~= nil
end

--- Send a new code to target, an email address or a phone number (number or number@domain). options: name (what
-- the code is for, at most 40 characters; shown in the message), by ("mail" or "phone", when the target alone does
-- not say), mail (an account as mail.loadAccount() gives), phone (settings as phone.load().settings), password
-- (of that account or number, when it is not saved), signIn (true for a code asked after a right password: it has
-- limits of its own).
-- Returns the request id, whether or not anybody has that address or number.
function verify.start(target, options)
  options = options or {}
  local name = options.name or "this service"
  if not validName(name) then return nil, "invalid", "options.name: 1 to 40 characters on one line" end
  local by, to, settings = destination(target, options)
  if not by then return nil, to, settings end
  local state, code, message = load()
  if not state then return nil, code, message end

  local time, mine, all, last = now(), 0, 0, nil
  local signIn = options.signIn == true
  for _, one in ipairs(state.sent) do
    if (one.signIn == true) == signIn then
      all = all + 1
      if one.to == to then
        mine = mine + 1
        last = math.max(last or one.at, one.at)
      end
    end
  end
  if last and time < last + verify.RESEND_SECONDS * 1000 then
    local wait = math.ceil((last + verify.RESEND_SECONDS * 1000 - time) / 1000)
    return nil, "rate_limited", "try again in " .. wait .. " seconds"
  end
  if mine >= verify.PER_TARGET then return nil, "rate_limited", "too many codes for this one; try again later" end
  if all >= verify.TOTAL then return nil, "rate_limited", "too many codes sent; try again later" end

  local digits, id, salt = newCode(), hex(crypto().randomBytes(16)), crypto().randomBytes(16)
  state.sent[#state.sent + 1] = { to = to, at = time, signIn = signIn }
  state.requests[id] = { to = to, by = by, name = name, signIn = signIn, salt = hex(salt), hash = hex(digest(salt, digits)), at = time,
    expires = time + verify.CODE_SECONDS * 1000, tries = 0 }
  local ok
  ok, code, message = save(state)
  if not ok then return nil, code, message end

  -- The code comes first, so that the notice shows it.
  local first = digits .. " is your code for " .. name
  local rest = "It works once, for 10 minutes. Tell nobody."
  local ran, sent, why, problem
  if by == "mail" then
    ran, sent, why, problem = pcall(sendMail, to, options, first,
      first .. ".\n" .. rest .. "\nIf you did not ask for it, you can ignore this.")
  else
    ran, sent, why, problem = pcall(sendText, settings, to, options, first .. ". " .. rest)
  end
  -- Ctrl+T while waiting for the server stops the program, as it would anywhere else.
  if not ran and sent == "Terminated" then error(sent, 0) end
  -- Sending takes a while, and other programs may have written meanwhile: read again.
  state, code, message = load()
  if not state then return nil, code, message end
  if not ran or not sent then
    state.requests[id] = nil
    save(state) -- it still counts against the limits: it may have arrived
    if not ran then return nil, "unreachable", "the code could not be sent" end
    return nil, why, problem
  end
  -- A new code ends the earlier ones for the same thing; another program's codes stay good.
  for other, request in pairs(state.requests) do
    if other ~= id and request.to == to and request.name == name and request.signIn == signIn
        and request.at <= time then
      request.expires = math.min(request.expires, time)
    end
  end
  save(state)
  return id
end

--- Was code, as typed, the one sent for this request? Returns true, the address or number, and "mail" or "phone".
-- Else nil, code, message: invalid (not 6 digits, not counted), denied (wrong), expired, used_up (used already, or
-- too many wrong tries), not_found.
function verify.check(id, typed)
  local digits = type(typed) == "string" and #typed <= 32 and typed:gsub("[%s%-]", "")
  if not digits or #digits ~= verify.DIGITS or not digits:match("^%d+$") then
    return nil, "invalid", "a code is " .. verify.DIGITS .. " digits"
  end
  local state, code, message = load()
  if not state then return nil, code, message end
  local request = type(id) == "string" and state.requests[id]
  if not request then return nil, "not_found", "no code is waiting" end
  if request.used then return nil, "used_up", "that code has been used" end
  if request.tries >= verify.TRIES then return nil, "used_up", "too many wrong tries" end
  if request.expires <= now() then return nil, "expired", "that code has run out" end
  local salt = crypto().fromHex(request.salt)
  local right = crypto().equals(digest(salt, digits), crypto().fromHex(request.hash))
  if right then request.used = true else request.tries = request.tries + 1 end
  -- Written before anything is said: a full disk must not give free tries.
  local ok
  ok, code, message = save(state)
  if not ok then return nil, code, message end
  if right then return true, request.to, request.by end
  if request.tries >= verify.TRIES then return nil, "used_up", "too many wrong tries" end
  return nil, "denied", "wrong code"
end

return verify
