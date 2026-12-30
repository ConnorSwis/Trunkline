---@meta trunkline.sim
--- On: computer, turtle
---
--- Write, read and blank SIM cards in a disk drive beside the computer. The card holds only what its writer put on
--- it. The number, account and password have to be known to a telephone exchange, which is a player's program
--- <!-- extras -->(`examples/exchange`)<!-- /extras -->: writing and erasing here touch the card only.

--- The SIM module. Failures return `nil, code, message`.
--- ```lua norun: needs a disk drive with a SIM card in a world
--- local sim = require("trunkline.sim")
--- assert(sim.write(sim.findDrive(), { number = "205", account = "205", password = "secret",
---   exchange = "phone.acme.craft", name = "Ann" }))
--- ```
---@class trunkline.sim
---@field KNOWN string  Networks written before, `/etc/sim.cfg`.
local sim = {}

--- The side with a drive holding a SIM card, else the first side with a drive, else nil. Only a drive touching the
--- computer can write a card.
---@return string? side
function sim.findDrive() end

--- Wireless networks written from this computer before.
---@param options? trunkline.sim.Options  Default: the usual file.
---@return trunkline.sim.Wifi[] networks
function sim.known(options) end

--- What is on the card. See `trunkline_sim.read`.
--- Fails: unavailable, no_drive, no_sim, data_unreadable
---@async
---@param side string
---@return trunkline.sim.Card? card
---@return string? code
---@return string? message
function sim.read(side) end

--- Writes a card and returns its id. A Wi-Fi password left out is taken from a card written before.
--- Fails: unavailable, no_drive, no_sim, invalid, rate_limited, limit, storage_full, data_unreadable
---@async
---@param side string
---@param card trunkline.sim.RawCard  `number`, `account`, `password` and `exchange` are needed.
---@param options? trunkline.sim.Options  Default: the usual file.
---@return string? id
---@return string? code
---@return string? message
function sim.write(side, card, options) end

--- Blanks a card. Ending the number's login is the exchange's part.
--- Fails: unavailable, no_drive, no_sim, storage_full, data_unreadable
---@async
---@param side string
---@return true? ok
---@return string? code
---@return string? message
function sim.erase(side) end

--- Which file `sim.known` reads and `sim.write` keeps networks in.
--- Example: { known = "/etc/sim.cfg" }
---@class trunkline.sim.Options
---@field known? string  Default `sim.KNOWN`.

--- A card as read.
--- Example: { id = "bac84b24-82d6-4d4b-8ced-4276249f9a22", blank = false, replaced = false, number = "205", domain = "tel.mc", exchange = "tel.mc", name = "Ann", home = "https://town.mc", wifi = { "Town" }, contacts = { { number = "100", name = "Mill" } }, apps = { "dial.town.mc" } }
---@class trunkline.sim.Card
---@field id string  "" for a card never written.
---@field blank boolean
---@field replaced boolean  A newer copy of this card exists.
---@field number string  "" on a blank card.
---@field domain string  "" for none.
---@field exchange string  "" on a blank card.
---@field name string
---@field home string
---@field wifi string[]  Network names; passwords are never read back.
---@field contacts trunkline.sim.Contact[]
---@field apps string[]  Sites whose apps the card offers.

--- A wireless network.
--- Example: { name = "Town", password = "open sesame" }
---@class trunkline.sim.Wifi
---@field name string  At most 32 characters.
---@field password? string  Default "".

--- A contact on a card.
--- Example: { name = "Mill", number = "100" }
---@class trunkline.sim.Contact
---@field name string
---@field number string

return sim
