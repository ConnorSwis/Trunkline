---@meta _
--- Kind: peripheral trunkline_access_point
--- On: computer, turtle
---
--- A wireless access point, named by an SSID. Its events (`trunkline_device` for leases, `trunkline_link_alert`) reach computers
--- which have unlocked it.

--- The block as a peripheral. Also has the methods on the radio page and of every block. `set` also takes what
--- is below.
--- ```lua norun: needs the block standing in a world
--- local base = peripheral.find("trunkline_access_point")
--- assert(base.unlock("admin password"))
--- assert(base.set({ ssid = "Harbor", key = "open sesame" }))
--- ```
--- No example: a block in a world.
---@class trunkline_access_point : trunkline.Radio
local AccessPoint = {}

--- `info` of this block.
--- Fails: not_found, unreachable
---@async
---@return trunkline.RadioInfo? info
---@return string? code
---@return string? message
function AccessPoint.info() end

--- What `set` also takes. An empty key or carrier removes it. A base with a key cannot be set to `carriers`: remove
--- the key first.
--- Example: { ssid = "Harbor", key = "open sesame", joining = "key" }
---@class trunkline.AccessPointSettings : trunkline.DeviceSettings
---@field ssid? string  Network name, 1 to 32 bytes. Default: unchanged.
---@field key? string  At most 64 bytes. Default: unchanged.
---@field carrier? string  A domain or an address. Default: unchanged.
---@field joining? "key"|"carriers"  Default: unchanged.
