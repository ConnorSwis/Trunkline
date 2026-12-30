---@meta _
--- Kind: global trunkline_sim
--- On: computer, turtle
---
--- Read, write and blank a SIM card in a CC disk drive beside the computer. It only touches the card: the number's
--- login at an exchange is made by `trunkline.sim`, which most programs use instead. It exists only in game. A
--- pocket computer has no sides and finds no drive.

--- The `trunkline_sim` global.
--- No probe: it exists only in game.
--- ```lua norun: needs a disk drive with a SIM card in a world
--- local card = assert(trunkline_sim.read("left"))
--- print(card.blank and "a blank card" or ("number " .. card.number))
--- ```
---@class trunkline_sim
local sim = {}

--- What is on the card in the drive.
--- Fails: no_drive, no_sim, unavailable, data_unreadable
---@async
---@param side string  `top`, `bottom`, `left`, `right`, `front` or `back`.
---@return trunkline.sim.Card? card
---@return string? code
---@return string? message
function sim.read(side) end

--- Writes the card. One write a second for each computer. A field of the wrong type gives `invalid`.
--- Fails: no_drive, no_sim, invalid, rate_limited, limit, storage_full, unavailable, data_unreadable
---@async
---@param side string
---@param card trunkline.sim.RawCard
---@return string? id
---@return string? code
---@return string? message
function sim.write(side, card) end

--- Blanks the card. Returns the id it had, "" for a blank one.
--- Fails: no_drive, no_sim, storage_full, unavailable, data_unreadable
---@async
---@param side string
---@return string? id
---@return string? code
---@return string? message
function sim.erase(side) end

--- What `write` puts on a card.
---@class trunkline.sim.RawCard
---@field number string  At most 32 characters.
---@field account string  Login name at the exchange.
---@field password string  Login password.
---@field exchange string  Domain or address of the exchange.
---@field domain? string  Default: none.
---@field name? string  Owner's name. Default "".
---@field home? string  Home page. Default "".
---@field wifi? trunkline.sim.Wifi[]  At most 8. Default: none.
---@field contacts? trunkline.sim.Contact[]  At most 16. Default: none.
---@field apps? string[]  At most 4 secure sites, such as "dial.town.craft", offered on the Hello page. Default: none.
