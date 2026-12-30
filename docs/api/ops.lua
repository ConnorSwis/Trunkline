---@meta trunkline.ops
--- On: computer, turtle
---
--- An operation which happens once, also across restarts.
--- What is about to be done is written down before it is done. After a stop in between, `verify` looks at the world
--- and says whether it happened. When nothing can tell, a person decides (review), with what is known as evidence.

--- A journal of operations.
--- ```lua
--- local ops = require("trunkline.ops")
--- local journal = ops.open("/bakery")
--- local function bake()
---   return journal:run("loaf-1", "bake", { loaves = 1 }, {
---     apply = function(data) return true, data.loaves end })
--- end
--- print(bake())
--- print(bake()) -- done already: nothing happens twice
--- ```
---@class trunkline.ops
---@field MAX integer  Unfinished operations: 200.
---@field MAX_REVIEW integer  50.
---@field MAX_RESULTS integer  Finished ones which keep their result: 200.
---@field MAX_DONE integer  Finished ids remembered: 1000.
---@field KEEP integer  Milliseconds a finished id is remembered at least: 7 days.
---@field MAX_MARKS integer  512.
---@field MAX_DATA integer  Bytes of an operation's data: 2048.
---@field MAX_RESULT integer  1024.
---@field MAX_EVIDENCE integer  512.
local ops = {}

--- The operations kept in `dir`.
--- Fails: invalid
---@param dir string
---@param options? trunkline.ops.OpenOptions  Default: every field's own default.
---@return trunkline.ops.Journal? journal
---@return string? code
---@return string? message
function ops.open(dir, options) end

--- For `ops.open`.
---@class trunkline.ops.OpenOptions
---@field max? integer  Unfinished operations. Default 200.
---@field maxDone? integer  Finished ids remembered. Default 1000.
---@field events? trunkline.events.Journal  Told `order.review {op, kind, ref?, reason}`. Default none.

--- Says whether an interrupted operation was done: "done", "not_done" or "unknown".
---@alias trunkline.ops.Verify fun(data: table, id: string): "done"|"not_done"|"unknown", string?

--- How to do an operation.
--- Example: { apply = function() return true end }
---@class trunkline.ops.Steps
---@field apply fun(data: table, id: string): boolean, any, any  Returns true and a result, or false, code, message and nothing done.
---@field verify? trunkline.ops.Verify  Asked after a stop in the middle. Missing: nothing can tell, so a person decides.

--- A transfer for `move`.
--- Example: { id = "m1", from = "minecraft:chest_0", to = "minecraft:chest_1", item = "minecraft:coal", count = 8 }
---@class trunkline.ops.Transfer
---@field id? string  Without it the call fails.
---@field from? string  Peripheral name. Without it the call fails.
---@field to? string  Peripheral name. Without it the call fails.
---@field item? string  A key of `trunkline.items`. Without it the call fails.
---@field count? integer  1 to 100000. Without it the call fails.

--- One operation.
--- Example: { id = "loaf-1", kind = "bake", state = "done", at = 1735000000000, result = 1 }
---@class trunkline.ops.Record
---@field id string
---@field kind string
---@field state "pending"|"doing"|"done"|"failed"|"review"
---@field at integer  Milliseconds since 1970 of the last change.
---@field data? table  Missing for a finished one.
---@field result? any  Of the newest finished ones. Missing otherwise.
---@field evidence? string  Why a person looks. Missing otherwise.
---@field outcome? "refunded"  Missing otherwise.
---@field by? string  Who resolved it. Missing otherwise.
---@field note? string  Missing otherwise.

--- A journal of operations.
--- Probe: require("trunkline.ops").open("/probe-ops", { events = require("trunkline.events").open({ dir = "/probe-ops-events" }) })
---@class trunkline.ops.Journal
---@field dir string
---@field path string
---@field max integer
---@field maxDone integer
---@field events? table  Missing unless given.
local Journal = {}

--- Does something once. A second call with a finished id returns true and the earlier result. An id belongs to one
--- kind. `busy`: it is running now; `review`: a person has to look.
--- Fails: invalid, busy, review, limit, conflict
---@async
---@param id string  1 to 64 characters.
---@param kind string  At most 32 characters.
---@param data? table  Kept with the record, at most 2048 bytes. Default: what the record has.
---@param steps trunkline.ops.Steps
---@return true? ok
---@return any? resultOrCode
---@return string? message
function Journal:run(id, kind, data, steps) end

--- Moves items between two inventories on the network, once. With `full` a fourth value says how many of `count`
--- are across by now; call again for the rest. After a restart the counts decide only when no other move of that
--- item has touched either inventory since; else a person looks.
--- Fails: invalid, not_found, full, busy, review, limit, conflict
---@async
---@param transfer trunkline.ops.Transfer
---@return true? ok
---@return integer|string countOrCode
---@return string? message
function Journal:move(transfer) end

--- Decides the moves an earlier run left in the middle. Call it at the start, before anything new moves.
---@return true? ok
---@return string? code
---@return string? message
function Journal:settle() end

--- Whether one more operation could be noted now. Writes nothing.
--- Fails: limit, invalid
---@return true? ok
---@return string? code
---@return string? message
function Journal:room() end

--- The record of an id.
--- Fails: not_found, invalid
---@param id string
---@return trunkline.ops.Record? record
---@return string? code
---@return string? message
function Journal:get(id) end

--- The operations which need a person, oldest first: `{id, kind, at, data, evidence}`.
---@return trunkline.ops.Record[]? records
---@return string? code
---@return string? message
function Journal:review() end

--- What a person found: "done" (it happened), "retry" (it did not: the next run does it) or "refunded".
--- Fails: invalid, not_found, conflict, limit
---@param id string
---@param outcome "done"|"retry"|"refunded"
---@param by string  Who decided.
---@param note? string  At most 120 characters kept. Default none.
---@return true? ok
---@return string? code
---@return string? message
function Journal:resolve(id, outcome, by, note) end

--- Drops a finished record at once, once your own record says it is done.
--- Fails: conflict, invalid, limit
---@param id string
---@return true? ok
---@return string? code
---@return string? message
function Journal:forget(id) end

---@private
function Journal:_load() end

---@private
function Journal:_save(records) end

---@private
function Journal:_room(records) end

---@private
function Journal:_done(records, id, record, result, outcome) end

---@private
function Journal:_review(records, id, record, evidence) end

---@private
function Journal:_run(id, kind, data, steps) end

---@private
function Journal:_mark(d) end

return ops
