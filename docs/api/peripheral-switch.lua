---@meta _
--- Kind: peripheral trunkline_switch
--- On: computer, turtle
---
--- A switch. Programs can look at it (the list of its devices needs `unlock` when the switch has an owner), and, after `unlock(password)`, hold new devices back until they are
--- approved (`set({ approval = true })`). A device which waits comes as `trunkline_device` with the action
--- `waiting`, for computers which have unlocked it.

--- A switch as a peripheral. Has the methods of every block.
--- ```lua norun: needs a switch standing in a world
--- local switch = peripheral.find("trunkline_switch")
--- assert(switch.unlock("admin password"))
--- assert(switch.set({ approval = true }))
--- ```
---@class trunkline_switch : trunkline.Device
local Switch = {}

--- `info` of this block.
--- Fails: not_found, unreachable
---@async
---@return trunkline.SwitchInfo? info
---@return string? code
---@return string? message
function Switch.info() end

--- What is beside each of the six sides.
--- Fails: denied, not_found, unreachable
---@return trunkline.SwitchPort[]? ports
---@return string? code
---@return string? message
function Switch.ports() end

--- The devices on its network, 64 to a page. Without options, all of them. With the switch unlocked also those which wait for approval and those
--- let in which are away.
--- Fails: denied, invalid, not_found, unreachable
--- ```lua norun: needs the block standing in a world
--- local switch = peripheral.find("trunkline_switch")
--- assert(switch.unlock("admin password"))
--- for _, each in ipairs(switch.devices({ only = "waiting" }).devices) do
---   switch.setDevice(each.deviceId, { approved = true })
--- end
--- ```
---@async
---@param options? trunkline.SwitchDevicesOptions
---@return trunkline.SwitchDevices? list
---@return string? code
---@return string? message
function Switch.devices(options) end

--- One device, by its id or address.
--- Fails: denied, invalid, not_found, unreachable
---@async
---@param idOrAddress string
---@return trunkline.SwitchDevice? device
---@return string? code
---@return string? message
function Switch.device(idOrAddress) end

--- Lets a device in or out and names it in this switch's lists. The name is the switch's own: routers keep theirs.
--- `false` takes approval back and forgets the name. Needs `unlock`.
--- Fails: denied, invalid, limit, not_found, rate_limited, unreachable
---@async
---@param deviceId string  Device id.
---@param changes trunkline.SwitchDeviceChanges|false
---@return trunkline.SwitchDevice|true? device
---@return string? code
---@return string? message
function Switch.setDevice(deviceId, changes) end

--- What a switch adds to `info`.
--- Example: { type = "trunkline_switch", deviceId = "02:a6:17:1f:01:76", unlocked = true, linked = true, tier = "basic", approval = false, counters = { rxPackets = 0, txPackets = 0, rxBytes = 0, txBytes = 0, drops = 0 } }
---@class trunkline.SwitchInfo : trunkline.DeviceInfo
---@field tier string  Its upgrade tier.
---@field approval? boolean  Whether new devices wait for approval. Missing while locked.

--- What a switch adds to `set`.
--- Example: { approval = true }
---@class trunkline.SwitchSettings : trunkline.DeviceSettings
---@field approval? boolean  On lets in everything connected now. Default: unchanged.

--- One side of a switch.
--- Example: { side = "north", attached = "cable" }
---@class trunkline.SwitchPort
---@field side string  Face name.
---@field attached string  `nothing`, `cable`, `switch`, `router`, `computer`, `access_point` and so on.

--- Which devices to list.
--- No example: it depends on the world.
---@class trunkline.SwitchDevicesOptions
---@field only? "waiting"|"online"  Default: all.
---@field page? integer  Default 1.

--- A page of devices.
--- No example: it depends on the world.
---@class trunkline.SwitchDevices
---@field devices trunkline.SwitchDevice[]
---@field page integer
---@field pages integer
---@field total integer

--- One device of a switch.
--- No example: it depends on the world.
---@class trunkline.SwitchDevice
---@field deviceId string
---@field kind string  `computer`, `wireless`, `phone`, `registry` or `away`; a waiting one as it is, such as `nic`.
---@field address? string  Missing without one.
---@field name? string  Missing without one.
---@field label? string  Missing without one.
---@field computer? integer  Missing without one.
---@field blocked boolean
---@field online boolean
---@field attached boolean
---@field state "open"|"waiting"
---@field approved? boolean  Missing while locked or with approval off.
---@field seconds? integer  How long it has waited.  Missing without one.
---@field rxBytes? integer  Missing without one.
---@field txBytes? integer  Missing without one.

--- Changes of `setDevice`.
--- Example: { approved = true, name = "Till" }
---@class trunkline.SwitchDeviceChanges
---@field approved? boolean  Needs approval to be on. Default: unchanged.
---@field name? string  "" forgets it. At most 64 named devices. Default: unchanged.
