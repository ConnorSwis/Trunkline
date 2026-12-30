---@meta trunkline.id
--- On: computer, turtle
---
--- Ids of accounts and operations. A uid is `a` and 16 hex digits, given out once; outside its own server it is
--- written `uid@issuer`.

--- The id module.
--- ```lua
--- local id = require("trunkline.id")
--- local player = id.new()
--- print(id.global(player, "arcade.mc"))
--- ```
---@class trunkline.id
---@field MAX_OP_SECONDS integer  Longest life of an operation id which expires, 30 days in seconds.
local id = {}

--- A new uid.
---@return string uid
function id.new() end

--- Whether `text` is a uid.
---@param text any
---@return boolean isUid
function id.isUid(text) end

--- `uid@issuer`.
--- Fails: invalid
---@param uid string
---@param issuer string  Host name: lower case letters, digits, `-` and `.`.
---@return string? globalId
---@return string? code
---@return string? message
function id.global(uid, issuer) end

--- The parts of a uid or global id; the second value is nil for a local one.
--- Fails: invalid
---@param text string
---@return string? uid
---@return string? issuer  Or the code on failure.
function id.parse(text) end

--- A new operation id of 32 hex digits. With `expSeconds` its first 8 digits are the time it lapses (seconds
--- since 1970), which is also the second result.
--- Fails: invalid
--- ```lua
--- local id = require("trunkline.id")
--- local ticket, lapses = id.op(3600)
--- print(ticket, "lapses at " .. lapses)
--- ```
---@param expSeconds? integer  1 to 2592000. Without it the id does not expire.
---@return string? op
---@return integer|string|nil expiresAt
---@return string? message
function id.op(expSeconds) end

return id
