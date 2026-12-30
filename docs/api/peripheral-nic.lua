---@meta _
--- Kind: peripheral trunkline_nic
--- On: computer, turtle, pocket
---
--- A network card. Attaching it gives the computer a network interface.
--- A card block answers to the methods of every block. The wireless card of a pocket computer or turtle answers
--- only to `info` and `diagnose`, and those never fail with a code.

--- A network card as a peripheral.
--- ```lua norun: needs a network card standing in a world
--- local card = peripheral.find("trunkline_nic")
--- local info = card.info()
--- print(info.linked and ("up as " .. tostring(info.address))
---   or "cable unplugged")
--- ```
--- No example: a block in a world.
---@class trunkline_nic : trunkline.Device
local Nic = {}

--- `info` of this block.
--- Fails: not_found, unreachable
---@async
---@return trunkline.NicInfo? info
---@return string? code
---@return string? message
function Nic.info() end

--- What a network card adds to `info`.
--- Example: { type = "trunkline_nic", deviceId = "02:93:bf:2b:fd:d6", unlocked = true, linked = true, computer = 3, interface = "eth0", address = "10.0.9.10/24", counters = { rxPackets = 1, txPackets = 1, rxBytes = 90, txBytes = 90, drops = 0 } }
---@class trunkline.NicInfo : trunkline.DeviceInfo
---@field unlocked? boolean  Whether this computer has unlocked it. Missing on a pocket or turtle card.
---@field computer? integer  Computer the block is attached to. Missing for none, and on a pocket or turtle card.
---@field interface? string  Interface name there, such as `eth0`. Missing when there is none.
---@field address? string  A block gives address and prefix (`10.0.0.5/24`); an upgrade card only the address. Missing without one.
---@field reason? string  Upgrade card only: why the interface has no address. Missing otherwise.
