-- Trunkline: telephone client helpers. The call itself is run by the mod; Lua can set the phone up,
-- dial, mute and hang up. It cannot answer a call or open a microphone: only a person can, through
-- the prompt in the game. Text messages and signing up for a number are done here, over datagrams to
-- the exchange.
local store = require("trunkline.store")

local phone = {}

phone.SETTINGS = "/.trunkline/phone.cfg"
phone.MAX_CONTACTS = 100
phone.MAX_HISTORY = 50
phone.MAX_TEXTS = 100
phone.MAX_TEXT_BYTES = 500

local function raw()
  local api = _G.trunkline
  if not api then error("Trunkline networking is not available on this computer", 3) end
  return api
end

---------------------------------------------------------------------------- names
function phone.isNumber(text)
  return type(text) == "string" and #text >= 1 and #text <= 32 and text:match("^[%w%*#%+%._%-]+$") ~= nil
end

function phone.isDomain(text)
  if type(text) ~= "string" or #text < 1 or #text > 253 or not text:match("^[a-z0-9%.%-]+$") then return false end
  if text:match("^[0-9%.]+$") or text:sub(1, 1) == "." or text:sub(-1) == "." or text:find("..", 1, true) then
    return false
  end
  return true
end

--- "number", "number@domain" or "ip:a.b.c.d[:port]" split into its parts, or nil.
function phone.parseTarget(text)
  if type(text) ~= "string" or #text > 128 then return nil end
  local rest = text:match("^ip:(.*)$")
  if rest then
    local address, port = rest:match("^([%d%.]+):(%d+)$")
    address = address or rest
    local a, b, c, d = address:match("^(%d%d?%d?)%.(%d%d?%d?)%.(%d%d?%d?)%.(%d%d?%d?)$")
    if not a or tonumber(a) > 255 or tonumber(b) > 255 or tonumber(c) > 255 or tonumber(d) > 255 then
      return nil
    end
    if port and (tonumber(port) < 1 or tonumber(port) > 65535) then return nil end
    return { ip = address, port = tonumber(port) }
  end
  local number, domain = text:match("^([^@]*)@(.*)$")
  if not number then number = text end
  if not phone.isNumber(number) then return nil end
  if domain then
    domain = domain:lower()
    if not phone.isDomain(domain) then return nil end
  end
  return { number = number, domain = domain }
end

---------------------------------------------------------------------------- saved data
--- {settings?, contacts = {{name, target}}, history = {entry}, texts = {text}}
function phone.load(path)
  local data, code, message = store.readTable(path or phone.SETTINGS, {})
  if not data then return nil, code, message end
  data.contacts = data.contacts or {}
  data.history = data.history or {}
  data.texts = data.texts or {}
  return data
end

function phone.save(data, path)
  return store.writeTable(path or phone.SETTINGS, data)
end

function phone.findContact(data, name)
  local wanted = tostring(name):lower()
  for index, contact in ipairs(data.contacts) do
    if contact.name:lower() == wanted then return contact, index end
  end
  return nil
end

