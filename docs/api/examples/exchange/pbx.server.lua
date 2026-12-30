---@meta pbx.server
--- Not part of the mod: this module is in `examples/exchange/`. With the folder in `/pkg/exchange`, set
--- `package.path = "/pkg/exchange/?.lua;" .. package.path` before `require("pbx.server")`.
---
--- On: computer, turtle
---
--- The telephone exchange behind `pbxd`: numbers and logins, redirects for calls, texts, queues, menus and sign-up.
--- It never carries a call. Transport, clock and data folder are passed in, so it also runs without a network.

--- The exchange: settings, stored files and servers.
--- ```lua
--- local pbx = require("pbx.server")
--- local server = assert(pbx.new({ domain = "base.mc",
---   signup = { enabled = true } }, { send = function() end }))
--- server:tick()
--- print(server:stats().numbers, #server:directory())
--- ```
---@class pbx.server
---@field PORT integer  5060.
---@field MAX_TARGETS integer  Phones rung for one call, 8.
---@field MAX_CHAIN integer  Forwards and groups followed, 5.
---@field limits table<string, integer>  Sizes and rates of the exchange, such as `accounts` (64).
---@field SIGNUP pbx.server.SignupSettings  Default sign-up settings.
local pbx = {}

--- Whether a text will do as a number.
---@param text any
---@return boolean isNumber  1 to 32 of letters, digits and `* # + . _ -`.
function pbx.isNumber(text) end

--- Whether a text will do as a domain name.
---@param text any
---@return boolean isDomain
function pbx.isDomain(text) end

--- Reads "201", "201@acme.mc" or "ip:10.0.1.7".
---@param text any
---@return trunkline.phone.Target? target
function pbx.parseTarget(text) end

--- Whether a table is a stored login record: salt, verifier and iterations.
---@param account any
---@return boolean isAccount
function pbx.isAccount(account) end

--- The settings with every field, or nil and the first bad entry.
--- ```lua
--- local pbx = require("pbx.server")
--- print(pbx.normalise({ domain = "base.mc" }).port)
--- ```
---@param config any  The settings.
---@return trunkline.cfg.Pbxd? config
---@return string? why
function pbx.normalise(config) end

--- Checks queues and menus.
---@param config trunkline.cfg.Pbxd  With `queues`, `menus`, `numbers` and `groups`.
---@return true? ok
---@return string? why
function pbx.checkTools(config) end

--- The forwarding which phones asked for, from the data folder.
---@param data string
---@return table<string, pbx.server.Forward> forwards  By number.
function pbx.loadForwards(data) end

--- The domain to assume before `pbxd init`: the one this computer holds a registry key of, if exactly one.
---@param keys? string  Folder of keys. Default "/.trunkline/keys".
---@return string domain  "" when there is none.
function pbx.defaultDomain(keys) end

--- The keys of a table, sorted.
---@param t table
---@return any[] keys
function pbx.sortedKeys(t) end

--- Whether this computer can make the certificate of a domain and has none yet.
---@param domain? string  Default none: false.
---@return boolean can
function pbx.canCertify(domain) end

--- The certificate of the exchange, renewed if due; nil when there is none.
---@async
---@param domain string
---@return trunkline.secure.Certificate? certificate
function pbx.certificate(domain) end

--- A signer for `pbx.new`.
---@param domainOf fun(): string  The domain to sign for now.
---@return fun(purpose: string, payload: table, seconds: number): string? sign
function pbx.signer(domainOf) end

--- The first number of the sign-up range which nothing uses.
---@param config trunkline.cfg.Pbxd  Normalised.
---@param data string  Data folder.
---@return string? number
---@return string? why
function pbx.freeNumber(config, data) end

--- Gives a number a new login for a SIM card. Returns the login and two functions: one takes it back, one notes
--- which card it went to.
--- Fails: invalid, conflict, exists, limit, full
---@param config trunkline.cfg.Pbxd  Normalised.
---@param data string  Data folder.
---@param number string  At most 28 characters.
---@param options? pbx.server.AssignOptions  Default: every field's own default.
---@return pbx.server.Login? login
---@return function|string undoOrCode
---@return function|string noteOrMessage  The note function takes the card's id.
function pbx.assignSim(config, data, number, options) end

