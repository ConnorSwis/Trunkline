---@meta trunkline.log
--- On: computer, turtle
---
--- Bounded rotating logs: a log takes at most about `maxBytes` times `keep + 1`. On a full disk the old
--- generations are deleted.

--- The log module.
--- ```lua
--- local log = require("trunkline.log").open("/logs/gate.log", { echo = true })
--- log:info("gate %s by %s", "opened", "Ann")
--- ```
---@class trunkline.log
local log = {}

--- A log file. Nothing is written yet.
---@param path string
---@param options? trunkline.log.Options  Default: every field's own default.
---@return trunkline.log.Log log
function log.open(path, options) end

--- Text made safe for one line: control characters become `?`, at most 512 bytes.
---@param text any
---@return string clean
function log.clean(text) end

--- Settings of `open`.
---@class trunkline.log.Options
---@field maxBytes? integer  Bytes of one file. Default 16384.
---@field keep? integer  Old files kept. Default 2.
---@field echo? boolean  Also print. Default false.

--- One open log.
--- Probe: require("trunkline.log").open("/probe.log")
---@class trunkline.log.Log
---@field path string
---@field maxBytes integer
---@field keep integer
---@field echo boolean
---@field dropped integer  Lines which could not be written.
local Log = {}

--- Moves the file to the next generation.
function Log:rotate() end

--- Writes one line.
--- Fails: limit
---@param line string
---@return true? ok
---@return string? code
---@return string? message
function Log:write(line) end

--- A line `<seconds> INFO <message>`. With more arguments the message is a format.
--- Fails: limit
---@param message string
---@param ... any  For `string.format`.
---@return true? ok
---@return string? code
function Log:info(message, ...) end

--- As `info`, marked WARN.
--- Fails: limit
---@param message string
---@param ... any
---@return true? ok
---@return string? code
function Log:warn(message, ...) end

--- As `info`, marked ERROR.
--- Fails: limit
---@param message string
---@param ... any
---@return true? ok
---@return string? code
function Log:error(message, ...) end

return log
