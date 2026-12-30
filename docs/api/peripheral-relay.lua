---@meta _
--- Kind: peripheral trunkline_relay
--- On: computer, turtle
---
--- Redstone through a network relay next to the computer or on its wired modem. It works only after the owner has
--- switched attached control on, on the relay's screen; with a password set it needs `unlock` too. Sides are
--- `top`, `bottom`, `front`, `back`, `left` and `right`, seen from the relay's front. A change of input queues
--- `trunkline_relay`.

--- The relay as `peripheral.find("trunkline_relay")` gives it. Also has the methods of every block.
--- ```lua norun: needs a relay standing in a world
--- local relay = peripheral.find("trunkline_relay")
--- assert(relay.setOutput("back", 15))
--- ```
---@class trunkline_relay : trunkline.Device
local Relay = {}

--- `info` of this block.
--- Fails: not_found, unreachable
---@async
---@return trunkline.RelayInfo? info
---@return string? code
---@return string? message
function Relay.info() end

--- The redstone power coming in on a side.
--- Fails: denied, invalid, not_found, unreachable
---@async
---@param side string
---@return integer? power  0 to 15.
---@return string? code
---@return string? message
function Relay.getInput(side) end

--- The power coming in on every side, by the side's name.
--- Fails: denied, not_found, unreachable
---@async
---@return table<string, integer>? power
---@return string? code
---@return string? message
function Relay.getInputs() end

--- The power the relay gives on a side.
--- Fails: denied, invalid, not_found, unreachable
---@async
---@param side string
---@return integer? power  0 to 15.
---@return string? code
---@return string? message
function Relay.getOutput(side) end

--- Sets the power the relay gives on a side.
--- Fails: denied, invalid, not_found, unreachable
---@async
---@param side string
---@param power integer  0 to 15.
---@return true? ok
---@return string? code
---@return string? message
function Relay.setOutput(side, power) end

--- Makes another key and returns it; the old one stops working. Needs the device password.
--- Fails: denied, not_found, rate_limited, unreachable
--- ```lua norun: needs the block standing in a world
--- local relay = peripheral.find("trunkline_relay")
--- assert(relay.unlock("password"))
--- local key = assert(relay.newKey())
--- ```
---@async
---@return string? key
---@return string? code
---@return string? message
function Relay.newKey() end

--- What a relay adds to `info`, as its screen says. Attached control is not needed.
--- Example: { type = "trunkline_relay", deviceId = "02:8b:f1:71:37:80", unlocked = true, linked = true, address = "10.0.1.20", port = 5076, attached = true, keySet = true, key = "ABCDEFGH23456789JKMNPQRS", counters = { rxPackets = 0, txPackets = 0, rxBytes = 0, txBytes = 0, drops = 0 } }
---@class trunkline.RelayInfo : trunkline.DeviceInfo
---@field address? string  Missing while it has none.
---@field port? integer  This and the next two are missing while locked.  Missing while locked.
---@field attached? boolean  Whether computers beside it may control the sides. Only a player changes it.  Missing while locked.
---@field keySet? boolean  Missing without the device password.
---@field key? string  Missing without the device password, or without a key.
