---@meta trunkline.provider
--- On: computer, turtle
---
--- Register a provider and its public addresses at the registry.
--- The key stays on this computer, in `/.trunkline/provider`. A request which got no answer is kept and sent
--- again with the same id, so it is not done twice. A registry node must stand on the network; the registry also
--- fails with the codes of its connection (`timeout`, `unreachable`, `refused`).

--- Registration, records and address blocks.
--- ```lua
--- local provider = require("trunkline.provider")
--- local data, code, message = provider.load("acme")
--- print(data and data.asn or message)
--- ```
---@class trunkline.provider
---@field DIR string  "/.trunkline/provider".
local provider = {}

--- The exact text a signed operation signs.
--- ```lua
--- local provider = require("trunkline.provider")
--- print(provider.signingText("provider.retire", "64512",
---   "ab12", "{}"))
--- ```
---@param op string
---@param subject string
---@param nonce string
---@param body string
---@return string text
function provider.signingText(op, subject, nonce, body) end

--- What is kept here about a provider: `seed`, `public` (hex), `asn` and `pending`. The seed is the secret.
--- Fails: invalid, not_found
---@param name string  1 to 32 letters, digits, `-` and `_`.
---@return table? data
---@return string? code
---@return string? message
function provider.load(name) end

--- Registers the name, or finds it again when this computer holds its key.
--- A player has at most 3 providers.
--- Fails: invalid, exists, limit, expired, timeout
--- ```lua norun: needs a registry node on the network
--- local provider = require("trunkline.provider")
--- local me = assert(provider.register("acme"))
--- print(me.asn, table.concat(me.prefixes, " "))
--- ```
---@async
---@param name string
---@param options? trunkline.provider.Options  Default: the registry of this world.
---@return trunkline.provider.Record? record
---@return string? code
---@return string? message
function provider.register(name, options) end

--- The public record by ASN, name, or an address or prefix.
--- Fails: invalid, not_found, timeout
---@async
---@param what integer|string
---@param options? trunkline.provider.Options  Default: the registry of this world.
---@return trunkline.provider.Record? record
---@return string? code
---@return string? message
function provider.info(what, options) end

--- Asks for a block of public addresses. The first /27 is free; every further 32 addresses cost one credit
--- (a diamond used on the registry node). The reply's `prefix` is the new block. At most 1024 addresses a player.
--- Fails: invalid, no_credit, limit, denied, retired, timeout
---@async
---@param name string  A provider registered from this computer.
---@param length? integer  24 to 27. Default 27.
---@param options? trunkline.provider.Options  Default: the registry of this world.
---@return trunkline.provider.Record? record
---@return string? code
---@return string? message
function provider.requestPrefix(name, length, options) end

--- Gives a block back. It is held for 24 hours before it is given again.
--- Fails: invalid, not_found, denied, retired, timeout
---@async
---@param name string
---@param prefix string  Such as "20.0.0.0/27".
---@param options? trunkline.provider.Options  Default: the registry of this world.
---@return trunkline.provider.Record? record
---@return string? code
---@return string? message
function provider.releasePrefix(name, prefix, options) end

--- Ends the provider for good.
--- Fails: invalid, not_found, denied, retired, timeout
---@async
---@param name string
---@param options? trunkline.provider.Options  Default: the registry of this world.
---@return trunkline.provider.Record? record
---@return string? code
---@return string? message
function provider.retire(name, options) end

--- Which registry is asked.
---@class trunkline.provider.Options
---@field server? string  Address or name. Default the CC setting `trunkline.registry`, else 10.255.0.53.
---@field port? integer  Default 43.
---@field timeout? number  Seconds. Default 10.

--- A provider as the registry records it.
--- Example: { ok = true, asn = 64512, name = "acme", prefixes = { "20.0.0.0/27" }, revision = 2, retired = false }
---@class trunkline.provider.Record
---@field ok true
---@field asn integer
---@field name string
---@field prefixes string[]
---@field revision integer
---@field retired boolean
---@field player? string  The player it counts for. Missing from `info`.
---@field credits? integer  Address credit left. Missing from `info`.
---@field prefix? string  The new block. Missing from every call but `requestPrefix`.
