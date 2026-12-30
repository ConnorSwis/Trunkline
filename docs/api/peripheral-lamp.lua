---@meta _
--- Kind: peripheral trunkline_lamp
--- On: computer, turtle
---
--- A signal lamp next to the computer or on its wired modem. Without a colour or pattern of its own it copies the
--- device behind it. Any computer which can reach the lamp may set it; no password. These methods raise an error
--- for a wrong value.

--- The lamp as `peripheral.find("trunkline_lamp")` gives it.
--- ```lua norun: needs a lamp standing in a world
--- local lamp = peripheral.find("trunkline_lamp")
--- lamp.set({ rgb = 0x30C060, pattern = "steady" })
--- ```
---@class trunkline_lamp
local Lamp = {}

--- What the lamp is and shows.
---@async
---@return trunkline.LampInfo info
function Lamp.info() end

--- Names the lamp or gives it a colour or pattern of its own, all of it or none. A colour alone keeps the lamp's own
--- pattern, or shows steadily if it was copying or off; a pattern alone makes a lamp which was copying white.
--- ```lua norun: needs a lamp standing in a world
--- local lamp = peripheral.find("trunkline_lamp")
--- lamp.set({ pattern = "alarm" })
--- ```
---@async
---@param changes trunkline.LampChanges
---@return boolean ok
function Lamp.set(changes) end

--- Goes back to copying the device behind the lamp.
---@async
---@return boolean ok
function Lamp.clear() end

--- What `info` answers.
--- Example: { type = "trunkline_lamp", name = "", pattern = "blink", copying = false, rgb = 3194976 }
---@class trunkline.LampInfo
---@field type string
---@field name string  "" without one.
---@field pattern string  `off`, `steady`, `blink`, `pulse` or `alarm`.
---@field copying boolean  Whether it copies the device behind it.
---@field rgb? integer  Its own colour. Missing while it copies.

--- Changes of `set`.
--- Example: { rgb = 3194976, pattern = "blink", name = "Door" }
---@class trunkline.LampChanges
---@field name? string  At most 32 characters; "" takes it away. Default: unchanged.
---@field rgb? integer  0x000000 to 0xFFFFFF. Default: unchanged.
---@field pattern? string  `off`, `steady`, `blink`, `pulse` or `alarm`. Default: unchanged.
