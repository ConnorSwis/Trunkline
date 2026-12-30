---@meta _
--- Kind: peripheral trunkline_router
--- On: computer, turtle
---
--- A router. Ports are named after the faces of the block in the world: `down`, `up`, `north`, `south`, `west`,
--- `east` (`top` and `bottom` are taken as `up` and `down`). Sizes are bytes, speeds bytes a second, times
--- milliseconds since 1970. A missing network gives `unreachable`. A table with an unknown field or a value of the
--- wrong type raises a Lua error. Events `trunkline_device` and `trunkline_link_alert` reach computers which have
--- unlocked it or hold a right.
---
--- Who may do what: a computer beside a router which has an owner reads what a stranger sees on its screen: `info`,
--- `diagnose`, `ports` (without addresses and counts) and its own record through `device`. Lists of devices and
--- customers, rules, routes, neighbours, history and receipts need any right the owner gave (`requestAccess`) or
--- `unlock(password)`. A router without an owner and a password is open. A password closes the rest too. Service (speed, data, time, kinds) needs the right `lines` or the password; `name`, `address` and
--- `approved` need the right `settings` or the password; `blocked` either. `managed` needs the right `settings`. The
--- home password of a managed router reaches the home side only and never service.
---
--- Budgets: 40 changes at once, then 10 a second; changes with a `requestId` have their own of 64 at once, then 5 a
--- second. Over them `rate_limited`.

--- A router as a peripheral. A router keeps at most one record for a device id: a house is the device id of its
--- home router; a phone, a wireless device or a plugged card is its own.
--- ```lua norun: needs a router standing in a world
--- local router = peripheral.find("trunkline_router")
--- assert(router.unlock("admin password"))
--- assert(router.setRules({ open = false }))
--- local id = "02:93:bf:2b:fd:d6"
--- assert(router.setDevice(id, { down = 50000, addSeconds = 30 * 86400 }, { requestId = "order-1" }))
--- print(router.device(id).state)
--- ```
---@class trunkline_router
local Router = {}

--- Everything about the router which this computer may see, in one table.
--- Fails: not_found, unreachable
---@async
---@return trunkline.RouterInfo? info
---@return string? code
---@return string? message
function Router.info() end

--- Changes settings by the names `info` gives them. All of them or none. Only the fields given change.
--- Fails: denied, invalid, limit, not_found, rate_limited, unreachable, conflict
---@async
---@param changes trunkline.RouterSettings
---@return true? ok
---@return string? code
---@return string? message
function Router.set(changes) end

--- Lets this computer manage the router. The owner sets the password on the router's screen.
--- Fails: denied, rate_limited, unreachable
---@param password string
---@return true? ok
---@return string? code
---@return string? message
function Router.unlock(password) end

--- Without an argument, checks of the router: a list of `{check, ok, detail}`. With a device id, whether anything\nhere stops that device, as `{ok, code, message}`; `code` is "", `blocked`, `not_approved`, `restricted` or\n`no_transit`.
--- Fails: denied, invalid, not_found, unreachable
---@async
---@param deviceId? string
---@return trunkline.Verdict|trunkline.Check[]? result
---@return string? code
---@return string? message
function Router.diagnose(deviceId) end

--- Makes the router blank where it stands, records and all. The owner and the things in it stay.
--- Fails: denied, invalid, not_found, unreachable
---@async
---@return true? ok
---@return string? code
---@return string? message
function Router.factoryReset() end

--- What this computer may do here and what it still asks for; with the router unlocked also which computers hold\nrights and which ask.
--- Fails: not_found, unreachable
---@return trunkline.RouterAccess? access
---@return string? code
---@return string? message
function Router.access() end

--- Asks the owner, on the router's screen, for rights.
--- Fails: invalid, limit, not_found, unreachable
---@param label string  Who asks.
---@param rights ("lines"|"routes"|"settings")[]
---@return true? ok
---@return string? code
---@return string? message
function Router.requestAccess(label, rights) end

--- Takes a computer's rights and request away.
--- Fails: denied, not_found, rate_limited, unreachable
---@async
---@param computer integer  Its id.
---@return true? ok
---@return string? code
---@return string? message
function Router.removeAccess(computer) end

