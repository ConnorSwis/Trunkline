---@meta trunkline.service
--- On: computer, turtle
---
--- Background services: the list is in `/etc/service.cfg` and a supervisor keeps the enabled ones running,
--- restarting one which stops (after 1 s, doubling to 60 s). The `service` program does the same from the shell.
--- Failures return `nil, code, message`.

--- The service module.
--- ```lua
--- local service = require("trunkline.service")
--- assert(service.enable("harvester", "farm/harvest", { "north" }))
--- print(table.concat(service.names(service.load()), " "))
--- ```
---@class trunkline.service
---@field CONFIG string  `/etc/service.cfg`.
---@field DIR string  `/srv/service`.
---@field STATUS string  `/srv/service/status`.
---@field STARTUP string  The startup file it adds.
---@field MARKER string  First line of that file.
---@field MAX_BACKOFF integer  Seconds, 60.
---@field STABLE integer  Seconds of running after which the delay starts anew, 60.
---@field KNOWN table<string, string>  Daemons enabled by name alone, with what each is.
local service = {}

--- A token which changes at every reboot.
---@return string token
function service.bootId() end

--- The settings.
--- Fails: invalid
---@return trunkline.service.Config? config
---@return string? code
---@return string? message
function service.load() end

--- Service names, sorted.
---@param config trunkline.service.Config
---@return string[] names
function service.names(config) end

--- Whether any service is enabled.
---@return boolean any
function service.anyEnabled() end

--- Adds or updates a service and enables it.
--- Fails: invalid, limit
---@param name string  1 to 32 letters, digits, `_`, `-`; not `status`.
---@param command? string  Program. Default: the one it has, else the name.
---@param args? string[]  Default: none, or those it has when `command` is omitted.
---@return true? ok
---@return string? code
---@return string? message
function service.enable(name, command, args) end

--- Disables a service.
--- Fails: invalid, not_found, limit
---@param name string
---@return true? ok
---@return string? code
---@return string? message
function service.disable(name) end

--- Stops until `start` or the next reboot.
--- Fails: invalid, not_found, limit
---@param name string
---@return true? ok
---@return string? code
---@return string? message
function service.stop(name) end

--- Starts a stopped, enabled service.
--- Fails: invalid, not_found, limit
---@param name string
---@return true? ok
---@return string? code
---@return string? message
function service.start(name) end

--- Restarts an enabled service.
--- Fails: invalid, not_found, limit
---@param name string
---@return true? ok
---@return string? code
---@return string? message
function service.restart(name) end

--- What the supervisor last reported.
---@return trunkline.service.Status status
function service.status() end

--- The log file of a service.
---@param name string
---@return string path
function service.logPath(name) end

--- The last log lines.
--- Fails: invalid
---@param name string
---@param count? integer  Default 15.
---@return string[]? lines
---@return string? code
---@return string? message
function service.tail(name, count) end

--- Makes services start after a reboot on computers without tabs.
--- Fails: exists, limit
---@return true? ok
---@return string? code
---@return string? message
function service.installStartup() end

--- Removes that startup file, if it is the one added.
function service.removeStartup() end

--- Runs the enabled services until terminated.
--- Fails: in_use
---@async
---@param options trunkline.service.SuperviseOptions
---@return true? ok
---@return string? code
---@return string? message
function service.supervise(options) end

--- Options of `supervise`.
---@class trunkline.service.SuperviseOptions
---@field shell table  The `shell` API.
---@field interactive? boolean  Also run a prompt. Default false.

--- The settings file.
--- Example: { services = { webd = { command = "webd", args = {}, enabled = true, generation = 0 } } }
---@class trunkline.service.Config
---@field services table<string, trunkline.service.Entry>

--- One service.
--- Example: { command = "harvest", args = { "north" }, enabled = true, generation = 0 }
---@class trunkline.service.Entry
---@field command string
---@field args string[]
---@field enabled boolean
---@field generation integer  Raised by each restart.
---@field stopped? string  Boot token of a stop. Missing unless stopped.

--- The supervisor's report.
--- Example: { alive = false, services = {} }
---@class trunkline.service.Status
---@field alive boolean  Whether a supervisor reported in the last 15 s.
---@field services table<string, trunkline.service.State>
---@field boot? string  Missing when not alive.
---@field at? integer  Milliseconds since 1970. Missing when not alive.

--- One running or waiting service.
--- Example: { state = "waiting", restarts = 2, detail = "program not found: harvest" }
---@class trunkline.service.State
---@field state "running"|"waiting"|"stopped"
---@field restarts integer
---@field detail? string  Why it stopped. Missing while running.

return service
