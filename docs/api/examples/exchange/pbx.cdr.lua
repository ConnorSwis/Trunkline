---@meta pbx.cdr
--- Not part of the mod: this module is in `examples/exchange/`. With the folder in `/pkg/exchange`, set
--- `package.path = "/pkg/exchange/?.lua;" .. package.path` before `require("pbx.cdr")`.
---
--- On: computer, turtle
---
--- Call records of a phone exchange (`pbxd` uses it): one record for each call leg, with numbers, times and how
--- the call ended. No words, sound or contacts. It records only calls which the exchange says it redirected.

--- Call records.
--- ```lua
--- local records = assert(require("pbx.cdr").open("/calls"))
--- local call = "0123456789abcdef"
--- records:introduced(call, "100@base.mc", "200@base.mc")
--- records:report({ call = call, from = "100@base.mc", peer = "200@base.mc", side = "out",
---   state = "up", talk = 5, held = 0 }, "100")
--- print(records:stats().running)
--- ```
---@class pbx.cdr
---@field MAX_OPEN integer  Calls recorded at once, 64.
---@field MAX_CLOSED integer  Finished records kept, 500.
---@field MAX_BYTES integer  Bytes of finished records, 65536.
---@field MAX_INTRODUCED integer  Redirected calls waiting for an answer, 256.
---@field INTRODUCED_SECONDS integer  3600.
---@field MAX_SIDS integer  Numbers with a subscriber id, 1024.
---@field LOST_SECONDS integer  Without a report for this long a record closes as "lost", 150.
---@field GRACE_SECONDS integer  Wait for the other side after one ended, 10.
---@field FLUSH_SECONDS integer  Running calls are written at most this often, 60.
local cdr = {}

--- Opens the records of a folder.
--- Fails: invalid
---@param dir string
---@param options? pbx.cdr.OpenOptions  Default: every field's own default.
---@return pbx.cdr.Records? records
---@return string? code
---@return string? message
function cdr.open(dir, options) end

--- For `open`.
---@class pbx.cdr.OpenOptions
---@field events? trunkline.events.Journal  Told of attempted, answered and ended calls. Default: nothing is told.
---@field clock? fun(): number  Seconds. Default: since 1970.
---@field maxOpen? integer  Default 64.
---@field maxClosed? integer  Default 500.
---@field maxBytes? integer  Default 65536.

--- The records of one folder.
--- Probe: require("pbx.cdr").open("/probe-cdr")
---@class pbx.cdr.Records
---@field dir string
---@field events? trunkline.events.Journal  Missing without one.
---@field clock function
---@field maxOpen integer
---@field maxClosed integer
---@field maxBytes integer
---@field unrecorded integer  Calls not recorded because too many ran.
---@field private introducedCalls table
---@field private dirty boolean
---@field private flushed number
---@field private running table
---@field private closed table
local Records = {}

---@private
function Records:_saveRunning() end
---@private
function Records:_emit(type_, data, options) end
---@private
function Records:_closedRow(call) end
---@private
function Records:_close(record) end

--- The exchange redirected this call; only such calls are recorded.
--- Fails: invalid
---@param call string  8 to 36 characters of 0-9, a-f and -.
---@param from string  Such as "100@base.mc", at most 128 characters.
---@param to string
---@return true? ok
---@return string? code
---@return string? message
function Records:introduced(call, from, to) end

--- A call which was only asked for: emits `call.attempted`.
---@param call string
---@param from string
---@param to string
---@param result string  A short word such as "busy".
function Records:attempted(call, from, to, result) end

--- Takes one report of a phone. "not_found": a call this exchange did not redirect; "denied": not the sender's.
--- Fails: invalid, denied, not_found, limit
---@param message pbx.cdr.ReportOptions
---@param number string  The number the sender is registered for, checked by the exchange.
---@param info? pbx.cdr.InfoOptions  Default: none.
---@return true? ok
---@return string? code
---@return string? message
function Records:report(message, number, info) end

--- Closes what is due and writes progress. Returns when to call again, on the store's clock, or nil.
---@return number? dueAt
function Records:tick() end

--- Writes what is only in memory; call it when the exchange stops.
--- Fails: limit
---@return true? ok
---@return string? code
---@return string? message
function Records:flush() end

