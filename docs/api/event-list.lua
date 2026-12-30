---@meta _
--- Kind: events
---
--- Every event Trunkline puts in a computer's queue, with its arguments in order.
--- Read one with `os.pullEvent`; the first value is the event's name. An event is a hint: it can be missed by a
--- program which was not waiting, so read the state again when it matters.

--- A wired or wireless interface went up or down.
--- From: the `trunkline` global.
--- On: computer, turtle
--- Example: { interface = "eth0", up = false, reason = "detached" }
--- ```lua
--- local _, interface, up, reason = os.pullEvent("trunkline_link")
--- print(interface, up and "up" or ("down: " .. tostring(reason)))
--- ```
---@class event.trunkline_link
---@field interface string  Such as `"eth0"`.
---@field up boolean
---@field reason? string  Missing when up with an address. Else `no_link`, `address_conflict`, `no_dhcp_server`, `acquiring`, `detached`.

--- A stream socket made with `connect` is open.
--- From: the `trunkline` global.
--- Example: { sid = 1 }
---@class event.trunkline_connected
---@field sid integer  Socket number.

--- A listening socket has a connection waiting for `accept`.
--- From: the `trunkline` global.
--- Example: { sid = 1 }
---@class event.trunkline_accept
---@field sid integer  The listening socket.

--- A stream has bytes to read.
--- From: the `trunkline` global.
--- Example: { sid = 3 }
--- ```lua
--- local _, sid = os.pullEvent("trunkline_readable")
--- print("news on socket " .. sid)
--- ```
---@class event.trunkline_readable
---@field sid integer  Socket number.

--- A stream which was full takes bytes again.
--- From: the `trunkline` global.
--- Example: { sid = 4 }
---@class event.trunkline_writable
---@field sid integer  Socket number.

--- A stream ended or failed.
--- From: the `trunkline` global.
--- Example: { sid = 1, code = "refused" }
---@class event.trunkline_closed
---@field sid integer  Socket number.
---@field code string  Why, such as `refused`, `reset`, `timeout`, `tls_failed`.

--- A datagram socket has a datagram waiting.
--- From: the `trunkline` global.
--- Example: { sid = 4 }
---@class event.trunkline_datagram
---@field sid integer  Socket number.

--- The end of a ping made with `trunkline.ping`.
--- From: the `trunkline` global.
--- Example: { id = 1, ok = false, result = "no_route", from = "10.0.1.1" }
---@class event.trunkline_ping
---@field id integer  What `trunkline.ping` returned.
---@field ok boolean
---@field result integer|string  Milliseconds there and back, or a code.
---@field from? string  The address which answered. Missing when nothing did.

--- The end of a trace made with `trunkline.trace`.
--- From: the `trunkline` global.
--- Example: { id = 6, hops = { { address = "10.0.1.1", rttMs = 100 }, { address = "10.0.2.10", rttMs = 100 } } }
---@class event.trunkline_trace
---@field id integer  What `trunkline.trace` returned.
---@field hops trunkline.net.Hop[]
---@field code? string  Missing when the host was reached.

--- The computer's phone line changed: registration or a call.
--- From: the `trunkline` global.
--- Example: { state = "ended", callId = "ee10909c-6255-5390-f0aa-c2e68feeb81f", reason = "cancelled" }
---@class event.trunkline_phone
---@field state string  The line's state, such as `idle`.
---@field callId? string  Missing when no call is concerned.
---@field reason? string  Missing unless a call ended or failed for a reason.

--- A record was added by a journal of this computer (`trunkline.events`).
--- From: module trunkline.events.
--- Example: { type = "custom.door.opened", envelope = { v = 1, id = "1891e8c719137b32", src = "c1-dbcee9a3", seq = 1798342059, type = "custom.door.opened", at = 1798342059318, class = "critical", data = { who = "Ann" } } }
---@class event.trunkline_event
---@field type string  The record's type.
---@field envelope trunkline.events.Envelope

--- A signed event from another computer arrived at a hook receiver of this program, and was accepted.
--- From: modules trunkline.hooks and trunkline.events.
--- Example: { event = "door.opened", data = { who = "Ann" }, id = "abc123" }
---@class event.trunkline_hook
---@field event string  Its name, without `custom.`.
---@field data table  What the sender put in.
---@field id string  The sender's id for it, hex.

--- A locker slot was opened, filled or emptied.
--- From: peripheral trunkline_locker.
--- Example: { side = "right", slot = 1, what = "filled" }
--- ```lua norun: needs a locker standing in a world
--- local _, side, slot, what = os.pullEvent("trunkline_locker")
--- if what == "emptied" then print("slot " .. slot .. " of " .. side .. " was collected") end
--- ```
---@class event.trunkline_locker
---@field side string  The locker's peripheral name.
---@field slot integer  1 to 6.
---@field what "opened"|"filled"|"emptied"

--- A fax arrived. Only for computers with the receive right.
--- From: peripheral trunkline_fax.
--- Example: { side = "top", seq = 1, id = "182d900d-7e2d-4913-8f52-5564919b1913" }
---@class event.trunkline_fax_received
---@field side string  The machine's peripheral name.
---@field seq integer  Its number in the inbox.
---@field id string

