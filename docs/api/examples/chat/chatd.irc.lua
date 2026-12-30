---@meta chatd.irc
--- Not part of the mod: this module is in `examples/chat/`. With the folder in `/pkg/chat`, set
--- `package.path = "/pkg/chat/?.lua;" .. package.path` before `require("chatd.irc")`.
---
--- On: computer, turtle
---
--- A chat client and the line format of the chat protocol. Text on the wire is UTF-8.
--- The stream format is on the wire formats page.

--- Lines, names, discovery and the client.
---@class chatd.irc
---@field PORT integer  6667.
---@field MAX_LINE integer  Bytes with CR LF, 512.
---@field MAX_TEXT integer  Message bytes per line, 380.
---@field MAX_CHUNKS integer  Lines one message may be split into, 6.
---@field SERVICE string  "irc", used in the login proof.
---@field WAKE string  Name of the client's own wake event.
local irc = {}

--- Reads one line without CR LF.
--- ```lua
--- local message = require("chatd.irc").parse(":bee!-@10.0.0.2 PRIVMSG #hive :honey is ready")
--- print(message.nick, message.command, message.params[2])
--- ```
---@param line string
---@return chatd.irc.Message? message  nil when it is not a chat line.
function irc.parse(line) end

--- Cuts to at most `max` bytes without splitting a character.
---@param text string
---@param max integer
---@return string text
function irc.clip(text, max) end

--- Builds a line without CR LF.
--- ```lua
--- print(require("chatd.irc").format(nil, "PRIVMSG", { "#farm" }, "dinner"))
--- ```
---@param prefix string|nil
---@param command string
---@param middle? string[]  Parameters without spaces. Default none.
---@param trailing? string  Last parameter, spaces allowed. Omitted: none.
---@return string line
function irc.format(prefix, command, middle, trailing) end

--- A name in lower case, for comparing.
---@param name string
---@return string lower
function irc.lower(name) end

--- Whether a nickname is allowed: 1 to 16 characters.
--- ```lua
--- print(require("chatd.irc").validNick("rail_master"))
--- ```
---@param nick string
---@return boolean valid
function irc.validNick(nick) end

--- Whether a channel name is allowed: `#` and up to 31 more.
---@param name string
---@return boolean valid
function irc.validChannel(name) end

--- Splits long text into pieces, at spaces where it can.
---@param text string
---@param max? integer  Bytes per piece. Default 380.
---@return string[] pieces
function irc.split(text, max) end

--- Where to connect for a server name: SRV `_irc._stream.<name>`, else port 6667.
--- Fails: invalid, not_found, unreachable, timeout, refused
--- ```lua
--- local places = assert(require("chatd.irc").discover("10.0.0.2"))
--- print(places[1].host, places[1].port)
--- ```
---@async
---@param server string  Name or address.
---@param port? integer  Skips the SRV lookup. Omitted: looked up.
---@param options? trunkline.dns.ResolveOptions  Default: every field's own default.
---@return chatd.irc.Place[]? places
---@return string? code
---@return string? message
function irc.discover(server, port, options) end

--- A client. It connects when `run` is called, stays connected and reconnects.
--- ```lua norun: needs a chat server
--- local irc = require("chatd.irc")
--- local bot = irc.new({ server = "chat.craft", nick = "lamp", channels = { "#base" } })
--- bot.onEvent = function(e)
---   if e.type == "message" and not e.mine and e.text == "light" then redstone.setOutput("top", true) end
--- end
--- bot:run()
--- ```
---@param options chatd.irc.ClientOptions
---@return chatd.irc.Client client
function irc.new(options) end

--- For `irc.new`.
---@class chatd.irc.ClientOptions
---@field server string  Name or address.
---@field port? integer  Default: looked up, else 6667.
---@field nick string
---@field password? string  Logs in to the account. Missing: no login.
---@field account? string  Default: the nick.
---@field credential? chatd.irc.Credential  Saved login used instead of the password. Missing: none.
---@field serverPassword? string  Missing on an open server.
---@field channels? table[]|string[]  Names or `{name, key}`. Default none.
---@field register? boolean  Register the nick as an account. Default false.
---@field reconnect? boolean  Default true.
---@field pingInterval? number  Seconds of silence before a ping. Default 30.
---@field pingTimeout? number  Seconds of silence before giving up. Default 75.
---@field connectTimeout? number  Seconds. Default 10.
---@field maxBackoff? number  Longest wait between tries, seconds. Default 30.
---@field onEvent? function  Given each event. Default none.

