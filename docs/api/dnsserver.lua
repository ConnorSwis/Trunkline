---@meta trunkline.dnsserver
--- On: computer, turtle
---
--- A name server: your own zones, and optionally a caching resolver which follows referrals.
--- The program `dnsd` uses it.

--- Zones, lookups and the server itself.
---@class trunkline.dnsserver
---@field MAX_DEPTH integer  Referrals and nested lookups at most, 8.
local server = {}

--- A configuration record as a wire record. Names without a last dot are within the zone; `@` is the zone.
--- Fails: invalid
--- ```lua
--- local rr = require("trunkline.dnsserver").record({ name = "@", type = "MX", value = "mail" }, "base.mc")
--- print(rr.d, rr.p)
--- ```
---@param entry trunkline.dnsserver.ZoneEntry
---@param zone string  Zone name.
---@return trunkline.dns.Record? record
---@return string? code
---@return string? message
function server.record(entry, zone) end

--- A zone from configuration records. The zone `"."` is a root zone.
--- Fails: invalid
--- ```lua
--- local zone = require("trunkline.dnsserver").zone("base.mc", {
---   { name = "@", type = "A", value = "10.0.0.2" },
---   { name = "door", type = "CNAME", value = "@" },
--- })
--- print(#zone.names)
--- ```
---@param name string  Zone name.
---@param entries trunkline.dnsserver.ZoneEntry[]
---@return trunkline.dnsserver.Zone? zone
---@return string? code
---@return string? message
function server.zone(name, entries) end

--- Whether a name is in a zone.
--- ```lua
--- print(require("trunkline.dnsserver").within("door.base.mc", "base.mc"))
--- ```
---@param name string
---@param zone string  "" is the root.
---@return boolean inside
function server.within(name, zone) end

--- The zone with the longest matching ending, or nil.
---@param zones trunkline.dnsserver.Zone[]
---@param name string
---@return trunkline.dnsserver.Zone? zone
function server.findZone(zones, name) end

--- Answers a question from one zone.
--- ```lua
--- local server = require("trunkline.dnsserver")
--- local zone = server.zone("base.mc", { { name = "door", type = "A", value = "10.0.0.7" } })
--- local result = server.lookup(zone, "door.base.mc", "A")
--- print(result.rc, result.an[1].a)
--- ```
---@param zone trunkline.dnsserver.Zone
---@param name string  Lower case, no last dot.
---@param type string  Record type.
---@return trunkline.dnsserver.Result result
function server.lookup(zone, name, type) end

--- A resolver which starts at the root servers and follows referrals, and remembers answers.
--- ```lua
--- local resolver = require("trunkline.dnsserver").resolver({ roots = { "10.0.0.2" }, timeout = 2 })
--- local result = resolver:resolve("peer.mc", "A")
--- print(result.rc, result.an[1].a)
--- ```
---@param options? trunkline.dnsserver.ResolverOptions  Default: the registry's address as the root.
---@return trunkline.dnsserver.Resolver resolver
function server.resolver(options) end

--- Answers one decoded question from the zones, or through the resolver when `rd` is true.
---@async
---@param config trunkline.dnsserver.ServeOptions
---@param query trunkline.wire.DnsQuery
---@return trunkline.dnsserver.Result result
function server.answer(config, query) end

--- Serves datagram queries on a scheduler. Questions which need another server are limited in number; a client
--- over the rate is answered `refused`. `config` is read for every question, so it may be changed while serving.
--- Fails: invalid, in_use, limit
--- ```lua serves
--- local server, net = require("trunkline.dnsserver"), require("trunkline.net")
--- local scheduler = net.scheduler()
--- local zone = server.zone("farm.mc", { { name = "@", type = "A", value = "10.0.0.1" } })
--- assert(server.start({ zones = { zone } }, { scheduler = scheduler }))
--- scheduler:run()
--- ```
---@param config trunkline.dnsserver.ServeOptions
---@param options trunkline.dnsserver.StartOptions
---@return trunkline.dnsserver.Handle? handle
---@return string? code
---@return string? message
function server.start(config, options) end