--- Ends the login of a number if the card with this id still holds it.
---@param data string  Data folder.
---@param number string
---@param card string  Card id.
---@return boolean released
function pbx.releaseSim(data, number, card) end

--- Calls made and texts sent by each number.
---@param data string  Data folder.
---@return table<string, pbx.server.Count> counts
function pbx.loadCounts(data) end

--- Self-registered numbers, SIM logins and activation codes, and the text they were read from.
---@param data string  Data folder.
---@return pbx.server.Signups? signups  nil when the file is damaged.
---@return string text  "" without a file.
---@return string? message
function pbx.loadSignups(data) end

--- Writes what `loadSignups` gave.
---@param data string  Data folder.
---@param signups pbx.server.Signups
---@return string? text  What was written.
---@return string? code
---@return string? message
function pbx.saveSignups(data, signups) end

--- Waiting messages by storage key.
---@param data string  Data folder.
---@return table<string, pbx.server.Waiting> messages
function pbx.loadMessages(data) end

--- One `pbxd` admin command. Changes `config` in place; the caller saves it.
---@param config trunkline.cfg.Pbxd  Normalised.
---@param argv string[]  Such as `{ "add", "100" }`.
---@param ask fun(prompt: string): string?  Returns a password typed twice, or nil.
---@param context? pbx.server.AdminOptions  Default: none; commands which change files then fail.
---@return string[]? lines  To show.
---@return string? why
function pbx.admin(config, argv, ask, context) end

--- An exchange.
--- Fails: invalid
---@param config trunkline.cfg.Pbxd
---@param options pbx.server.Options
---@return pbx.server.Server? server
---@return string? code
---@return string? message
function pbx.new(config, options) end

--- For `new`.
---@class pbx.server.Options
---@field send fun(address: string, port: integer, text: string)  Sends a datagram.
---@field introduce? fun(address: string, port: integer, text: string)  Tells a phone who is about to call it. Default: not told.
---@field clock? fun(): number  Seconds. Default: since 1970.
---@field data? string  Data folder. Without it nothing is stored.
---@field resolve? fun(domain: string, done: fun(exchanges: table[]))  Finds another exchange. Without it only local messages.
---@field sign? fun(purpose: string, payload: table, seconds: number): string?  See `pbx.signer`. Default: nothing is signed.
---@field records? pbx.cdr.Records  Call records. Default none.
---@field events? trunkline.events.Journal  Told of texts. Default none.
---@field verifyMember? fun(account: string, server: string, nonce: string, proof: string, done: fun(good: boolean, code?: string))  Checks a member's login. Default: members cannot log in.

--- For `assignSim`.
---@class pbx.server.AssignOptions
---@field name? string  Listed name. Default: the one it had.
---@field replace? boolean  Take a number which is in use. Default false.
---@field card? string  Id of the card which holds the number now. Default none.

--- For `admin`.
---@class pbx.server.AdminOptions
---@field data? string  Data folder of the daemon. Default none.
---@field now? number  Seconds since 1970. Default: now.

--- An exchange made by `new`. Call `tick` twice a second and hand it each datagram.
--- Probe: require("pbx.server").new({ domain = "a.mc" }, { send = function() end })
---@class pbx.server.Server
---@field config trunkline.cfg.Pbxd  The settings with self-registered numbers added.
---@field recent pbx.server.Call[]  The last 20 calls, newest first.
---@field private base trunkline.cfg.Pbxd
---@field private send function
---@field private introduce? function
---@field private clock function
---@field private data? string
---@field private resolve? function
---@field private sign? function
---@field private records? table
---@field private events? table
---@field private verifyMember? function
---@field private memberPeople table
---@field private memberNames table
---@field private checkingMembers table
---@field private registrations table
---@field private readers table
---@field private signups table
---@field private signupText string
---@field private passes table
---@field private counts table
---@field private countsDirty boolean
---@field private stored table
---@field private order number
---@field private jobs table
---@field private jobCount number
---@field private out table
---@field private seen table
---@field private seenOrder table
---@field private lookups number
---@field private checking table
---@field private checks number
---@field private pending table
---@field private pendingOrder table
---@field private replies table
---@field private replyOrder table
---@field private sources table
---@field private sourceCount number
---@field private rotate table
---@field private phoneForwards table
---@field private holding table
---@field private holdingOrder table
---@field private released table
---@field private engaged table
---@field private ringing table
---@field private pickups table
---@field private faxOut table
---@field private faxCount number
---@field private faxChecks table
---@field private counters table
---@field private dirty boolean
---@field private secret string
---@field private callLog? table
---@field private eventLog? table
---@field private hook table
---@field private problem? string
local Server = {}

