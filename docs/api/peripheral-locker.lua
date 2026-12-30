---@meta _
--- Kind: peripheral trunkline_locker
--- On: computer, turtle
---
--- A pickup locker next to the computer or on its wired modem: six slots, each opened by a 4 digit code.
--- It works only after the owner has switched attached control on, on the locker's Network page; until then
--- every method here fails with `denied` (the methods of every block still work). What reads codes, keys and
--- networks or takes things out needs the locker's password too, given with `unlock`. `factoryReset` always fails with `denied` here: a locker is reset by its
--- owner. Its events are on the events page.

--- The locker as `peripheral.find("trunkline_locker")` gives it. Also has the methods of every block.
--- ```lua
--- local locker = peripheral.find("trunkline_locker")
--- local code = assert(locker.setCode(3))
--- print("Your parcel is in slot 3. Code: " .. code)
--- ```
---@class trunkline_locker : trunkline.Device
local Locker = {}

--- `info` of this block.
--- Fails: not_found, unreachable
---@async
---@return trunkline.LockerInfo? info
---@return string? code
---@return string? message
function Locker.info() end

--- Every slot, 1 to 6.
--- Fails: denied, not_found
--- ```lua
--- local locker = peripheral.find("trunkline_locker")
--- for _, row in ipairs(assert(locker.slots())) do
---   print(row.slot, row.used and "taken" or "free")
--- end
--- ```
---@async
---@return trunkline.LockerSlot[]? slots
---@return string? code
---@return string? message
function Locker.slots() end

--- Gives a slot a code, which takes it into use. No two slots of a locker have the same code. The code is
--- returned here and not repeated by `slots`.
--- Fails: denied, not_found, invalid, taken
--- ```lua
--- local locker = peripheral.find("trunkline_locker")
--- local team = { red = 1, blue = 2 }
--- for name, slot in pairs(team) do
---   print(name, locker.setCode(slot))
--- end
--- ```
---@async
---@param slot integer  1 to 6.
---@param code? string  4 digits, as text. Without it a random one is picked.
---@return string? newCode
---@return string? code
---@return string? message
function Locker.setCode(slot, code) end

--- Frees a slot and forgets its code. Only an empty slot can be freed.
--- Fails: denied, not_found, invalid, not_empty, busy
---@async
---@param slot integer  1 to 6.
---@return true? ok
---@return string? code
---@return string? message
function Locker.clearCode(slot) end

--- Says whether a slot keeps its code after it was emptied.
--- Fails: denied, not_found, invalid, free
---@async
---@param slot integer  1 to 6. It must have a code.
---@param keep boolean
---@return true? ok
---@return string? code
---@return string? message
function Locker.keepCode(slot, keep) end

--- The slot which a code opens. Nil without a code and message when no slot has it.
--- Fails: denied, not_found
--- ```lua
--- local locker = peripheral.find("trunkline_locker")
--- write("Code from your ticket: ")
--- local slot = locker.find("0000")
--- print(slot and ("Go to slot " .. slot) or "No such code")
--- ```
---@async
---@param code string  4 digits.
---@return integer? slot
---@return string? code
---@return string? message
function Locker.find(code) end

--- Moves things from an inventory attached to the same computer into a slot. A free slot gets a random code.
--- One call moves from one stack.
--- Fails: denied, not_found, invalid, busy
--- ```lua norun: needs a locker and a chest standing in a world
--- local locker = peripheral.find("trunkline_locker")
--- local moved = assert(locker.load(1, "minecraft:chest_0", 1, 16))
--- print(moved .. " loaded")
--- ```
---@async
---@param slot integer  1 to 6.
---@param from string  Peripheral name of the inventory.
---@param fromSlot integer  Slot of that inventory, from 1.
---@param count? integer  Most things to move, at least 1. Default 64.
---@return integer? moved
---@return string? code
---@return string? message
function Locker.load(slot, from, fromSlot, count) end

--- What `locker.contents` reads of a slot; a `LockerSlot` has it all.
--- No example: any part of a `LockerSlot`.
---@class trunkline.LockerRow
---@field items trunkline.LockerItems[]  Empty list for an empty slot.
---@field more? integer  Things which `items` does not name. Missing when it names them all.

--- One slot of a locker.
--- Example: { slot = 1, used = true, keep = true, items = { { count = 16, name = "minecraft:apple" } } }
---@class trunkline.LockerSlot : trunkline.LockerRow
---@field slot integer  1 to 6.
---@field used boolean  Whether it has a code.
---@field keep boolean  Whether the code stays after the slot was emptied.
---@field items trunkline.LockerItems[]  Empty list for an empty slot.
---@field more? integer  Over the network, in a listing too long for one packet: how many more things than `items` names. Missing when `items` names them all.

