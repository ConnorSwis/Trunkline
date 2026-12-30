---@meta trunkline.limit
--- On: computer, turtle
---
--- Request limits for each key (such as a client's address), kept in memory.

--- The limit module.
--- ```lua
--- local limit = require("trunkline.limit").new(2, 60)
--- for press = 1, 3 do
---   print(press, limit:take("door button"))
--- end
--- ```
---@class trunkline.limit
local limit = {}

--- Allows `requests` in each `per` seconds for each key, with bursts up to `requests`.
---@param requests integer  At least 1.
---@param per number  Seconds, at least 0.05.
---@param maxKeys? integer  Keys remembered. Default 256.
---@return trunkline.limit.Limit limiter
function limit.new(requests, per, maxKeys) end

--- One limiter.
--- Probe: require("trunkline.limit").new(2, 60)
---@class trunkline.limit.Limit
---@field requests number
---@field per number  Seconds.
---@field maxKeys integer
---@field private buckets table
---@field private count integer
---@field private clock function
local Limit = {}

---@private
function Limit:_prune(now) end

--- Takes one request. False also when every slot is busy.
---@param key any  Who asks.
---@return boolean allowed
---@return integer? wait  Whole seconds to wait, when refused.
function Limit:take(key) end

return limit
