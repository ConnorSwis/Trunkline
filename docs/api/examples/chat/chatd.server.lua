---@meta chatd.server
--- Not part of the mod: this module is in `examples/chat/`. With the folder in `/pkg/chat`, set
--- `package.path = "/pkg/chat/?.lua;" .. package.path` before `require("chatd.server")`.
---
--- On: computer, turtle
---
--- A chat server speaking IRC lines. The program `ircd` uses it.
--- It takes CAP, PASS, NICK, USER, REGISTER, AUTH, AUTHPROOF, OPER, KILL, PING, PONG, QUIT, MOTD, AWAY, JOIN, PART,
--- PRIVMSG, NOTICE, TOPIC, NAMES, LIST, WHO, WHOIS, INVITE, KICK, MODE (`i m n s t o v b k l`) and
--- `CHANNEL REGISTER|DROP`. The stream format is on the wire formats page.

--- Makes servers, and matches ban masks.
---@class chatd.server
---@field defaults table  The value of every setting which a configuration leaves out.
local ircserver = {}

--- Glob match with `*` and `?`, ignoring case.
--- ```lua
--- print(require("chatd.server").matches("*!*@10.0.*", "bee!bee@10.0.0.7"))
--- ```
---@param mask string
---@param text string
---@return boolean matches
function ircserver.matches(mask, text) end

--- A ban mask completed to `nick!account@address`; nil when it is not a mask.
--- ```lua
--- local server = require("chatd.server")
--- print(server.mask("griefer"), server.mask("10.0.*"))
--- ```
---@param text string  A nick, part of a mask, or an address; at most 64 bytes.
---@return string? mask
function ircserver.mask(text) end

--- A server with its accounts and registered channels loaded. Nothing listens until `run`.
--- Fails: invalid, too_large
--- ```lua
--- local server = require("chatd.server").new({ name = "farm.chat", data = "/srv/farmchat" })
--- print(server:stats().accounts)
--- ```
---@param config chatd.server.ServerOptions
---@return chatd.server.Server? server
---@return string? code
---@return string? message
function ircserver.new(config) end

--- Lets the accounts of a members service log in. Returns the hooks for `config.members` and a function to run
--- beside `Server:run`.
---@param client table  A members client.
---@return chatd.server.MemberHooks hooks
---@return function work  Called with the server; it does not return.
function ircserver.members(client) end

--- A server's settings. Each one left out has the value in `ircserver.defaults`.
---@class chatd.server.ServerOptions
---@field name? string  Server name. Default "irc.local".
---@field port? integer  Default 6667.
---@field data? string  Folder. Default "/srv/ircd".
---@field quota? integer  Bytes on disk. Default 196608.
---@field motd? string  Message of the day. Missing: none.
---@field password? table  Server password as `{iterations, salt, verifier}`. Missing: open.
---@field opers? table  Operators by name, each like `password`. Default none.
---@field log? table  Object with `info` and `error`. Default none.
---@field members? chatd.server.MemberHooks  Default none.
---@field maxClients? integer  Default 40.
---@field maxPerAddress? integer  Default 4.
---@field maxChannels? integer  Default 64.
---@field maxChannelsPerUser? integer  Default 10.
---@field maxAccounts? integer  Default 200.
---@field maxRegisteredChannels? integer  Default 48.
---@field maxChannelsPerFounder? integer  Default 5.
---@field maxBans? integer  Default 32.
---@field maxAccess? integer  Default 32.
---@field maxSendQueue? integer  Bytes waiting for one client. Default 49152.
---@field maxInputLines? integer  Default 30.
---@field floodBurst? number  Lines at once. Default 12.
---@field floodRate? number  Lines per second. Default 3.
---@field pingInterval? number  Seconds. Default 45.
---@field pingTimeout? number  Seconds. Default 100.
---@field registrationTimeout? number  Seconds. Default 40.
---@field authAttempts? integer  Failures per address per minute. Default 6.
---@field registrationsPerHour? integer  New accounts per address. Default 5.

--- A running or ready server.
--- Probe: require("chatd.server").new({ data = "/srv/probe" })
---@class chatd.server.Server
---@field config table  Settings, with the defaults filled in.
---@field log? table  Missing without one.
---@field sessions table<integer, chatd.server.Session>
---@field nicks table<string, chatd.server.Session>  By lower case nick.
---@field channels table<string, table>
---@field failures table
---@field registrations table
---@field nextId integer
---@field created integer  Seconds since 1970.
---@field store table  Storage of accounts and channels.
---@field accounts table
---@field registered table  Registered channels.
---@field running? boolean  Missing before `run`.
local Server = {}

