---@meta _
--- Kind: types
--- On: computer, turtle
---
--- What access points and radio towers share: clients, access by carriers, leases and counts.
--- Changing methods need `unlock` first. Changes have a budget of 40 at once, then 10 a second; changes of a lease
--- with a `requestId` have their own of 64 at once, then 5 a second.
--- A method which gets a table with an unknown field or a wrong type raises a Lua error instead of returning a code.

--- Methods which an access point and a tower share, besides those of every block.
--- No probe: a base for the two peripheral pages.
---@class trunkline.Radio : trunkline.Device
local Radio = {}

--- The interfaces joined to it, and with the base unlocked also who is blocked. 64 to a page. Without options,
--- all of them.
--- Fails: denied, invalid, not_found, unreachable
--- ```lua norun: needs the block standing in a world
--- local base = peripheral.find("trunkline_access_point")
--- for _, each in ipairs(base.devices().devices) do
---   print(each.name or each.deviceId, each.distance)
--- end
--- ```
---@async
---@param options? trunkline.RadioDevicesOptions
---@return trunkline.RadioDevices? list
---@return string? code
---@return string? message
function Radio.devices(options) end

--- One of them, by its id or address.
--- Fails: denied, invalid, not_found, unreachable
---@async
---@param idOrAddress string
---@return trunkline.RadioDevice? device
---@return string? code
---@return string? message
function Radio.device(idOrAddress) end

--- Blocks or names a device. Only a connected one can be blocked. The name is kept by this base. `false` lifts a
--- block and forgets the name. Needs `unlock`.
--- Fails: denied, invalid, limit, not_found, rate_limited, unreachable
--- ```lua norun: needs the block standing in a world
--- local base = peripheral.find("trunkline_access_point")
--- assert(base.unlock("admin password"))
--- assert(base.setDevice("02:1e:f8:1e:1b:c0", { blocked = true }))
--- ```
---@async
---@param deviceId string  Device id.
---@param changes trunkline.RadioDeviceChanges|false
---@return trunkline.RadioDevice|true? device
---@return string? code
---@return string? message
function Radio.setDevice(deviceId, changes) end

--- Traffic counted by minute, of the whole base or of one lease. Needs `unlock`.
--- Fails: denied, invalid, unreachable
---@param of? trunkline.RadioHistoryOptions  Default: the whole base.
---@param minutes? integer  Minutes back. Default 60.
---@return trunkline.LinkStats? stats
---@return string? code
---@return string? message
function Radio.history(of, minutes) end

--- The leases of this base, one for each carrier. Needs `unlock`.
--- Fails: denied, unreachable
---@return trunkline.Lease[]? carriers
---@return string? code
---@return string? message
function Radio.carriers() end

--- Makes or changes a carrier's lease; only named fields change, all of them or none. `false` removes it. The fields,
--- `requestId` and `revision` follow a router's customer record: with `addBytes` or `addSeconds` a `requestId` is
--- needed, and the same one with the same changes adds nothing more. Without options the change is made once and
--- unchecked. Needs `unlock`.
--- Fails: denied, invalid, conflict, stale_revision, limit, not_found, storage_full, rate_limited, unreachable
--- ```lua norun: needs the block standing in a world
--- local base = peripheral.find("trunkline_tower")
--- assert(base.unlock("admin password"))
--- assert(base.setCarrier("tel.mc", { addBytes = 1000000 }, { requestId = "order-7" }))
--- ```
---@async
---@param name string  The carrier's domain.
---@param changes trunkline.LeaseChanges|false
---@param options? trunkline.LeaseRequest
---@return trunkline.Lease? carrier
---@return string? code
---@return string? message
function Radio.setCarrier(name, changes, options) end

--- Who used the base lately as a subscriber of a carrier. Needs `unlock`.
--- Fails: denied, unreachable
---@return trunkline.Subscriber[]? subscribers
---@return string? code
---@return string? message
function Radio.subscribers() end

--- What `history` counts.
---@class trunkline.RadioHistoryOptions
---@field carrier? string  Count this carrier's lease. Without it, the whole base.

--- What an access point or tower adds to `info`. An access point has `ssid`, a tower `channel`. The key is never
--- returned.
--- Example: { type = "trunkline_access_point", deviceId = "02:a6:17:1f:01:76", unlocked = true, linked = true, ssid = "shape-ap", range = 24, clients = 1, secured = true, carrier = "", joining = "key", wired = true, counters = { rxPackets = 0, txPackets = 0, rxBytes = 0, txBytes = 0, drops = 0 } }
---@class trunkline.RadioInfo : trunkline.DeviceInfo
---@field ssid? string  Missing on a tower.
---@field channel? string  Missing on an access point.
---@field range integer  Blocks.
---@field clients? integer  Interfaces joined now. Missing while locked, as the next three are.
---@field secured? boolean  Whether it has a key.  Missing while it does not apply.
---@field carrier? string  Carrier it announces; "" for none.  Missing while it does not apply.
---@field joining? "key"|"carriers"  Who is let in: holders of the key, or subscribers of leased carriers.  Missing while it does not apply.
---@field wired? boolean  It reaches a router. This and the rest only with the base unlocked.  Missing while it does not apply.
---@field masts? integer  Tower only.  Missing while it does not apply.
---@field maxMasts? integer  Tower only.  Missing while it does not apply.
---@field mastRange? integer  Blocks each mast adds. Tower only.  Missing while it does not apply.
---@field nearby? trunkline.NearbyChannel[]  Other channels around. Tower only.  Missing while it does not apply.
---@field links? trunkline.LinkedTower[]  Towers linked by radio. Tower only.  Missing while it does not apply.