--- The six ports, with medium, limit and load of what is connected.
--- Fails: not_found, unreachable
---@return trunkline.RouterPort[]? ports
---@return string? code
---@return string? message
function Router.ports() end

--- Changes one port, only the fields given; `false` resets the port and takes its name away.
--- Fails: denied, invalid, limit, not_found, rate_limited, unreachable
---@async
---@param side string  Face name.
---@param changes trunkline.PortOptions|false
---@return true? ok
---@return string? code
---@return string? message
function Router.setPort(side, changes) end

--- Counts by minute of a port (`side`) or of an agreement with another router (`neighbour`).
--- Fails: denied, invalid, not_found, unreachable
---@param of trunkline.HistoryOf
---@param minutes? integer  Default 60.
---@return trunkline.LinkHistory? history
---@return string? code
---@return string? message
function Router.history(of, minutes) end

--- Every device of the router and every record, 64 to a page. `only` picks the devices with a record\n("customers"), those waiting for approval or those online.
--- Fails: denied, invalid, not_found, unreachable
---@async
---@param options? trunkline.DevicesOptions  Default: every device, page 1.
---@return trunkline.DeviceRecords? list
---@return string? code
---@return string? message
function Router.devices(options) end

--- One device: its record, state and what is known of it. Give its id or its address.
--- Fails: denied, invalid, not_found, unreachable
---@async
---@param idOrAddress string
---@return trunkline.DeviceRecord? device
---@return string? code
---@return string? message
function Router.device(idOrAddress) end

--- Changes the record of a device, only the fields given, all or none; the device need not be there. `false`\nforgets the record and answers what it was. With `opts.requestId` the change is on disk before the answer, and\nthe same id with the same changes answers the first result again; the same id for anything else is `conflict`.\n`requestId` is required with `addBytes` or `addSeconds`. Receipts are kept at least 24 hours; when no more fit\nthe change is refused with `limit`. `opts.revision` refuses with `stale_revision` when the record changed since.\n`addSeconds` counts from the later of now and `ends`; `addBytes` adds to what is left, or to nothing when no\namount was set, so adding to "no limit" sets one.
--- Fails: denied, invalid, limit, not_found, rate_limited, unreachable, conflict, exists, stale_revision, storage_full
---@async
---@param deviceId string
---@param changes trunkline.RecordChanges|false
---@param opts? trunkline.RequestOptions  Default: no request id and no revision.
---@return trunkline.Record? record
---@return string? code
---@return string? message
function Router.setDevice(deviceId, changes, opts) end

--- What the request with this id did, or nil.
--- Fails: denied, invalid, not_found, unreachable
---@param requestId string
---@return trunkline.Receipt? receipt
---@return string? code
---@return string? message
function Router.receipt(requestId) end

--- The rules: whether devices without service are let through, the sign-in page, free addresses, firewall,\nport forwards and the transit policy.
--- Fails: not_found, unreachable
---@return trunkline.Rules? rules
---@return string? code
---@return string? message
function Router.rules() end

--- Changes rules, only the fields given; a given list replaces the old one. `transit` takes "default", "open" or\n"agreements", or `{revision, rules}` for who may pass through a border router (right `routes`); then the answer\nis `{revision}`.
--- Fails: denied, invalid, limit, not_found, rate_limited, unreachable, stale_revision
---@async
---@param changes trunkline.RuleChanges
---@return true|trunkline.Revision? ok
---@return string? code
---@return string? message
function Router.setRules(changes) end

--- Without a peer the routing table. With one, what that border peer announced and its use (right `routes`).
--- Fails: denied, invalid, not_found, unreachable
---@param peer? string
---@return trunkline.RouterRoute[]|trunkline.PeerState? routes
---@return string? code
---@return string? message
function Router.routes(peer) end

--- Sets a static route, replacing one for the same prefix; `false` removes it.
--- Fails: denied, invalid, limit, not_found, rate_limited, unreachable
---@async
---@param prefix string  Such as `10.2.0.0/16`.
---@param route trunkline.StaticRoute|false
---@return true? ok
---@return string? code
---@return string? message
function Router.setRoute(prefix, route) end

