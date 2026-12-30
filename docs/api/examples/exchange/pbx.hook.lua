---@meta pbx.hook
--- Not part of the mod: this module is in `examples/exchange/`. With the folder in `/pkg/exchange`, set
--- `package.path = "/pkg/exchange/?.lua;" .. package.path` before `require("pbx.hook")`.
---
--- On: computer, turtle
---
--- Runs a phone exchange's hook file (`pbx.server` uses it). The file returns
--- `{ ask = function(q), used = function(u) }`, both optional. `ask` may not wait; `used` may.

--- The hook of an exchange.
--- ```lua
--- local hooks = require("pbx.hook")
--- local hook = hooks.new({ data = "/pbx", clock = os.clock, log = print })
--- hook:refresh()
--- print(hook:ask({ kind = "call", to = "200" }))
--- ```
---@class pbx.hook
---@field QUEUE integer  Records waiting for `used`, 256.
---@field SLOW_MS integer  A call longer than this is slow, 500.
---@field LIMIT_MS integer  A stretch without waiting ends here, 2000.
---@field USED_MS integer  A whole `used` call, waiting included, 10000.
local hooks = {}

--- A hook. Nothing is read until `refresh`.
---@param options pbx.hook.Options
---@return pbx.hook.Hook hook
function hooks.new(options) end

--- For `new`.
---@class pbx.hook.Options
---@field data? string  Folder of the exchange. Without it no file is read.
---@field log fun(line: string)  Told of problems.
---@field clock fun(): number  Seconds.

--- One hook.
--- Probe: require("pbx.hook").new({ clock = os.clock, log = print })
---@class pbx.hook.Hook
---@field data? string  Missing without a folder.
---@field log fun(line: string)
---@field clock fun(): number
---@field name string  File name in `data`, "hook.lua" by default.
---@field fail "allow"|"refuse"  What `ask` does when the hook does not work.
---@field private slow integer
---@field private logged number
---@field private failing? boolean
---@field private text? string
---@field private functions? table
---@field private off? boolean
---@field private queue? table
---@field private state? table
---@field private lost? integer
---@field private dirty? boolean
---@field private stateDirty? boolean
---@field private job? table
local Hook = {}

---@private
function Hook:_problem(text) end
---@private
function Hook:_run(f, ...) end
---@private
function Hook:_failed() end
---@private
function Hook:_load() end
---@private
function Hook:_add(record) end
---@private
function Hook:_resume(job, ...) end
---@private
function Hook:_finish(job, ok) end

--- Loads the file again if its name or text changed.
---@param name? string  Default "hook.lua".
---@param fail? "allow"|"refuse"  Default "allow".
function Hook:refresh(name, fail) end

--- "HOOK failing" while the hook does not work, else nil.
---@return string? status
function Hook:status() end

--- Asks the hook whether something may happen. Without a hook it may.
---@param question table  Handed to the hook's `ask`.
---@return boolean allowed
---@return integer|string|nil maxSecondsOrReason  When allowed the longest time in seconds, if the hook gave one; else why not.
function Hook:ask(question) end

--- Whether somebody is to be told what was used.
---@return boolean listens
function Hook:listens() end

--- Writes what waits to the folder.
function Hook:save() end

--- Queues a record of a call or text for the hook's `used`.
---@param record table  `{id, kind, from, to, seconds}`.
function Hook:used(record) end

--- Tells the hook which numbers were assigned or released since last time.
---@param current table<string, string>  Number to who holds it.
function Hook:numbers(current) end

--- Tells the hook that a number logged in from a new address.
---@param number string
---@param address string
---@param use? string  Keeps kinds of program apart, such as "texts". Default: phones.
function Hook:online(number, address, use) end

--- Queues calls which ended since last time.
---@param records pbx.cdr.Records
---@param record fun(row: pbx.cdr.Record): table  Makes the record given to `used`.
function Hook:calls(records, record) end

--- Gives waiting records to `used`, one at a time.
function Hook:deliver() end

--- Hand every computer event to this, for a `used` which waits.
---@param name string
---@param ... any  The event's values.
function Hook:event(name, ...) end

return hooks
