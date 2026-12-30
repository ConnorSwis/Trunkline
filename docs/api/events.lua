---@meta trunkline.events
--- On: computer, turtle
---
--- Things which happened, told to your own programs and to other computers. One journal for each emitting program
--- and a cursor for each subscriber. An event is a hint; the record it talks about is the truth. When the journal
--- had to drop events a subscriber had not taken, the subscriber is told there is a gap.
---
--- A `critical` event is written to disk and numbered; a `status` event lives in memory, the latest for each key,
--- told at most once in 5 s. An event of the list below may not carry `text`, `body`, `page`, `title`, `password`,
--- `token` or `secret`. Your own are `custom.<name>`.
---
--- The program `eventd` delivers a computer's journal (`/srv/events`) and turns what its routers, base stations and
--- fax machines report into events: `customer.service`, `customer.used_up`, `customer.ended`, `transit.changed`, `lease.changed`, `link.down`, `link.up`,
--- `link.congested`, `device.changed`, `fax.received`, `fax.sent`. `eventd add <url> <type..>` subscribes,
--- `eventd unlock <device>` saves a router's password. Its settings are on the settings page.

--- The events module.
--- ```lua
--- local events = require("trunkline.events")
--- local journal = assert(events.open({ dir = "/station" }))
--- journal:on("custom.*", function(e) print(e.type, e.data.line) end)
--- journal:emit("custom.train.arrived", { line = "red" })
--- ```
---@class trunkline.events
---@field DIR string  Default journal folder, `/srv/events`.
---@field MAX_RECORDS integer  Records kept, 512.
---@field MAX_BYTES integer  Journal bytes, 98304.
---@field MAX_RECORD integer  Bytes of one event, 1024.
---@field MAX_CUSTOM integer  Bytes of a custom event, 4608.
---@field MAX_BODY integer  Largest signed request a receiver reads, 6144.
---@field MAX_SUBSCRIBERS integer  16.
---@field MAX_STATUS integer  Status keys held, 64.
---@field MAX_SOURCES integer  Senders a receiver remembers, 64.
---@field MAX_SEEN integer  Ids a receiver remembers, 500.
---@field MIN_FREE integer  Free disk bytes below which critical events are dropped, 32768.
---@field STATUS_EVERY integer  Milliseconds between two tellings of one status, 5000.
---@field PER_CALL integer  Events sent to one subscriber by one `deliver`, 16.
---@field PULL_MAX integer  Most events of one `since` or pull, 64.
---@field WINDOW integer  Seconds a signature stays good, 600.
---@field BACKOFF integer[]  Seconds between tries.
---@field PAUSE_AFTER integer  Seconds of failure before a subscriber is paused, 7 days.
---@field KEEPER_STALE integer  Seconds without a sign of life before a keeper is gone, 10.
---@field BUSY_STALE integer  Seconds before a stuck delivery stops holding others off, 60.
---@field CRITICAL table<string, boolean>  Set of the listed names which are critical (name to `true`), such as `call.ended`, `fax.received`, `content.published` and `lease.changed`: written to disk and numbered. Read it with `pairs`.
---@field STATUS table<string, boolean>  Names of the status events.
local events = {}

--- HMAC-SHA256 over "trunkline-hook-v1", id, time, event and body, one a line, in hex.
---@param key string
---@param id string
---@param time string
---@param event string
---@param body string
---@return string signature
function events.signature(key, id, time, event, body) end

--- Whether a name is in the lists or is `custom.<name>` with at most 32 characters.
---@param kind any
---@return boolean valid
function events.valid(kind) end

--- Whether `kind` matches one of the patterns (`*`, a first part and `.*` such as `custom.*`, or a whole name).
---@param patterns? string[]  Without it, true.
---@param kind string
---@return boolean matches
function events.matches(patterns, kind) end

--- A request handler for signed events. Each good one runs `work` once and queues `trunkline_hook`.
---@param key string
---@param work? fun(event: trunkline.hooks.Received)  Default: nothing but the computer event.
---@param dir string  Where what was seen is kept.
---@return fun(request: trunkline.web.Request, response: trunkline.web.Response) handler
function events.receiver(key, work, dir) end

--- Pulls from a `Journal:handler` made with types.
--- Fails: timeout, denied, invalid
---@async
---@param url string
---@param key string
---@param after? integer  Number to ask after. Default 0.
---@param types? string[]  Patterns. Default: all the handler offers.
---@param fetch? fun(url: string, headers: table): table  Default: an HTTP GET.
---@return trunkline.events.Envelope[]? list
---@return integer|string nextOrCode
---@return boolean|string gapOrMessage
function events.pull(url, key, after, types, fetch) end

--- For a program which only emits: a function which sends what is due, and nothing while nobody subscribed.
---@param dir? string  Default `events.DIR`.
---@return fun(post?: function) courier
function events.courier(dir) end

--- Whether `Journal:device` makes something of the computer event of this name.
---@param name string
---@return boolean known
function events.deviceEvent(name) end

--- Opens a journal.
--- Fails: limit
---@param options? trunkline.events.OpenOptions  Default: every field's own default.
---@return trunkline.events.Journal? journal
---@return string? code
---@return string? message
function events.open(options) end