--- Replaces everything a border peer announced. Needs the right `routes`.
--- Fails: denied, invalid, limit, not_found, stale_revision, unreachable
---@async
---@param peer string
---@param revision integer
---@param routes trunkline.PeerRouteOptions[]
---@return trunkline.PeerRoutesApplied? applied
---@return string? code
---@return string? message
function Router.replaceRoutes(peer, revision, routes) end

--- Every router next to this one, trusted, preferred or in an agreement. What it prefers and what is agreed is for\nwhoever manages the router.
--- Fails: not_found, unreachable
---@async
---@return trunkline.Neighbour[]? neighbours
---@return string? code
---@return string? message
function Router.neighbours() end

--- Changes what this router does with a neighbour, all or nothing; `false` forgets everything about it. `sell`\noffers or changes transit with the rules of a record (one meter for both directions), and answers the agreement;\n`opts.requestId` belongs to a sale.
--- Fails: denied, invalid, limit, not_found, rate_limited, unreachable, conflict, storage_full
---@async
---@param id string
---@param changes trunkline.NeighbourChanges|false
---@param opts? trunkline.SaleRequest  Default: no request id.
---@return true|trunkline.Agreement? ok
---@return string? code
---@return string? message
function Router.setNeighbour(id, changes, opts) end

--- What `info` returns.
--- No example: it depends on the world.
---@class trunkline.RouterInfo
---@field type string  Peripheral type.
---@field deviceId string
---@field unlocked boolean
---@field linked boolean
---@field accent? integer  Missing without an own colour.
---@field name? string  "" without one. This and what follows needs the right to read. Missing when not there.
---@field password? boolean  Missing when not there.
---@field ownerOnly? boolean  Missing when not there.
---@field owner? string  Missing when not there.
---@field managed? boolean  Missing when not there.
---@field homePassword? boolean  Missing when not there.
---@field counters? trunkline.Traffic  Missing when not there.
---@field role? "home"|"routed"|"access"|"border"  Missing when not there.
---@field tier? string  Missing when not there.
---@field limits? table  Missing when not there.
---@field wan? string  The chosen outside side of a home router, or `auto`. Missing when not there.
---@field nat? table  `state`, `wan?`, `side?`, `mappings`, `limit`. Missing when not there.
---@field uplink? table  The router's own connection to a provider: `state`, `name?`, `address?`, `down?`, `up?`, `bytes?`, `ends?`, `provider?`, `providerOwner?`. Missing when not there.
---@field provider? integer  Provider number set on it. Missing when not there.
---@field providerName? string  Missing when not there.
---@field warnings? trunkline.RouterWarnings  Missing when not there.
---@field suggestions? trunkline.Suggestions  Missing when not there.
---@field approval? boolean  Missing when not there.

--- What `set` takes.
--- No example: it depends on the world.
---@class trunkline.RouterSettings
---@field name? string  Default: unchanged.
---@field accent? integer|false  Default: unchanged.
---@field password? string  "" removes it. Default: unchanged.
---@field ownerOnly? boolean  Default: unchanged.
---@field role? "home"|"routed"|"access"|"border"  Default: unchanged.
---@field wan? string  `auto` or a side. Default: unchanged.
---@field provider? integer|false  Default: unchanged.
---@field managed? boolean  Default: unchanged.
---@field homePassword? string  Needed when switching managing on the first time. Default: unchanged.
---@field approval? boolean  Default: unchanged.
---@field suggestions? trunkline.Suggestions  Default: unchanged.

--- Whether anything stops a device.
--- No example: it depends on the world.
---@class trunkline.Verdict
---@field ok boolean
---@field code string
---@field message string

--- Rights of this computer.
--- No example: it depends on the world.
---@class trunkline.RouterAccess
---@field rights string[]
---@field requested string[]
---@field computers? trunkline.Computer[]  Missing while locked.

--- A computer with rights or asking for them.
--- No example: it depends on the world.
---@class trunkline.Computer
---@field computer integer
---@field label string
---@field rights string[]
---@field requested string[]

