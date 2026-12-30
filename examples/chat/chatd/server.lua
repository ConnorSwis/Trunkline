-- Trunkline: the chat server. The protocol core works on sessions and byte strings; Server:run does the
-- socket work without ever blocking on one slow client.
local irc = require("chatd.irc")
local auth = require("trunkline.auth")
local storage = require("trunkline.store")

local ircserver = {}

local Server = {}
Server.__index = Server

ircserver.defaults = {
  name = "irc.local",
  port = irc.PORT,
  data = "/srv/ircd",
  quota = 196608,
  maxClients = 40,             -- a computer has 64 sockets
  maxPerAddress = 4,
  maxChannels = 64,
  maxChannelsPerUser = 10,
  maxAccounts = 200,
  maxRegisteredChannels = 48,
  maxChannelsPerFounder = 5,
  maxBans = 32,
  maxAccess = 32,
  maxSendQueue = 49152,
  maxInputLines = 30,
  floodBurst = 12,
  floodRate = 3,               -- lines per second
  pingInterval = 45,
  pingTimeout = 100,
  registrationTimeout = 40,
  authAttempts = 6,            -- failures per address per minute
  registrationsPerHour = 5,    -- new accounts per address
}

local TOPIC_MAX, AWAY_MAX, KICK_MAX, KEY_MAX, MASK_MAX = 300, 160, 160, 24, 64

local function now() return os.clock() end
local function wall() return math.floor(os.epoch("utc") / 1000) end
local lower = irc.lower

local function count(t)
  local n = 0
  for _ in pairs(t) do n = n + 1 end
  return n
end

