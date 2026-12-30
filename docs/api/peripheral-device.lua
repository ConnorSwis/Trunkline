---@meta _
--- Kind: types
--- On: computer, turtle
---
--- What every Trunkline block but the router answers to as a peripheral. The router has calls of the same names.
--- A peripheral's methods are called with a dot: `device.info()`. They fail with `nil, code, message`.
--- The methods on this page also fail with `unreachable` while the network is not there. A kind of block may
--- answer differently; its own page says so.
---
--- A computer beside a block which has an owner reads what a stranger sees on its screen: `info`, `diagnose`, `ports`
--- and its own entry through `device`. Lists and settings need `unlock(password)`, so without a password only the
--- screen shows them. A block without an owner and a password is open; once a password is set everything needs it.

--- Methods which each of these blocks has.
--- No probe: a base for the peripheral pages.
---@class trunkline.Device
local Device = {}

--- Everything about the block which this computer may see, in one table. The block's own page lists what it adds.
--- Fails: not_found, unreachable
---@async
---@return trunkline.DeviceInfo? info
---@return string? code
---@return string? message
function Device.info() end

--- Changes settings by the names `info` gives them, all of them or none. Only the fields given change. A field the
--- block does not have raises a Lua error. The name needs `unlock` (a server rack has no password; a locker needs
--- attached control instead), as do the colour, the password and `ownerOnly`. Turning `ownerOnly` off needs the right
--- `settings` from the owner, so on these blocks only a player can. A program which sets a password stays unlocked.
--- A block has a budget of 40 changes at once, then 10 a second.
--- Fails: denied, invalid, conflict, limit, not_found, rate_limited, unreachable
--- ```lua norun: needs the block standing in a world
--- local device = peripheral.find("trunkline_switch")
--- assert(device.unlock("old secret"))
--- assert(device.set({ name = "Shed", ownerOnly = true }))
--- ```
---@async
---@param changes trunkline.DeviceSettings
---@return true? ok
---@return string? code
---@return string? message
function Device.set(changes) end

--- Lets this computer change the block's settings. The owner sets the password on the block's screen.
--- Fails: denied, rate_limited, unreachable
---@param password string
---@return true? ok
---@return string? code
---@return string? message
function Device.unlock(password) end

--- What works and what does not, one row for each check.
--- Fails: denied, unreachable
---@async
---@return trunkline.Check[]? checks
---@return string? code
---@return string? message
function Device.diagnose() end

--- Makes the block blank where it stands. The owner and the things in it stay. The computer must have unlocked it.
--- Waits one server tick.
--- Fails: denied, invalid, not_found, unreachable
---@async
---@return true? ok
---@return string? code
---@return string? message
function Device.factoryReset() end

--- What this computer may do here and what it still asks for. Only a router and a fax machine give rights; the others
--- answer with two empty lists.
--- Fails: not_found, unreachable
---@async
---@return trunkline.DeviceAccess? access
---@return string? code
---@return string? message
function Device.access() end

--- Asks the owner for rights. Only a router takes requests; here it fails.
--- Fails: invalid, unreachable
---@async
---@param label string  What to call this computer.
---@param rights string[]
---@return true? ok
---@return string? code
---@return string? message
function Device.requestAccess(label, rights) end

--- Takes a computer's rights away. Only a router and a fax machine have any.
--- Fails: denied, invalid, not_found, rate_limited, unreachable
---@async
---@param computer integer
---@return true? ok
---@return string? code
---@return string? message
function Device.removeAccess(computer) end

--- What `info` answers on every block. A rack and a locker have no `ownerOnly`; a rack has no `password`.
--- Example: { type = "trunkline_nic", deviceId = "02:93:bf:2b:fd:d6", unlocked = true, linked = true, name = "Shed", password = true, ownerOnly = false, owner = "Alex", counters = { rxPackets = 63, txPackets = 63, rxBytes = 36048, txBytes = 36048, drops = 4 } }
---@class trunkline.DeviceInfo
---@field type string  Peripheral type.
---@field deviceId string  It stays with the block when it is broken and placed again.
---@field unlocked boolean  Whether this computer has unlocked it.
---@field linked? boolean  Whether a cable or link is connected. Missing on a server rack.
---@field counters trunkline.Traffic  Frames since the server started. A server rack counts loaded ticks instead.
---@field name? string  "" without one. Missing when it is locked for this computer.
---@field accent? integer  The block's own colour, 0xRRGGBB. Missing without one.
---@field password? boolean  Whether there is a device password.  Missing when locked, and on a rack and a locker for `ownerOnly`.
---@field ownerOnly? boolean  Only the owner, operators and creative mode can remove the block.  Missing when locked, and on a rack and a locker for `ownerOnly`.
---@field owner? string  The owner's name. Missing when not known.

--- Changes of `set` on every block; each page lists more.
--- Example: { name = "Shed", accent = 3194976 }
---@class trunkline.DeviceSettings
---@field name? string  At most 32 characters; "" takes it away. Default: unchanged.
---@field accent? integer|false  0x000000 to 0xFFFFFF; false takes the colour away. Default: unchanged.
---@field password? string  At most 128 bytes; "" removes it. Default: unchanged.
---@field ownerOnly? boolean  Default: unchanged.

--- What `access` answers.
--- Example: { rights = {}, requested = {} }
---@class trunkline.DeviceAccess
---@field rights string[]
---@field requested string[]
---@field computers? trunkline.DeviceRights[]  Who holds rights. Fax machine with the password only.  Missing otherwise.

--- The rights of one computer.
--- Example: { computer = 12, rights = { "receive", "send" } }
---@class trunkline.DeviceRights
---@field computer integer
---@field rights string[]

--- Counters of a block.
--- Example: { rxPackets = 63, txPackets = 63, rxBytes = 36048, txBytes = 36048, drops = 4 }
---@class trunkline.Traffic
---@field rxPackets integer
---@field txPackets integer
---@field rxBytes integer  Bytes.
---@field txBytes integer  Bytes.
---@field drops integer  Packets thrown away.

--- One check of `diagnose`.
--- Example: { check = "device", ok = true, detail = "router" }
---@class trunkline.Check
---@field check string  Name, such as `device`, `link`, `computer`, `address`.
---@field ok boolean
---@field detail string