--- One port, with its counters.
--- Example: { rxPackets = 30, txPackets = 29, rxBytes = 34373, txBytes = 1515, drops = 4, side = "east", linked = true, enabled = true, auto = true, dhcp = true, dns = {}, address = "10.0.9.1/24", dhcpRange = { "10.0.9.10", "10.0.9.250" }, attached = "computer", devices = 1, conflict = false }
---@class trunkline.RouterPort : trunkline.Traffic
---@field side string  Face name.
---@field name? string  Missing when unnamed.
---@field linked boolean  Something is connected.
---@field enabled boolean
---@field auto boolean  The address was chosen by itself.
---@field dhcp boolean  Gives out addresses.
---@field dns string[]  Name servers told to clients.
---@field address? string  Address and prefix. Missing without one.
---@field dhcpRange? string[]  First and last address. Missing without an address.
---@field attached string  What is plugged in: `nothing`, `cable`, `switch`, `computer` and so on.
---@field devices integer  Devices on this port now.
---@field conflict boolean  The address is used by something else, so the port is off.
---@field medium? string  Missing with nothing connected.
---@field neighbour? string  Missing with nothing connected.
---@field limit? integer  Bytes a second. Missing with nothing connected.
---@field load? table  `out` and `in`: `bytesPerSecond`, `limit`, `queueUs`, `drops`. Missing with nothing connected.

--- Changes of `setPort`.
--- Example: { address = "10.0.1.1/24", dhcp = true }
---@class trunkline.PortOptions
---@field address? string  `auto`, or address and prefix. Default: unchanged.
---@field dhcp? boolean  Default: unchanged.
---@field dhcpRange? string[]  `{first, last}`. Default: unchanged.
---@field dns? string[]  Default: unchanged.
---@field enabled? boolean  Default: unchanged.
---@field name? string  At most 32 characters; "" removes it. Default: unchanged.

--- What to count.
--- No example: it depends on the world.
---@class trunkline.HistoryOf
---@field side? string  A port. Without it, `neighbour`.
---@field neighbour? string  A router with an agreement. Default: unchanged.

--- Counts over time.
--- No example: it depends on the world.
---@class trunkline.LinkHistory
---@field since integer
---@field minutes table[]  `at`, `up`, `down`, `packets` and drop counts.
---@field changes table[]  `at`, `up`.

--- Which devices to list.
--- No example: it depends on the world.
---@class trunkline.DevicesOptions
---@field only? "customers"|"waiting"|"online"  Default: unchanged.
---@field page? integer  Default 1.

--- One page of devices.
--- No example: it depends on the world.
---@class trunkline.DeviceRecords
---@field devices trunkline.DeviceRecord[]
---@field page integer
---@field pages integer
---@field total integer  Devices on all pages.

--- The record of a device.
--- No example: it depends on the world.
---@class trunkline.Record
---@field deviceId string
---@field name? string  Missing when not there.
---@field address? string  Reserved address. Missing when not there.
---@field blocked boolean
---@field service boolean  Service was set; the next five are there only then.
---@field down? integer|false  false is no limit. Missing when not there.
---@field up? integer|false  Missing when not there.
---@field bytes? integer|false  What is left. Missing when not there.
---@field ends? integer|false  Missing when not there.
---@field allow? string[]  `data`, `voice`, `text`. Missing without service.
---@field revision? integer  Missing when not there.
---@field used? trunkline.Used  Only grows. Missing when not there.
---@field requestId? string  Missing when not there.
---@field repeated? boolean  The request had been applied before. Missing when not there.

--- Bytes counted.
--- No example: it depends on the world.
---@class trunkline.Used
---@field down integer
---@field up integer

--- What `device` returns: the record and what is known of the device.
--- No example: it depends on the world.
---@class trunkline.DeviceRecord : trunkline.Record
---@field state "open"|"closed"|"active"|"ended"|"used_up"|"blocked"|"waiting"
---@field kind? string  `computer`, `phone`, `wireless`, `registry`, `house` or `away`. Missing when not there.
---@field owner? string  The player who owns it. Missing when not there.
---@field side? string  Its port. Missing when not there.
---@field lease? table  The address it has now: `address`, `expires?`. Missing when not there.
---@field label? string  Missing when not there.
---@field computer? integer  Missing when not there.
---@field online boolean
---@field attached boolean
---@field lastSeen? integer  Missing when not there.
---@field approved? boolean  Missing while approval is off.

