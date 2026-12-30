---@meta trunkline.phone
--- On: computer, turtle
---
--- Telephone helpers: set the phone up, dial, hang up, contacts, history and text messages.
--- A call itself is run by the mod. A program cannot answer a call or open a microphone: only a person can, through
--- the prompt in the game. Text messages and signing up for a number are done here, over datagrams to the exchange.
--- A target is `number`, `number@domain` or `ip:a.b.c.d[:port]`. The raw shapes are `trunkline.PhoneLineState` and
--- `trunkline.PhoneLineCall`.
---
--- Links of the phone's pages and apps: `trunkline:install` (install this site), `trunkline:notify?code=CODE`,
--- `trunkline:confirm?id=ID` (see `trunkline.confirm`) and `trunkline:join?code=CODE` (set up this phone, from the
--- members pages). They work on secure pages only.

--- The phone and its messages.
--- Sign up for a number, write to yourself and receive it:
--- ```lua
--- local phone = require("trunkline.phone")
--- local me = assert(phone.signup("peer.mc", { name = "Dock" }))
--- local mine = me.number .. "@peer.mc"
--- print(mine, phone.sendText(me, mine, "crane is free"))
--- local got = {}
--- phone.receiveTexts(me, me.password, function(entry)
---   got[#got + 1] = entry.text
---   return true -- saved
--- end, function() return #got > 0 or os.clock() > 10 end)
--- print(got[1])
--- ```
---@class trunkline.phone
---@field SETTINGS string  "/.trunkline/phone.cfg".
---@field MAX_CONTACTS integer  100.
---@field MAX_HISTORY integer  50.
---@field MAX_TEXTS integer  100.
---@field MAX_TEXT_BYTES integer  500.
---@field MAX_HANDLED integer  Texts remembered as dealt with: 128.
---@field MAX_TRIES integer  Times `onText` may fail for one text: 3.
---@field MAX_REPLIES integer  Replies to one sender in a minute: 3.
---@field LOG string  "/.trunkline/phone.log".
local phone = {}

--- Whether a text is a phone number.
---@param text any
---@return boolean isNumber  1 to 32 of letters, digits and `* # + . _ -`.
function phone.isNumber(text) end

--- Whether a text is a lower-case domain name.
---@param text any
---@return boolean isDomain
function phone.isDomain(text) end

--- A target split into its parts, or nil.
--- ```lua
--- local phone = require("trunkline.phone")
--- print(phone.parseTarget("201@acme.mc").domain)
--- print(phone.parseTarget("ip:10.0.1.7").ip)
--- ```
---@param text any
---@return trunkline.phone.Target? target
function phone.parseTarget(text) end

--- The saved settings, contacts, history and texts.
--- Fails: invalid
---@param path? string  Default `SETTINGS`.
---@return trunkline.phone.Data? data
---@return string? code
---@return string? message
function phone.load(path) end

--- Writes what `load` gave.
--- Fails: limit
---@param data trunkline.phone.Data
---@param path? string  Default `SETTINGS`.
---@return true? ok
---@return string? code
---@return string? message
function phone.save(data, path) end

--- A contact by name, whatever the case, and its place.
---@param data trunkline.phone.Data
---@param name string
---@return trunkline.phone.Contact? contact
---@return integer? index
function phone.findContact(data, name) end

--- Adds a contact or changes its target; kept sorted by name. Save the data afterwards.
--- Fails: invalid, limit
--- ```lua
--- local phone = require("trunkline.phone")
--- local book = assert(phone.load("/book"))
--- phone.addContact(book, "Mill", "202@peer.mc")
--- print(phone.nameFor(book, "202@peer.mc"))
--- ```
---@param data trunkline.phone.Data
---@param name string  1 to 24 plain characters.
---@param target string
---@return trunkline.phone.Contact? contact
---@return string? code
---@return string? message
function phone.addContact(data, name, target) end

--- Removes a contact.
--- Fails: not_found
---@param data trunkline.phone.Data
---@param name string
---@return true? ok
---@return string? code
---@return string? message
function phone.removeContact(data, name) end

--- "Name (peer)" for a contact, else the peer. A caller only claims its identity.
---@param data trunkline.phone.Data
---@param peer? string  Without it "unknown".
---@return string text
function phone.nameFor(data, peer) end

--- Who is at the other end, as far as it is proved: a caller or sender is marked verified, or shown as only a
--- claim, never by a contact's name.
---@param data trunkline.phone.Data
---@param peer? string  Default none.
---@param direction "in"|"out"
---@param verified? boolean  Default false.
---@return string text
function phone.callerText(data, peer, direction, verified) end

--- Words for why a call ended or failed.
---@param code? string  Default "ended".
---@return string text
function phone.reasonText(code) end

