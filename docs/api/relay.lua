---@meta trunkline.relay
--- On: computer, turtle, pocket
---
--- Redstone through a network relay, from a computer beside it or over the network.
--- Both give the same functions. Sides are `top`, `bottom`, `front`, `back`, `left` and `right`, seen from the
--- relay's front; a power is 0 to 15.

--- Make a relay object.
--- ```lua
--- local relay = require("trunkline.relay")
--- local lamp, code, message = relay.wrap("left")
--- print(lamp and lamp.status().outputs.back or message)
--- ```
---@class trunkline.relay
---@field PORT integer  5091.
---@field SIDES string[]  The six sides.
---@field TIMEOUT number  Seconds one answer is waited for, 2.
---@field TRIES integer  Times a lost packet is sent, 3.
local relay = {}

--- A relay which touches this computer or hangs on its cable. The relay's owner must have switched attached
--- control on; with a password set, call `unlock` on the peripheral first.
--- Fails: not_found
---@param side string  A peripheral name.
---@return trunkline.relay.Relay? relay
---@return string? code
---@return string? message
function relay.wrap(side) end

--- A relay over the network. The key is on the relay's screen; a computer needs it, not the password.
--- Nothing is sent yet: a wrong key shows at the first call, as `denied`. A relay answers only when its chunk has
--- been loaded since the server started, otherwise `timeout`.
--- Fails: invalid, not_found, unreachable, timeout
--- ```lua
--- local relay = require("trunkline.relay")
--- print(select(3, relay.open("10.0.0.2")))
--- ```
---@async
---@param host string  Address or name.
---@param key string  Spaces and dashes are ignored, case does not matter.
---@return trunkline.relay.Relay? relay
---@return string? code
---@return string? message
function relay.open(host, key) end

--- The functions of a relay. Over the network each call also fails with `timeout`, `denied` or `unreachable`.
--- Probe: require("trunkline.relay").open("10.0.0.2", "ABCDEFGH")
---@class trunkline.relay.Relay
local Relay = {}

--- The power coming in on a side.
--- Fails: invalid, denied, timeout
--- ```lua norun: needs a relay standing in a world
--- local relay = require("trunkline.relay")
--- local gate = assert(relay.open("gate.mc", "ABCD EFGH"))
--- print(gate.input("top"))
--- assert(gate.output("back", 15))
--- ```
---@async
---@param side string
---@return integer? power
---@return string? code
---@return string? message
function Relay.input(side) end

--- Without `power`, what the relay gives on a side; with it, sets that and returns it.
--- Fails: invalid, denied, timeout
---@async
---@param side string
---@param power? integer  0 to 15. Without it the power is read.
---@return integer? power
---@return string? code
---@return string? message
function Relay.output(side, power) end

--- Every side at once: `inputs` and `outputs` by side, and over the network `name`.
--- Fails: denied, timeout
---@async
---@return table? status
---@return string? code
---@return string? message
function Relay.status() end

--- The relay's name; with an argument sets it. Beside the computer it fails with `unsupported`.
--- Fails: invalid, unsupported, denied, timeout
---@async
---@param new? string  Up to 32 characters. Without it the name is read.
---@return string? name
---@return string? code
---@return string? message
function Relay.name(new) end