--- What `setDevice` changes.
--- No example: it depends on the world.
---@class trunkline.RecordChanges
---@field name? string  "" removes it. Default: unchanged.
---@field address? string|false  Reserved address. Default: unchanged.
---@field blocked? boolean  Default: unchanged.
---@field approved? boolean  Default: unchanged.
---@field down? integer|false  Default: unchanged.
---@field up? integer|false  Default: unchanged.
---@field bytes? integer|false  Default: unchanged.
---@field ends? integer|false  Default: unchanged.
---@field allow? string[]  Default: unchanged.
---@field service? false  Takes service away. Default: unchanged.
---@field addBytes? integer  Default: unchanged.
---@field addSeconds? integer  Default: unchanged.

--- How a change is applied.
--- No example: it depends on the world.
---@class trunkline.RequestOptions
---@field requestId? string  1 to 64 printable characters. Default: unchanged.
---@field revision? integer  0 expects no record. Default: unchanged.

--- What a request did.
--- No example: it depends on the world.
---@class trunkline.Receipt
---@field requestId string
---@field at integer
---@field deviceId? string  With the fields of the record as the change left it. Missing for a sale.
---@field neighbour? string  Missing unless it was a sale.
---@field name? string  Missing when unnamed.
---@field address? string  Missing without a reservation.
---@field blocked? boolean  Missing for a sale.
---@field service? boolean  Missing for a sale.
---@field down? integer|false  Missing without service.
---@field up? integer|false  Missing without service.
---@field bytes? integer|false  Missing without service.
---@field ends? integer|false  Missing without service.
---@field allow? string[]  Missing without service and for a sale.
---@field revision? integer  Missing for a sale.
---@field used? trunkline.Used  Missing for a sale.

--- What `rules` returns.
--- No example: it depends on the world.
---@class trunkline.Rules
---@field open boolean  Devices without service are let through.
---@field portal? string  Missing when not there.
---@field free string[]
---@field firewall trunkline.FirewallRule[]
---@field forwards trunkline.Forward[]
---@field transit? string  Missing while locked.

--- What `setRules` changes.
--- No example: it depends on the world.
---@class trunkline.RuleChanges
---@field open? boolean  Default: unchanged.
---@field portal? string|false  Default: unchanged.
---@field free? string[]  Default: unchanged.
---@field firewall? trunkline.FirewallRule[]  Default: unchanged.
---@field forwards? trunkline.Forward[]  Default: unchanged.
---@field transit? string|table  Default: unchanged.

--- The new revision of border rules.
--- No example: it depends on the world.
---@class trunkline.Revision
---@field revision integer

--- One rule. A field left out matches everything.
--- Example: { action = "deny", proto = "stream", from = "10.99.0.0/16", to = "10.98.0.0/16", port = { 1, 79 } }
---@class trunkline.FirewallRule
---@field action "allow"|"deny"
---@field proto? "stream"|"datagram"|"icmp"  Default: any.
---@field from? string  Address range. Default: any.
---@field to? string  Address range. Default: any.
---@field port? integer|integer[]  One port or `{low, high}`. Default: any.

--- One port forward.
--- Example: { proto = "stream", first = 80, last = 80, to = "192.168.1.10", toPort = 80, name = "web" }
---@class trunkline.Forward
---@field proto string  `stream` or `datagram`.
---@field first integer  First outside port.
---@field last? integer  Default `first`.
---@field to string  Address at home.
---@field toPort? integer  Default `first`.
---@field name? string  Default "".

--- One route.
--- Example: { prefix = "10.0.2.0/24", gateway = "10.0.4.1", side = "north", metric = 2, source = "auto" }
---@class trunkline.RouterRoute
---@field prefix string
---@field gateway? string  Missing on a connected network.
---@field side? string  Missing when not tied to a port.
---@field metric integer
---@field source "connected"|"static"|"auto"

--- A static route.
--- No example: it depends on the world.
---@class trunkline.StaticRoute
---@field via string  Gateway address.
---@field metric? integer  Default 1.

--- One route from a peer.
--- No example: it needs a peer.
---@class trunkline.PeerRoute
---@field prefix string
---@field nextHop string
---@field port string  The side.
---@field originAsn integer
---@field path integer[]  Provider numbers.
---@field preference integer
---@field until integer  Milliseconds since 1970, 0 never.