--- A client's state and commands. Commands queue lines which `run` sends.
--- Probe: require("chatd.irc").new({ server = "10.0.0.2", nick = "probe" })
---@class chatd.irc.Client
---@field server string
---@field sid? integer  Socket of the `trunkline` global. Missing while not connected.
---@field port? integer  Missing: looked up.
---@field nick string  The name in use.
---@field wantedNick string
---@field password? string  Missing without one.
---@field account? string  Missing without one.
---@field credential? chatd.irc.Credential  Missing without one.
---@field serverPassword? string  Missing without one.
---@field register? boolean  Missing when not asked for.
---@field reconnect boolean
---@field pingInterval number
---@field pingTimeout number
---@field connectTimeout number
---@field maxBackoff number
---@field onEvent? function  Missing until set.
---@field state "disconnected"|"connecting"|"registering"|"ready"
---@field channels table<string, chatd.irc.Channel>  By lower case name.
---@field wanted table<string, table>  Channels to join again.
---@field private queue table
---@field events chatd.irc.Event[]  The last 200.
---@field attempts integer
---@field connections integer
---@field private tokens number
---@field private tokensAt number
---@field private stopped boolean
local Client = {}

---@private
function Client:wake() end

---@private
function Client:emit(kind, fields) end

---@private
function Client:note(text, buffer, level) end

--- Queues a line as it is.
--- Fails: closed, rate_limited
---@param line string  Without CR LF.
---@param urgent? boolean  Skips the queue and the pacing. Default false.
---@return true? ok
---@return string? code
---@return string? message
function Client:raw(line, urgent) end

--- Queues a command.
--- Fails: closed, rate_limited
---@param command string
---@param middle? string[]  Default none.
---@param trailing? string  Omitted: none.
---@return true? ok
---@return string? code
---@return string? message
function Client:sendCommand(command, middle, trailing) end

---@private
function Client:_flush() end

---@private
function Client:_pump() end

---@private
function Client:_register() end

---@private
function Client:_introduce() end

---@private
function Client:_refuse(code, message) end

---@private
function Client:_challenge(message) end

--- Makes the current nick an account, or changes its password.
--- Fails: closed, invalid, rate_limited
---@param password string  4 to 128 characters.
---@return true? ok
---@return string? code
---@return string? message
function Client:registerAccount(password) end

--- Logs in on the open connection.
--- Fails: closed, rate_limited
---@param password string
---@param account? string  Default: the current account or nick.
---@return true? ok
---@return string? code
---@return string? message
function Client:login(password, account) end

---@private
function Client:_channel(name) end

---@private
function Client:_isMe(nick) end

---@private
function Client:_modes(channel, message) end

---@private
function Client:_message(message) end

---@private
function Client:_session() end

--- Connects and stays connected until `quit` or a refusal. It waits all that time, so run it beside your own
--- work with `parallel` or a `net.scheduler`.
---@async
---@return true? ok
---@return string? code
---@return string? message
function Client:run() end

--- Says goodbye and ends `run`.
---@param reason? string  Default "Leaving".
function Client:quit(reason) end

--- Lets `run` be called again.
function Client:reset() end

--- Connects again now.
function Client:reconnectNow() end

--- Waits for an event not yet seen.
--- Fails: timeout
---@async
---@param kind string  Event type.
---@param predicate? function  Given the event. Omitted: any.
---@param timeout? number  Seconds. Default 15.
---@return chatd.irc.Event? event
---@return string? code
function Client:expect(kind, predicate, timeout) end

--- Says text to a channel or a nick.
--- Fails: closed, too_large, rate_limited
---@param target string
---@param text string
---@param notice? boolean  Send as a notice. Default false.
---@return true? ok
---@return string? code
---@return string? message
function Client:say(target, text, notice) end

--- An action line, as `/me`.
--- Fails: closed, rate_limited
---@param target string
---@param text string
---@return true? ok
---@return string? code
---@return string? message
function Client:action(target, text) end

