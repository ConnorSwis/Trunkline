---@meta _
--- Kind: peripheral trunkline_tap
--- On: computer, turtle
---
--- A cable tap next to the computer or on its wired modem. It copies the packets which pass its cable. `start`
--- and `stop` need `unlock`; `read` and the counts in `info` need it once a password is set. A server may turn taps off, and
--- then `start` fails with `denied`. A tap with something to read queues `trunkline_tap`.

--- The tap as `peripheral.find("trunkline_tap")` gives it. Also has the methods of every block.
--- ```lua norun: needs a tap standing in a world
--- local tap = peripheral.find("trunkline_tap")
--- assert(tap.unlock("password"))
--- assert(tap.start({ proto = "stream", port = 80 }))
--- os.pullEvent("trunkline_tap")
--- print(textutils.serialize(tap.read()))
--- ```
---@class trunkline_tap : trunkline.Device
local Tap = {}

--- `info` of this block.
--- Fails: not_found, unreachable
---@async
---@return trunkline.TapInfo? info
---@return string? code
---@return string? message
function Tap.info() end

--- Starts copying, afresh if it already did.
--- Fails: denied, invalid, not_found, unreachable
---@async
---@param filter? trunkline.TapOptions  Without it everything is copied.
---@return true? ok
---@return string? code
---@return string? message
function Tap.start(filter) end

--- Stops copying and throws away what waits.
--- Fails: denied, not_found, unreachable
---@async
---@return true? ok
---@return string? code
---@return string? message
function Tap.stop() end

--- Takes the oldest copied packet, or nil when none waits. At most 256 packets and 256 KiB wait; more are dropped.
--- Fails: denied, not_found, unreachable
---@async
---@return trunkline.TapPacket? packet
---@return string? code
---@return string? message
function Tap.read() end

--- What a tap copies. A host or port matches as source or destination.
--- Example: { proto = "stream", port = 80 }
---@class trunkline.TapOptions
---@field proto? string  `datagram`, `stream`, `icmp` or `dhcp`; `udp` and `tcp` also work. Without it every protocol.
---@field host? string  An address. Without it every address.
---@field port? integer  1 to 65535. Without it every port.

--- One copied packet.
--- No example: its values depend on the traffic.
---@class trunkline.TapPacket
---@field time integer  Milliseconds since 1970, UTC.
---@field proto string  `datagram`, `stream`, `icmp` or `dhcp`.
---@field src string  Source address.
---@field dst string  Destination address.
---@field srcPort integer
---@field dstPort integer
---@field size integer  Bytes.
---@field data string  The bytes carried, at most 8192.

--- What a tap adds to `info`. All of it is missing while locked.
--- Example: { type = "trunkline_tap", deviceId = "02:8b:f1:71:37:80", unlocked = true, linked = true, seen = 12, copied = 10, dropped = 0, running = true, queued = 3, enabled = true, filter = { proto = "stream", port = 80 }, counters = { rxPackets = 0, txPackets = 0, rxBytes = 0, txBytes = 0, drops = 0 } }
---@class trunkline.TapInfo : trunkline.DeviceInfo
---@field seen? integer  Packets which passed.  Missing while locked.
---@field copied? integer  Packets which matched and were kept.  Missing while locked.
---@field dropped? integer  Packets lost because too much waited.  Missing while locked.
---@field running? boolean  Missing while locked.
---@field queued? integer  Packets which wait for `read`.  Missing while locked.
---@field enabled? boolean  Whether this server allows taps.  Missing while locked.
---@field filter? trunkline.TapOptions  What is copied; empty for everything.  Missing while locked.
