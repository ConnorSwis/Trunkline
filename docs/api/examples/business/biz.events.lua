---@meta biz.events
--- Not part of the mod: this module is in `examples/business/`. With the folder in `/pkg/business`, set
--- `package.path = "/pkg/business/?.lua;" .. package.path` before `require("biz.events")`.
---
--- On: computer
---
--- The event names of this example. Requiring it adds them to the critical events of `trunkline.events`.
--- The module it returns is `trunkline.events` itself: load it before a program emits one, or subscribes to one by
--- its full name. The names: `payment.settled`, `payment.refunded`, `payment.failed`, `invoice.created`,
--- `invoice.approved`, `invoice.cancelled`, `invoice.fulfilled`, `mandate.created`, `mandate.cancelled`,
--- `order.review`.

--- The events module of the mod, with the names above in `CRITICAL`.
--- ```lua
--- local events = require("biz.events")
--- print(events.valid("payment.settled"), events.CRITICAL["order.review"])
--- ```
---@class biz.events : trunkline.events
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

--- Whether `kind` matches one of the patterns (`*`, a first part and `.*`, or a whole name).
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

return events