function phone.addContact(data, name, target)
  if type(name) ~= "string" or #name < 1 or #name > 24 or name:find("[^\32-\126]") then
    return nil, "invalid", "a name is 1..24 plain characters"
  end
  if not phone.parseTarget(target) then
    return nil, "invalid", "a number, number@domain or ip:10.0.1.7"
  end
  local contact = phone.findContact(data, name)
  if contact then
    contact.target = target
    return contact
  end
  if #data.contacts >= phone.MAX_CONTACTS then return nil, "limit", "the contact list is full" end
  contact = { name = name, target = target }
  data.contacts[#data.contacts + 1] = contact
  table.sort(data.contacts, function(a, b) return a.name:lower() < b.name:lower() end)
  return contact
end

function phone.removeContact(data, name)
  local _, index = phone.findContact(data, name)
  if not index then return nil, "not_found", "no contact of that name" end
  table.remove(data.contacts, index)
  return true
end

--- The contact name of a caller or callee, else the identity itself. A caller only claims its identity.
function phone.nameFor(data, peer)
  if not peer then return "unknown" end
  local domain = data.settings and data.settings.domain
  for _, contact in ipairs(data.contacts) do
    if contact.target == peer or (domain and contact.target .. "@" .. domain == peer) then
      return contact.name .. " (" .. peer .. ")"
    end
  end
  return peer
end

--- Who is at the other end, as far as it is proved (commerce.md 7). Who we rang or wrote to is what we
-- asked for; a caller or sender is marked as verified, or shown as only a claim, never by a contact's name.
function phone.callerText(data, peer, direction, verified)
  if direction ~= "in" then return phone.nameFor(data, peer) end
  local name = phone.nameFor(data, peer)
  if verified then return "[verified] " .. name end
  if name ~= peer then return "Unverified: claims to be " .. (peer or "unknown") end
  return name .. " (Unverified)"
end

---------------------------------------------------------------------------- wording
local reasons = {
  busy = "the number is busy",
  declined = "the call was declined",
  cancelled = "the call was cancelled",
  hangup = "hung up",
  missed = "not answered",
  no_answer = "no answer",
  timeout = "no reply (is it on and reachable?)",
  peer_lost = "the other phone lost the call",
  loop = "call forwarding goes in a circle",
  too_many_redirects = "forwarded too many times",
  not_found = "no such number",
  unavailable = "nobody is registered there",
  unreachable = "the name server cannot be reached",
  no_route = "no route to that address",
  no_address = "no network address",
  link_down = "the network link is down",
  host_down = "the other computer is off",
  rate_limited = "too many attempts; wait a minute",
  denied = "refused: check number and password",
  invalid = "the exchange sent something unusable",
  closed = "this exchange does not give out numbers",
  full = "there is no room left",
  exists = "that account is taken",
  too_large = "the message is too long",
  time_limit = "the time for this call is used up",
  timeout_exchange = "the exchange did not answer",
  expired = "login took too long; retrying",
}

function phone.reasonText(code)
  return reasons[code] or tostring(code or "ended")
end

local voiceText = {
  no_voice_mod = "No voice mod on this server: calls are silent.",
  disconnected = "Voice chat is not connected: you will hear nothing.",
}

--- The lines to show for a phoneState() result.
function phone.describe(status, data)
  local lines = {}
  local function add(text) lines[#lines + 1] = text end
  local who = phone.callerText(data, status.peer, status.direction, status.verified)
  local state = status.state
  if state == "ringing_in" then
    add("INCOMING CALL")
    add("From " .. who)
    if status.peerAddress then add("Address " .. status.peerAddress) end
    add("To answer, confirm the prompt in the game. This program cannot answer.")
    add("X declines.")
  elseif state == "dialing" or state == "ringing_out" then
    add((state == "dialing" and "Calling " or "Ringing ") .. who)
    if status.awaitingConsent then
      add("Your mic stays closed until you confirm the prompt in the game.")
    end
    add("X cancels.")
  elseif state == "active" then
    add("In call with " .. who)
    if status.awaitingConsent then
      add("Mic CLOSED. Confirm the prompt in the game to talk.")
    elseif status.muted then
      add("Muted. M to unmute.")
    else
      add("Mic open. M mutes.")
    end
    add("X hangs up.")
  elseif state == "busy" then
    add("Busy: " .. who)
  elseif state == "ended" then
    add("Call ended: " .. phone.reasonText(status.reason))
  else
    add("Ready.")
  end
  if state ~= "idle" and voiceText[status.voice] then add(voiceText[status.voice]) end
  return lines
end

--- One line about registration.
function phone.registrationText(status, settings)
  if not settings then return "Not set up. Press S." end
  if not settings.domain and not settings.exchange then return "No exchange: dial ip:address" end
  if status.registered then return "Registered" end
  if status.state == "idle" and status.reason then
    return "Not registered: " .. phone.reasonText(status.reason)
  end
  return "Registering..."
end

---------------------------------------------------------------------------- history
local Tracker = {}
Tracker.__index = Tracker

--- Builds call history from successive phoneState() results, so a lost event loses nothing important.
function phone.tracker(history)
  return setmetatable({ history = history }, Tracker)
end

local function finish(entry, now, reason)
  entry.open = nil
  if entry.answered then
    entry.duration = math.max(0, math.floor(now - entry.answered))
    entry.outcome = "answered"
  elseif entry.direction == "in" then
    entry.outcome = reason == "declined" and "declined" or "missed"
  else
    entry.outcome = reason or "ended"
  end
end

--- True when the history changed.
function Tracker:update(status, now)
  local history, changed = self.history, false
  local newest = history[1]
  if newest and newest.open and newest.call ~= status.call then
    finish(newest, now, nil)
    changed = true
  end
  if not status.call then return changed end
  if not newest or newest.call ~= status.call then
    newest = { call = status.call, time = now, direction = status.direction, peer = status.peer, open = true,
      verified = status.verified or nil }
    table.insert(history, 1, newest)
    while #history > phone.MAX_HISTORY do table.remove(history) end
    changed = true
  end
  if not newest.open then return changed end
  if status.state == "active" and not newest.answered then
    newest.answered = now
    changed = true
  elseif status.state == "ended" or status.state == "busy" then
    finish(newest, now, status.reason)
    changed = true
  end
  return changed
end

function phone.historyLine(entry, data)
  local arrow = entry.direction == "in" and "<" or ">"
  local result
  if entry.open then
    result = "in progress"
  elseif entry.outcome == "answered" then
    result = ("%d:%02d"):format(math.floor((entry.duration or 0) / 60), (entry.duration or 0) % 60)
  else
    result = entry.outcome == "missed" and "missed" or phone.reasonText(entry.outcome)
  end
  return arrow .. " " .. phone.callerText(data, entry.peer, entry.direction, entry.verified), result
end

---------------------------------------------------------------------------- the phone itself
function phone.state()
  return raw().phoneState()
end

--- settings: {number, domain?, exchange?, account?, password?}
function phone.configure(settings)
  if not settings then return raw().phoneConfigure(nil) end
  return raw().phoneConfigure({
    number = settings.number, domain = settings.domain, exchange = settings.exchange,
    account = settings.account, password = settings.password,
  })
end

function phone.dial(target)
  if not phone.parseTarget(target) then return nil, "invalid", "dial number, number@domain or ip:10.0.1.7" end
  return raw().phoneDial(target)
end

--- Every connection: {call, state, peer, verified, held, heldByPeer, waiting, conference}.
function phone.calls() return raw().phoneCalls() end
--- Only the person holding the phone can resume a held call.
function phone.hold(call) return raw().phoneHold(call) end
--- The call in front, or the one with the given id.
function phone.hangup(call)
  if call then return raw().phoneHangup(call) end
  return raw().phoneHangup()
end
function phone.mute(muted) return raw().phoneMute(muted) end

--- Where an exchange is: spec is address[:port] or a domain (SRV _phone._datagram, else its A record).
-- Returns the host (an address or a name) and port.
function phone.exchangeHost(spec, timeout)
  local net = require("trunkline.net")
  local host, port = spec:match("^([^:]+):(%d+)$")
  host, port = host or spec, tonumber(port)
  if not port and not net.isAddress(host) then
    local records = require("trunkline.dns").srv("_phone._datagram", host, { timeout = timeout or 5 })
    if records and records[1] then host, port = records[1].d, records[1].port end
  end
  return host, port or 5060
end

--- The listed numbers of the phone's exchange: {{number, name, group}}.
function phone.directory(settings, timeout)
  local spec = settings and (settings.exchange or settings.domain)
  if not spec then return nil, "not_found", "no exchange is set up" end
  local net = require("trunkline.net")
  local json = require("trunkline.json")
  local host, port = phone.exchangeHost(spec, timeout)
  local conn, code, message = net.connect(host, port, timeout or 5)
  if not conn then return nil, code, message end
  local ok
  ok, code, message = conn:send('{"op":"directory"}\n', timeout or 5)
  local line
  if ok then line, code, message = conn:readLine(timeout or 5, 65536) end
  conn:close()
  if not line then return nil, code, message end
  local reply = json.decode(line, 65536)
  if not reply or reply.ok ~= true or type(reply.entries) ~= "table" then
    return nil, "invalid", "unexpected directory reply"
  end
  local out = {}
  for _, entry in ipairs(reply.entries) do
    if type(entry) == "table" and phone.isNumber(entry.number) and type(entry.name) == "string" then
      out[#out + 1] = { number = entry.number, name = entry.name:sub(1, 32), group = entry.group == true }
    end
  end
  return out
end

---------------------------------------------------------------------------- talking to the exchange
--- A random id, as used for calls and messages.
function phone.newId()
  local crypto = raw().crypto
  local hex = crypto.toHex(crypto.randomBytes(16))
  return ("%s-%s-%s-%s-%s"):format(hex:sub(1, 8), hex:sub(9, 12), hex:sub(13, 16), hex:sub(17, 20), hex:sub(21))
end

-- The exchange's address and port as a datagram socket needs them.
local function exchangeAddress(spec)
  if not spec then return nil, "not_found", "no exchange is set up" end
  local host, port = phone.exchangeHost(spec, 5)
  local address, code, message = require("trunkline.net").resolve(host, { timeout = 5 })
  if not address then return nil, code, message end
  return address, port
end

local function exchangeOf(settings)
  return settings and (settings.exchange or settings.domain)
end

-- Send one request until it is answered, as signalling requests are (500 ms doubling to 4 s, 16 s in
-- all). Only the exchange's own answer to this very request counts; everything else goes to other().
local function request(socket, address, port, message, timeout, other)
  local json = require("trunkline.json")
  local text = json.encode(message)
  local deadline, wait = os.clock() + (timeout or 16), 0.5
  while os.clock() < deadline do
    local ok, code, problem = socket:send(address, port, text)
    if not ok then return nil, code, problem end
    local resend = math.min(os.clock() + wait, deadline)
    wait = math.min(wait * 2, 4)
    while os.clock() < resend do
      local from, fromPort, data = socket:receive(resend - os.clock())
      if not from then
        if fromPort ~= "timeout" then return nil, fromPort, data end
        break
      end
      local reply = json.decode(data, 8192)
      if reply and from == address and fromPort == port then
        local mine = reply.call == message.call and reply.seq == message.seq
        if mine and (reply.m == "OK" or reply.m == "CHALLENGE") then return reply end
        if mine and reply.m == "ERROR" then
          return nil, tostring(reply.code), type(reply.message) == "string" and reply.message:sub(1, 80)
            or phone.reasonText(reply.code)
        end
        if other then other(reply) end
      end
    end
  end
  return nil, "timeout", phone.reasonText("timeout_exchange")
end

--- Get a number from an exchange which allows it. spec is its domain or address; options: name, account,
-- timeout. The password is made here and never typed. Returns settings for phone.configure, or nil, code,
-- message.
function phone.signup(spec, options)
  options = options or {}
  local address, port, problem = exchangeAddress(spec)
  if not address then return nil, port, problem end
  local net = require("trunkline.net")
  local crypto = raw().crypto
  local password = crypto.toHex(crypto.randomBytes(16))
  local record, code, message = require("trunkline.auth").register(password)
  if not record then return nil, code, message end
  local socket
  socket, code, message = net.udp()
  if not socket then return nil, code, message end
  local reply
  reply, code, message = request(socket, address, port, { v = 1, m = "SIGNUP", call = phone.newId(), seq = 1,
    account = options.account, salt = record.salt, iterations = record.iterations,
    verifier = record.verifier, name = options.name }, options.timeout)
  socket:close()
  if not reply then return nil, code, message end
  if not phone.isNumber(reply.number) or not phone.isNumber(reply.account) then
    return nil, "invalid", phone.reasonText("invalid")
  end
  local domain = type(reply.domain) == "string" and phone.isDomain(reply.domain) and reply.domain or nil
  return { number = reply.number, domain = domain, account = reply.account ~= reply.number and reply.account or nil,
    exchange = spec ~= domain and spec or nil, password = password }
end

-- Challenge login on this socket, for messages only: the exchange never rings this registration. was is the
-- address this socket last registered from, if the computer has moved to another network since.
local function register(socket, address, port, settings, password, other, was)
  local auth = require("trunkline.auth")
  local identity = settings.number .. (settings.domain and ("@" .. settings.domain) or "")
  local first = { v = 1, m = "REGISTER", call = phone.newId(), seq = 1, from = identity,
    to = settings.domain or "", account = settings.account or settings.number, use = "messages", was = was }
  local reply, code, message = request(socket, address, port, first, 8, other)
  if not reply then return nil, code, message end
  if reply.m == "CHALLENGE" then
    if type(reply.iterations) ~= "number" or reply.iterations > 50000 then
      return nil, "invalid", phone.reasonText("invalid")
    end
    local proof
    proof, code, message = auth.respond(password or "", tostring(reply.salt), reply.iterations, "phone",
      tostring(reply.server), first.account, tostring(reply.nonce))
    if not proof then return nil, code, message end
    local second = {}
    for key, value in pairs(first) do second[key] = value end
    second.seq, second.nonce, second.proof = 2, reply.nonce, proof
    reply, code, message = request(socket, address, port, second, 8, other)
    if not reply then return nil, code, message end
  end
  return tonumber(reply.expires) or 120
end

---------------------------------------------------------------------------- text messages
function phone.findText(data, id, peer)
  for index, text in ipairs(data.texts) do
    if text.id == id and text.peer == peer then return text, index end
  end
  return nil
end

--- Keep a message, newest first. entry: {id, peer, text, time, direction = "in"|"out", state?, unread?,
-- verified?}.
function phone.addText(data, entry)
  if phone.findText(data, entry.id, entry.peer) then return false end
  table.insert(data.texts, 1, entry)
  while #data.texts > phone.MAX_TEXTS do table.remove(data.texts) end
  return true
end

function phone.removeText(data, index)
  if not data.texts[index] then return nil, "not_found", "no such message" end
  table.remove(data.texts, index)
  return true
end

function phone.unread(data)
  local count = 0
  for _, text in ipairs(data.texts) do
    if text.unread then count = count + 1 end
  end
  return count
end

--- One line about a message: who and the start of it, and its state.
function phone.textLine(entry, data)
  local who = phone.callerText(data, entry.peer, entry.direction, entry.verified)
  if entry.direction == "in" then return (entry.unread and "* " or "< ") .. who .. ": " .. entry.text, "received" end
  return "> " .. who .. ": " .. entry.text, entry.state or "failed"
end

--- CraftOS reads a JSON surrogate pair (how it writes emoji) as two separate characters. Join them again.
function phone.joinSurrogates(text)
  return (text:gsub("\237([\160-\175])([\128-\191])\237([\176-\191])([\128-\191])", function(a, b, c, d)
    local high = (a:byte() - 0xA0) * 64 + b:byte() - 0x80
    local low = (c:byte() - 0xB0) * 64 + d:byte() - 0x80
    return utf8.char(0x10000 + high * 0x400 + low)
  end))
end

--- A message from the exchange's datagram, or nil.
local function incoming(message)
  if message.m ~= "MESSAGE" or message.v ~= 1 then return nil end
  local id, from, text = message.id, message.from, message.text
  if type(text) == "string" then text = phone.joinSurrogates(text) end
  if type(id) ~= "string" or #id < 8 or #id > 36 or not id:match("^[0-9a-f%-]+$") or not phone.parseTarget(from)
      or type(text) ~= "string" or #text < 1 or #text > phone.MAX_TEXT_BYTES then
    return nil
  end
  local sent = type(message.sentAt) == "number" and message.sentAt or os.epoch("utc")
  -- What the sender's exchange signed, checked before the message is shown.
  return { id = id, peer = from, text = text, time = math.floor(sent / 1000), direction = "in", unread = true }
end

-- True when the exchange of the sender's domain signed exactly this message, for this phone. Looks the
-- domain's key up in the registry (at most 2 s); any doubt means false.
local function proved(settings, entry, message)
  local token, domain = message.signed, entry.peer:match("@([^@]+)$")
  if type(token) ~= "string" or not domain then return false end
  local mine = settings.number .. (settings.domain and ("@" .. settings.domain) or "")
  if message.to ~= mine then return false end
  local api = raw().secure
  if api.tokenIssuer(token) ~= domain then return false end
  local secure = require("trunkline.secure")
  local key, cached = secure.ownerKey(domain, { timeout = 2 })
  if not key then return false end
  local text = api.verifySigned(token, "text", key)
  if not text and cached == true then
    key = secure.ownerKey(domain, { timeout = 2, fresh = true })
    if key then text = api.verifySigned(token, "text", key) end
  end
  local payload = text and require("trunkline.json").decode(text, 4096)
  local crypto = raw().crypto
  return payload ~= nil and payload.id == entry.id and payload.from == entry.peer and payload.to == message.to
    and payload.hash == crypto.toHex(crypto.sha256(entry.text))
end

--- Send a text through the phone's exchange. Returns "delivered" or "stored", or nil, code, message.
-- options: password (when it is not saved), onText(entry) for messages which arrive meanwhile.
function phone.sendText(settings, to, text, options)
  options = options or {}
  if not settings then return nil, "not_found", "set the phone up first" end
  if not phone.parseTarget(to) or phone.parseTarget(to).ip then
    return nil, "invalid", "write to a number or number@domain"
  end
  if type(text) ~= "string" or #text < 1 then return nil, "invalid", "there is nothing to send" end
  if #text > phone.MAX_TEXT_BYTES then return nil, "too_large", phone.reasonText("too_large") end
  local address, port, problem = exchangeAddress(exchangeOf(settings))
  if not address then return nil, port, problem end
  local net = require("trunkline.net")
  local socket, code, message = net.udp()
  if not socket then return nil, code, message end
  local id = options.id or phone.newId()
  local out = { v = 1, m = "MESSAGE", call = phone.newId(), seq = 1, id = id,
    from = settings.number .. (settings.domain and ("@" .. settings.domain) or ""), to = to, text = text,
    sentAt = os.epoch("utc") }
  local reply
  reply, code, message = request(socket, address, port, out)
  -- Only for that reason: a refusal by the exchange's hook or a suspension must not log this computer in
  -- for the number's calls.
  if not reply and code == "denied" and message == "register your number first" then
    -- The exchange does not know this computer as that number yet: log in, then send again.
    local registered
    registered, code, message = register(socket, address, port, settings, options.password or settings.password)
    if registered then
      out.seq = 2
      reply, code, message = request(socket, address, port, out)
    end
  end
  socket:close()
  if not reply then return nil, code, message end
  return reply.state == "stored" and "stored" or "delivered"
end

phone.MAX_HANDLED = 128   -- texts remembered as dealt with
phone.MAX_TRIES = 3       -- times onText may fail for one text
phone.MAX_REPLIES = 3     -- replies to one sender in a minute
phone.LOG = "/.trunkline/phone.log"

-- Kept for as long as the program runs, so that it holds across calls of receiveTexts.
local handled, handledOrder = {}, {}
local replies = {}

local function remembered(key)
  local record = handled[key]
  if not record then
    record = { tries = 0 }
    handled[key] = record
    handledOrder[#handledOrder + 1] = key
    if #handledOrder > phone.MAX_HANDLED then handled[table.remove(handledOrder, 1)] = nil end
  end
  return record
end

local function replier(settings, password, peer)
  return function(text)
    local now, times = os.epoch("utc") / 1000, replies[peer] or {}
    while times[1] and now - times[1] >= 60 do table.remove(times, 1) end
    if #times >= phone.MAX_REPLIES then
      return nil, "rate_limited", "at most " .. phone.MAX_REPLIES .. " replies a minute to one number"
    end
    times[#times + 1], replies[peer] = now, times
    return phone.sendText(settings, peer, text, { password = password })
  end
end

--- Receive texts until stopped() is true: log in for messages, keep the login fresh and hand each new
-- message to onText(entry, reply), which returns true once it is saved; reply(text) answers the sender, at most
-- three times a minute. onState(ok, message) reports the login. Only the exchange's messages are believed, and
-- each is acknowledged once saved: a repeat of it is acknowledged without a second run. After three failures a
-- text is left to the exchange and noted in /.trunkline/phone.log.
function phone.receiveTexts(settings, password, onText, stopped, onState)
  local net = require("trunkline.net")
  local json = require("trunkline.json")
  local socket, address, port, due, registeredFrom
  local mine = tostring(settings and settings.number) .. "@" .. tostring(settings and settings.domain)
  local function handle(message)
    local entry = incoming(message)
    if not entry then return end
    local record = remembered(mine .. "\n" .. entry.peer .. "\n" .. entry.id)
    if not record.done then
      if record.tries >= phone.MAX_TRIES then return end
      entry.verified = proved(settings, entry, message) or nil
      local ok, saved = pcall(onText, entry, replier(settings, password, entry.peer))
      if not ok and saved == "Terminated" then error(saved, 0) end
      if not ok or not saved then
        record.tries = record.tries + 1
        if record.tries >= phone.MAX_TRIES then
          require("trunkline.log").open(phone.LOG, { maxBytes = 4096 }):write("text " .. entry.id .. " from "
            .. entry.peer .. " left at the exchange: " .. (ok and "not saved" or tostring(saved)))
        end
        return
      end
      record.done = true
    end
    socket:send(address, port, json.encode({ v = 1, m = "OK", re = "MESSAGE", call = message.call,
      seq = message.seq, id = entry.id }))
  end
  while not stopped() do
    if not socket then socket = net.udp() end
    if socket and (not due or os.clock() >= due) then
      local where, at, problem = exchangeAddress(exchangeOf(settings))
      local expires, code = nil, at
      if where then
        address, port = where, at
        local here = net.localAddress()
        expires, code, problem = register(socket, address, port, settings, password, handle,
          here and registeredFrom and here ~= registeredFrom and registeredFrom or nil)
        if expires and here then registeredFrom = here end
      end
      due = os.clock() + (expires and math.max(5, expires / 2) or 30)
      if onState then onState(expires ~= nil, problem or code) end
    end
    if socket and address then
      local from, fromPort, data = socket:receive(1)
      if from == address and fromPort == port then
        local message = json.decode(data, 8192)
        if message then handle(message) end
      elseif not from and fromPort ~= "timeout" then
        socket:close()
        -- Another socket has another port: the old registration cannot be named and runs out.
        socket, due, registeredFrom = nil, nil, nil
        os.sleep(1)
      end
    else
      os.sleep(1)
    end
  end
  if socket then socket:close() end
end

return phone
