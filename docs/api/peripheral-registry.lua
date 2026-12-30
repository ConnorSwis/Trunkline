---@meta _
--- Kind: peripheral trunkline_registry
--- On: computer, turtle
---
--- The registry block, which keeps the domain names. Programs register names with `trunkline.registry`; this
--- peripheral only shows the block. Its counters are those of its own network host.

--- A registry block as a peripheral. Has the methods of every block.
--- ```lua norun: needs a registry block standing in a world
--- local registry = peripheral.find("trunkline_registry")
--- print(registry.info().domains .. " domains are registered")
--- ```
---@class trunkline_registry : trunkline.Device
local Registry = {}

--- `info` of this block.
--- Fails: not_found, unreachable
---@async
---@return trunkline.RegistryInfo? info
---@return string? code
---@return string? message
function Registry.info() end

--- What a registry block adds to `info`.
--- Example: { type = "trunkline_registry", deviceId = "02:c4:6f:7c:9a:48", unlocked = true, linked = true, domains = 0, endings = { "mc", "craft" }, counters = { rxPackets = 0, txPackets = 0, rxBytes = 0, txBytes = 0, drops = 0 } }
---@class trunkline.RegistryInfo : trunkline.DeviceInfo
---@field domains integer  Domains registered.
---@field endings? string[]  The endings names can be registered under. Missing while locked.

--- Providers and their address blocks, 50 to a page.
--- Fails: denied, unreachable
--- ```lua norun: needs the block standing in a world
--- local registry = peripheral.find("trunkline_registry")
--- for _, p in ipairs(assert(registry.providers()).providers) do
---   print(p.asn, p.name)
--- end
--- ```
---@async
---@param page? integer  From 1. Default 1.
---@return trunkline.RegistryProviders? list
---@return string? code
---@return string? message
function Registry.providers(page) end

--- The names of this block's owner, 50 to a page, as the owner sees them on the screen. Needs the device password. All names are shown only to operators, on the screen.
--- Fails: denied, unreachable
--- ```lua norun: needs the block standing in a world
--- local registry = peripheral.find("trunkline_registry")
--- assert(registry.unlock("password"))
--- for _, n in ipairs(assert(registry.names()).names) do
---   print(n.name, n.secondsLeft)
--- end
--- ```
---@async
---@param page? integer  From 1. Default 1.
---@return trunkline.RegistryNames? list
---@return string? code
---@return string? message
function Registry.names(page) end

--- A page of providers.
--- Example: { providers = { { asn = 64512, name = "Ridge Net", prefixes = { "100.64.0.0/20" }, retired = false } }, page = 1, pages = 1, total = 1 }
---@class trunkline.RegistryProviders
---@field providers trunkline.RegistryProvider[]
---@field page integer
---@field pages integer
---@field total integer

--- A provider.
--- Example: { asn = 64512, name = "Ridge Net", prefixes = { "100.64.0.0/20" }, retired = false }
---@class trunkline.RegistryProvider
---@field asn integer
---@field name string
---@field prefixes string[]
---@field retired boolean

--- A page of names.
--- Example: { names = { { name = "shop.mc", secondsLeft = -1, address = "10.0.0.5", records = 1, delegated = false } }, page = 1, pages = 1, total = 1 }
---@class trunkline.RegistryNames
---@field names trunkline.RegistryName[]
---@field page integer
---@field pages integer
---@field total integer

--- A registered name.
--- Example: { name = "shop.mc", secondsLeft = -1, address = "10.0.0.5", records = 1, delegated = false }
---@class trunkline.RegistryName
---@field name string
---@field secondsLeft integer  -1 if it never ends.
---@field address string  Its own address record, or "".
---@field records integer
---@field delegated boolean  Whether other name servers answer for it.
