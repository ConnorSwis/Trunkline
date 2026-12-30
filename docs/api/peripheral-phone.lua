---@meta _
--- Kind: peripheral trunkline_phone
--- On: computer, turtle
---
--- A phone block. A program can place, hold and end calls and set the number. Nothing here answers a call or
--- opens a microphone: that takes a player at the phone. Changes need `unlock` first. The block queues no events of
--- its own; `info` and `calls` tell how calls stand.

--- A phone block as a peripheral. Also has the methods of every block.
--- ```lua norun: needs a phone block standing in a world
--- local phone = peripheral.find("trunkline_phone")
--- assert(phone.unlock("admin password"))
--- local call = assert(phone.dial("100@tel.mc"))
--- sleep(20)
--- phone.hangup(call)
--- ```
---@class trunkline_phone : trunkline.Device
local Phone = {}

--- `info` of this block.
--- Fails: not_found, unreachable
---@async
---@return trunkline.PhoneInfo? info
---@return string? code
---@return string? message
function Phone.info() end

--- Places a call. The answer is the call's id at once; how it goes is read from `info`.
--- Fails: denied, invalid, in_use, no_address, not_found, host_down, unreachable
---@param target string  A number, `number@domain` or `ip:10.0.1.7`.
---@return string? callId
---@return string? code
---@return string? message
function Phone.dial(target) end

--- Every connection of the phone.
--- Fails: not_found, unreachable
---@return trunkline.PhoneLineCall[]? calls
---@return string? code
---@return string? message
function Phone.calls() end

--- Puts an answered call on hold. Only a player at the phone can resume it.
--- Fails: denied, not_found, unreachable
---@param call string  Call id.
---@return true? ok
---@return string? code
---@return string? message
function Phone.hold(call) end

--- Ends a call.
--- Fails: denied, not_found, unreachable
---@param call? string  Call id. Without it, the call in front.
---@return true? ok
---@return string? code
---@return string? message
function Phone.hangup(call) end

--- A number and where it is registered, as `set({ registration = ... })` takes it, also on a fax machine. A field
--- not listed raises a Lua error.
--- Example: { number = "205", exchange = "tel.mc", account = "205", password = "from the exchange" }
---@class trunkline.NumberOptions
---@field number string
---@field domain? string  Default: none.
---@field exchange? string  Domain or address of the exchange. Default: none.
---@field account? string  Login name there. Default: none.
---@field password? string  Login password there. Default: none.

--- The line of a phone.
--- Example: { state = "ended", call = "1ae5eb89-1d6e-2ef7-f448-713bf7cfdb19", peer = "ip:10.0.3.10", verified = false, peerAddress = "10.0.3.10", direction = "out", registered = false, muted = false, awaitingConsent = false, voice = "ready", reason = "hangup", number = "205" }
---@class trunkline.PhoneLineState
---@field state "idle"|"dialing"|"ringing_out"|"ringing_in"|"active"|"ended"|"busy"  `ended` and `busy` show for a few seconds.
---@field call? string  Call id. Missing when there is no call.
---@field peer? string  Who was dialled or who says they call (not proved). Missing when there is no call.
---@field verified? boolean  Whether the caller's exchange proved who they are. Missing when there is no call.
---@field peerAddress? string  Where their packets come from. Missing while unknown.
---@field direction? "out"|"in"  Missing before any call.
---@field registered boolean  Whether the exchange knows this number.
---@field muted boolean
---@field awaitingConsent boolean  A player at the phone still has to act.
---@field voice string  Voice status, such as `ready`, `disconnected` or `no_voice_mod`.
---@field reason? string  Why a call ended or registration failed. Missing otherwise.
---@field number? string  Missing without a number.