--- The lines to show for a `state()`.
---@param status trunkline.PhoneLineState
---@param data trunkline.phone.Data
---@return string[] lines
function phone.describe(status, data) end

--- One line about registration.
---@param status trunkline.PhoneLineState
---@param settings? trunkline.phone.Settings  Without it "Not set up".
---@return string text
function phone.registrationText(status, settings) end

--- Builds call history from successive `state()` results, so a missed event loses nothing important.
--- ```lua
--- local phone = require("trunkline.phone")
--- local history = {}
--- local tracker = phone.tracker(history)
--- tracker:update(phone.state(), os.epoch("utc") / 1000)
--- print(#history)
--- ```
---@param history trunkline.phone.HistoryEntry[]  Changed in place, newest first.
---@return trunkline.phone.Tracker tracker
function phone.tracker(history) end

--- One history entry as who and result.
---@param entry trunkline.phone.HistoryEntry
---@param data trunkline.phone.Data
---@return string who
---@return string result
function phone.historyLine(entry, data) end

--- The phone of this computer now.
--- ```lua
--- print(require("trunkline.phone").state().state)
--- ```
---@return trunkline.PhoneLineState state
function phone.state() end

--- Sets the phone up, or with nil takes the set-up away.
--- Fails: invalid, in_use, limit, not_found, host_down
---@param settings? trunkline.phone.Settings  Without it the phone is unconfigured.
---@return true? ok
---@return string? code
---@return string? message
function phone.configure(settings) end

--- Calls a target. A person confirms in the game before the microphone opens.
--- Fails: invalid, in_use, no_address, limit, host_down, not_found
--- ```lua
--- local phone = require("trunkline.phone")
--- print(phone.dial("ip:10.0.0.2"))
--- print(phone.state().state)
--- print(phone.hangup())
--- ```
---@param target string
---@return any? ok
---@return string? code
---@return string? message
function phone.dial(target) end

--- Every connection of the phone.
---@return trunkline.PhoneLineCall[] calls
function phone.calls() end

--- Puts a call on hold. Only the person holding the phone can resume it.
--- Fails: not_found, host_down
---@param call string  Call id.
---@return any? ok
---@return string? code
---@return string? message
function phone.hold(call) end

--- Ends the call in front, or the one given.
--- Fails: not_found, host_down
---@param call? string  Default: the call in front.
---@return any? ok
---@return string? code
---@return string? message
function phone.hangup(call) end

--- Mutes or unmutes the microphone.
--- Fails: not_found, host_down
---@param muted boolean
---@return any? ok
---@return string? code
---@return string? message
function phone.mute(muted) end

--- Where an exchange is: an `address[:port]`, or a domain (SRV `_phone._datagram`, else its A record).
---@async
---@param spec string
---@param timeout? number  Seconds. Default 5.
---@return string host
---@return integer port  Default 5060.
function phone.exchangeHost(spec, timeout) end

--- The listed numbers of the phone's exchange.
--- Fails: not_found, invalid, unreachable, timeout, refused, closed
---@async
---@param settings? trunkline.phone.Settings  Without it `not_found`.
---@param timeout? number  Seconds. Default 5.
---@return trunkline.phone.Listing[]? numbers
---@return string? code
---@return string? message
function phone.directory(settings, timeout) end

--- A random id, as used for calls and messages.
---@return string id
function phone.newId() end

--- Gets a number from an exchange which allows it. The password is made here and never typed. Returns settings for
--- `configure`.
--- Fails: not_found, invalid, denied, closed, full, exists, rate_limited, timeout, unreachable
---@async
---@param spec string  The exchange's domain or address.
---@param options? trunkline.phone.SignupOptions  Default: none set.
---@return trunkline.phone.Settings? settings
---@return string? code
---@return string? message
function phone.signup(spec, options) end

--- A kept message by its id and sender, and its place.
---@param data trunkline.phone.Data
---@param id string
---@param peer string
---@return trunkline.phone.Text? text
---@return integer? index
function phone.findText(data, id, peer) end

--- Keeps a message, newest first; false when it is there already.
---@param data trunkline.phone.Data
---@param entry trunkline.phone.Text
---@return boolean added
function phone.addText(data, entry) end

--- Removes a kept message.
--- Fails: not_found
---@param data trunkline.phone.Data
---@param index integer
---@return true? ok
---@return string? code
---@return string? message
function phone.removeText(data, index) end

--- How many texts are unread.
---@param data trunkline.phone.Data
---@return integer count
function phone.unread(data) end

--- One line about a message, and its state.
---@param entry trunkline.phone.Text
---@param data trunkline.phone.Data
---@return string line
---@return string state
function phone.textLine(entry, data) end

