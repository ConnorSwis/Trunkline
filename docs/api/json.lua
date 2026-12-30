---@meta trunkline.json
--- On: computer, turtle
---
--- JSON for messages between computers, with limits on size and depth.

--- Encode and decode.
---@class trunkline.json
---@field MAX_DEPTH integer  16.
---@field emptyArray table  A value which encodes as `[]`.
local json = {}

--- A list which stays a list when empty.
--- ```lua
--- local json = require("trunkline.json")
--- print(json.encode({ players = json.array({}) }))
--- ```
---@param list? table  Without it, an empty array.
---@return table array
function json.array(list) end

--- JSON text of a value.
--- Fails: invalid
--- ```lua
--- print(require("trunkline.json").encode({ crop = "wheat", ripe = true }))
--- ```
---@param value any
---@return string? text
---@return string? code
---@return string? message
function json.encode(value) end

--- An object or array from text.
--- Fails: invalid, too_large
--- ```lua
--- local data = require("trunkline.json").decode('{"score":[3,9]}')
--- print(data.score[2])
--- ```
---@param text string
---@param maxBytes? integer  Default 65536.
---@return table? value
---@return string? code
---@return string? message
function json.decode(text, maxBytes) end

return json