--- Joins a channel, now or when connected.
--- Fails: invalid, rate_limited
---@param name string  `#` is added if missing.
---@param key? string  Omitted: none.
---@return true? ok
---@return string? code
---@return string? message
function Client:join(name, key) end

--- Leaves a channel.
--- Fails: rate_limited
---@param name string
---@param reason? string  Omitted: none.
---@return true? ok
---@return string? code
---@return string? message
function Client:part(name, reason) end

--- A parsed line.
--- Example: { prefix = "ann!-@10.0.0.2", nick = "ann", user = "-", host = "10.0.0.2", command = "PRIVMSG", params = { "#farm", "wheat is ripe" } }
---@class chatd.irc.Message
---@field prefix? string  Missing in a client's line.
---@field nick? string  Missing without a prefix.
---@field user? string  Missing unless the prefix has `!`.
---@field host? string  Missing unless the prefix has `!`.
---@field command string  Upper case or a number.
---@field params string[]

--- A place to connect.
--- Example: { host = "10.0.1.10", port = 6667, name = "arcade.craft" }
---@class chatd.irc.Place
---@field host string  Address.
---@field port integer
---@field name string  Name asked for.

--- A saved login.
--- Example: { server = "arcade.craft", salt = "a883b64d805129c3196df955df7a1839", iterations = 10000, verifier = "905e84da134d971d029d0959d82a99c49ec0384cb0348a54f8328ce5cd721031" }
---@class chatd.irc.Credential
---@field salt string  Hex.
---@field iterations integer
---@field verifier string  Hex; as good as the password for this server.
---@field server? string  Server name it belongs to. Missing: not checked.

--- A joined channel.
--- Example: { name = "#farm", modes = {}, members = { ann = { nick = "ann", voice = false, op = true } } }
---@class chatd.irc.Channel
---@field name string
---@field topic? string  Missing without one.
---@field modes table<string, boolean>
---@field members table<string, chatd.irc.Member>  By lower case nick.

--- Someone in a channel.
--- Example: { nick = "ann", voice = false, op = true }
---@class chatd.irc.Member
---@field nick string
---@field op? boolean  Missing when not known.
---@field voice? boolean  Missing when not known.

--- What the client reports. `type` is `state`, `ready`, `message`, `notice`, `join`, `part`, `kick`, `quit`, `nick`,
--- `topic`, `mode`, `names`, `namesEnd`, `invite`, `numeric`, `note`, `error`, `login`, `disconnected`, `waiting`,
--- `failed` or `stopped`.
--- Example: { type = "message", buffer = "#farm", nick = "ann", target = "#farm", text = "wheat is ripe", mine = true, private = false }
---@class chatd.irc.Event
---@field type string
---@field buffer? string  Channel or nick to show it under. Missing when it belongs nowhere.
---@field nick? string  Who did it. Missing when nobody did.
---@field target? string  Missing except on messages and notices.
---@field text? string  Missing on some types.
---@field mine? boolean  Your own message. Missing otherwise.
---@field public private? boolean  Not to a channel. Missing except on messages.
---@field action? boolean  A `/me` line. Missing except on messages.
---@field server? string|boolean  On `ready` the server's name; on a message, true when from the server. Missing otherwise.
---@field account? string  `join` and `login`. Missing otherwise.
---@field me? boolean  `part`, `kick`, `nick` about you. Missing otherwise.
---@field by? string  `kick`. Missing otherwise.
---@field new? string  `nick`. Missing otherwise.
---@field buffers? string[]  `quit` and `nick`. Missing otherwise.
---@field channel? string  `invite`. Missing otherwise.
---@field numeric? string  `numeric` and some errors. Missing otherwise.
---@field params? string[]  `numeric`. Missing otherwise.
---@field problem? boolean  `numeric`. Missing otherwise.
---@field quiet? boolean  `numeric`. Missing otherwise.
---@field code? string  `error`, `disconnected`, `failed`. Missing otherwise.
---@field level? string  `note`. Missing otherwise.
---@field state? string  `state`. Missing otherwise.
---@field delay? number  `waiting`, seconds. Missing otherwise.
---@field attempt? integer  `waiting`. Missing otherwise.

return irc
