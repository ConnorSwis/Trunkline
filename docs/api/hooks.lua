---@meta trunkline.hooks
--- On: computer, turtle
---
--- Tell your other computers that something happened. An event is posted to each subscriber's web address, signed
--- with a shared key, with an id, and repeated until taken (after 5 s, 15 s, 1, 5 and 10 minutes, then hourly); a
--- subscriber which failed for 7 days is paused until subscribed again. These are the events `custom.<name>` of
--- `trunkline.events`.

--- The hooks module.
--- ```lua
--- local hooks = require("trunkline.hooks")
--- local key = hooks.key()
--- assert(hooks.subscribe("https://base.mc/hook", key, { "harvest" }))
--- print(hooks.emit("harvest", { field = 2 }))
--- ```
---@class trunkline.hooks
---@field CONFIG string  The subscribers file, `/etc/hooks.cfg`.
---@field DIR string  Its journal, `/srv/hooks`.
---@field MAX_SUBSCRIBERS integer  16.
---@field MAX_BODY integer  Bytes of an event's data, 4096.
---@field MAX_SEEN integer  Ids a receiver remembers, 500.
---@field WINDOW integer  Seconds a signature stays good, 600.
local hooks = {}

--- A new shared key, to give to both computers.
---@return string key
function hooks.key() end

--- HMAC-SHA256 over "trunkline-hook-v1", id, time, event and body, one a line, in hex.
---@param key string
---@param id string
---@param time string  Seconds since 1970.
---@param event string
---@param body string
---@return string signature
function hooks.signature(key, id, time, event, body) end

--- The subscribers.
---@return trunkline.hooks.Subscriber[] subscribers
function hooks.subscribers() end

--- Sends events to a web address from now on; replaces an entry for the same address.
--- Fails: invalid, limit
---@param url string
---@param key string  At least 16 characters.
---@param names? string[]  Event names. Without it all.
---@return true? ok
---@return string? code
---@return string? message
function hooks.subscribe(url, key, names) end

--- Stops sending to an address.
--- Fails: limit
---@param url string
---@return true? ok
---@return string? code
---@return string? message
function hooks.unsubscribe(url) end

--- Queues an event for every subscriber which wants it. `deliver` sends; `webd` does it by itself.
--- Fails: invalid, limit
---@param event string  At most 32 letters, digits, `.`, `_`, `-`.
---@param data? table  At most 4096 bytes. Default {}.
---@return string? id
---@return string? code
---@return string? message
function hooks.emit(event, data) end

--- Sends what is due.
---@async
---@param post? fun(url: string, body: string, headers: table): table  Default: an HTTP POST.
---@return integer sent
---@return integer waiting
function hooks.deliver(post) end

--- A request handler for the receiving side. Each good event runs `work` once and queues the computer event
--- `trunkline_hook` (event, data, id).
--- ```lua norun: a handler for a web server
--- local hooks = require("trunkline.hooks")
--- local handler = hooks.receiver("the-shared-key-of-both", function(got)
---   print(got.event, got.data.field)
--- end)
--- require("trunkline.http").server({ default = { root = "/www", handlers = { ["/hook"] = handler } } }):start()
--- ```
---@param key string
---@param work? fun(event: trunkline.hooks.Received)  Default: nothing but the computer event.
---@return fun(request: table, response: table) handler
function hooks.receiver(key, work) end

--- One subscriber.
--- Example: { url = "https://base.mc/hook", key = "a-shared-key-of-16", events = { "harvest" } }
---@class trunkline.hooks.Subscriber
---@field url string
---@field key string
---@field events? string[]  Missing for all events.
---@field types? string[]  Patterns, on an entry made by `events:subscribe`. Missing otherwise.

--- What `work` gets.
--- Example: { event = "door.opened", id = "abc123", data = { who = "Ann" } }
---@class trunkline.hooks.Received
---@field event string  Name, without `custom.`.
---@field id string
---@field data table
---@field envelope? trunkline.events.Envelope  Missing when the sender used `hooks`.
---@field gap? boolean  True when the sender had to drop some before this one. Missing otherwise.

return hooks
