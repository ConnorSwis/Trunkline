---@meta trunkline.items
--- On: computer, turtle
---
--- Items and chests, with no idea of money or accounts.
--- An item is known by its key: `"mod:name"`, or `"mod:name@hash"` with the inventory's nbt hash, so an enchanted
--- or named thing stays that thing. Two of the same key are interchangeable.

--- Keys, names people saw, and moves measured by what the chests really held.
--- ```lua
--- local items = require("trunkline.items")
--- local key = items.key("minecraft:oak_log")
--- print(key, items.valid(key), items.pretty(key))
--- ```
---@class trunkline.items
---@field MAX_COUNT integer  Of one kind in one move: 100000.
---@field MAX_NAMES integer  Names of items remembered: 1500.
---@field Chests table  The methods of a `chests` object.
local items = {}

--- The key of a stack.
---@param name string
---@param nbt? string  The inventory's hash. Without it the key is the name.
---@return string key
function items.key(name, nbt) end

--- A key as name and hash.
--- ```lua
--- print(require("trunkline.items").split("minecraft:book@ab12"))
--- ```
---@param key string
---@return string name
---@return string? nbt
function items.split(key) end

--- Whether a text is a key, at most 160 characters.
---@param key any
---@return boolean valid
function items.valid(key) end

--- "minecraft:diamond_sword" as "Diamond sword", for an item no chest named.
---@param key string
---@return string label
function items.pretty(key) end

--- What a person should see of a stack, from `getItemDetail` where the inventory offers it.
--- ```lua
--- local items = require("trunkline.items")
--- print(items.describe({}, 1, "minecraft:iron_ingot").label)
--- ```
---@param inventory table  A wrapped inventory.
---@param slot integer
---@param key string
---@return trunkline.items.Label label
function items.describe(inventory, slot, key) end

--- Remembers what items are called, in a file.
--- ```lua
--- local names = require("trunkline.items").names("/museum/names")
--- print(names:things(3, "minecraft:gold_ingot"))
--- ```
---@param path? string  Without it until the computer stops.
---@param keep? fun(): table<string, any>  The keys whose names must stay when room is made. Default none.
---@return trunkline.items.Names names
function items.names(path, keep) end

--- One vault made of one or more inventories. An error when a name is no inventory.
--- ```lua
--- local items = require("trunkline.items")
--- local box = { list = function() return { { name = "minecraft:coal", count = 5 } } end }
--- local vault = items.chests("box", function() return box end)
--- print(vault:counts()["minecraft:coal"])
--- ```
---@param names string|string[]  Peripheral names or sides.
---@param wrap? fun(name: string): table?  Default `peripheral.wrap`.
---@return trunkline.items.Chest chests
function items.chests(names, wrap) end

--- The stacks of one inventory in slot order.
---@param inventory table  A wrapped inventory.
---@return trunkline.items.Stack[] stacks
function items.stacks(inventory) end

--- What to show of a stack.
--- Example: { label = "Iron ingot" }
---@class trunkline.items.Label
---@field label string  At most 40 plain characters.
---@field note? string  Enchantments and wear. Missing when there are none.

--- One stack.
--- Example: { slot = 1, key = "minecraft:coal", name = "minecraft:coal", count = 5 }
---@class trunkline.items.Stack
---@field slot integer
---@field key string
---@field name string
---@field count integer

--- What items are called.
--- Probe: require("trunkline.items").names("/probe-names", function() return {} end)
---@class trunkline.items.Names
---@field path? string  Missing when kept in memory only.
---@field keep? function  Missing unless given.
---@field known table<string, trunkline.items.Label>
local Names = {}

--- The name of an item.
---@param key string
---@return string name  As seen, else made from the key.
function Names:name(key) end

--- The remembered note, or "special (1a2b)" for a key with a hash.
---@param key string
---@return string? note
function Names:note(key) end

--- "3 x Gold ingot".
---@param count integer
---@param key string
---@return string text
function Names:things(count, key) end

--- The id to show beside a name which is not the item's own (an anvil can name things), or nil.
---@param key string
---@return string? id
function Names:trueName(key) end

--- `things` with the id in brackets where the name is not the item's own.
---@param count integer
---@param key string
---@return string text
function Names:exactly(count, key) end

--- Notes what a stack is called, the first time its key is seen.
---@param inventory table
---@param slot integer
---@param key string
function Names:remember(inventory, slot, key) end

--- The key among `keys` which someone means by a word (key or name); nil when none or several.
---@param keys table<string, any>
---@param text? string  Default "".
---@return string? key
function Names:find(keys, text) end

--- The plain item a word means, for "what I want".
---@param text? string  Default "".
---@return string? key
function Names:meant(text) end

--- Sorts a list of keys by name, in place, and returns it.
---@param keys string[]
---@return string[] keys
function Names:sort(keys) end

--- Several inventories as one.
--- Probe: require("trunkline.items").chests("x", function() return {} end)
---@class trunkline.items.Chest
---@field names string[]
---@field invs table[]
local Chest = {}

--- How many of each key all the chests hold.
---@return table<string, integer> counts
function Chest:counts() end

--- Moves up to `count` of one slot of `inventory` into the chests. Returns how many it says it moved, and what
--- really arrived.
---@param inventory table  A wrapped inventory on the same network.
---@param slot integer
---@param count integer
---@param expect? string  The key counted first. Default none.
---@return integer moved
---@return table<string, integer> arrived
function Chest:put(inventory, slot, count, expect) end

--- Moves what `want` asks for out of the chests into `target`. Returns what left, and what else left instead.
---@param target string  Peripheral name.
---@param want table<string, integer>  Key to count.
---@return table<string, integer> moved
---@return table<string, integer> stray
function Chest:take(target, want) end

---@private
function Chest:_push(sign, expect, push) end

return items