---@private
function Server:info(message, ...) end

---@private
function Server:_restore(record) end

---@private
function Server:_record(channel) end

---@private
function Server:_save(which) end

---@private
function Server:_persist(channel) end

---@private
function Server:_queue(session, line) end

---@private
function Server:_send(session, command, middle, trailing) end

---@private
function Server:_numeric(session, numeric, middle, trailing) end

---@private
function Server:_toChannel(channel, line, except) end

---@private
function Server:_toPeers(session, line, includeSelf) end

--- A new client. Use it, `input`, `process` and `tick` to serve over something other than `run`.
--- ```lua
--- local server = require("chatd.server").new({ data = "/srv/test" })
--- local session = server:connect("10.0.0.9")
--- server:input(session, "NICK ann\r\nUSER ann 0 * :Ann\r\n")
--- print(session.out[1])
--- ```
---@param address string  The client's address.
---@return chatd.server.Session session  Lines to send are in `session.out`.
function Server:connect(address) end

---@private
function Server:_detach(session, reason) end

--- Ends a session with an ERROR line; what is queued is still written.
---@param session chatd.server.Session
---@param reason string
function Server:drop(session, reason) end

--- The connection is gone: forgets the session.
---@param session chatd.server.Session
---@param reason? string  Default "Connection closed".
function Server:remove(session, reason) end

--- Bytes from a client. Bad lines are answered or ignored.
---@param session chatd.server.Session
---@param data string
function Server:input(session, data) end

--- Handles waiting lines as far as the flood limit allows.
---@param session chatd.server.Session
function Server:process(session) end

--- Pings, timeouts and waiting lines. Call a few times a second.
function Server:tick() end

---@private
function Server:_command(session, message) end

---@private
function Server:_passwordOk(record, password) end

---@private
function Server:_lockedOut(session) end

---@private
function Server:_tryAgain(session, command) end

---@private
function Server:_admitted(session) end

---@private
function Server:_welcome(session) end

---@private
function Server:_motd(session) end

---@private
function Server:_loggedIn(session, account, text) end

---@private
function Server:_authFailed(session) end

---@private
function Server:_lookup(session, name) end

---@private
function Server:_access(channel, session) end

---@private
function Server:_applyAccess(session, channel) end

---@private
function Server:_banned(channel, session) end

---@private
function Server:_names(session, channel) end

---@private
function Server:_join(session, name, key) end

---@private
function Server:_leave(session, channel) end

---@private
function Server:_message(session, params, command) end

---@private
function Server:_remember(channel, target, flag, adding) end

--- Listens and serves until `stop` or terminate.
--- Fails: in_use, limit, invalid
--- ```lua serves
--- assert(require("chatd.server").new({ data = "/srv/chat" })):run()
--- ```
---@async
---@param onReady? function  Called once it listens. Default none.
---@return true? ok
---@return string? code
---@return string? message
function Server:run(onReady) end

--- Closes the sessions of members who are suspended or gone.
function Server:checkMembers() end

--- Ends `run`.
function Server:stop() end

--- Counts for a status display.
---@return chatd.server.Stats stats
function Server:stats() end

--- One client.
--- Example: { id = 1, address = "10.0.1.10", nick = "ann", user = "ann", realname = "ann", welcomed = true, tokens = 12, out = {}, channels = {} }
---@class chatd.server.Session
---@field id integer
---@field address string
---@field nick? string  Missing before NICK.
---@field user? string  Missing before USER.
---@field realname? string  Missing before USER.
---@field welcomed? boolean  Missing before registration.
---@field tokens number  Flood budget.
---@field out string[]  Lines to send.
---@field channels table  Channels joined.

--- Counts.
--- Example: { clients = 0, channels = 0, accounts = 0, registered = 0 }
---@class chatd.server.Stats
---@field clients integer
---@field channels integer
---@field accounts integer
---@field registered integer

--- What a server asks of a members service.
--- No example: they are functions.
---@class chatd.server.MemberHooks
---@field has function  Given a name.
---@field active function  Given a name.
---@field challenge function  Given a name and a callback.
---@field verify function  Given name, server, nonce, proof and a callback.

return ircserver
