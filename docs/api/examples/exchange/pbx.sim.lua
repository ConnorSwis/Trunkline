---@meta pbx.sim
--- Not part of the mod: this module is in `examples/exchange/`. With the folder in `/pkg/exchange`, set
--- `package.path = "/pkg/exchange/?.lua;" .. package.path` before `require("pbx.sim")`.
---
--- On: computer
---
--- SIM cards of this exchange: gives a number its login and writes the card in a disk drive. Run it on the computer
--- which runs `pbxd`. A call which fails returns nil, code, message.

--- SIM cards of this exchange.
--- ```lua norun: needs a disk drive with a SIM card and a set up pbxd
--- local sim = require("pbx.sim")
--- local side = sim.findDrive()
--- print(sim.write(side, { number = "205", name = "Ann" }))
--- ```
---@class pbx.sim
---@field CONFIG string  "/etc/pbxd.cfg".
---@field DATA string  "/srv/pbxd".
---@field KNOWN string  Networks written before, "/etc/sim.cfg".
local sim = {}

--- The side with a drive holding a SIM card, else the first side with a drive, else nil.
---@return string? side
function sim.findDrive() end

--- What is on the card. The same as `trunkline.sim.read`.
--- Fails: unavailable, no_drive, no_sim, data_unreadable
---@async
---@param side string
---@return trunkline.sim.Card? card
---@return string? code
---@return string? message
function sim.read(side) end

--- Wireless networks written from this computer before.
---@param options? trunkline.sim.Options  Default: the usual file.
---@return trunkline.sim.Wifi[] networks
function sim.known(options) end

--- The exchange of this computer. "no_exchange" when `pbxd` is not set up here.
--- Fails: no_exchange, invalid
---@param options? pbx.sim.Options  Default: the usual files.
---@return pbx.sim.Exchange? exchange
---@return string? code
---@return string? message
function sim.exchange(options) end

--- Writes a card and gives its number a new login. Without a number the next free one of the sign-up range is
--- taken. A number which is in use needs `replace`.
--- Fails: unavailable, no_drive, no_sim, invalid, no_exchange, no_address, limit, conflict, exists, full
---@async
---@param side string
---@param card pbx.sim.Card
---@param options? pbx.sim.Options  Default: the usual files.
---@return string? number
---@return string? code
---@return string? message
function sim.write(side, card, options) end

--- Blanks a card. The login it had at this exchange ends with it.
--- Fails: unavailable, no_drive, no_sim
---@async
---@param side string
---@param options? pbx.sim.Options  Default: the usual files.
---@return true? ok
---@return string? code
---@return string? message
function sim.erase(side, options) end

--- For `exchange`, `write` and `erase`.
---@class pbx.sim.Options
---@field config? string  Settings file of the exchange. Default `sim.CONFIG`.
---@field data? string  Data folder of the exchange. Default `sim.DATA`.
---@field known? string  File of networks written before. Default "/etc/sim.cfg".

--- What to write on a card.
--- No example: it goes into `write`, which needs a disk drive.
---@class pbx.sim.Card
---@field number? string  At most 28 characters. Default: the next free one.
---@field name? string  Default: the name the number had.
---@field wifi? trunkline.sim.Wifi[]  A password left out is taken from a card written before. Default none.
---@field home? string  Home page. Default none.
---@field contacts? trunkline.sim.Contact[]  Default none.
---@field apps? string[]  Up to 4 secure sites to offer. Default none.
---@field domain? string  The exchange's domain or an alias of it. Default: the exchange's domain.
---@field replace? boolean  Take over a number which is in use. Default false.

--- The exchange of this computer.
--- No example: it holds the exchange's module.
---@class pbx.sim.Exchange
---@field config trunkline.cfg.Pbxd
---@field data string  Data folder.
---@field pbx pbx.server

return sim