--- One route given to `replaceRoutes`.
--- Example: { prefix = "203.0.113.0/24", nextHop = "10.0.0.9", port = "north", originAsn = 64512, path = { 64512 } }
---@class trunkline.PeerRouteOptions
---@field prefix string
---@field nextHop string
---@field port string  The side.
---@field originAsn integer
---@field path integer[]
---@field preference? integer  Default 0.
---@field until? integer  Default 0: never.

--- The result of `replaceRoutes`.
--- Example: { revision = 1, installed = 1 }
---@class trunkline.PeerRoutesApplied
---@field revision integer
---@field installed integer

--- A border peer.
--- No example: it depends on the world.
---@class trunkline.PeerState
---@field routes trunkline.PeerRoute[]
---@field in integer
---@field out integer
---@field packetsIn integer
---@field packetsOut integer
---@field dropped integer

--- A router next to this one or known to it.
--- No example: it depends on the world.
---@class trunkline.Neighbour
---@field id string
---@field name? string  Missing when not there.
---@field present boolean  It is next door now.
---@field address? string  Missing when not there.
---@field side? string  Missing when not there.
---@field trusted boolean
---@field cost? integer  This and what follows needs the right to manage. Missing when not there.
---@field suspended? boolean  Missing when not there.
---@field inUse? boolean  Missing when not there.
---@field carriesUs? boolean  Missing when not there.
---@field sells? trunkline.Agreement  Missing when not there.
---@field buys? trunkline.Agreement  Missing when not there.

--- Transit sold or bought.
--- No example: it depends on the world.
---@class trunkline.Agreement
---@field name string
---@field down integer|false  One speed for both directions.
---@field up integer|false
---@field bytes integer|false
---@field ends integer|false
---@field routes? string[]  Missing when not there.
---@field accepted boolean
---@field state string
---@field used trunkline.Used
---@field requestId? string  Missing when not there.
---@field repeated? boolean  Missing when not there.

--- What `setNeighbour` changes.
--- No example: it depends on the world.
---@class trunkline.NeighbourChanges
---@field trust? boolean  Default: unchanged.
---@field cost? integer  Default: unchanged.
---@field suspended? boolean  Default: unchanged.
---@field accept? boolean  Takes what it offers. Default: unchanged.
---@field sell? trunkline.SaleChanges|false  Default: unchanged.

--- The terms of a sale.
--- No example: it depends on the world.
---@class trunkline.SaleChanges
---@field name? string  Default: unchanged.
---@field down? integer|false  Default: unchanged.
---@field up? integer|false  If both are given they are equal. Default: unchanged.
---@field bytes? integer|false  Default: unchanged.
---@field ends? integer|false  Default: unchanged.
---@field routes? string[]  Default: unchanged.
---@field addBytes? integer  Default: unchanged.
---@field addSeconds? integer  Default: unchanged.

--- For a sale which counts once.
--- No example: it depends on the world.
---@class trunkline.SaleRequest
---@field requestId? string  Default: unchanged.

--- What a network suggests to its users; each is a host name of at most 100 characters.
--- Example: { home = "town.mc", search = "find.mc", directory = "list.mc" }
---@class trunkline.Suggestions
---@field home? string  Without it, none.
---@field search? string  Without it, none.
---@field directory? string  Without it, none.

--- Another provider's access router holds a cable of this one, which therefore serves nobody there.
--- No example: it needs two owners.
---@class trunkline.ProviderWarning
---@field side string
---@field owner? string  The player who was there first. Missing for a router without an owner.

--- Another router also gives out addresses on a network of this one.
--- Example: { side = "east" }
---@class trunkline.AddressWarning
---@field side string
---@field name? string  Its name. Missing without one, and for another owner's router.
---@field x? integer  Its place. Missing for another owner's router.
---@field y? integer  Missing with `x`.
---@field z? integer  Missing with `x`.

--- `warnings` of `info`. An empty table: nothing is wrong.
--- Example: {}
---@class trunkline.RouterWarnings
---@field provider? trunkline.ProviderWarning  Missing while no cable is another provider's.
---@field addresses? trunkline.AddressWarning  Missing while no second router gives out addresses.
