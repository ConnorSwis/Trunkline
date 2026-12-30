---@meta trunkline.notify
--- On: computer
---
--- Notices from a site to the phones which installed it, and the app manifest.
--- A secure site passes `notify:handle()` the requests for the manifest and under `/.trunkline/notify/`. A phone
--- subscribes itself; a notice waits at the site until the phone has fetched it or it expires. The wake datagram
--- (port 5063, `{v = 1, notify = <link>}`) only says "look now".
---
--- A secure site (https, port 443) can be installed on a phone: one app per host; installing takes a tap, which
--- allows what the manifest asks (calls, texts, contacts); notices are off until the holder switches them on. An app
--- belongs to the host and the owner key of its domain: after the domain changes hands it must be installed again.
---
--- The manifest is `https://<host>/.well-known/trunkline-app.json`, at most 2048 bytes (see
--- `trunkline.notify.Manifest`). `notify` serves one itself; a file `trunkline-app.json` of the site works too.
--- A page offers installing with `<a href="trunkline:install">` and links a phone to an account with
--- `<a href="trunkline:notify?code=CODE">`. Both work only on secure pages.
---
--- The phone's calls are POSTs to `/.trunkline/notify/subscribe|pending|unsubscribe`, signed with its key; a
--- refusal is `{ok = false, code}` with `denied`, `rate_limited`, `invalid`, `code`, `bad_signature`, `limit`,
--- `revoked`, `replay` or `insecure`.

--- A site's notices.
--- ```lua
--- local notify = require("trunkline.notify")
--- local farm = assert(notify.new("/farm-app", { host = "farm.mc", name = "Farm" }))
--- local code = assert(farm:code("uid-ada")) -- show on a signed-in page
--- print('<a href="trunkline:notify?code=' .. code .. '">Link</a>')
--- local id, why = farm:send("uid-ada", { title = "Wheat is ripe", path = "/field" })
--- print(id or why) -- not_found until her phone subscribes
--- print(farm:broadcast({ title = "Harvest day" }))
--- -- in the site's handler:
--- -- if farm:handle(request, response) then return end
--- ```
---@class trunkline.notify
---@field PREFIX string  "trunkline-notify-v1".
---@field PATH string  "/.trunkline/notify/".
---@field MANIFEST string  "/.well-known/trunkline-app.json".
---@field WAKE_PORT integer  5063.
---@field CODE_SECONDS integer  Life of a code: 300.
---@field CODE_TRIES integer  Bad signatures before a code is dropped: 5.
---@field MAX_SUBSCRIBERS integer  128.
---@field PER_SUBSCRIBER integer  Notices waiting for one phone: 8.
---@field MAX_PERSONAL integer  Personal notices waiting in all: 200.
---@field MAX_BROADCASTS integer  Broadcasts kept: 20.
---@field MAX_BROADCAST_BYTES integer  8192.
---@field MAX_STATE integer  Bytes of the state file: 49152.
---@field TTL integer  Default life of a notice, seconds: 86400.
---@field MAX_TTL integer  7 days, in seconds.
---@field REPLY_NOTICES integer  Notices in one reply: 8.
---@field REPLY_BYTES integer  7500.
---@field STALE_SECONDS integer  A subscriber unheard of this long may make room for a new one: 30 days.
local notify = {}

--- The bytes a phone signs: the parts joined by line breaks.
--- ```lua
--- local notify = require("trunkline.notify")
--- print(notify.message("farm.mc", "pending", 1, "{}"))
--- ```
---@param host string
---@param op "subscribe"|"pending"|"unsubscribe"
---@param counter integer  0 to subscribe, then ever higher.
---@param body string
---@return string bytes
function notify.message(host, op, counter, body) end

--- Keeps the links and waiting notices in `dir/state`.
--- Fails: invalid, denied
--- ```lua
--- local notify = require("trunkline.notify")
--- local door = assert(notify.new("/door-app", { host = "door.mc", notices = false }))
--- print(door.name, #door:subscribers())
--- ```
---@param dir string
---@param options? trunkline.notify.NewOptions  Without it `host` is missing and the call fails.
---@return trunkline.notify.Site? site
---@return string? code
---@return string? message
function notify.new(dir, options) end

--- For `notify.new`.
---@class trunkline.notify.NewOptions
---@field host? string  The site's host name. Without it the call fails.
---@field name? string  1 to 24 characters. Default: the host, cut to 24.
---@field version? string  At most 16 characters. Default none.
---@field icon? string  Path on the site of an nfp of at most 16 by 16 and 512 bytes. Default none.
---@field start? string  Path the app opens. Default "/".
---@field notices? boolean  false for an app which only installs. Default true.
---@field permissions? string[]  What the app asks of the phone besides notices: of "calls", "texts", "contacts". Default none.
---@field events? trunkline.events.Journal  For `app.subscribed {host, subscription, account}` and `app.unsubscribed {host, subscription, account, reason}` (reason: `phone`, `revoked`, `expired`). Default none.

