---@meta _
--- Kind: peripheral trunkline_backbone
--- On: computer, turtle
---
--- A backbone terminal, one end of a long link. A player pairs two terminals with the analyzer or on the screen. A
--- program pairs them only with the password of both ends.

--- A backbone terminal as a peripheral. Has the methods of every block.
--- ```lua norun: needs a backbone terminal standing in a world
--- local terminal = peripheral.find("trunkline_backbone")
--- local info = terminal.info()
--- print(info.paired and info.linked and "the long line is up" or "the long line is down")
--- ```
---@class trunkline_backbone : trunkline.Device
local Backbone = {}

--- `info` of this block.
--- Fails: not_found, unreachable
---@async
---@return trunkline.BackboneInfo? info
---@return string? code
---@return string? message
function Backbone.info() end

--- What a backbone terminal adds to `info`.
--- Example: { type = "trunkline_backbone", deviceId = "02:48:a1:4a:ef:f7", unlocked = true, linked = false, enabled = true, mode = "limited", paired = true, partner = "minecraft:overworld,-6786728,-54,11229045", reason = "this server links only different dimensions", counters = { rxPackets = 0, txPackets = 0, rxBytes = 0, txBytes = 0, drops = 0 } }
---@class trunkline.BackboneInfo : trunkline.DeviceInfo
---@field enabled boolean  Whether this server allows backbone links.
---@field mode "limited"|"off"  The server's rule: `limited` links only between dimensions.
---@field paired boolean
---@field partner? string  Position of the other terminal. Missing when not paired.
---@field present? boolean  Whether the other terminal is there and points back. Missing when not paired.
---@field reason? string  Why a paired link carries nothing under the current rule. Missing otherwise.

--- The other terminals of this one's owner, 50 to a page. Needs the device password.
--- Fails: denied, unreachable
--- ```lua norun: needs the block standing in a world
--- local terminal = peripheral.find("trunkline_backbone")
--- assert(terminal.unlock("password"))
--- for _, t in ipairs(assert(terminal.terminals()).terminals) do
---   print(t.position, t.paired)
--- end
--- ```
---@async
---@param page? integer  From 1. Default 1.
---@return trunkline.BackboneTerminals? list
---@return string? code
---@return string? message
function Backbone.terminals(page) end

--- Links this terminal with the one at a position. Both need a password: this one unlocked, the other's given here. Ends the links either had.
--- Fails: denied, invalid, not_found, rate_limited, unreachable
--- ```lua norun: needs the block standing in a world
--- local terminal = peripheral.find("trunkline_backbone")
--- assert(terminal.unlock("password"))
--- local far = assert(terminal.terminals()).terminals[1]
--- assert(terminal.pair(far.position, "far password"))
--- ```
---@async
---@param position string  As `terminals` gives it.
---@param password string  The other terminal's.
---@return true? ok
---@return string? code
---@return string? message
function Backbone.pair(position, password) end

--- Ends the link at both ends. Needs the device password.
--- Fails: denied, not_found, rate_limited, unreachable
--- ```lua norun: needs the block standing in a world
--- local terminal = peripheral.find("trunkline_backbone")
--- assert(terminal.unlock("password"))
--- assert(terminal.unpair())
--- ```
---@async
---@return true? ok
---@return string? code
---@return string? message
function Backbone.unpair() end

--- A page of terminals.
--- Example: { terminals = { { position = "minecraft:the_nether,8,64,8", paired = false, hasPassword = true } }, page = 1, pages = 1, total = 1 }
---@class trunkline.BackboneTerminals
---@field terminals trunkline.BackboneTerminal[]
---@field page integer
---@field pages integer
---@field total integer  Terminals on all pages.

--- Another backbone terminal.
--- Example: { position = "minecraft:overworld,10,64,8", paired = true, partner = "minecraft:overworld,900,64,8", hasPassword = true, distance = 890 }
---@class trunkline.BackboneTerminal
---@field position string
---@field paired boolean
---@field partner? string  Position of what it is linked to. Missing when not paired.
---@field hasPassword boolean  Without one only a player can pair it.
---@field distance? integer  Blocks from this one. Missing in another dimension.