---@private
function Server:_merge(base) end
---@private
function Server:_dropForwards() end
---@private
function Server:_saveForwards() end
---@private
function Server:_circle(number, to) end
---@private
function Server:_features(number, features) end
---@private
function Server:_dropOrphans() end
---@private
function Server:_forget(key) end
---@private
function Server:_reread() end
---@private
function Server:_event(line) end
---@private
function Server:_prune() end
---@private
function Server:_saveSignups() end
---@private
function Server:_expireSignups() end
---@private
function Server:_used(number, address) end
---@private
function Server:_identity(claim, address, port) end
---@private
function Server:_party(text) end
---@private
function Server:_tellHook() end
---@private
function Server:_tally(number, what) end
---@private
function Server:_source(address) end
---@private
function Server:_local(domain) end
---@private
function Server:_register(message, address, port, source) end
---@private
function Server:_registerMember(message, address, port, source, from, account, challenge) end
---@private
function Server:_registered(message, address, port, source, from, account, good) end
---@private
function Server:_pass(number, sim) end
---@private
function Server:_vouches(from, address, port) end
---@private
function Server:_sign(purpose, payload, seconds) end
---@private
function Server:_mayClaim(from, address, port) end
---@private
function Server:_logCall(from, to, address, result) end
---@private
function Server:_invite(message, address, port, source) end
---@private
function Server:_counted(own, from, to, address, result) end
---@private
function Server:_redirect(request, call, address, port, targets, ring) end
---@private
function Server:_holder(number) end
---@private
function Server:_record(message, address, port) end
---@private
function Server:_entry(number) end
---@private
function Server:_return(key, message, to) end
---@private
function Server:_drop(key) end
---@private
function Server:_finish(held, answer) end
---@private
function Server:_line(number) end
---@private
function Server:_tell(held) end
---@private
function Server:_hold(key, message, address, port, kind, number, before, own) end
---@private
function Server:_settle(held) end
---@private
function Server:_available(number, held) end
---@private
function Server:_serveQueue(number) end
---@private
function Server:_serveHolding() end
---@private
function Server:_digit(message, address, port) end
---@private
function Server:_choose(held, to) end
---@private
function Server:_rings(call, address, port, number, seconds) end
---@private
function Server:_holds(number, member) end
---@private
function Server:_colleagues(a, b) end
---@private
function Server:_pickup(message, address, port, wanted) end
---@private
function Server:_servePickups() end
---@private
function Server:_free(number) end
---@private
function Server:_redeem(message, address, source) end
---@private
function Server:_signup(message, address, source) end
---@private
function Server:_answer(sender, id, state, code, text) end
---@private
function Server:_remember(key, state) end
---@private
function Server:_keep(key, record) end
---@private
function Server:_job(key, record, sender, forward) end
---@private
function Server:_push(key, address, port, seconds) end
---@private
function Server:_close(key) end
---@private
function Server:_flush(number, address, port) end
---@private
function Server:_giveUp(slot) end
---@private
function Server:_retransmit() end
---@private
function Server:_response(message, address, port, slot) end
---@private
function Server:_textEvent(kind, record, number) end
---@private
function Server:_textUsed(record) end
---@private
function Server:_accept(key, record, sender, target) end
---@private
function Server:_message(message, address, port) end
---@private
function Server:_faxAnswer(sender, id, targets, token, code, why) end
---@private
function Server:_faxHere(sender, id, number, token) end
---@private
function Server:_faxAllowed(source, key, allowed) end
---@private
function Server:_faxAsk(entry, question) end
---@private
function Server:_fax(message, address, port, source) end
---@private
function Server:_faxDone(key) end
---@private
function Server:_faxResponse(message, address, port) end
---@private
function Server:_retransmitFaxes() end
---@private
function Server:_receipt(message, address, port, source) end

--- The exchange's name: its domain, or "pbx".
---@return string name
function Server:serverName() end

--- Gives the exchange the members of its domain. A suspended one loses number and registration.
---@param people table<string, table>  By name, as a members client has heard them.
---@return true? ok
---@return string? code
---@return string? message
function Server:setMembers(people) end