--- What a phone block adds to `info`: how its line stands, and what its screen says of the number.
--- Example: { type = "trunkline_phone", deviceId = "02:8b:f1:71:37:80", unlocked = true, linked = true, state = "active", call = "1ae5eb89-1d6e-2ef7-f448-713bf7cfdb19", peer = "ip:10.0.3.10", verified = false, peerAddress = "10.0.3.10", direction = "out", registered = false, muted = false, awaitingConsent = true, voice = "ready", number = "205", speaker = false, address = "10.0.0.7", registration = { number = "205", domain = "tel.mc", exchange = "tel.mc", account = "205" }, counters = { rxPackets = 0, txPackets = 0, rxBytes = 0, txBytes = 0, drops = 0 } }
---@class trunkline.PhoneInfo : trunkline.DeviceInfo, trunkline.PhoneLineState
---@field speaker? boolean  Only a player changes it. Missing while locked, as the next two are.
---@field address? string  Missing off the network.
---@field registration? trunkline.NumberOptions  Never the password; exchange and account only with the device password.  Missing without one.
---@field signup? string  `pending`, or why the exchange refused. Only with the device password.  Missing without one.

--- What a phone block adds to `set`.
--- Example: { registration = { number = "205", exchange = "tel.mc" } }
---@class trunkline.PhoneSettingsChanges : trunkline.DeviceSettings
---@field registration? trunkline.NumberOptions|false  false removes the number. Needs `unlock`.  Default: unchanged.

--- One connection of a phone.
--- Example: { call = "1ae5eb89-1d6e-2ef7-f448-713bf7cfdb19", state = "active", peer = "ip:10.0.3.10", verified = false, held = false, heldByPeer = false, waiting = false, conference = false, congested = false }
---@class trunkline.PhoneLineCall
---@field call string  Call id.
---@field state "idle"|"dialing"|"ringing_out"|"ringing_in"|"active"|"ended"|"busy"
---@field peer string
---@field verified boolean
---@field held boolean  This side put it on hold.
---@field heldByPeer boolean
---@field waiting boolean  A second caller ringing.
---@field conference boolean
---@field congested boolean  A link on the way has had no room for the call for a while.

--- Gets the phone a number from an exchange. `info` shows what came of it. Needs the device password.
--- Fails: denied, exists, in_use, invalid, rate_limited, unreachable
--- ```lua norun: needs the block standing in a world
--- local phone = peripheral.find("trunkline_phone")
--- assert(phone.unlock("password"))
--- assert(phone.signUp("tel.mc"))
--- ```
---@async
---@param exchange string
---@return true? ok
---@return string? code
---@return string? message
function Phone.signUp(exchange) end

--- Recent calls, newest first: who and when, never what was said. Needs the device password.
--- Fails: denied, unreachable
--- ```lua norun: needs the block standing in a world
--- local phone = peripheral.find("trunkline_phone")
--- assert(phone.unlock("password"))
--- for _, call in ipairs(assert(phone.recents())) do
---   print(call.peer, call.answered)
--- end
--- ```
---@async
---@return trunkline.PhoneRecent[]? calls
---@return string? code
---@return string? message
function Phone.recents() end

--- Deletes one recent call. Needs the device password.
--- Fails: denied, not_found, rate_limited, unreachable
--- ```lua norun: needs the block standing in a world
--- local phone = peripheral.find("trunkline_phone")
--- assert(phone.unlock("password"))
--- local last = assert(phone.recents())[1]
--- if last then assert(phone.deleteRecent(last.id)) end
--- ```
---@async
---@param id integer  As `recents` gives it.
---@return true? ok
---@return string? code
---@return string? message
function Phone.deleteRecent(id) end

--- Deletes all recent calls. Needs the device password.
--- Fails: denied, rate_limited, unreachable
--- ```lua norun: needs the block standing in a world
--- local phone = peripheral.find("trunkline_phone")
--- assert(phone.unlock("password"))
--- assert(phone.clearRecents())
--- ```
---@async
---@return true? ok
---@return string? code
---@return string? message
function Phone.clearRecents() end

--- A recent call.
--- Example: { id = 1, peer = "206", direction = "out", answered = true, at = 1798347177000, seconds = 12, verified = false }
---@class trunkline.PhoneRecent
---@field id integer
---@field peer string
---@field direction "out"|"in"
---@field answered boolean
---@field at integer  Milliseconds since 1970.
---@field seconds integer
---@field verified boolean
