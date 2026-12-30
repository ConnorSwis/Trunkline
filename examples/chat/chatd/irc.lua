-- Trunkline: chat protocol client (docs/protocols/basics.md).
-- irc.new{...} gives a client which connects, logs in, tracks channels and reconnects. It runs as one
-- task of a net.scheduler, so programs stay responsive while it works. Text on the wire is UTF-8.
local net = require("trunkline.net")
local auth = require("trunkline.auth")

local irc = {}

irc.PORT = 6667
irc.MAX_LINE = 512          -- including CR LF
irc.MAX_TEXT = 380          -- message bytes per line, leaving room for the server's prefix
irc.MAX_CHUNKS = 6
irc.SERVICE = "irc"
irc.WAKE = "trunkline_irc_wake"

---------------------------------------------------------------------------- lines and names
--- {prefix?, nick?, user?, host?, command, params} or nil when the line is not IRC.
function irc.parse(line)
  if type(line) ~= "string" or line == "" or line:find("[%z\r\n]") then return nil end
  local message = { params = {} }
  local position = 1
  if line:sub(1, 1) == ":" then
    local prefix, after = line:match("^:([^ ]+) +()")
    if not prefix then return nil end
    message.prefix, position = prefix, after
    message.nick, message.user, message.host = prefix:match("^([^!@]+)!([^@]*)@(.*)$")
    message.nick = message.nick or prefix
  end
  local command, after = line:match("^([%a%d]+)()", position)
  if not command or (after <= #line and line:sub(after, after) ~= " ") then return nil end
  message.command = command:upper()
  position = after
  local params = message.params
  while true do
    position = line:find("[^ ]", position)
    if not position then break end
    if line:sub(position, position) == ":" or #params == 14 then
      params[#params + 1] = line:sub(position + (line:sub(position, position) == ":" and 1 or 0))
      break
    end
    local stop = line:find(" ", position, true) or (#line + 1)
    params[#params + 1] = line:sub(position, stop - 1)
    position = stop
  end
  return message
end

--- Cut to at most max bytes without splitting a UTF-8 character.
function irc.clip(text, max)
  if #text <= max then return text end
  local stop = max
  while stop > 0 do
    local byte = text:byte(stop + 1)
    if byte < 0x80 or byte >= 0xC0 then break end
    stop = stop - 1
  end
  return text:sub(1, stop)
end

--- One line without CR LF. middle is a list of parameters without spaces; trailing may contain them.
function irc.format(prefix, command, middle, trailing)
  local parts = {}
  if prefix then parts[1] = ":" .. prefix:gsub("[%z\r\n ]", "") end
  parts[#parts + 1] = command
  for _, value in ipairs(middle or {}) do
    value = tostring(value):gsub("[%z\r\n ]", "_"):gsub("^:", "_")
    parts[#parts + 1] = value == "" and "*" or value
  end
  if trailing then parts[#parts + 1] = ":" .. tostring(trailing):gsub("[%z\r\n]", " ") end
  return irc.clip(table.concat(parts, " "), irc.MAX_LINE - 2)
end

function irc.lower(name) return (name:lower()) end

function irc.validNick(nick)
  return type(nick) == "string" and #nick <= 16 and nick:match("^[%a_%[%]\\`^{}|][%w_%[%]\\`^{}|%-]*$") ~= nil
end

function irc.validChannel(name)
  return type(name) == "string" and #name >= 2 and #name <= 32 and name:sub(1, 1) == "#"
    and not name:find("[%z\1-\32,:\127]")
end

--- Split long text into pieces that fit a line, preferring spaces.
function irc.split(text, max)
  max = max or irc.MAX_TEXT
  local out = {}
  while #text > max do
    local piece = irc.clip(text, max)
    local space = piece:match("^.*() ")
    if space and space > max / 2 then piece = piece:sub(1, space - 1) end
    if piece == "" then piece = text:sub(1, max) end
    out[#out + 1] = piece
    text = text:sub(#piece + 1):gsub("^ ", "")
  end
  if text ~= "" then out[#out + 1] = text end
  return out
end

---------------------------------------------------------------------------- discovery
--- The places to try for a server: SRV _irc._stream.<domain>, else the name or address on port 6667.
-- An explicit port skips SRV. Returns a list of {host = address, port, name} or nil, code, message.
function irc.discover(server, port, options)
  if type(server) ~= "string" or server == "" then return nil, "invalid", "no server given" end
  if net.isAddress(server) then return { { host = server, port = port or irc.PORT, name = server } } end
  local dns = require("trunkline.dns")
  local out = {}
  if not port then
    local records, code, message = dns.srv("_irc._stream", server, options)
    if records then
      for _, rr in ipairs(records) do
        local address = dns.resolveHost(rr.d, options)
        if address then out[#out + 1] = { host = address, port = rr.port, name = rr.d } end
        if #out >= 4 then break end
      end
      if #out > 0 then return out end
    elseif code ~= "not_found" then
      return nil, code, message
    end
  end
  local address, code, message = dns.resolveHost(server, options)
  if not address then return nil, code, message end
  return { { host = address, port = port or irc.PORT, name = server } }
end

---------------------------------------------------------------------------- client
local Client = {}
Client.__index = Client

--- Options: server, port?, nick, password?, account? (defaults to nick), credential? (a saved
-- {salt, iterations, verifier, server}), serverPassword?, channels? (names or {name, key}), register?,
-- reconnect (true), pingInterval (30), pingTimeout (75), connectTimeout (10), maxBackoff (30),
-- onEvent(event).
function irc.new(options)
  assert(type(options) == "table", "options table expected")
  local self = setmetatable({
    server = options.server, port = options.port, nick = options.nick, wantedNick = options.nick,
    password = options.password, account = options.account, credential = options.credential,
    serverPassword = options.serverPassword, register = options.register,
    reconnect = options.reconnect ~= false,
    pingInterval = options.pingInterval or 30, pingTimeout = options.pingTimeout or 75,
    connectTimeout = options.connectTimeout or 10, maxBackoff = options.maxBackoff or 30,
    onEvent = options.onEvent,
    state = "disconnected", channels = {}, wanted = {}, queue = {}, events = {},
    attempts = 0, connections = 0, tokens = 8, tokensAt = os.clock(), stopped = false,
  }, Client)
  for _, entry in ipairs(options.channels or {}) do
    if type(entry) == "string" then entry = { entry } end
    if irc.validChannel(entry[1]) then self.wanted[irc.lower(entry[1])] = { name = entry[1], key = entry[2] } end
  end
  return self
end

function Client:wake()
  -- Coalesced while the connection loop is there to take the event.
  if not self.woken or not self.sid then
    self.woken = true
    os.queueEvent(irc.WAKE)
  end
end

function Client:emit(kind, fields)
  fields = fields or {}
  fields.type = kind
  local events = self.events
  events[#events + 1] = fields
  if #events > 200 then table.remove(events, 1) end
  if self.onEvent then self.onEvent(fields) end
  self:wake()
end

function Client:note(text, buffer, level)
  self:emit("note", { text = text, buffer = buffer, level = level or "info" })
end

-- Queue a line. urgent lines (PING, PONG) skip ahead and are not paced.
function Client:raw(line, urgent)
  if not self.sid then return nil, "closed", "not connected" end
  if #self.queue >= 64 then return nil, "rate_limited", "too many messages waiting to be sent" end
  if urgent then
    table.insert(self.queue, 1, { line, true })
  else
    self.queue[#self.queue + 1] = { line }
  end
  self:wake()
  return true
end

function Client:sendCommand(command, middle, trailing)
  return self:raw(irc.format(nil, command, middle, trailing))
end

-- Move paced lines into the output buffer and write as much as the socket takes.
function Client:_flush()
  local now = os.clock()
  self.tokens = math.min(8, self.tokens + (now - self.tokensAt) * 2)
  self.tokensAt = now
  local queue = self.queue
  while queue[1] and (queue[1][2] or self.tokens >= 1) do
    local entry = table.remove(queue, 1)
    if not entry[2] then self.tokens = self.tokens - 1 end
    self.out = self.out .. entry[1] .. "\r\n"
  end
  if self.out ~= "" then
    local sent, code = net.raw().send(self.sid, self.out:sub(1, 4096))
    if not sent then return nil, code end
    self.out = self.out:sub(sent + 1)
  end
  return true
end

-- One pass of non-blocking I/O: nil while the connection lives, else why it ended.
function Client:_pump()
  if self.drop then return self.drop end
  local ok, code = self:_flush()
  if not ok then return code end
  for _ = 1, 16 do
    local data, why = net.raw().receive(self.sid, 4096)
    if not data then
      if why == "empty" then break end
      return why or "closed"
    end
    if data == "" then break end
    self.input = self.input .. data
    while true do
      local at = self.input:find("\n", 1, true)
      if not at then break end
      local line = self.input:sub(1, at - 1):gsub("\r$", "")
      self.input = self.input:sub(at + 1)
      local message = #line <= irc.MAX_LINE and irc.parse(line)
      if message then
        self.heard = os.clock()
        self.pinged = false
        -- A line the server should not have sent must not end the connection.
        local handled, problem = pcall(self._message, self, message)
        if not handled then self:note("Ignored a line from the server: " .. tostring(problem), nil, "error") end
      end
      if self.drop then return self.drop end
    end
    if #self.input > 4 * irc.MAX_LINE then return "too_large" end
  end
  local quiet = os.clock() - self.heard
  if quiet > self.pingTimeout then return "timeout" end
  if quiet > self.pingInterval and not self.pinged then
    self.pinged = true
    self:raw("PING :keepalive", true)
  end
  ok, code = self:_flush()
  if not ok then return code end
  return nil
end

function Client:_register()
  if self.serverPassword then self:sendCommand("PASS", nil, self.serverPassword) end
  if self.password or self.credential then
    if not self.register then
      self:sendCommand("AUTH", { self.account or self.wantedNick })
      return
    end
  end
  self:_introduce()
end

function Client:_introduce()
  self:sendCommand("NICK", { self.nick })
  self:sendCommand("USER", { self.nick, "0", "*" }, self.nick)
end

-- A permanent failure: stop reconnecting and say why.
function Client:_refuse(code, message)
  self.reconnect = false
  self.failure = { code = code, message = message }
  self.drop = code
end

function Client:_challenge(message)
  local salt, iterations, nonce = message.params[1], tonumber(message.params[2]), message.params[3]
  local serverName = message.prefix
  local account = self.account or self.wantedNick
  if not (salt and iterations and nonce and serverName) or #salt % 2 ~= 0 or not salt:match("^%x+$") then
    return self:_refuse("invalid", "bad login challenge")
  end
  local credential = self.credential
  if credential and credential.server and credential.server ~= serverName then
    return self:_refuse("denied", "server name changed from " .. credential.server .. " to " .. serverName
      .. "; save the login again if you trust it")
  end
  local verifier
  if credential and credential.salt == salt and credential.iterations == iterations then
    verifier = trunkline.crypto.fromHex(credential.verifier)
  elseif self.password then
    local code, why
    verifier, code, why = auth.verifier(self.password, trunkline.crypto.fromHex(salt), iterations)
    if not verifier then return self:_refuse(code, why) end
  else
    return self:_refuse("denied", "the saved login no longer matches; give the password again")
  end
  self.proven = { salt = salt, iterations = iterations, verifier = trunkline.crypto.toHex(verifier),
    server = serverName }
  local proof = auth.proof(verifier, irc.SERVICE, serverName, account, nonce)
  self:sendCommand("AUTHPROOF", { trunkline.crypto.toHex(proof) })
end

--- Register the current nick as an account (or change its password).
function Client:registerAccount(password)
  if self.state ~= "ready" then return nil, "closed", "not connected" end
  if type(password) ~= "string" or #password < 4 or #password > 128 then
    return nil, "invalid", "use a password of 4 to 128 characters"
  end
  local record, code, message = auth.register(password)
  if not record then return nil, code, message end
  self.pending = { password = password, account = self.nick,
    credential = { salt = record.salt, iterations = record.iterations, verifier = record.verifier,
      server = self.serverName } }
  return self:sendCommand("REGISTER", { record.iterations, record.salt, record.verifier })
end

--- Log in on an open connection.
function Client:login(password, account)
  if not self.sid then return nil, "closed", "not connected" end
  self.previous = { password = self.password, account = self.account, credential = self.credential }
  self.password, self.account, self.credential = password, account or self.account or self.nick, nil
  return self:sendCommand("AUTH", { self.account })
end

---------------------------------------------------------------------------- incoming
function Client:_channel(name)
  return self.channels[irc.lower(name or "")]
end

function Client:_isMe(nick)
  return nick and irc.lower(nick) == irc.lower(self.nick)
end

local function member(channel, nick)
  return channel.members[irc.lower(nick)]
end

function Client:_modes(channel, message)
  local flags = message.params[2] or ""
  local argument, adding = 3, true
  for flag in flags:gmatch(".") do
    if flag == "+" then adding = true
    elseif flag == "-" then adding = false
    elseif flag == "o" or flag == "v" then
      local who = member(channel, message.params[argument] or "")
      argument = argument + 1
      if who then
        if flag == "o" then who.op = adding else who.voice = adding end
      end
    elseif flag == "b" or (flag == "k") or (flag == "l" and adding) then
      if flag == "k" then
        local wanted = self.wanted[irc.lower(channel.name)]
        if wanted then wanted.key = adding and message.params[argument] or nil end
      end
      argument = argument + 1
      if flag ~= "b" then channel.modes[flag] = adding or nil end
    else
      channel.modes[flag] = adding or nil
    end
  end
end

local quiet = { ["001"] = true, ["002"] = true, ["003"] = true, ["004"] = true, ["329"] = true }

local handlers = {}

function handlers.PING(self, message)
  self:raw(irc.format(nil, "PONG", nil, message.params[1] or ""), true)
end

function handlers.PONG() end

function handlers.ERROR(self, message)
  self:note("Server: " .. (message.params[1] or "error"), nil, "error")
end

function handlers.AUTHCHALLENGE(self, message)
  self:_challenge(message)
end

handlers["900"] = function(self, message)
  self.loggedIn = message.params[2]
  self.account = self.loggedIn or self.account
  local pending = self.pending
  if pending then
    self.password, self.credential, self.register, self.pending = pending.password, pending.credential, nil, nil
  elseif self.proven then
    self.credential = self.proven
  end
  self:emit("login", { account = self.loggedIn, text = message.params[#message.params] })
  if self.state == "registering" and not self.introduced then
    self.introduced = true
    self:_introduce()
  end
end

handlers["904"] = function(self, message)
  local text = message.params[#message.params]
  self.pending = nil
  local previous = self.previous
  if previous and self.state == "ready" then
    -- A mistyped /login must not spoil the next reconnect.
    self.password, self.account, self.credential = previous.password, previous.account, previous.credential
    self.previous = nil
  end
  self:emit("error", { code = "denied", text = "Login failed: " .. text })
  if self.state == "registering" then self:_refuse("denied", "login failed: " .. text) end
end

handlers["464"] = function(self, message)
  self:emit("error", { code = "denied", text = message.params[#message.params] })
  if self.state == "registering" then self:_refuse("denied", "wrong server password") end
end

local function nickRefused(self, message)
  local text = message.params[#message.params]
  self:emit("error", { code = "in_use", numeric = message.command, text = text })
  if self.state ~= "registering" then return end
  self.nickTries = (self.nickTries or 0) + 1
  -- A new account must get the nick asked for, not a variation of it.
  if message.command == "432" or self.register or self.nickTries > 3 then
    return self:_refuse("in_use", "cannot use the nick " .. self.wantedNick .. ": " .. text)
  end
  self.nick = irc.clip(self.wantedNick, 15 - self.nickTries + 1) .. ("_"):rep(self.nickTries)
  self:sendCommand("NICK", { self.nick })
end
handlers["432"] = nickRefused
handlers["433"] = nickRefused

handlers["001"] = function(self, message)
  self.nick = message.params[1] or self.nick
  self.serverName = message.prefix
  self.state = "ready"
  self.attempts = 0
  self.connections = self.connections + 1
  if self.register and self.password then
    self:registerAccount(self.password)
  end
  local names = {}
  for key in pairs(self.wanted) do names[#names + 1] = key end
  table.sort(names)
  for _, key in ipairs(names) do
    local wanted = self.wanted[key]
    self:sendCommand("JOIN", { wanted.name, wanted.key })
  end
  self:emit("ready", { server = self.serverName, text = message.params[#message.params] })
end

function handlers.JOIN(self, message)
  local name = message.params[1]
  if not (name and message.nick) then return end
  local key = irc.lower(name)
  if self:_isMe(message.nick) then
    self.channels[key] = { name = name, members = {}, modes = {} }
    self.wanted[key] = self.wanted[key] or { name = name }
    self.wanted[key].name = name
    if self.joinKeys and self.joinKeys[key] then self.wanted[key].key = self.joinKeys[key] end
  end
  local channel = self.channels[key]
  if not channel then return end
  channel.members[irc.lower(message.nick)] = { nick = message.nick }
  self:emit("join", { buffer = name, nick = message.nick, account = message.user })
end

local function leave(self, name, nick)
  local key = irc.lower(name)
  local channel = self.channels[key]
  if not channel then return end
  if self:_isMe(nick) then
    self.channels[key] = nil
    self.wanted[key] = nil
  else
    channel.members[irc.lower(nick)] = nil
  end
end

function handlers.PART(self, message)
  local name = message.params[1]
  if not (name and message.nick) then return end
  leave(self, name, message.nick)
  self:emit("part", { buffer = name, nick = message.nick, text = message.params[2], me = self:_isMe(message.nick) })
end

function handlers.KICK(self, message)
  local name, nick = message.params[1], message.params[2]
  if not (name and nick) then return end
  local me = self:_isMe(nick)
  leave(self, name, nick)
  self:emit("kick", { buffer = name, nick = nick, by = message.nick, text = message.params[3], me = me })
end

function handlers.QUIT(self, message)
  local key = irc.lower(message.nick or "")
  local buffers = {}
  for _, channel in pairs(self.channels) do
    if channel.members[key] then
      channel.members[key] = nil
      buffers[#buffers + 1] = channel.name
    end
  end
  self:emit("quit", { nick = message.nick, text = message.params[1], buffers = buffers })
end

function handlers.NICK(self, message)
  local new = message.params[1]
  if not new or not message.nick then return end
  local me = self:_isMe(message.nick)
  local buffers = {}
  for _, channel in pairs(self.channels) do
    local entry = member(channel, message.nick)
    if entry then
      channel.members[irc.lower(message.nick)] = nil
      entry.nick = new
      channel.members[irc.lower(new)] = entry
      buffers[#buffers + 1] = channel.name
    end
  end
  if me then self.nick, self.wantedNick = new, new end
  self:emit("nick", { nick = message.nick, new = new, buffers = buffers, me = me })
end

local function chat(kind)
  return function(self, message)
    local target, text = message.params[1], message.params[2]
    if not target or not text or not message.nick then return end
    local action = text:match("^\1ACTION (.-)\1?$")
    local buffer = target
    if target:sub(1, 1) ~= "#" then buffer = message.user and message.nick or nil end
    self:emit(kind, { buffer = buffer, nick = message.nick, target = target, text = action or text,
      action = action ~= nil, private = target:sub(1, 1) ~= "#", server = message.user == nil })
  end
end
handlers.PRIVMSG = chat("message")
handlers.NOTICE = chat("notice")

function handlers.TOPIC(self, message)
  local channel = self:_channel(message.params[1])
  if channel then channel.topic = message.params[2] ~= "" and message.params[2] or nil end
  self:emit("topic", { buffer = message.params[1], nick = message.nick, text = message.params[2] or "" })
end

handlers["331"] = function(self, message)
  self:emit("note", { buffer = message.params[2], text = "No topic set", level = "info" })
end

handlers["332"] = function(self, message)
  local channel = self:_channel(message.params[2])
  if channel then channel.topic = message.params[3] end
  self:emit("topic", { buffer = message.params[2], text = message.params[3] or "" })
end

function handlers.MODE(self, message)
  local channel = self:_channel(message.params[1])
  if channel then self:_modes(channel, message) end
  self:emit("mode", { buffer = message.params[1], nick = message.nick,
    text = table.concat(message.params, " ", 2) })
end

handlers["353"] = function(self, message)
  local channel = self:_channel(message.params[3])
  local list = message.params[4] or ""
  if channel then
    for entry in list:gmatch("%S+") do
      local mark, nick = entry:match("^([@+]?)(.+)$")
      channel.members[irc.lower(nick)] = { nick = nick, op = mark == "@", voice = mark == "+" }
    end
  end
  self:emit("names", { buffer = message.params[3], text = list })
end

handlers["366"] = function(self, message)
  self:emit("namesEnd", { buffer = message.params[2] })
end

function handlers.INVITE(self, message)
  self:emit("invite", { nick = message.nick, channel = message.params[2] })
end

function Client:_message(message)
  local handler = handlers[message.command]
  if handler then return handler(self, message) end
  if message.command:match("^%d%d%d$") then
    local params = {}
    for i = 2, #message.params do params[#params + 1] = message.params[i] end
    local numeric = tonumber(message.command)
    local problem = numeric >= 400 and numeric < 600 and numeric ~= 422
    local buffer
    for _, value in ipairs(params) do
      if self:_channel(value) then
        buffer = value
        break
      end
    end
    self:emit("numeric", { numeric = message.command, params = params, buffer = buffer, problem = problem,
      quiet = quiet[message.command], text = table.concat(params, " ") })
  end
end

---------------------------------------------------------------------------- connection task
local function sleep(self, seconds)
  net.wait(function()
    if self.stopped or self.retryNow then return true end
    return false
  end, seconds)
  self.retryNow = false
end

function Client:_session()
  self.state = "connecting"
  self.drop = nil
  self:emit("state", { state = "connecting" })
  local places, code, message = irc.discover(self.server, self.port)
  if not places then return code, message end
  local conn
  for _, place in ipairs(places) do
    conn, code, message = net.connect(place.host, place.port, self.connectTimeout)
    if conn then
      self.address, self.boundPort = place.host, place.port
      break
    end
  end
  if not conn then return code, message end
  if self.stopped then
    conn:close()
    return "closed", "stopped"
  end
  self.sid, self.input, self.out, self.queue = conn.sid, "", "", {}
  self.state, self.heard, self.pinged = "registering", os.clock(), false
  self.introduced, self.nickTries, self.loggedIn, self.pending = false, 0, nil, nil
  self.nick = self.wantedNick
  self.tokens, self.tokensAt = 8, os.clock()
  self:_register()

  local reason = net.wait(function()
    self.woken = false
    local why = self:_pump()
    if why then return true, why end
    if self.stopped and ((#self.queue == 0 and self.out == "") or os.clock() - (self.stoppedAt or 0) > 3) then
      return true, "closed"
    end
    return false
  end)
  self.sid = nil
  conn:close()
  return reason, reason == "timeout" and "no answer from the server" or "the connection ended"
end

--- The connection task: connect, stay connected, reconnect with backoff until quit() or a refusal.
function Client:run()
  while not self.stopped do
    local code, message = self:_session()
    self.channels, self.state = {}, "disconnected"
    if self.stopped then break end
    if self.failure then
      self:emit("failed", { code = self.failure.code, text = self.failure.message })
      return nil, self.failure.code, self.failure.message
    end
    self:emit("disconnected", { code = code, text = message })
    if not self.reconnect then return nil, code, message end
    self.attempts = self.attempts + 1
    local delay = math.min(self.maxBackoff, 2 ^ math.min(self.attempts - 1, 6))
    delay = delay + delay * math.random() * 0.25
    self:emit("waiting", { delay = delay, attempt = self.attempts })
    sleep(self, delay)
  end
  self.state = "disconnected"
  self:emit("stopped", {})
  return true
end

--- Say goodbye and end run().
function Client:quit(reason)
  self.reconnect = false
  if self.sid then self:raw(irc.format(nil, "QUIT", nil, reason or "Leaving"), true) end
  self.stopped, self.stoppedAt = true, os.clock()
  self:wake()
end

--- Allow run() to be called again after quit() or a refusal.
function Client:reset()
  self.stopped, self.failure, self.reconnect, self.attempts = false, nil, true, 0
end

--- Do not wait out the backoff (or drop the current connection and dial again).
function Client:reconnectNow()
  self.reconnect, self.stopped = true, false
  self.failure = nil
  if self.sid then self.drop = "closed" end
  self.retryNow = true
  self:wake()
end

--- Wait (inside a scheduler task or a plain program which also runs the client) for an event matching
-- kind and predicate. Events are looked for from self.cursor on. Returns the event or nil, "timeout".
function Client:expect(kind, predicate, timeout)
  self.seen = self.seen or setmetatable({}, { __mode = "k" })
  return net.wait(function()
    for _, event in ipairs(self.events) do
      if not self.seen[event] and event.type == kind and (not predicate or predicate(event)) then
        self.seen[event] = true
        return true, event
      end
    end
    return false
  end, timeout or 15)
end

---------------------------------------------------------------------------- commands
function Client:say(target, text, notice)
  if self.state ~= "ready" then return nil, "closed", "not connected; wait or type /reconnect" end
  local pieces = irc.split(text)
  if #pieces > irc.MAX_CHUNKS then return nil, "too_large", "that message is too long" end
  for _, piece in ipairs(pieces) do
    local ok, code, message = self:sendCommand(notice and "NOTICE" or "PRIVMSG", { target }, piece)
    if not ok then return nil, code, message end
    self:emit(notice and "notice" or "message", { buffer = target, nick = self.nick, target = target,
      text = piece, mine = true, private = target:sub(1, 1) ~= "#" })
  end
  return true
end

function Client:action(target, text)
  if self.state ~= "ready" then return nil, "closed", "not connected; wait or type /reconnect" end
  text = irc.clip(text, irc.MAX_TEXT)
  local ok, code, message = self:sendCommand("PRIVMSG", { target }, "\1ACTION " .. text .. "\1")
  if not ok then return nil, code, message end
  self:emit("message", { buffer = target, nick = self.nick, target = target, text = text, mine = true,
    action = true, private = target:sub(1, 1) ~= "#" })
  return true
end

function Client:join(name, key)
  if name:sub(1, 1) ~= "#" then name = "#" .. name end
  if not irc.validChannel(name) then return nil, "invalid", "bad channel name" end
  local lower = irc.lower(name)
  self.joinKeys = self.joinKeys or {}
  self.joinKeys[lower] = key
  if self.state ~= "ready" then
    self.wanted[lower] = { name = name, key = key }
    return true
  end
  return self:sendCommand("JOIN", { name, key })
end

function Client:part(name, reason)
  self.wanted[irc.lower(name)] = nil
  if self.state ~= "ready" then return true end
  return self:sendCommand("PART", { name }, reason)
end

return irc