--- The app manifest. At most 2048 bytes; redirects are not followed; `icon` and `start` are paths of the same
--- site, at most 128 characters.
--- Example: { manifest = 1, name = "Shop", version = "1", icon = "/i.nfp", start = "/app", permissions = { "notices" } }
---@class trunkline.notify.Manifest
---@field manifest integer  1.
---@field name string  1 to 24 characters.
---@field version? string  At most 16 characters. Missing when not given.
---@field icon? string  Missing without an icon.
---@field start? string  Missing means "/".
---@field permissions? string[]  Of "calls", "texts", "contacts", "notices" (or "notify"). The holder is asked and may switch each off. Missing means none.

--- A notice to send.
---@class trunkline.notify.NoticeOptions
---@field title? string  1 to 40 characters on one line. Without it the call fails.
---@field body? string  At most 120 characters on one line. Default "".
---@field path? string  A path of this site which a tap opens. Default none.
---@field ttl? number  Seconds, 1 to 604800. Default 86400.

--- One phone which is subscribed.
--- Example: { id = "0123456789abcdef0123456789abcdef", account = "uid-ada", since = 1735000000000, seen = 1735000000000 }
---@class trunkline.notify.Subscriber
---@field id string  The subscription.
---@field account? string  Missing for one which gets broadcasts only.
---@field since integer  Milliseconds since 1970.
---@field seen integer  Milliseconds since 1970.

--- What `notify.new` gives. Every call reads the file again when it changed.
--- Probe: require("trunkline.notify").new("/probe-notify", { host = "probe.mc", version = "1", icon = "/i.nfp", events = require("trunkline.events").open({ dir = "/probe-events" }) })
---@class trunkline.notify.Site
---@field host string
---@field name string
---@field version? string  Missing when not given.
---@field icon? string  Missing when not given.
---@field start string
---@field notices boolean
---@field events? table  Missing when not given.
---@field path string  The state file.
---@field private asks string[]  The `permissions` given to `new`.
---@field private counters table
---@field private perAddress table
---@field private overall table
---@field private perSubscriber table
---@field private broadcasts table
---@field private state? table  Missing only before the first load.
---@field private data? string|boolean  Missing without a state file.
---@field private udp? table  Missing until a phone is woken.
local Site = {}

--- A one-time code, 8 characters, good for 5 minutes, which the page offers as `trunkline:notify?code=CODE`.
--- Pass the account's uid, not its name. A new code for an account replaces its last one.
--- Fails: invalid, limit, denied
---@param account string  1 to 64 characters.
---@return string? code
---@return string? why
---@return string? message
function Site:code(account) end

--- A notice for the phones of one account. All of its phones get it or none.
--- Fails: invalid, not_found, limit, rate_limited, denied
--- ```lua
--- local app = assert(require("trunkline.notify").new("/mine-app", { host = "mine.mc" }))
--- local id, code, message = app:send("uid-bo", { title = "Ore is in" })
--- print(id or (code .. ": " .. message))
--- ```
---@param account string
---@param notice trunkline.notify.NoticeOptions
---@return integer? id
---@return string? code
---@return string? message
function Site:send(account, notice) end

--- The same notice for every subscriber, at most 3 an hour; the oldest gives way.
--- Fails: invalid, rate_limited, limit, denied
--- ```lua
--- local app = assert(require("trunkline.notify").new("/fair-app", { host = "fair.mc" }))
--- print(app:broadcast({ title = "Fair opens", ttl = 3600 }))
--- ```
---@param notice trunkline.notify.NoticeOptions
---@return integer? id
---@return string? code
---@return string? message
function Site:broadcast(notice) end

--- Who is subscribed, the oldest first.
---@return trunkline.notify.Subscriber[] subscribers
function Site:subscribers() end

--- Ends the subscription with this id, or every one of an account. Call it when an account is removed.
--- Fails: not_found, limit
--- ```lua
--- local app = assert(require("trunkline.notify").new("/inn-app", { host = "inn.mc" }))
--- print(select(2, app:revoke("uid-gone")))
--- ```
---@param idOrAccount string
---@return integer? count
---@return string? code
---@return string? message
function Site:revoke(idOrAccount) end

--- Answers the manifest and the phone's requests; false for any other path, which the application then handles.
---@param request trunkline.web.Request
---@param response trunkline.web.Response
---@return boolean handled
function Site:handle(request, response) end

--- Adds the manifest and the phone's calls to the handlers of your own https `http.server`.
---@param handlers table<string, function>
---@return table<string, function> handlers
function Site:mount(handlers) end

---@private
function Site:_load() end

---@private
function Site:_save() end

---@private
function Site:_expire() end

---@private
function Site:_seq() end

---@private
function Site:_emit(kind, id, account, reason) end

---@private
function Site:_wake(targets) end

---@private
function Site:_manifest(request, response) end

---@private
function Site:_entry(code) end

---@private
function Site:_reclaim() end

---@private
function Site:_subscribe(request, response, message) end

---@private
function Site:_account(request, response, id, sub, body) end

---@private
function Site:_pending(response, sub, body, changed) end

return notify
