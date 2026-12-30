---@meta _
--- Kind: peripheral trunkline_rack
--- On: computer, turtle
---
--- A server rack, which keeps its chunk running. It is not a network node: it has no `linked`, its
--- counters are loaded ticks, it has no password, and `factoryReset` fails with `invalid`.

--- A server rack as a peripheral. Has the methods of every block.
--- ```lua norun: needs a server rack standing in a world
--- local rack = peripheral.find("trunkline_rack")
--- local info = rack.info()
--- if not info.active then print("idle: " .. info.detail) end
--- ```
--- No example: a block in a world.
---@class trunkline_rack : trunkline.Device
local Rack = {}

--- `info` of this block.
--- Fails: not_found, unreachable
---@async
---@return trunkline.RackInfo? info
---@return string? code
---@return string? message
function Rack.info() end

--- What a rack adds to `info`. What is in the chunk is listed only on the screen, for the owner.
--- Example: { type = "trunkline_rack", deviceId = "02:c7:cd:bb:27:30", unlocked = false, active = true, detail = "loading its chunk", counters = { loadedTicks = 91 }, enabled = true, loadedSeconds = 40, interfaces = 1, maxInterfaces = 8, owned = 1, maxPerPlayer = 4 }
---@class trunkline.RackInfo : trunkline.DeviceInfo
---@field counters trunkline.RackCounters  Loaded ticks.
---@field active boolean  Whether it keeps its chunk running.
---@field detail string  Why or why not, in English.
---@field enabled boolean  Switched by an operator.
---@field loadedSeconds integer
---@field interfaces integer  Network interfaces with a computer, in its chunk.
---@field maxInterfaces integer
---@field owned? integer  Running racks of the same owner. Missing for a rack nobody owns.
---@field maxPerPlayer? integer  Missing with `owned`.

--- Counters of a server rack.
--- Example: { loadedTicks = 91 }
---@class trunkline.RackCounters
---@field loadedTicks integer  Game ticks spent loading its chunk (20 a second).