--- Joins the surrogate pairs which CraftOS reads as two characters (emoji).
---@param text string
---@return string text
function phone.joinSurrogates(text) end

--- Sends a text through the phone's exchange. Returns "delivered" or "stored".
--- Fails: not_found, invalid, too_large, denied, rate_limited, full, unavailable, timeout, unreachable, closed
---@async
---@param settings? trunkline.phone.Settings  Without it `not_found`.
---@param to string  A number or `number@domain`, not `ip:`.
---@param text string  At most 500 bytes.
---@param options? trunkline.phone.SendOptions  Default: the settings' password.
---@return "delivered"|"stored"|nil state
---@return string? code
---@return string? message
function phone.sendText(settings, to, text, options) end

--- Receives texts until `stopped()`: logs in for messages, keeps the login fresh and hands each new one to
--- `onText(entry, reply)`, which returns true once it is saved. `reply(text)` answers the sender, at most 3 a
--- minute. A text is acknowledged once saved; after 3 failures it is left to the exchange and noted in `LOG`.
---@async
---@param settings trunkline.phone.Settings
---@param password? string  Default "".
---@param onText fun(entry: trunkline.phone.Text, reply: fun(text: string): any): boolean?
---@param stopped fun(): boolean
---@param onState? fun(ok: boolean, message: string?)  Default none. Told of each login.
function phone.receiveTexts(settings, password, onText, stopped, onState) end

--- A target in parts: either `ip` (and `port`) or `number` (and `domain`).
--- Example: { number = "201", domain = "acme.mc" }
---@class trunkline.phone.Target
---@field number? string  Missing for `ip:`.
---@field domain? string  Missing without "@".
---@field ip? string  Missing for a number.
---@field port? integer  Missing unless given.

--- The phone's set-up.
--- Example: { number = "1000", domain = "farm.mc", password = "4f1a" }
---@class trunkline.phone.Settings
---@field number? string  Missing for a phone which only dials `ip:`.
---@field domain? string  Missing without an exchange domain.
---@field exchange? string  Address of the exchange. Missing: the domain.
---@field account? string  Login account. Missing: the number.
---@field password? string  Missing when it is not saved.

--- A saved contact.
--- Example: { name = "Mill", target = "202@farm.mc" }
---@class trunkline.phone.Contact
---@field name string
---@field target string

--- A past or current call.
--- Example: { call = "1ae5", time = 1735000000, direction = "in", peer = "202@farm.mc", outcome = "missed" }
---@class trunkline.phone.HistoryEntry
---@field call string
---@field time number  Seconds since 1970.
---@field direction "in"|"out"
---@field peer? string  Missing when unknown.
---@field verified? boolean  Missing unless proved.
---@field open? boolean  Missing once it has ended.
---@field answered? number  Seconds since 1970. Missing when not answered.
---@field duration? integer  Seconds. Missing when not answered.
---@field outcome? string  "answered", "missed", "declined" or a reason. Missing while open.

--- A text message.
--- Example: { id = "a1b2c3d4-0000", peer = "202@farm.mc", text = "hi", time = 1735000000, direction = "in", unread = true }
---@class trunkline.phone.Text
---@field id string
---@field peer string
---@field text string
---@field time number  Seconds since 1970.
---@field direction "in"|"out"
---@field state? "delivered"|"stored"|"failed"  Of a sent one. Missing for a received one.
---@field unread? boolean  Missing once read.
---@field verified? boolean  The sender's exchange signed it. Missing unless proved.

--- What `load` gives.
--- Example: { contacts = {}, history = {}, texts = {} }
---@class trunkline.phone.Data
---@field settings? trunkline.phone.Settings  Missing before set-up.
---@field contacts trunkline.phone.Contact[]
---@field history trunkline.phone.HistoryEntry[]
---@field texts trunkline.phone.Text[]

--- A number of the directory.
--- Example: { number = "201", name = "Mill", group = false }
---@class trunkline.phone.Listing
---@field number string
---@field name string  At most 32.
---@field group boolean

--- For `signup`.
---@class trunkline.phone.SignupOptions
---@field name? string  Shown in the directory. Default none.
---@field account? string  Default: the number.
---@field timeout? number  Seconds. Default 16.

--- For `sendText`.
---@class trunkline.phone.SendOptions
---@field password? string  Default: the settings'.
---@field id? string  The message id, to send again without a double. Default: a new one.

--- What `tracker` gives.
--- Probe: require("trunkline.phone").tracker({})
---@class trunkline.phone.Tracker
---@field history trunkline.phone.HistoryEntry[]
local Tracker = {}

--- Takes the phone's state at the time `now` (seconds). True when the history changed.
---@param status trunkline.PhoneLineState
---@param now number
---@return boolean changed
function Tracker:update(status, now) end

return phone