--- The things of one kind in a slot.
--- Example: { name = "minecraft:apple", count = 16 }
---@class trunkline.LockerItems
---@field name string  Item id.
---@field count integer

--- Makes another network key and returns it; the old one stops working.
--- Fails: denied, not_found, rate_limited
--- ```lua norun: needs the block standing in a world
--- local locker = peripheral.find("trunkline_locker")
--- assert(locker.unlock("password"))
--- print(assert(locker.newKey()))
--- ```
---@async
---@return string? key
---@return string? code
---@return string? message
function Locker.newKey() end

--- The Wi-Fi networks in range of the locker.
--- Fails: denied, not_found, rate_limited
--- ```lua norun: needs the block standing in a world
--- local locker = peripheral.find("trunkline_locker")
--- assert(locker.unlock("password"))
--- for _, net in ipairs(assert(locker.survey())) do
---   print(net.ssid, net.signal)
--- end
--- ```
---@async
---@return trunkline.LockerNetwork[]? networks
---@return string? code
---@return string? message
function Locker.survey() end

--- Puts the locker on a Wi-Fi network.
--- Fails: denied, not_found, invalid, rate_limited
--- ```lua norun: needs the block standing in a world
--- local locker = peripheral.find("trunkline_locker")
--- assert(locker.unlock("password"))
--- assert(locker.join({ ssid = "Town", password = "open sesame" }))
--- ```
---@async
---@param network trunkline.LockerJoinOptions
---@return true? ok
---@return string? code
---@return string? message
function Locker.join(network) end

--- Forgets the Wi-Fi network.
--- Fails: denied, not_found, rate_limited
--- ```lua norun: needs the block standing in a world
--- local locker = peripheral.find("trunkline_locker")
--- assert(locker.unlock("password"))
--- assert(locker.leave())
--- ```
---@async
---@return true? ok
---@return string? code
---@return string? message
function Locker.leave() end

--- Takes things of a slot into an inventory touching the locker, as many as fit; the rest stays. An emptied slot becomes free unless its code is kept.
--- Fails: denied, not_found, invalid, busy, rate_limited
--- ```lua norun: needs the block standing in a world
--- local locker = peripheral.find("trunkline_locker")
--- assert(locker.unlock("password"))
--- local moved = assert(locker.unload(2, "left"))
--- print(moved .. " taken out")
--- ```
---@async
---@param slot integer  1 to 6.
---@param side string  `top`, `bottom`, `front`, `back`, `left` or `right`, seen from the front.
---@param count? integer  Most to take. Default: all.
---@return integer? moved
---@return string? code
---@return string? message
function Locker.unload(slot, side, count) end

--- What a locker adds to `info`: whose it is, and with attached control and the password what the owner's page shows,
--- with the codes and the key. `set` also takes the password of that page (needs attached control and `unlock`, so
--- the first one is set by a player; at most 64 bytes, "" removes it); a locker has no `ownerOnly`.
--- Example: { type = "trunkline_locker", deviceId = "02:28:86:8d:d6:46", unlocked = true, linked = false, password = true, owner = "Alex", attached = true, address = "10.0.0.9", ssid = "Town", key = "ABCDEFGH23456789JKMNPQRS", slots = { { slot = 1, used = true, code = "2468", keep = false, busy = false, items = { { name = "minecraft:bread", count = 2 } } } }, counters = { rxPackets = 0, txPackets = 0, rxBytes = 0, txBytes = 0, drops = 0 } }
---@class trunkline.LockerInfo : trunkline.DeviceInfo
---@field attached? boolean  This and the rest only with attached control and the password.  Missing without them.
---@field address? string  Missing off the network.
---@field ssid? string  Missing without Wi-Fi.
---@field key? string  Missing until one was made.
---@field slots? trunkline.LockerOwnerSlot[]  Missing without them.

--- A slot as its owner sees it.
--- Example: { slot = 1, used = true, code = "2468", keep = false, busy = false, items = {} }
---@class trunkline.LockerOwnerSlot : trunkline.LockerSlot
---@field code? string  Missing for a free slot.
---@field busy boolean  Somebody has it open.

--- A Wi-Fi network in range.
--- Example: { ssid = "Town", kind = "access_point", owner = "", locked = true, signal = 4 }
---@class trunkline.LockerNetwork
---@field ssid string
---@field kind string
---@field owner string
---@field locked boolean
---@field signal integer  0 to 4.

--- A network to join.
--- Example: { ssid = "Town", password = "open sesame" }
---@class trunkline.LockerJoinOptions
---@field ssid string
---@field password? string  Without it an open network or a carrier's.
---@field kind? string  As `survey` gives it, to pick among networks of one name. Without it any.
---@field owner? string  As `survey` gives it. Without it any.