local function sortedKeys(t)
  local out = {}
  for key in pairs(t) do out[#out + 1] = key end
  table.sort(out)
  return out
end

--- Glob match with * and ?, without the backtracking cost of a pattern.
function ircserver.matches(mask, text)
  mask, text = mask:lower(), text:lower()
  local m, t, star, resume = 1, 1, nil, nil
  while t <= #text do
    local c = mask:sub(m, m)
    if c == "*" then
      star, resume = m, t
      m = m + 1
    elseif c == "?" or c == text:sub(t, t) then
      m, t = m + 1, t + 1
    elseif star then
      m, resume = star + 1, resume + 1
      t = resume
    else
      return false
    end
  end
  return mask:find("^%**$", m) ~= nil
end

--- nick, nick!account@address, *!account@* or an address, completed to nick!account@address.
function ircserver.mask(text)
  if type(text) ~= "string" or text == "" or #text > MASK_MAX or text:find("[%z\1-\32]") then return nil end
  text = text:gsub("%*+", "*")
  local nick, rest = text:match("^([^!]*)!(.*)$")
  if not nick then
    if text:match("^[%d%*%?]+%.[%d%*%?%.]+$") then return "*!*@" .. text end
    nick, rest = text, "*@*"
  end
  local user, host = rest:match("^([^@]*)@(.*)$")
  if not user then user, host = rest, "*" end
  local function part(value) return value == "" and "*" or value end
  return part(nick) .. "!" .. part(user) .. "@" .. part(host)
end

---------------------------------------------------------------------------- construction and storage
--- config overrides ircserver.defaults; also motd, password = {iterations, salt, verifier},
-- opers = {[name] = same}, log = object with :info.
function ircserver.new(config)
  local self = setmetatable({}, Server)
  self.config = setmetatable({}, { __index = function(_, key)
    local value = config[key]
    if value == nil then value = ircserver.defaults[key] end
    return value
  end })
  self.log = config.log
  self.sessions, self.nicks, self.channels = {}, {}, {}
  self.failures, self.registrations = {}, {}
  self.nextId = 1
  self.created = wall()

  self.store = storage.open(self.config.data, { quota = self.config.quota, version = 1 })
  local accounts, code, message = self.store:load("accounts", {})
  if not accounts then return nil, code, message end
  local registered
  registered, code, message = self.store:load("channels", {})
  if not registered then return nil, code, message end
  self.accounts, self.registered = accounts, registered
  for key, record in pairs(registered) do self.channels[key] = self:_restore(record) end
  return self
end

function Server:info(message, ...)
  if self.log then self.log:info(message, ...) end
end

function Server:_restore(record)
  local channel = {
    name = record.name, members = {}, invites = {}, modes = {}, bans = {},
    topic = record.topic, key = record.key, limit = record.limit, registered = true,
  }
  for flag in (record.modes or ""):gmatch(".") do channel.modes[flag] = true end
  for _, mask in ipairs(record.bans or {}) do channel.bans[#channel.bans + 1] = mask end
  return channel
end

function Server:_record(channel)
  local key = lower(channel.name)
  local record = self.registered[key]
  if not record then return end
  record.name, record.topic, record.key, record.limit = channel.name, channel.topic, channel.key, channel.limit
  record.modes = table.concat(sortedKeys(channel.modes))
  record.bans = { table.unpack(channel.bans) }
end

-- Write accounts or channels. Returns true, or nil, message.
function Server:_save(which)
  local ok, _, message = self.store:save(which, which == "accounts" and self.accounts or self.registered)
  if not ok then
    if self.log then self.log:error("cannot save %s: %s", which, tostring(message)) end
    return nil, message
  end
  return true
end

function Server:_persist(channel)
  if not channel.registered then return true end
  self:_record(channel)
  return self:_save("channels")
end

---------------------------------------------------------------------------- output
function Server:_queue(session, line)
  if session.closing then return end
  line = line .. "\r\n"
  session.out[#session.out + 1] = line
  session.outBytes = session.outBytes + #line
  if session.outBytes > self.config.maxSendQueue then
    session.out, session.outBytes = {}, 0
    self:drop(session, "SendQ exceeded")
  end
end

-- A line from the server itself.
function Server:_send(session, command, middle, trailing)
  self:_queue(session, irc.format(self.config.name, command, middle, trailing))
end

function Server:_numeric(session, numeric, middle, trailing)
  local params = { session.nick or "*" }
  for _, value in ipairs(middle or {}) do params[#params + 1] = value end
  self:_send(session, numeric, params, trailing)
end

local function prefixOf(session)
  return session.nick .. "!" .. (session.account or "-") .. "@" .. session.address
end

function Server:_toChannel(channel, line, except)
  for _, key in ipairs(sortedKeys(channel.members)) do
    local member = channel.members[key]
    -- A full send queue can remove members while we are telling them something.
    if member and member.session ~= except then self:_queue(member.session, line) end
  end
end

-- Everyone sharing a channel with session, once each.
function Server:_toPeers(session, line, includeSelf)
  local seen = { [session] = true }
  for _, key in ipairs(sortedKeys(session.channels)) do
    local channel = self.channels[key]
    for _, member in pairs(channel and channel.members or {}) do
      if not seen[member.session] then
        seen[member.session] = true
        self:_queue(member.session, line)
      end
    end
  end
  if includeSelf then self:_queue(session, line) end
end

---------------------------------------------------------------------------- sessions
--- A new connection from address. Returns the session, which may already be closing.
function Server:connect(address)
  local session = {
    id = self.nextId, address = address, channels = {}, out = {}, outBytes = 0, input = "",
    lines = {}, connectedAt = now(), heard = now(), spoke = now(), tokens = self.config.floodBurst,
    tokensAt = now(), authFailures = 0, operAttempts = 0,
  }
  self.nextId = self.nextId + 1
  local total, same = 0, 0
  for _, other in pairs(self.sessions) do
    total = total + 1
    if other.address == address then same = same + 1 end
  end
  self.sessions[session.id] = session
  if total >= self.config.maxClients then
    self:drop(session, "The server is full, try again later")
  elseif same >= self.config.maxPerAddress then
    self:drop(session, "Too many connections from your address")
  end
  return session
end

-- Remove a session from the chat: channels, nick, peers told. The connection is closed by the caller.
function Server:_detach(session, reason)
  if session.detached then return end
  session.detached = true
  if session.welcomed then
    self:_toPeers(session, irc.format(prefixOf(session), "QUIT", nil, reason))
    self:info("%s (%s) left: %s", session.nick, session.address, reason)
  end
  for key in pairs(session.channels) do self:_leave(session, self.channels[key]) end
  if session.nick and self.nicks[lower(session.nick)] == session then self.nicks[lower(session.nick)] = nil end
  for _, channel in pairs(self.channels) do channel.invites[session] = nil end
end

--- End a session with an ERROR line; queued output is still written.
function Server:drop(session, reason)
  if session.closing then return end
  self:_queue(session, irc.format(nil, "ERROR", nil, reason))
  session.closing, session.closingAt = true, now()
  session.lines = {}
  self:_detach(session, reason)
end

--- The connection is gone.
function Server:remove(session, reason)
  session.closing = true
  self:_detach(session, reason or "Connection closed")
  self.sessions[session.id] = nil
end

---------------------------------------------------------------------------- input
--- Bytes from a client. Malformed lines are answered or ignored; they never raise.
function Server:input(session, data)
  if session.closing then return end
  session.input = session.input .. data
  while true do
    local at = session.input:find("\n", 1, true)
    if not at then break end
    local line = session.input:sub(1, at - 1)
    session.input = session.input:sub(at + 1)
    if session.discarding then
      session.discarding = false
    elseif #line + 1 > irc.MAX_LINE then
      self:_numeric(session, "417", nil, "Input line was too long")
      session.lines[#session.lines + 1] = false
    else
      line = line:gsub("\r$", "")
      if line ~= "" then
        local message = irc.parse(line)
        if message then session.heard = now() end
        -- Liveness answers are not held back behind throttled lines.
        if message and message.command == "PONG" then
          session.pinged = false
        else
          session.lines[#session.lines + 1] = message or false
        end
      end
    end
    if #session.lines > self.config.maxInputLines then return self:drop(session, "Excess flood") end
  end
  if #session.input > irc.MAX_LINE then
    if not session.discarding then
      self:_numeric(session, "417", nil, "Input line was too long")
      session.lines[#session.lines + 1] = false
    end
    session.discarding = true
    session.input = ""
  end
  self:process(session)
end

--- Run as many waiting lines as the flood allowance permits.
function Server:process(session)
  local time = now()
  session.tokens = math.min(self.config.floodBurst, session.tokens + (time - session.tokensAt) * self.config.floodRate)
  session.tokensAt = time
  while not session.closing and not session.waiting and session.lines[1] ~= nil and session.tokens >= 1 do
    local message = table.remove(session.lines, 1)
    session.tokens = session.tokens - 1
    if message then self:_command(session, message) end
  end
end

--- Timeouts and throttled input; call a few times a second.
function Server:tick()
  local time = now()
  for _, id in ipairs(sortedKeys(self.sessions)) do
    local session = self.sessions[id]
    if session and not session.closing then
      self:process(session)
      if not session.welcomed then
        if time - session.connectedAt > self.config.registrationTimeout then
          self:drop(session, "Registration timed out")
        end
      elseif time - session.heard > self.config.pingTimeout then
        self:drop(session, "Ping timeout")
      elseif time - session.heard > self.config.pingInterval and not session.pinged then
        session.pinged = true
        self:_queue(session, irc.format(nil, "PING", nil, self.config.name))
      end
    end
  end
  for address, entry in pairs(self.failures) do
    if time - entry.since > 60 then self.failures[address] = nil end
  end
  for address, entry in pairs(self.registrations) do
    if time - entry.since > 3600 then self.registrations[address] = nil end
  end
end

---------------------------------------------------------------------------- registration and accounts
local commands = {}
local beforeWelcome = { PASS = true, NICK = true, USER = true, AUTH = true, AUTHPROOF = true, PING = true,
  QUIT = true, CAP = true }

function Server:_command(session, message)
  local handler = commands[message.command]
  if not session.welcomed and not beforeWelcome[message.command] then
    return self:_numeric(session, "451", nil, "Register first with NICK and USER")
  end
  if not handler then
    return self:_numeric(session, "421", { irc.clip(message.command, 32) }, "Unknown command")
  end
  handler(self, session, message.params, message)
end

local function need(self, session, params, n, command)
  if #params >= n then return true end
  self:_numeric(session, "461", { command }, "Not enough parameters")
  return false
end

-- true or false, or nil when this computer cannot hash right now, which says nothing about the password.
function Server:_passwordOk(record, password)
  local verifier, code = auth.verifier(password, trunkline.crypto.fromHex(record.salt), record.iterations)
  if not verifier then
    if code == "rate_limited" then return nil end
    return false
  end
  return trunkline.crypto.equals(verifier, trunkline.crypto.fromHex(record.verifier))
end

-- Too many wrong passwords from this address within a minute: refused before any hashing.
function Server:_lockedOut(session)
  local failures = self.failures[session.address]
  return failures ~= nil and failures.count >= self.config.authAttempts
end

function Server:_tryAgain(session, command)
  self:_numeric(session, "263", { command }, "The server is busy. Please wait a moment and try again.")
end

-- A server password, when set, must have been given before anything that identifies the client.
function Server:_admitted(session)
  if not self.config.password or session.passed then return true end
  self:_numeric(session, "464", nil, "This server needs a password")
  self:drop(session, "Bad password")
  return false
end

function Server:_welcome(session)
  if session.welcomed or not (session.nick and session.user) then return end
  if not self:_admitted(session) then return end
  session.welcomed = true
  local name = self.config.name
  self:_numeric(session, "001", nil, "Welcome to " .. name .. ", " .. session.nick)
  self:_numeric(session, "002", nil, "Your host is " .. name .. ", running Trunkline ircd")
  self:_numeric(session, "004", { name, "trunkline-ircd-1", "o", "bikl-mnost" })
  self:_motd(session)
  self:info("%s connected from %s", session.nick, session.address)
end

function Server:_motd(session)
  local motd = self.config.motd
  if type(motd) ~= "string" or motd == "" then return self:_numeric(session, "422", nil, "There is no message of the day") end
  self:_numeric(session, "375", nil, "Message of the day")
  local lines = 0
  for line in (motd .. "\n"):gmatch("([^\n]*)\n") do
    lines = lines + 1
    if lines > 20 then break end
    self:_numeric(session, "372", nil, "- " .. line)
  end
  self:_numeric(session, "376", nil, "End of message of the day")
end

function commands.CAP(self, session, params)
  if params[1] == "LS" then self:_send(session, "CAP", { "*", "LS" }, "") end
end

function commands.PASS(self, session, params)
  if session.welcomed then return self:_numeric(session, "462", nil, "Already registered") end
  if not need(self, session, params, 1, "PASS") then return end
  local record = self.config.password
  if not record then return end
  if self:_lockedOut(session) then
    self:_tryAgain(session, "PASS")
    return self:drop(session, "Too many wrong passwords, wait a minute")
  end
  local ok = self:_passwordOk(record, params[1])
  if ok then
    session.passed = true
  elseif ok == nil then
    self:_tryAgain(session, "PASS")
    self:drop(session, "Server busy, try again")
  else
    self:_authFailed(session)
    self:_numeric(session, "464", nil, "Wrong server password")
    self:drop(session, "Bad password")
  end
end

function commands.NICK(self, session, params)
  local nick = params[1]
  if not nick then return self:_numeric(session, "431", nil, "No nickname given") end
  if not irc.validNick(nick) then
    return self:_numeric(session, "432", { irc.clip(nick, 32) }, "Use 1 to 16 letters, digits or _-[]{}|")
  end
  if not self:_admitted(session) then return end
  local key = lower(nick)
  local members = self.config.members
  local owner = self.accounts[key] or (members and members.has(key))
  if owner and (not session.account or lower(session.account) ~= key) then
    return self:_numeric(session, "433", { nick }, "That nickname is registered; log in as it with AUTH")
  end
  local holder = self.nicks[key]
  if holder and holder ~= session then
    -- The owner of an account may reclaim its nick from an earlier connection.
    if owner and session.account and lower(session.account) == key then
      self:drop(holder, "Replaced by a new login")
    else
      return self:_numeric(session, "433", { nick }, "Nickname is already in use")
    end
  end
  if session.nick == nick then return end
  local old = session.nick
  local oldPrefix = session.welcomed and prefixOf(session)
  if old then self.nicks[lower(old)] = nil end
  self.nicks[key] = session
  session.nick = nick
  if session.welcomed then
    for name in pairs(session.channels) do
      local channel = self.channels[name]
      channel.members[key], channel.members[lower(old)] = channel.members[lower(old)], channel.members[key]
    end
    self:_toPeers(session, irc.format(oldPrefix, "NICK", { nick }), true)
  else
    self:_welcome(session)
  end
end

function commands.USER(self, session, params)
  if session.welcomed or session.user then return self:_numeric(session, "462", nil, "Already registered") end
  if not need(self, session, params, 4, "USER") then return end
  session.user = irc.clip(params[1], 16)
  session.realname = irc.clip(params[4], 64)
  self:_welcome(session)
end

function commands.REGISTER(self, session, params)
  if not need(self, session, params, 3, "REGISTER") then return end
  local iterations, salt, verifier = tonumber(params[1]), params[2], params[3]
  if not iterations or iterations ~= math.floor(iterations) or iterations < 1000 or iterations > auth.MAX_ITERATIONS
      or not salt:match("^%x+$") or #salt < 16 or #salt > 64 or #salt % 2 ~= 0
      or not verifier:match("^%x+$") or #verifier ~= 64 then
    return self:_numeric(session, "904", nil, "Malformed registration")
  end
  local key = lower(session.nick)
  local members = self.config.members
  if members and members.has(key) and not self.accounts[key] then
    return self:_numeric(session, "904", nil, "That is a member's name; log in with AUTH")
  end
  local existing = self.accounts[key]
  if existing and (not session.account or lower(session.account) ~= key) then
    return self:_numeric(session, "904", nil, "That account exists; log in first")
  end
  if not existing then
    if count(self.accounts) >= self.config.maxAccounts then
      return self:_numeric(session, "904", nil, "The server has no room for more accounts")
    end
    local recent = self.registrations[session.address]
    if not recent then
      recent = { count = 0, since = now() }
      self.registrations[session.address] = recent
    end
    if recent.count >= self.config.registrationsPerHour then
      return self:_numeric(session, "904", nil, "Too many new accounts from your address, try later")
    end
    recent.count = recent.count + 1
  end
  self.accounts[key] = { name = session.nick, iterations = iterations, salt = salt:lower(),
    verifier = verifier:lower(), created = existing and existing.created or wall() }
  if not self:_save("accounts") then
    self.accounts[key] = existing
    return self:_numeric(session, "904", nil, "The server could not save the account (storage full)")
  end
  self:_loggedIn(session, session.nick, existing and "Password changed" or "Account registered")
end

function Server:_loggedIn(session, account, text)
  session.account = account
  self:_numeric(session, "900", { account }, text)
  if not session.welcomed then return end
  for name in pairs(session.channels) do
    local channel = self.channels[name]
    self:_applyAccess(session, channel)
  end
end

function commands.AUTH(self, session, params)
  if not need(self, session, params, 1, "AUTH") then return end
  if not self:_admitted(session) then return end
  local failures = self.failures[session.address]
  if failures and failures.count >= self.config.authAttempts then
    return self:_numeric(session, "904", nil, "Too many failed logins, wait a minute")
  end
  local record = self.accounts[lower(params[1])]
  local members = self.config.members
  if not record and members then
    -- The members server has the password; the answer comes when it has spoken.
    local name, account = lower(params[1]), params[1]
    session.waiting = true -- lines which follow wait for the answer
    return members.challenge(name, function(asked)
      session.waiting = nil
      if session.closing then return end
      if not asked then return self:_numeric(session, "904", nil, "The members server is not answering") end
      session.challenge = { account = account, member = name, nonce = auth.nonce() }
      self:_send(session, "AUTHCHALLENGE", { asked.salt, asked.iterations, session.challenge.nonce })
    end)
  end
  if not record then
    self:_authFailed(session)
    return self:_numeric(session, "904", nil, "No such account or wrong password")
  end
  -- The proof covers the account name exactly as the client wrote it.
  session.challenge = { account = params[1], nonce = auth.nonce() }
  self:_send(session, "AUTHCHALLENGE", { record.salt, record.iterations, session.challenge.nonce })
end

function Server:_authFailed(session)
  local failures = self.failures[session.address]
  if not failures then
    failures = { count = 0, since = now() }
    self.failures[session.address] = failures
  end
  failures.count = failures.count + 1
  session.authFailures = session.authFailures + 1
end

function commands.AUTHPROOF(self, session, params)
  local challenge = session.challenge
  session.challenge = nil
  if challenge and challenge.member then
    local failures = self.failures[session.address]
    if failures and failures.count >= self.config.authAttempts then
      return self:_numeric(session, "904", nil, "Too many failed logins, wait a minute")
    end
    session.waiting = true
    return self.config.members.verify(challenge.member, self.config.name, challenge.nonce, params[1],
      function(good, code)
        session.waiting = nil
        if session.closing then return end
        if good then
          session.member = challenge.member
          return self:_loggedIn(session, challenge.account, "You are now logged in as " .. challenge.account)
        end
        if code ~= "denied" then
          return self:_numeric(session, "904", nil, "The members server is not answering")
        end
        self:_authFailed(session)
        self:_numeric(session, "904", nil, "No such account or wrong password")
        if session.authFailures >= 3 then self:drop(session, "Too many failed logins") end
      end)
  end
  local record = challenge and self.accounts[lower(challenge.account)]
  if not record then return self:_numeric(session, "904", nil, "Ask for a challenge with AUTH first") end
  local failures = self.failures[session.address]
  if (not failures or failures.count < self.config.authAttempts)
      and auth.check(record.verifier, irc.SERVICE, self.config.name, challenge.account, challenge.nonce, params[1]) then
    return self:_loggedIn(session, record.name, "You are now logged in as " .. record.name)
  end
  self:_authFailed(session)
  self:info("failed login for %s from %s", record.name, session.address)
  self:_numeric(session, "904", nil, "No such account or wrong password")
  if session.authFailures >= 3 then self:drop(session, "Too many failed logins") end
end

function commands.OPER(self, session, params)
  if not need(self, session, params, 2, "OPER") then return end
  session.operAttempts = session.operAttempts + 1
  if session.operAttempts > 3 then return self:drop(session, "Too many OPER attempts") end
  if self:_lockedOut(session) then return self:_tryAgain(session, "OPER") end
  local record = (self.config.opers or {})[params[1]]
  local ok = false
  if record then ok = self:_passwordOk(record, params[2]) end
  if ok == nil then return self:_tryAgain(session, "OPER") end
  if not ok then
    self:_authFailed(session)
    self:info("failed OPER %s from %s", params[1], session.address)
    return self:_numeric(session, "464", nil, "Wrong operator name or password")
  end
  session.oper = true
  self:info("%s is now an operator (%s)", session.nick, params[1])
  self:_numeric(session, "381", nil, "You are now a server operator")
end

function commands.KILL(self, session, params)
  if not session.oper then return self:_numeric(session, "481", nil, "You are not a server operator") end
  if not need(self, session, params, 1, "KILL") then return end
  local target = self.nicks[lower(params[1])]
  if not target then return self:_numeric(session, "401", { params[1] }, "No such nick") end
  self:drop(target, "Killed by " .. session.nick .. ": " .. irc.clip(params[2] or "no reason", KICK_MAX))
end

function commands.PING(self, session, params)
  self:_send(session, "PONG", { self.config.name }, irc.clip(params[1] or "", 64))
end

function commands.PONG() end

function commands.QUIT(self, session, params)
  self:drop(session, "Quit: " .. irc.clip(params[1] or "", KICK_MAX))
end

function commands.MOTD(self, session)
  self:_motd(session)
end

function commands.AWAY(self, session, params)
  local text = params[1]
  if text and text ~= "" then
    session.away = irc.clip(text, AWAY_MAX)
    self:_numeric(session, "306", nil, "You are marked as away")
  else
    session.away = nil
    self:_numeric(session, "305", nil, "You are no longer away")
  end
end

---------------------------------------------------------------------------- channels
local function membership(channel, session)
  return channel and channel.members[lower(session.nick)]
end

local function isOp(channel, session)
  local member = membership(channel, session)
  return session.oper or (member ~= nil and member.op == true)
end

local function visible(channel, session)
  return not channel.modes.s or session.oper or membership(channel, session) ~= nil
end

function Server:_lookup(session, name)
  local channel = name and self.channels[lower(name)]
  if not channel then
    self:_numeric(session, "403", { irc.clip(name or "*", 32) }, "No such channel")
    return nil
  end
  return channel
end

function Server:_access(channel, session)
  local record = channel.registered and self.registered[lower(channel.name)]
  if not record or not session.account then return nil end
  local account = lower(session.account)
  if account == record.founder then return "founder" end
  return record.access[account]
end

function Server:_applyAccess(session, channel)
  local level = self:_access(channel, session)
  local member = membership(channel, session)
  if not level or not member then return end
  local flag = (level == "founder" or level == "o") and "o" or "v"
  local field = flag == "o" and "op" or "voice"
  if member[field] then return end
  member[field] = true
  self:_toChannel(channel, irc.format(self.config.name, "MODE", { channel.name, "+" .. flag, session.nick }))
end

function Server:_banned(channel, session)
  local identity = prefixOf(session)
  for _, mask in ipairs(channel.bans) do
    if ircserver.matches(mask, identity) then return true end
  end
  return false
end

function Server:_names(session, channel)
  if visible(channel, session) then
    local line = {}
    local length = 0
    local function flush()
      if #line > 0 then
        self:_numeric(session, "353", { channel.modes.s and "@" or "=", channel.name }, table.concat(line, " "))
        line, length = {}, 0
      end
    end
    for _, key in ipairs(sortedKeys(channel.members)) do
      local member = channel.members[key]
      local entry = (member.op and "@" or member.voice and "+" or "") .. member.session.nick
      if length + #entry > 360 then flush() end
      line[#line + 1] = entry
      length = length + #entry + 1
    end
    flush()
  end
  self:_numeric(session, "366", { channel.name }, "End of names")
end

function Server:_join(session, name, key)
  if not irc.validChannel(name) then
    return self:_numeric(session, "403", { irc.clip(name, 32) }, "Channel names start with # (up to 32 characters)")
  end
  local id = lower(name)
  if session.closing or session.channels[id] then return end
  if count(session.channels) >= self.config.maxChannelsPerUser then
    return self:_numeric(session, "405", { name }, "You are in too many channels")
  end
  local channel = self.channels[id]
  local created = false
  if not channel then
    if count(self.channels) >= self.config.maxChannels then
      return self:_numeric(session, "405", { name }, "The server has too many channels")
    end
    channel = { name = name, members = {}, invites = {}, modes = { n = true, t = true }, bans = {} }
    created = true
  else
    local level = self:_access(channel, session)
    local invited = channel.invites[session]
    if not session.oper and level ~= "founder" then
      if self:_banned(channel, session) then
        return self:_numeric(session, "474", { channel.name }, "Cannot join: you are banned")
      end
      if channel.modes.i and not invited and level ~= "o" then
        return self:_numeric(session, "473", { channel.name }, "Cannot join: invite only")
      end
      if channel.key and key ~= channel.key and not invited and level ~= "o" then
        return self:_numeric(session, "475", { channel.name }, "Cannot join: wrong channel key")
      end
      if channel.limit and count(channel.members) >= channel.limit and level ~= "o" then
        return self:_numeric(session, "471", { channel.name }, "Cannot join: channel is full")
      end
    end
  end
  self.channels[id] = channel
  channel.invites[session] = nil
  channel.members[lower(session.nick)] = { session = session, op = created }
  session.channels[id] = true
  self:_toChannel(channel, irc.format(prefixOf(session), "JOIN", { channel.name }))
  if channel.topic then self:_numeric(session, "332", { channel.name }, channel.topic) end
  self:_applyAccess(session, channel)
  self:_names(session, channel)
end

-- Take a member out without announcing it. Empty unregistered channels vanish.
function Server:_leave(session, channel)
  local id = lower(channel.name)
  channel.members[lower(session.nick)] = nil
  session.channels[id] = nil
  if not next(channel.members) and not channel.registered then self.channels[id] = nil end
end

local function list(text)
  local out = {}
  for item in (text or ""):gmatch("[^,]+") do
    out[#out + 1] = item
    if #out == 8 then break end
  end
  return out
end

function commands.JOIN(self, session, params)
  if not need(self, session, params, 1, "JOIN") then return end
  local keys = {}
  local i = 1
  for key in ((params[2] or "") .. ","):gmatch("([^,]*),") do
    keys[i], i = key ~= "" and key or nil, i + 1
  end
  for index, name in ipairs(list(params[1])) do self:_join(session, name, keys[index]) end
end

function commands.PART(self, session, params)
  if not need(self, session, params, 1, "PART") then return end
  local reason = params[2] and irc.clip(params[2], KICK_MAX)
  for _, name in ipairs(list(params[1])) do
    local channel = self:_lookup(session, name)
    if channel then
      if not membership(channel, session) then
        self:_numeric(session, "442", { channel.name }, "You are not in that channel")
      else
        self:_toChannel(channel, irc.format(prefixOf(session), "PART", { channel.name }, reason))
        self:_leave(session, channel)
      end
    end
  end
end

function Server:_message(session, params, command)
  local notice = command == "NOTICE"
  local function refuse(numeric, middle, text)
    if not notice then self:_numeric(session, numeric, middle, text) end
  end
  if not params[1] then return refuse("411", nil, "No recipient given") end
  local text = params[2]
  if not text or text == "" then return refuse("412", nil, "No text to send") end
  session.spoke = now()
  local target = params[1]
  if target:sub(1, 1) == "#" then
    local channel = self.channels[lower(target)]
    if not channel then return refuse("403", { irc.clip(target, 32) }, "No such channel") end
    local member = membership(channel, session)
    if not session.oper then
      if not member and channel.modes.n then return refuse("404", { channel.name }, "You are not in that channel") end
      local privileged = member and (member.op or member.voice)
      if not privileged and channel.modes.m then
        return refuse("404", { channel.name }, "The channel is moderated; ask for voice")
      end
      if not privileged and self:_banned(channel, session) then
        return refuse("404", { channel.name }, "You are banned there")
      end
    end
    self:_toChannel(channel, irc.format(prefixOf(session), command, { channel.name }, text), session)
  else
    local other = self.nicks[lower(target)]
    if not other or not other.welcomed then return refuse("401", { irc.clip(target, 32) }, "No such nick") end
    self:_queue(other, irc.format(prefixOf(session), command, { other.nick }, text))
    if other.away and not notice then self:_numeric(session, "301", { other.nick }, other.away) end
  end
end

function commands.PRIVMSG(self, session, params) self:_message(session, params, "PRIVMSG") end
function commands.NOTICE(self, session, params) self:_message(session, params, "NOTICE") end

function commands.TOPIC(self, session, params)
  if not need(self, session, params, 1, "TOPIC") then return end
  local channel = self:_lookup(session, params[1])
  if not channel then return end
  local member = membership(channel, session)
  if not params[2] then
    if not visible(channel, session) then return self:_numeric(session, "442", { channel.name }, "You are not in that channel") end
    if channel.topic then return self:_numeric(session, "332", { channel.name }, channel.topic) end
    return self:_numeric(session, "331", { channel.name }, "No topic is set")
  end
  if not member and not session.oper then return self:_numeric(session, "442", { channel.name }, "You are not in that channel") end
  if channel.modes.t and not isOp(channel, session) then
    return self:_numeric(session, "482", { channel.name }, "Only channel operators may set the topic")
  end
  local topic = irc.clip(params[2], TOPIC_MAX)
  channel.topic = topic ~= "" and topic or nil
  self:_persist(channel)
  self:_toChannel(channel, irc.format(prefixOf(session), "TOPIC", { channel.name }, topic))
  if not member then self:_queue(session, irc.format(prefixOf(session), "TOPIC", { channel.name }, topic)) end
end

function commands.NAMES(self, session, params)
  if not params[1] then return self:_numeric(session, "366", { "*" }, "Name a channel: NAMES #channel") end
  for _, name in ipairs(list(params[1])) do
    local channel = self.channels[lower(name)]
    if channel then
      self:_names(session, channel)
    else
      self:_numeric(session, "366", { irc.clip(name, 32) }, "End of names")
    end
  end
end

function commands.LIST(self, session)
  self:_numeric(session, "321", nil, "Channel Users Topic")
  for _, id in ipairs(sortedKeys(self.channels)) do
    local channel = self.channels[id]
    if visible(channel, session) then
      self:_numeric(session, "322", { channel.name, count(channel.members) }, channel.topic or "")
    end
  end
  self:_numeric(session, "323", nil, "End of list")
end

function commands.WHO(self, session, params)
  local target = params[1] or "*"
  local function row(other, channel, member)
    local flags = (other.away and "G" or "H") .. (other.oper and "*" or "")
      .. (member and (member.op and "@" or member.voice and "+") or "")
    self:_numeric(session, "352", { channel, other.account or "-", other.address, self.config.name, other.nick, flags },
      "0 " .. (other.realname or ""))
  end
  if target:sub(1, 1) == "#" then
    local channel = self.channels[lower(target)]
    if channel and visible(channel, session) then
      for _, key in ipairs(sortedKeys(channel.members)) do
        local member = channel.members[key]
        row(member.session, channel.name, member)
      end
    end
  else
    local other = self.nicks[lower(target)]
    if other and other.welcomed then row(other, "*") end
  end
  self:_numeric(session, "315", { irc.clip(target, 32) }, "End of WHO")
end

function commands.WHOIS(self, session, params)
  if not need(self, session, params, 1, "WHOIS") then return end
  local nick = params[#params]
  local other = self.nicks[lower(nick)]
  if not other or not other.welcomed then
    self:_numeric(session, "401", { irc.clip(nick, 32) }, "No such nick")
  else
    self:_numeric(session, "311", { other.nick, other.account or "-", other.address, "*" }, other.realname or "")
    local channels = {}
    for _, id in ipairs(sortedKeys(other.channels)) do
      local channel = self.channels[id]
      if visible(channel, session) then
        local member = membership(channel, other)
        channels[#channels + 1] = (member.op and "@" or member.voice and "+" or "") .. channel.name
      end
    end
    if #channels > 0 then self:_numeric(session, "319", { other.nick }, table.concat(channels, " ")) end
    self:_numeric(session, "312", { other.nick, self.config.name }, "Trunkline chat")
    if other.account then self:_numeric(session, "330", { other.nick, other.account }, "is logged in as") end
    if other.oper then self:_numeric(session, "313", { other.nick }, "is a server operator") end
    if other.away then self:_numeric(session, "301", { other.nick }, other.away) end
    self:_numeric(session, "317", { other.nick, math.floor(now() - other.spoke) }, "seconds idle")
  end
  self:_numeric(session, "318", { irc.clip(nick, 32) }, "End of WHOIS")
end

function commands.INVITE(self, session, params)
  if not need(self, session, params, 2, "INVITE") then return end
  local other = self.nicks[lower(params[1])]
  if not other or not other.welcomed then return self:_numeric(session, "401", { params[1] }, "No such nick") end
  local channel = self:_lookup(session, params[2])
  if not channel then return end
  if not membership(channel, session) and not session.oper then
    return self:_numeric(session, "442", { channel.name }, "You are not in that channel")
  end
  if channel.modes.i and not isOp(channel, session) then
    return self:_numeric(session, "482", { channel.name }, "Only channel operators may invite here")
  end
  if membership(channel, other) then
    return self:_numeric(session, "443", { other.nick, channel.name }, "Already in the channel")
  end
  channel.invites[other] = true
  self:_numeric(session, "341", { other.nick, channel.name })
  self:_queue(other, irc.format(prefixOf(session), "INVITE", { other.nick, channel.name }))
end

function commands.KICK(self, session, params)
  if not need(self, session, params, 2, "KICK") then return end
  local channel = self:_lookup(session, params[1])
  if not channel then return end
  if not isOp(channel, session) then
    return self:_numeric(session, "482", { channel.name }, "You are not a channel operator")
  end
  local member = channel.members[lower(params[2])]
  if not member then
    return self:_numeric(session, "441", { params[2], channel.name }, "They are not in that channel")
  end
  local target = member.session
  if target.oper and not session.oper then
    return self:_numeric(session, "482", { channel.name }, "You cannot kick a server operator")
  end
  local reason = irc.clip(params[3] or session.nick, KICK_MAX)
  local line = irc.format(prefixOf(session), "KICK", { channel.name, target.nick }, reason)
  self:_toChannel(channel, line)
  if not membership(channel, session) then self:_queue(session, line) end
  self:_leave(target, channel)
end

---------------------------------------------------------------------------- modes
local simple = { i = true, m = true, n = true, s = true, t = true }

-- Keep the stored operator and voice lists in step with a change to a logged in member.
function Server:_remember(channel, target, flag, adding)
  local record = channel.registered and self.registered[lower(channel.name)]
  if not record or not target.account then return end
  local account = lower(target.account)
  if account == record.founder then return end
  if adding then
    if record.access[account] == nil and count(record.access) >= self.config.maxAccess then return end
    if flag == "o" or record.access[account] == nil then record.access[account] = flag end
  elseif record.access[account] == flag then
    record.access[account] = nil
  end
end

function commands.MODE(self, session, params)
  if not need(self, session, params, 1, "MODE") then return end
  if params[1]:sub(1, 1) ~= "#" then
    if lower(params[1]) ~= lower(session.nick) then return self:_numeric(session, "502", nil, "You can only see your own modes") end
    if params[2] == "-o" then session.oper = false end
    return self:_numeric(session, "221", { session.oper and "+o" or "+" })
  end
  local channel = self:_lookup(session, params[1])
  if not channel then return end
  local member = membership(channel, session)
  if not params[2] then
    local flags, values = table.concat(sortedKeys(channel.modes)), {}
    if channel.key then
      flags = flags .. "k"
      if member or session.oper then values[#values + 1] = channel.key end
    end
    if channel.limit then
      flags = flags .. "l"
      values[#values + 1] = channel.limit
    end
    return self:_numeric(session, "324", { channel.name, "+" .. flags, table.unpack(values) })
  end
  if params[2] == "b" or params[2] == "+b" and not params[3] then
    if not member and not session.oper then return self:_numeric(session, "442", { channel.name }, "You are not in that channel") end
    for _, mask in ipairs(channel.bans) do self:_numeric(session, "367", { channel.name, mask }) end
    return self:_numeric(session, "368", { channel.name }, "End of ban list")
  end
  if not isOp(channel, session) then
    return self:_numeric(session, "482", { channel.name }, "You are not a channel operator")
  end

  local adding, argument, parameterised = true, 3, 0
  local done, values, lastSign = {}, {}, nil
  local function applied(flag, value)
    local sign = adding and "+" or "-"
    if sign ~= lastSign then
      done[#done + 1], lastSign = sign, sign
    end
    done[#done + 1] = flag
    if value then values[#values + 1] = tostring(value) end
  end
  local function take()
    parameterised = parameterised + 1
    if parameterised > 4 then return nil end
    local value = params[argument]
    argument = argument + 1
    return value
  end

  for flag in irc.clip(params[2], 16):gmatch(".") do
    if flag == "+" then adding = true
    elseif flag == "-" then adding = false
    elseif simple[flag] then
      if (channel.modes[flag] == true) ~= adding then
        channel.modes[flag] = adding or nil
        applied(flag)
      end
    elseif flag == "o" or flag == "v" then
      local nick = take()
      local target = nick and channel.members[lower(nick)]
      if not target then
        if nick then self:_numeric(session, "441", { nick, channel.name }, "They are not in that channel") end
      else
        local field = flag == "o" and "op" or "voice"
        if (target[field] == true) ~= adding then
          target[field] = adding or nil
          self:_remember(channel, target.session, flag, adding)
          applied(flag, target.session.nick)
        end
      end
    elseif flag == "k" then
      if adding then
        local key = take()
        if key and #key <= KEY_MAX and not key:find("[%z\1-\32,:]") and key ~= "" then
          channel.key = key
          applied("k", key)
        else
          self:_numeric(session, "525", { channel.name }, "A key is up to 24 characters without spaces or commas")
        end
      else
        take()
        if channel.key then
          channel.key = nil
          applied("k")
        end
      end
    elseif flag == "l" then
      if adding then
        local limit = tonumber(take())
        if limit and limit == math.floor(limit) and limit >= 1 and limit <= 1000 then
          channel.limit = limit
          applied("l", limit)
        else
          self:_numeric(session, "461", { "MODE" }, "+l needs a number of users")
        end
      elseif channel.limit then
        channel.limit = nil
        applied("l")
      end
    elseif flag == "b" then
      local mask = ircserver.mask(take())
      if mask then
        local found
        for i, existing in ipairs(channel.bans) do
          if lower(existing) == lower(mask) then found = i end
        end
        if adding and not found then
          if #channel.bans >= self.config.maxBans then
            self:_numeric(session, "478", { channel.name }, "The ban list is full")
          else
            channel.bans[#channel.bans + 1] = mask
            applied("b", mask)
          end
        elseif not adding and found then
          table.remove(channel.bans, found)
          applied("b", mask)
        end
      end
    else
      self:_numeric(session, "472", { flag }, "Unknown mode")
    end
  end

  if #done == 0 then return end
  if not self:_persist(channel) then
    self:_numeric(session, "400", { "MODE" }, "Changed, but the server could not save it (storage full)")
  end
  local middle = { channel.name, table.concat(done), table.unpack(values) }
  local line = irc.format(prefixOf(session), "MODE", middle)
  self:_toChannel(channel, line)
  if not member then self:_queue(session, line) end
end

--- CHANNEL REGISTER|DROP #name: keep a channel, its settings and operators across restarts.
function commands.CHANNEL(self, session, params)
  if not need(self, session, params, 2, "CHANNEL") then return end
  local action = params[1]:upper()
  local channel = self:_lookup(session, params[2])
  if not channel then return end
  local id = lower(channel.name)
  local record = self.registered[id]
  local function say(text)
    self:_send(session, "NOTICE", { session.nick }, channel.name .. ": " .. text)
  end
  if not session.account then return say("log in to an account first") end
  if action == "REGISTER" then
    if record then return say("already registered") end
    local member = membership(channel, session)
    if not member or not member.op then return say("you must be a channel operator") end
    local owned, total = 0, 0
    local account = lower(session.account)
    for _, other in pairs(self.registered) do
      total = total + 1
      if other.founder == account then owned = owned + 1 end
    end
    if owned >= self.config.maxChannelsPerFounder then return say("you have registered as many channels as allowed") end
    if total >= self.config.maxRegisteredChannels then return say("the server cannot register more channels") end
    self.registered[id] = { founder = account, access = {} }
    channel.registered = true
    for _, other in pairs(channel.members) do
      if other.op then self:_remember(channel, other.session, "o", true)
      elseif other.voice then self:_remember(channel, other.session, "v", true) end
    end
    if not self:_persist(channel) then
      self.registered[id], channel.registered = nil, nil
      return say("could not be saved (storage full)")
    end
    say("is now registered to " .. session.account)
  elseif action == "DROP" then
    if not record then return say("is not registered") end
    if record.founder ~= lower(session.account) and not session.oper then return say("only its founder may drop it") end
    self.registered[id] = nil
    if not self:_save("channels") then
      self.registered[id] = record
      return say("could not be saved (storage full)")
    end
    channel.registered = nil
    if not next(channel.members) then self.channels[id] = nil end
    say("is no longer registered")
  else
    say("use CHANNEL REGISTER or CHANNEL DROP")
  end
end

---------------------------------------------------------------------------- sockets
--- Serve until Server:stop() or Ctrl+T. Returns true, or nil, code, message if the port cannot be used.
function Server:run(onReady)
  local net = require("trunkline.net")
  local raw = net.raw()
  local listener, code, message = raw.listen(self.config.port, 16)
  if not listener then return nil, code, message end
  local bySid = {}
  self.running = true
  if onReady then onReady() end

  local function close(sid, session, reason)
    raw.close(sid)
    bySid[sid] = nil
    self:remove(session, reason)
  end

  local function accept()
    while true do
      local sid, address = raw.accept(listener)
      if not sid then return address == "empty" end
      bySid[sid] = self:connect(address)
    end
  end

  local function read(sid, session)
    for _ = 1, 4 do
      local data, why = raw.receive(sid, 2048)
      if not data then
        if why ~= "empty" then close(sid, session, "Connection " .. tostring(why)) end
        return
      end
      if data == "" then return end
      -- A closing session is only drained.
      if not session.closing then self:input(session, data) end
    end
  end

  local function write(sid, session)
    if session.out[1] then
      local pending = table.concat(session.out)
      local sent, why = raw.send(sid, pending:sub(1, 8192))
      if not sent then return close(sid, session, "Connection " .. tostring(why)) end
      local rest = pending:sub(sent + 1)
      session.out, session.outBytes = { rest ~= "" and rest or nil }, #rest
    end
    -- A client which never reads cannot keep its slot.
    if session.closing and (not session.out[1] or now() - (session.closingAt or 0) > 10) then
      close(sid, session, "Closed")
    end
  end

  local timer, due
  local ok, err = pcall(function()
    while self.running do
      local time = now()
      if not timer or time >= due then
        timer, due = os.startTimer(0.25), time + 0.25
      end
      local event, a = os.pullEventRaw()
      if event == "terminate" then
        self.running = false
      elseif event == "trunkline_readable" and bySid[a] then
        read(a, bySid[a])
      elseif event == "trunkline_closed" and bySid[a] then
        -- Read what arrived first (a QUIT, usually).
        local session = bySid[a]
        read(a, session)
        if bySid[a] then close(a, session, "Connection closed") end
      else
        if event == "timer" and a == timer then
          timer = nil
          -- Poll everything, so that a dropped event delays a client by at most one tick of this loop.
          for sid, session in pairs(bySid) do read(sid, session) end
          self:tick()
        end
        if event == "trunkline_accept" or event == "timer" then
          if not accept() then self.running = false end
        end
      end
      for sid, session in pairs(bySid) do write(sid, session) end
    end
  end)

  -- Tell everyone, give the lines a moment to leave, and close.
  for _, session in pairs(self.sessions) do self:drop(session, "Server shutting down") end
  for sid, session in pairs(bySid) do write(sid, session) end
  for sid, session in pairs(bySid) do close(sid, session) end
  raw.close(listener)
  self.running = false
  if not ok then error(err, 0) end
  return true
end

--- What the server needs of a members client: challenge and verify answer later, from a task of their own which
-- ircserver.members returns as the second value. Run it beside Server:run.
function ircserver.members(client)
  local queue = {}
  local function later(job)
    queue[#queue + 1] = job
    os.queueEvent("trunkline_members_job")
  end
  local hooks = {
    has = function(name) return client:person(name) ~= nil end,
    active = function(name)
      local person = client:person(name)
      return person ~= nil and person.on == true
    end,
    challenge = function(name, done) later(function() done((client:challenge(name))) end) end,
    verify = function(name, server, nonce, proof, done)
      later(function()
        local person, code = client:verify(name, server, nonce, proof)
        done(person ~= nil, code)
      end)
    end,
  }
  local function work(server)
    local function guarded()
      local nextSync = 0
      while true do
        while queue[1] do table.remove(queue, 1)() end
        if os.clock() >= nextSync then
          if client:sync() then server:checkMembers() end
          nextSync = os.clock() + 15
        end
        if not queue[1] then
          local timer = os.startTimer(math.max(0.05, nextSync - os.clock()))
          repeat
            local event, id = os.pullEvent()
          until event == "trunkline_members_job" or (event == "timer" and id == timer) or queue[1]
        end
      end
    end
    local ok, err = pcall(guarded)
    if not ok then
      if err ~= "Terminated" and server.log then server.log:info("members: %s", tostring(err)) end
      -- The server itself decides when to stop.
      while true do os.pullEventRaw() end
    end
  end
  return hooks, work
end

--- Sessions of members who are suspended or gone are closed.
function Server:checkMembers()
  local members = self.config.members
  if not members then return end
  for _, session in pairs(self.sessions) do
    if session.member and not members.active(session.member) then
      self:drop(session, "Your account was suspended")
    end
  end
end

function Server:stop()
  self.running = false
end

--- Counts for status displays and tests.
function Server:stats()
  return { clients = count(self.sessions), channels = count(self.channels), accounts = count(self.accounts),
    registered = count(self.registered) }
end

return ircserver