--- A sent fax got an answer. Only for computers with the send right.
--- From: peripheral trunkline_fax.
--- Example: { side = "right", id = "182d900d-7e2d-4913-8f52-5564919b1913", state = "delivered", ref = "shape-1" }
---@class event.trunkline_fax_sent
---@field side string
---@field id string  Fax id.
---@field state string  What became of it.
---@field ref? string  Your own reference. Missing when you gave none.

--- The machine's printing state changed. For computers with the receive or admin right.
--- From: peripheral trunkline_fax.
--- Example: { side = "top", state = "no_paper" }
---@class event.trunkline_fax_supply
---@field side string
---@field state "ready"|"no_paper"|"no_ink"|"output_full"|"printing"

--- One page of a fax was printed. Only for computers with the receive right.
--- From: peripheral trunkline_fax.
--- Example: { side = "top", seq = 1, printed = 1, pages = 1 }
---@class event.trunkline_fax_printed
---@field side string
---@field seq integer  The fax.
---@field printed integer  Pages printed so far.
---@field pages integer  Pages in all.

--- Something about a device changed. For computers which unlocked the block or hold a right on it; with a
--- managed router's home password, only about the house's devices. At most one per device and `action` a
--- second; a flood ends in one `many`. The block is compared with a second before, so what comes and goes
--- within one second (a plug pulled and put back, block and restore) can be missed. It is a hint: read the lists
--- again when it matters.
--- From: peripherals of routers, switches, access points, towers and other blocks with a password.
--- Example: { side = "left", change = { action = "joined", deviceId = "02:1e:f8:1e:1b:c0", kind = "computer", address = "10.0.1.20" } }
--- ```lua
--- local _, side, change = os.pullEvent("trunkline_device")
--- print(side, change.action, change.name or change.deviceId)
--- ```
---@class event.trunkline_device
---@field side string
---@field change trunkline.DeviceChange

--- The table of `trunkline_device`.
--- Example: { action = "named", deviceId = "02:1e:f8:1e:1b:c0", name = "Bakery", by = 4 }
---@class trunkline.DeviceChange
---@field action string  `joined`, `left`, `blocked`, `restored`, `named`, `reserved`, `approved`, `refused`, `waiting`, `service` (the record changed), `ended`, `used_up`, `neighbour` (offers and agreements), `requested`, `protection`, `password` or `many`. A carrier's lease on an access point or tower comes with `carrier` and `state`, as `service`, `ended` or `used_up`.
---@field deviceId? string  The device, or the block itself. Missing on `many`.
---@field kind? string  `computer`, `wireless`, `house` (a customer's home router) and so on. Missing on the block's own.
---@field side? string  The router's port. Missing when not known.
---@field address? string  On `reserved` the reserved one. Missing without one.
---@field name? string  Missing when unnamed.
---@field label? string  Missing without one.
---@field computer? integer  Its id; on `requested` who asks. Missing on the rest.
---@field rights? string[]  What is asked for. Missing unless `requested`.
---@field ownerOnly? boolean  Missing unless `protection`.
---@field managed? boolean  Missing unless `protection`.
---@field password? boolean  There is one now. Missing unless `password`.
---@field count? integer  Changes left out. Missing unless `many`.
---@field state? string  Of an agreement: `offered`, `active`, `exhausted`, `expired`, `suspended` or `removed`. Of a lease: `active`, `used_up`, `ended`, `blocked` or `removed`. Missing otherwise.
---@field carrier? string  The carrier of a lease. Missing otherwise.
---@field by? integer|string  A computer id or `"player"`. Missing when not known.

--- A port of a router went up or down, is busy, has a warning, or a peer's learned routes changed; on a base station
--- also its settings. Only for computers which have unlocked it.
--- From: peripherals trunkline_router, trunkline_access_point and trunkline_tower.
--- Example: { side = "left", subject = "north", what = "down" }
---@class event.trunkline_link_alert
---@field side string
---@field subject string  A port side, a peer, a device id or another end.
---@field what string

--- One record of `trunkline.events`.
--- Example: { v = 1, id = "1891e8c719137b32", src = "c1-dbcee9a3", seq = 1798342059, type = "custom.door.opened", at = 1798342059318, class = "critical", data = { who = "Ann" } }
---@class trunkline.events.Envelope
---@field v integer  1.
---@field id string  Hex.
---@field src string  The journal which wrote it.
---@field seq integer  Its number within `src`.
---@field type string
---@field at integer  Milliseconds since 1970.
---@field class "critical"|"status"
---@field subject? string  Missing when the emitter gave none.
---@field data table

--- A cable tap has something to read again.
--- From: peripheral trunkline_tap.
--- Example: { side = "left" }
---@class event.trunkline_tap
---@field side string  The tap's peripheral name.

--- The redstone coming into a network relay changed.
--- From: peripheral trunkline_relay.
--- Example: { side = "left", input = "back", power = 15 }
---@class event.trunkline_relay
---@field side string  The relay's peripheral name.
---@field input string  The side of the relay.
---@field power integer  0 to 15.