--- The record of one call, finished or running.
--- Fails: not_found
---@param call string
---@return pbx.cdr.Record|pbx.cdr.Running|nil record
---@return string? code
---@return string? message
function Records:get(call) end

--- Finished records, oldest first. Returns them, the number to ask from next time, and whether records after
--- `since` are already gone.
---@param options? pbx.cdr.ListOptions  Default: the first 50 kept.
---@return pbx.cdr.Record[] records
---@return integer next
---@return boolean gap
function Records:list(options) end

--- Counts and limits.
---@return pbx.cdr.Stats stats
function Records:stats() end

--- The subscriber id (16 hex digits) of this assignment of a number. A new holder gets a new id.
--- Fails: invalid, limit
---@param number string  Up to 16 digits.
---@param holder string  What tells one assignment from another, 1 to 128 characters.
---@return string? sid
---@return string? code
---@return string? message
function Records:sid(number, holder) end

--- The number was given up.
--- Fails: invalid, limit
---@param number string
---@return true? ok
---@return string? code
---@return string? message
function Records:release(number) end

--- A phone's report of a call.
---@class pbx.cdr.ReportOptions
---@field call string
---@field from string
---@field peer string
---@field side "out"|"in"
---@field state "answered"|"up"|"ended"
---@field talk integer  Seconds talking.
---@field held integer  Seconds on hold.
---@field reason? string  With "ended": a word of small letters and _. Default "hangup".
---@field prev? string  The call this one follows. Default none.
---@field conference? boolean  Default false.

--- What the exchange knows about the reporter.
---@class pbx.cdr.InfoOptions
---@field sid? string  Subscriber id of the caller. Default none.
---@field verified? boolean  Default false.

--- For `list`.
---@class pbx.cdr.ListOptions
---@field since? integer  Sequence number. Default 0.
---@field max? integer  Default 50.
---@field number? string  Only calls of this number, as caller or called. Default: all.

--- A finished record.
--- Example: { seq = 1, call = "0123456789abcdef", from = "100@farm.mc", to = "200@farm.mc", sid = "ab", at = 1798346419152, ended = 1798346419153, talkSec = 3, heldSec = 0, reason = "hangup" }
---@class pbx.cdr.Record
---@field seq integer
---@field call string
---@field from string
---@field to string
---@field sid? string  Missing when the exchange gave none.
---@field at integer  Answered, milliseconds since 1970.
---@field ended integer  Milliseconds since 1970.
---@field talkSec integer
---@field heldSec integer
---@field reason string  Such as "hangup" or "lost".
---@field conference? boolean  Missing unless it was one.
---@field prev? string  Missing unless it follows a call.

--- A record still running, as `get` gives it.
--- Example: { call = "0123456789abcdef", from = "100@farm.mc", to = "200@farm.mc", sid = "ab", at = 1798346419152, since = 1798346419.152, closeAt = 1798346429.152, out = { talk = 3, held = 0, seen = 1798346419.152, done = true, reason = "hangup" } }
---@class pbx.cdr.Running
---@field call string
---@field from string
---@field to string
---@field sid? string  Missing when the exchange gave none.
---@field at integer  Milliseconds since 1970.
---@field since number  When the call was introduced, seconds.
---@field closeAt? number  Missing until one side ended.
---@field out? pbx.cdr.Side  The caller's side. Missing until it reports.
---@field in? pbx.cdr.Side  The called side. Missing until it reports.
---@field inNumber? string  Missing until the called side reports.
---@field conference? boolean  Missing unless it is one.
---@field prev? string  Missing unless it follows a call.

--- What one side reported.
--- Example: { talk = 3, held = 0, seen = 1798346419.152, done = true, reason = "hangup" }
---@class pbx.cdr.Side
---@field talk integer
---@field held integer
---@field seen number  Seconds.
---@field done? boolean  Missing until it ended.
---@field reason? string  Missing until it ended.

--- Counts of the store.
--- Example: { running = 0, kept = 1, dropped = 0, unrecorded = 0, maxRunning = 64, maxKept = 500, maxBytes = 65536 }
---@class pbx.cdr.Stats
---@field running integer
---@field kept integer
---@field dropped integer
---@field unrecorded integer
---@field maxRunning integer
---@field maxKept integer
---@field maxBytes integer

return cdr