--- Takes changed settings. Registrations and messages which they no longer allow are dropped.
--- Fails: invalid
---@param config trunkline.cfg.Pbxd
---@return true? ok
---@return string? code
---@return string? message
function Server:apply(config) end

--- Where a number forwards to: the operator's setting, else the phone's own if allowed.
---@param number string
---@return pbx.server.Forward? forward
function Server:forwardOf(number) end

--- Expiry, retransmissions and changes made by admin commands. Call it twice a second.
function Server:tick() end

--- Writes what is only in memory.
---@return boolean? ok
---@return string? code
---@return string? message
function Server:flush() end

--- The registered phones of a number, newest first.
---@param number string
---@return pbx.server.Contact[] contacts
function Server:contacts(number) end

--- Where a call to a local number goes: targets in hunt order and the ring time in seconds, or nil and
--- "loop", "unavailable" or "not_found".
---@param number string
---@param caller? pbx.server.Contact  Its own address is left out. Default none.
---@return string[]? targets
---@return integer|string ringOrCode
function Server:route(number, caller) end

--- Where a number's texts go now: its message programs, and its phones on other computers.
---@param number string
---@return pbx.server.Contact[] contacts
function Server:recipients(number) end

--- Takes one datagram of the phone protocol. Malformed input is ignored.
---@param address string
---@param port integer
---@param data string
function Server:datagram(address, port, data) end

--- Listed numbers, groups, queues and menus, by number.
---@return pbx.server.Entry[] entries
function Server:directory() end

--- Counts of the exchange.
---@return pbx.server.Stats stats
function Server:stats() end

--- Sign-up settings.
--- Example: { enabled = false, first = 1000, last = 1999, perAddress = 2 }
---@class pbx.server.SignupSettings
---@field enabled boolean
---@field first integer  First number.
---@field last integer  Last number.
---@field perAddress integer  Numbers per computer, 1 to 16.

--- A forward.
--- No example: no value captured from a run.
---@class pbx.server.Forward
---@field to string
---@field when "always"|"fallback"
---@field verifier? string  Missing on the operator's own forwards.

--- A login for a SIM card.
--- No example: it holds a password.
---@class pbx.server.Login
---@field number string
---@field account string
---@field domain string
---@field password string

--- Use of one number.
--- No example: no value captured from a run.
---@class pbx.server.Count
---@field calls integer
---@field texts integer

--- What the sign-up file holds.
--- No example: it holds login records.
---@class pbx.server.Signups
---@field numbers table<string, table>  Self-registered numbers.
---@field sims table<string, table>  Logins of SIM cards.
---@field codes table<string, table>  Unused activation codes, by hash.
---@field next? integer  Where numbering goes on. Missing before the first sign-up.

--- A waiting message.
--- No example: it is made by a phone's message.
---@class pbx.server.Waiting
---@field id string
---@field from string
---@field to string
---@field text string
---@field number string  Who it waits for.
---@field at number  Seconds.
---@field sentAt? number  Missing when the sender gave none.
---@field sender? table  Where to answer. Missing when unknown.
---@field order? integer  Missing in older files.
---@field origin? string  Who handed it in. Missing when unknown.
---@field signed? string  Missing unless vouched for.

--- A registered phone.
--- No example: it needs a phone which logged in.
---@class pbx.server.Contact
---@field address string
---@field port integer
---@field expires? number  Seconds. Missing in a `caller` for `route`.

--- A call which was logged.
--- No example: it needs a phone which calls.
---@class pbx.server.Call
---@field time integer  Seconds.
---@field from string
---@field to string
---@field result string  Such as "redirected (1)" or "denied".

--- A directory entry.
--- No example: no value captured from a run.
---@class pbx.server.Entry
---@field number string
---@field name string
---@field group boolean  True for groups, queues and menus.

--- Counts since the start.
--- No example: the numbers depend on the run.
---@class pbx.server.Stats
---@field numbers integer
---@field registered integer
---@field calls integer
---@field refused integer
---@field failedLogins integer
---@field dropped integer  Datagrams over the rate limit.
---@field signups integer
---@field waiting integer  Stored texts.
---@field messages integer
---@field holding integer  Callers in queues and menus.
---@field hook? string  "HOOK failing". Missing while the hook works.

return pbx
