---@meta trunkline.locker
--- On: computer, turtle
---
--- The codes of a locker, from a computer next to it or over the network. Both give the same functions; slots are
--- 1 to 6. The methods of the peripheral are on the `trunkline_locker` page.

--- The locker module.
--- ```lua norun: needs a locker standing in a world
--- local lockers = require("trunkline.locker")
--- local locker = assert(lockers.wrap("left"))
--- print("Ticket code: " .. assert(locker.setCode(2)))
--- ```
---@class trunkline.locker
---@field PORT integer  Datagram port a locker answers on, 5075.
---@field TIMEOUT number  Seconds one answer is waited for, 2.
---@field TRIES integer  Times a lost packet is sent again, 3.
local locker = {}

--- A locker which touches this computer or hangs on its cable.
--- Fails: not_found
---@param side string  A peripheral name.
---@return trunkline.locker.Locker? locker
---@return string? code
---@return string? message
function locker.wrap(side) end

--- A locker over the network. Nothing is sent until a function is called.
--- Fails: invalid, not_found, unreachable, timeout, refused
--- ```lua
--- local lockers = require("trunkline.locker")
--- local remote = assert(lockers.connect("10.0.0.9", "ABCD-EFGH-2345-6789-JKMN-PQRS"))
--- print(select(2, remote.find("0000")) or "answered")
--- ```
---@async
---@param host string  Address or name.
---@param key string  Key from the owner's screen; spaces, dashes and case are ignored.
---@return trunkline.locker.Locker? locker
---@return string? code
---@return string? message
function locker.connect(host, key) end

--- What a slot of `slots()` holds, as words for people: "3 Apple, 1 Iron ingot", or "Empty". A listing too long
--- for one packet names only the first things of each slot; the rest are counted as "2 more".
--- ```lua
--- local lockers = require("trunkline.locker")
--- print(lockers.contents({ items = { { name = "minecraft:apple", count = 3 } } }))
--- ```
---@param row trunkline.LockerRow  One entry of `slots()`.
---@return string words
function locker.contents(row) end

--- The functions `wrap` and `connect` give. Call them with a dot. Over the network each also fails with the net
--- codes and `denied` (wrong key); `timeout` means no answer.
--- Probe: require("trunkline.locker").connect("10.0.0.9", "ABCDEFGH23456789JKMNPQRS")
---@class trunkline.locker.Locker
local Locker = {}

--- Every slot, 1 to 6.
--- Fails: denied, not_found, timeout
---@async
---@return trunkline.LockerSlot[]? slots
---@return string? code
---@return string? message
function Locker.slots() end

--- Gives a slot a code. No two slots of a locker have the same code.
--- Fails: denied, not_found, invalid, taken, timeout
---@async
---@param slot integer|nil  1 to 6.  nil is an error.
---@param code? string  4 digits, as text. Without it a random one is picked.
---@return string? newCode
---@return string? code
---@return string? message
function Locker.setCode(slot, code) end

--- Frees an empty slot and forgets its code.
--- Fails: denied, not_found, invalid, not_empty, busy, timeout
---@async
---@param slot integer|nil  nil is an error.
---@return true? ok
---@return string? code
---@return string? message
function Locker.clearCode(slot) end

--- Says whether a slot keeps its code after it was emptied.
--- Fails: denied, not_found, invalid, free, timeout
---@async
---@param slot integer
---@param on boolean
---@return true? ok
---@return string? code
---@return string? message
function Locker.keepCode(slot, on) end

--- The slot which a code opens, or nil.
--- Fails: denied, not_found, timeout
---@async
---@param code string  4 digits.
---@return integer? slot
---@return string? code
---@return string? message
function Locker.find(code) end

--- At a wrapped locker this takes `(slot, from, fromSlot, count?)` as `trunkline_locker.load` does. Over the
--- network it always returns `nil, "unsupported"`: things are loaded only by a computer at the locker.
--- Fails: unsupported, denied, not_found, invalid, busy
---@async
---@return integer? moved
---@return string? code
---@return string? message
function Locker.load() end

return locker