--- Which devices to list.
--- No example: it depends on the world.
---@class trunkline.RadioDevicesOptions
---@field only? "online"|"blocked"  Default: all.
---@field page? integer  Default 1.

--- A page of devices.
--- No example: it depends on the world.
---@class trunkline.RadioDevices
---@field devices trunkline.RadioDevice[]
---@field page integer
---@field pages integer
---@field total integer

--- One device of a base.
--- No example: it depends on the world.
---@class trunkline.RadioDevice
---@field deviceId string
---@field kind string  `wireless`, `phone` or `away`.
---@field computer? integer  Computer id. Missing on a handheld phone and away.
---@field interface? string  Interface name there.  Missing without one.
---@field name? string  Missing without one.
---@field address? string  Missing without one.
---@field distance? integer  Blocks from the base.  Missing without one.
---@field blocked boolean
---@field online boolean
---@field attached boolean
---@field state "open"|"blocked"

--- Changes of `setDevice`.
--- Example: { blocked = true, name = "Till" }
---@class trunkline.RadioDeviceChanges
---@field blocked? boolean  Default: unchanged.
---@field name? string  "" forgets it. At most 64 named devices. Default: unchanged.

--- Changes of a lease, with the words of a customer record. A lease has one meter: `down` and `up` are one speed.
--- Sizes in bytes, times in milliseconds since 1970.
--- Example: { down = 4000, addBytes = 1000000 }
---@class trunkline.LeaseChanges
---@field down? integer|false  Bytes a second, at least 1000; false for no limit.  Default: unchanged.
---@field up? integer|false  As `down`; give one of the two.  Default: unchanged.
---@field bytes? integer|false  Bytes left.  Default: unchanged.
---@field ends? integer|false  When it ends.  Default: unchanged.
---@field blocked? boolean  Holds the lease back without removing it.  Default: unchanged.
---@field announce? boolean  Default for a new lease: true.
---@field addBytes? integer  Added to what is left, or to nothing when there was no limit. Needs a `requestId`.  Default: unchanged.
---@field addSeconds? integer  Counted from the later of now and `ends`. Needs a `requestId`.  Default: unchanged.

--- Options of `setCarrier`.
--- Example: { requestId = "order-7" }
---@class trunkline.LeaseRequest
---@field requestId? string  1 to 64 printable characters.  Default: none.
---@field revision? integer  Refused with `stale_revision` when the lease changed; 0 expects none.  Default: none.

--- One lease.
--- Example: { name = "other.mc", down = 4000, up = 4000, bytes = 1000920, ends = 1798350777784, blocked = false, announce = true, state = "active", revision = 3, used = { down = 40, up = 40 } }
---@class trunkline.Lease
---@field name string  The carrier's domain.
---@field down integer|false
---@field up integer|false
---@field bytes integer|false
---@field ends integer|false
---@field blocked boolean
---@field announce boolean
---@field state "blocked"|"ended"|"used_up"|"active"
---@field revision integer
---@field used table  `down` and `up` bytes, which only grow.
---@field requestId? string  With a `requestId` only.  Missing without one.
---@field repeated? boolean  With a `requestId` only.  Missing without one.

--- One subscriber seen lately.
--- Example: { sim = "0486d840-3868-4fc9-b409-d0fe61088477", carrier = "other.mc", number = "300", up = 40, down = 40, lastSeen = 1798347178024 }
---@class trunkline.Subscriber
---@field sim string  The SIM card's id.
---@field carrier string
---@field number string
---@field up integer  Bytes.
---@field down integer  Bytes.
---@field lastSeen integer  Milliseconds since 1970.

--- Counts of one link, by minute.
--- Example: { since = 1798347174582, minutes = { { queueDrops = 0, rateDrops = 0, up = 34413, otherDrops = 4, at = 1798347120000, serviceDrops = 0, packets = 61, down = 1555, lossDrops = 0 } }, changes = { { at = 1798347174582, up = true }, { at = 1798347176825, up = false }, { at = 1798347176866, up = true } } }
---@class trunkline.LinkStats
---@field since integer  When counting began, milliseconds since 1970.
---@field minutes trunkline.LinkMinute[]
---@field changes trunkline.LinkChange[]  The last changes, at most 16.

--- One minute of counts.
--- Example: { at = 1798347120000, up = 34413, down = 1555, packets = 61, queueDrops = 0, serviceDrops = 0, rateDrops = 0, lossDrops = 0, otherDrops = 4 }
---@class trunkline.LinkMinute
---@field at integer  Start of the minute, milliseconds since 1970.
---@field up integer  Bytes.
---@field down integer  Bytes.
---@field packets integer
---@field queueDrops integer  Packets dropped: queue full.
---@field serviceDrops integer  Dropped: the service did not allow them.
---@field rateDrops integer  Dropped: over a speed limit.
---@field lossDrops integer  Dropped: lost on the way.
---@field otherDrops integer  Dropped for another reason.

--- The link came up or went down.
--- Example: { at = 1798347174582, up = true }
---@class trunkline.LinkChange
---@field at integer  Milliseconds since 1970.
---@field up boolean

--- A channel other towers around use.
--- Example: { channel = "Hill", towers = 2, yours = false, distance = 120 }
---@class trunkline.NearbyChannel
---@field channel string
---@field towers integer
---@field yours boolean  All of them are the owner's.
---@field distance integer  Blocks to the nearest.

--- A tower linked by radio.
--- Example: { x = 120, y = 70, z = -40, distance = 80, direction = "north" }
---@class trunkline.LinkedTower
---@field x integer
---@field y integer
---@field z integer
---@field distance integer
---@field direction "north"|"south"|"east"|"west"
