---@meta biz.holdings
--- Not part of the mod: this module is in `examples/business/`. With the folder in `/pkg/business`, set
--- `package.path = "/pkg/business/?.lua;" .. package.path` before `require("biz.holdings")`.
---
--- On: computer
---
--- The things a bank holds for people as themselves, and which items are money.
--- Keys, item names and chests are `trunkline.items`, also offered here. The book is filled from the bank's journal
--- (`biz.ledger`).

--- Items held and money.
--- ```lua
--- local holdings = require("biz.holdings")
--- print(holdings.amount(1, "emeralds"))
--- local money = assert(holdings.money({
---   { item = "minecraft:emerald", value = 9 } }))
--- print(holdings.cash(money, { ["minecraft:emerald"] = 2 }))
--- ```
---@class biz.holdings
---@field key fun(name: string, nbt?: string): string  As `items.key`.
---@field split fun(key: string): string, string?  As `items.split`.
---@field valid fun(key: any): boolean  As `items.valid`.
---@field pretty fun(key: string): string  As `items.pretty`.
---@field describe fun(inventory: table, slot: integer, key: string): trunkline.items.Label  As `items.describe`.
---@field names fun(path?: string, keep?: function): trunkline.items.Names  As `items.names`.
---@field chests fun(names: string|string[], wrap?: function): trunkline.items.Chest  As `items.chests`.
---@field Chests table  The methods of a chests object.
---@field stacks fun(inventory: table): trunkline.items.Stack[]  As `items.stacks`.
---@field MAX_COUNT integer  Of one kind in one move: 100000.
---@field MAX_NAMES integer  Names of items remembered: 1500.
---@field MAX_KINDS integer  Kinds in one account: 64.
---@field MAX_ACCOUNTS integer  Accounts which hold items: 200.
---@field MAX_HOLDINGS integer  Kinds over all accounts: 1000.
---@field RESERVE integer  Kinds every account may hold however full the bank is: 4.
---@field MAX_MONEY integer  Items which count as money: 16.
---@field MAX_VALUE integer  Of one money item: 100000.
local holdings = {}

--- "1 emerald", "5 emeralds".
---@param n integer
---@param unit string
---@return string text
function holdings.amount(n, unit) end

--- An empty book of held items.
---@return biz.holdings.Book book
function holdings.new() end

--- The owner's list of money items, checked.
---@param list? biz.holdings.MoneyOptions[]  Default: none.
---@return biz.holdings.Money? money
---@return string? message  Why not.
function holdings.money(list) end

--- The value of the money in a vault.
---@param money biz.holdings.Money
---@param counts table<string, integer>  Key to count.
---@param held? table<string, integer>  Belongs to people as items, never counted. Default none.
---@return integer total
function holdings.cash(money, counts, held) end

--- Makes an amount out of pieces, the largest first. Without an exact way the second value is the largest amount
--- below it which can be made.
---@param amount integer
---@param pieces biz.holdings.PieceOptions[]
---@return table<string, integer>? plan  Key to count.
---@return integer? best
function holdings.change(amount, pieces) end

--- What to tell the owner about a move cut short, or nil.
---@param intent biz.holdings.IntentOptions
---@param booked boolean  Whether the journal has the id.
---@param counts table<string, integer>  What the vault holds.
---@param place? string  Who stopped. Default "The bank".
---@return string? text
function holdings.recover(intent, booked, counts, place) end

--- One money item of the owner's list.
---@class biz.holdings.MoneyOptions
---@field item string  Without a hash.
---@field value integer  1 to 100000.

--- One move of items.
---@class biz.holdings.MoveOptions
---@field from string  "cash" is the world outside.
---@field to string
---@field key string
---@field count integer

--- Coins of one kind for `change`.
---@class biz.holdings.PieceOptions
---@field key string
---@field value integer
---@field have integer

--- The note written before real things move.
---@class biz.holdings.IntentOptions
---@field id string
---@field kind "in"|"out"
---@field account string
---@field want table<string, integer>  Key to count.
---@field before table<string, integer>  Vault counts before.

--- The money items.
--- Example: { list = { { item = "minecraft:emerald", value = 1 } }, value = { ["minecraft:emerald"] = 1 } }
---@class biz.holdings.Money
---@field list biz.holdings.MoneyOptions[]  Largest first.
---@field value table<string, integer>  Item name to value.

--- What the vault is short of.
--- Example: { key = "minecraft:coal", need = 4, have = 1 }
---@class biz.holdings.Short
---@field key string
---@field need integer
---@field have integer

--- Who holds which items.
--- Probe: require("biz.holdings").new()
---@class biz.holdings.Book
---@field accounts table<string, table<string, integer>>  Account to key to count.
local Book = {}

---@private
function Book:_add(account, key, change) end

--- How many of a key an account holds.
---@param account string
---@param key string
---@return integer count
function Book:count(account, key) end

--- Applies moves from the journal, unchecked.
---@param moves biz.holdings.MoveOptions[]
function Book:apply(moves) end

--- Whether these moves may happen together.
---@param moves biz.holdings.MoveOptions[]  At most 128.
---@return true? ok
---@return string? message
function Book:check(moves) end

--- What an account holds, a copy.
---@param account string
---@return table<string, integer> counts
function Book:of(account) end

--- All accounts together: what the vault must hold.
---@return table<string, integer> counts
function Book:held() end

--- What the vault is short of.
---@param counts table<string, integer>  What is really there.
---@return biz.holdings.Short[] short
function Book:shortfall(counts) end

return holdings
