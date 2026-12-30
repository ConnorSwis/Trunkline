---@meta biz.trade
--- Not part of the mod: this module is in `examples/business/`. With the folder in `/pkg/business`, set
--- `package.path = "/pkg/business/?.lua;" .. package.path` before `require("biz.trade")`.
---
--- On: computer
---
--- Buying, selling and swapping on the books of a `biz.ledger`.
--- The owner publishes what is paid and charged for an item. Trade goes out of a till, an account in the same books.
--- A quote fixes price and number; carrying it out is one journal line. Ask the person first with `biz.agree`.

--- A price list and till.
--- ```lua
--- local ledger = require("biz.ledger")
--- local trade = require("biz.trade")
--- local shop = assert(trade.new({
---   ledger = ledger.open("/bakery") }))
--- shop:setPrice("minecraft:bread", 1, 2, 64)
--- print(shop:text("minecraft:bread"), #shop:list())
--- ```
---@class biz.trade
---@field MAX_PRICES integer  32.
local trade = {}

--- Trade on a bank's books.
--- Fails: invalid
---@param options biz.trade.Options
---@return biz.trade.Trade? trade
---@return string? code
---@return string? message
function trade.new(options) end

--- For `trade.new`.
---@class biz.trade.Options
---@field ledger biz.ledger.Ledger  The books. The prices are saved in them.
---@field names? trunkline.items.Names  Default: in memory.
---@field unit? string|fun(): string  Default "coins".
---@field money? fun(item: string): boolean  Whether it is money, which has no price. Default: none is.
---@field place? string  Who the messages speak of. Default "The shop".
---@field till? string  Account. Default `ledger.TILL`.

--- A published price.
--- Example: { pays = 1, charges = 2, limit = 64 }
---@class biz.trade.Price
---@field pays? integer  Missing when not bought.
---@field charges? integer  Missing when not sold.
---@field limit integer  Most the till holds.

--- A sale or purchase with its price and number fixed.
--- No example: it has a random id.
---@class biz.trade.Quote
---@field id string
---@field account string
---@field key string
---@field count integer
---@field selling boolean  The account sells.
---@field price integer  Of one.
---@field amount integer  All of it.
---@field limit integer
---@field from string  Who pays.
---@field to string
---@field memo string
---@field items biz.holdings.MoveOptions[]

--- A swap offer for `Ledger:addOffer`.
--- No example: it has a random id.
---@class biz.trade.Offer
---@field id string
---@field from string
---@field to string
---@field give biz.ledger.SideOptions
---@field want biz.ledger.SideOptions

--- Trade on one bank's books.
--- Probe: require("biz.trade").new({ ledger = require("biz.ledger").open("/probe-trade") })
---@class biz.trade.Trade
---@field books biz.ledger.Ledger
---@field names trunkline.items.Names
---@field unit fun(): string
---@field money fun(item: string): boolean
---@field place string
---@field till string
local Trade = {}

---@private
function Trade:_cash(amount) end

--- The price of an item key.
---@param key string
---@return biz.trade.Price? price
function Trade:price(key) end

--- The keys with a price, sorted by name.
---@return string[] keys
function Trade:list() end

--- "pays 4 coins, charges 5 coins".
---@param key string
---@return string text
function Trade:text(key) end

--- Publishes a price. Give `pays`, `charges` or both.
--- Fails: invalid, limit
---@param key string
---@param pays? integer  Default: not bought.
---@param charges? integer  Default: not sold.
---@param limit integer  Most the till holds.
---@param by? string  For the audit log. Default "?".
---@return true? ok
---@return string? code
---@return string? message
function Trade:setPrice(key, pays, charges, limit, by) end

--- Takes a price away.
--- Fails: not_found
---@param key string
---@param by? string  Default "?".
---@return true? ok
---@return string? code
---@return string? message
function Trade:dropPrice(key, by) end

--- What it would be for `account` to sell or buy now. Also the code `not_enough`.
--- Fails: not_found, invalid, limit
---@param account string
---@param key string
---@param count integer
---@param selling boolean  True when the account sells.
---@return biz.trade.Quote? quote
---@return string? code
---@return string? message
function Trade:quote(account, key, count, selling) end

--- Carries a quote out, once per id. Also the code `not_enough`.
--- Fails: limit, denied
---@param quote biz.trade.Quote
---@param by? string  Who did it for a business account. Default none.
---@return biz.ledger.Entry? entry
---@return string? code
---@return string? message
function Trade:carry(quote, by) end

--- Moves money from an account into the till, or back.
--- Fails: denied
---@param account string
---@param amount integer
---@param into boolean  True into the till.
---@param by? string  Default none.
---@return integer? held  What the till holds now.
---@return string? code
---@return string? message
function Trade:fund(account, amount, into, by) end

--- Moves stock between an account and the till.
--- Fails: invalid, denied
---@param account string
---@param key string
---@param count integer
---@param into boolean  True into the till.
---@param by? string  Default none.
---@return integer? held  How many the till holds now.
---@return string? code
---@return string? message
function Trade:stock(account, key, count, into, by) end

--- One side of a swap in words.
---@param side biz.ledger.SideOptions
---@return string text
function Trade:half(side) end

--- Checks an offer to swap; nothing is published or set aside. Publish it with `Ledger:addOffer`. Also the code
--- `not_enough`.
--- Fails: invalid
---@param from string
---@param to string
---@param give biz.ledger.SideOptions
---@param want biz.ledger.SideOptions
---@return biz.trade.Offer? offer
---@return string? code
---@return string? message
function Trade:offer(from, to, give, want) end

return trade