--- Settings of `open`.
---@class trunkline.events.OpenOptions
---@field dir? string  Default `/srv/events`.
---@field src? string  Name of this source. Default: a name made once.
---@field subscribers? string  File of the subscribers. Default: in `dir`.
---@field call? function  Asks a peripheral. Default `peripheral.call`.

--- One open journal.
--- Probe: require("trunkline.events").open({ dir = "/probe-events" })
---@class trunkline.events.Journal
---@field dir string
---@field path string
---@field private wantedSrc? any
---@field private subscribersPath any
---@field private statePath any
---@field private handlers any
---@field private status any
---@field private statusSeq any
---@field private statusSent any
---@field private call any
---@field private records any
---@field private size any
---@field private stamp any
---@field src string  Name of this source.
---@field private next any
---@field private lost any
---@field private dropped any
---@field private unwritten? any
local Journal = {}

---@private
function Journal:_text(records) end
---@private
function Journal:_rewrite(records) end
---@private
function Journal:_load() end
---@private
function Journal:_sync() end
---@private
function Journal:_compact() end
---@private
function Journal:_drop() end
---@private
function Journal:_tell(envelope) end
---@private
function Journal:_status(envelope, key) end
---@private
function Journal:_subscribers() end
---@private
function Journal:_states() end
---@private
function Journal:_saveStates(states) end
---@private
function Journal:_follow(url, fresh) end
---@private
function Journal:_waiting(entry, state) end
---@private
function Journal:_sendStatus(entry, post) end
---@private
function Journal:_deliverTo(entry, post) end
---@private
function Journal:_stamps() end

--- Records that something happened. Returns its number and id.
--- Fails: invalid, limit
---@param kind string  A listed name or `custom.<name>`.
---@param data? table  Default {}.
---@param options? trunkline.events.EmitOptions  Default: none.
---@return integer? seq
---@return string? id  Or the code on failure.
---@return string? message
function Journal:emit(kind, data, options) end

--- Runs `handler(envelope)` in this program for matching types.
--- Fails: invalid
---@param pattern string  `*`, a first part and `.*` such as `custom.*`, or a whole name. `custom.train.*` is refused.
---@param handler fun(envelope: trunkline.events.Envelope)
---@return true? ok
---@return string? code
---@return string? message
function Journal:on(pattern, handler) end

--- Events after a number.
--- Fails: limit
---@param seq? integer  Default 0: from the start.
---@param types? string[]  Patterns. Default: all.
---@param max? integer  At most 64. Default 64.
---@return trunkline.events.Envelope[]? list
---@return integer|string nextOrCode  Number to ask after next time.
---@return boolean|string gapOrMessage  True when something after `seq` was dropped.
function Journal:since(seq, types, max) end

--- Emits what a peripheral's event means: `journal:device(os.pullEvent())`. Nil for every other event.
---@async
---@param event string
---@param name any  Peripheral name.
---@param ... any
---@return integer? seq
---@return string? id
function Journal:device(event, name, ...) end

--- Sends events to a web address from now on.
--- Fails: invalid, limit
---@param url string
---@param key string  At least 16 characters, shared with the receiver.
---@param types string[]  Names or patterns; `*` only when written.
---@return true? ok
---@return string? code
---@return string? message
function Journal:subscribe(url, key, types) end

--- Stops sending to an address.
--- Fails: limit
---@param url string
---@return true? ok
---@return string? code
---@return string? message
function Journal:unsubscribe(url) end

--- Takes over delivering this journal from other programs of this computer. Call it at least every 10 seconds.
--- Fails: in_use
---@return true? ok
---@return string? code
---@return string? message
function Journal:keep() end

--- Gives the journal back.
function Journal:leave() end

--- Sends what is due.
---@async
---@param post? fun(url: string, body: string, headers: table): table  Default: an HTTP POST.
---@return integer? dueAt  Seconds since 1970; nil when nothing waits.
---@return integer sent
---@return integer waiting
function Journal:deliver(post) end

--- Sizes and how far each subscriber is behind.
---@return trunkline.events.Stats stats
function Journal:stats() end

--- A web handler: a POST receives signed events and runs the `on` handlers. With `types`, a GET lets the holder of
--- the key pull those events.
--- Fails: invalid
---@param key string  At least 16 characters.
---@param types? string[]  Without it, nothing can be pulled.
---@return function? handler
---@return string? code
---@return string? message
function Journal:handler(key, types) end

--- Options of `emit`.
---@class trunkline.events.EmitOptions
---@field subject? string  Who it concerns. Default: none.
---@field key? string  Status events: what it is about. Default: the subject.
---@field only? table<string, boolean>  Only these addresses. Default: every subscriber.
---@field id? string  Use this id. Default: a new one.

--- State of a journal.
--- Example: { journal = 1, bytes = 229, dropped = 0, maxRecords = 512, maxBytes = 98304, paused = {}, lag = { ["https://base.mc/hook"] = 0 } }
---@class trunkline.events.Stats
---@field journal integer  Records kept.
---@field bytes integer
---@field dropped integer
---@field maxRecords integer
---@field maxBytes integer
---@field paused table<string, boolean>  By address.
---@field lag table<string, integer>  Events waiting for each address.

return events