--- A record as written in a configuration.
--- Example: { name = "@", type = "MX", value = "mail" }
---@class trunkline.dnsserver.ZoneEntry
---@field name? string  Missing or `@` means the zone itself.
---@field type string  A, CNAME, MX, SRV, TXT or NS.
---@field value string  Address, text or target name.
---@field ttl? integer  Seconds. Default 300.
---@field priority? integer  MX and SRV. Default 10 for MX, 0 for SRV.
---@field weight? integer  SRV. Default 0.
---@field port? integer  Missing unless SRV.

--- A built zone.
--- Example: { name = "base.mc", names = { "base.mc" }, records = { ["base.mc"] = { { a = "10.0.0.2", t = "A", ttl = 300, n = "base.mc" } } } }
---@class trunkline.dnsserver.Zone
---@field name string
---@field names string[]  Names in it, in the order added.
---@field records table<string, trunkline.dns.Record[]>

--- The answer of `lookup`, `answer` and the resolver.
--- Example: { rc = "ok", aa = true, an = { { t = "CNAME", d = "base.mc", ttl = 300, n = "door.base.mc" }, { a = "10.0.0.2", t = "A", ttl = 300, n = "base.mc" } }, ns = {}, ar = {} }
---@class trunkline.dnsserver.Result
---@field rc string  `ok`, `nxdomain`, `servfail`, `refused` or `format`.
---@field aa? boolean  Missing in a resolver's own answer.
---@field an trunkline.dns.Record[]
---@field ns? trunkline.dns.Record[]  Missing in a resolver's own answer.
---@field ar? trunkline.dns.Record[]  Missing in a resolver's own answer.
---@field referral? boolean  True when another server holds the name. Missing otherwise.
---@field cname? string  A target outside the zone still to be found. Missing otherwise.

--- For `resolver`.
---@class trunkline.dnsserver.ResolverOptions
---@field roots? string[]  Root server addresses. Default `{"10.255.0.53"}`.
---@field timeout? number  Seconds per question upstream. Default 3.
---@field query? function  Used instead of `dns.query`. Default `dns.query`.
---@field clock? function  Returns seconds. Default the real time.

--- A resolver with its cache.
--- Probe: require("trunkline.dnsserver").resolver()
---@class trunkline.dnsserver.Resolver
---@field roots string[]
---@field timeout number
---@field query function
---@field clock function
---@field private answers table
---@field private delegations table
---@field private entries integer
local Resolver = {}

--- Forgets everything remembered.
function Resolver:flush() end

---@private
function Resolver:_remember(bucket, key, entry) end

--- Notes the servers of a delegated zone.
---@param zone string
---@param addresses string[]
---@param ttl number  Seconds it holds.
function Resolver:delegate(zone, addresses, ttl) end

---@private
function Resolver:_servers(name) end

--- Looks a name up, at the servers it needs.
---@async
---@param name string  Lower case, no last dot.
---@param type string  Record type.
---@param depth? integer  Nesting so far. Default 0.
---@return trunkline.dnsserver.Result result
function Resolver:resolve(name, type, depth) end

--- A copy of the remembered answer, or nil.
---@param name string
---@param type string
---@return trunkline.dnsserver.Result? result
function Resolver:cached(name, type) end

--- What `answer` and `start` serve.
---@class trunkline.dnsserver.ServeOptions
---@field zones trunkline.dnsserver.Zone[]
---@field resolver? trunkline.dnsserver.Resolver  Missing: only the own zones are answered.

--- How `start` serves.
---@class trunkline.dnsserver.StartOptions
---@field scheduler trunkline.net.Scheduler
---@field port? integer  Default 53.
---@field log? function  Given a line for each answer. Default none.
---@field maxPending? integer  Questions waiting for other servers. Default 16.
---@field maxPendingPerClient? integer  Of those, from one address. Default 4.
---@field rate? table|false  `{queries=100, per=10}` per address; false switches it off. Default as shown.

--- A running server.
--- Probe: require("trunkline.dnsserver").start({ zones = {} }, { scheduler = require("trunkline.net").scheduler(), port = 5353 })
---@class trunkline.dnsserver.Handle
local Handle = {}

--- Closes the socket.
function Handle.close() end

return server
