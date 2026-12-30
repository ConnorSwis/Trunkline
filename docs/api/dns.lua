---@meta trunkline.dns
--- On: computer, turtle
---
--- Asks name servers: names to addresses, mail, service and text records.
--- The datagram format is on the wire formats page. Answers are kept in memory for their time to live.

--- Questions to the name servers of this computer's interfaces, or to one you name.
---@class trunkline.dns
---@field PORT integer  53.
---@field MAX_CHAIN integer  Longest CNAME chain, 8.
---@field NEGATIVE_TTL integer  Seconds "no such name" is remembered, 30.
---@field TYPES table<string, boolean>  Record types: A, CNAME, MX, SRV, TXT, NS.
local dns = {}

--- A time to live within 5 to 86400 seconds.
--- ```lua
--- print(require("trunkline.dns").clampTtl(1))
--- ```
---@param ttl any  Without a number, 300.
---@return integer ttl
function dns.clampTtl(ttl) end

--- A name in lower case without the last dot, and its labels.
--- Fails: invalid
--- ```lua
--- local dns = require("trunkline.dns")
--- local name, labels = dns.parseName("Farm.Base.MC.")
--- print(name, #labels)
--- ```
---@param name string  At most 253 characters, labels at most 63.
---@param options? trunkline.dns.ParseOptions  Default: no wildcard.
---@return string? name
---@return string[]|string labels  On failure the code.
---@return string? message
function dns.parseName(name, options) end

--- A checked copy of a resource record, or nil.
--- ```lua
--- local record = require("trunkline.dns").record({ n = "Door.Base.mc", t = "A", a = "10.0.0.9", ttl = 1 })
--- print(record.n, record.ttl)
--- ```
---@param rr trunkline.dns.Record
---@return trunkline.dns.Record? record
function dns.record(rr) end

--- The name servers of the interfaces which are up.
--- ```lua
--- print(table.concat(require("trunkline.dns").servers(), " "))
--- ```
---@return string[] addresses
function dns.servers() end

--- Sends one question to the servers and returns the first fitting reply.
--- Fails: unreachable, timeout, in_use, limit
--- ```lua
--- local dns = require("trunkline.dns")
--- local reply = assert(dns.query(dns.servers(), "peer.mc", "A", { timeout = 3 }))
--- print(reply.rc, reply.an[1].a)
--- ```
---@async
---@param servers string|string[]  Addresses.
---@param name string  The name asked.
---@param type string  Record type.
---@param options? trunkline.dns.QueryOptions  Default: every field's own default.
---@return trunkline.dns.Reply? reply
---@return string? code
---@return string? message
function dns.query(servers, name, type, options) end

--- Forgets every remembered answer.
function dns.flush() end

--- The remembered answers which still hold.
---@return trunkline.dns.CacheEntry[] entries
function dns.cacheInfo() end

--- The records of a name, with the CNAMEs passed through. An address is answered with itself.
--- Fails: invalid, not_found, unreachable, refused, timeout
--- ```lua
--- local dns = require("trunkline.dns")
--- for _, record in ipairs(assert(dns.resolve("peer.mc"))) do
---   print(record.t, record.a or record.d)
--- end
--- ```
---@async
---@param name string  A name or an address.
---@param type? string  Record type. Default "A".
---@param options? trunkline.dns.ResolveOptions  Default: every field's own default.
---@return trunkline.dns.Record[]? records
---@return string? code
---@return string? message
function dns.resolve(name, type, options) end

--- The first address of a name.
--- Fails: invalid, not_found, unreachable, refused, timeout
--- ```lua
--- print(require("trunkline.dns").resolveHost("peer.mc"))
--- ```
---@async
---@param name string  A name or an address.
---@param options? trunkline.dns.ResolveOptions  Default: every field's own default.
---@return string? address
---@return string? code
---@return string? message
function dns.resolveHost(name, options) end

--- Mail servers of a domain, lowest priority first.
--- Fails: invalid, not_found, unreachable, refused, timeout
--- ```lua
--- local list, code = require("trunkline.dns").mx("peer.mc")
--- print(list and list[1].d or code)
--- ```
---@async
---@param domain string
---@param options? trunkline.dns.ResolveOptions  Default: every field's own default.
---@return trunkline.dns.Record[]? records
---@return string? code
---@return string? message
function dns.mx(domain, options) end

--- SRV records of a service, by priority and then by weighted chance.
--- Fails: invalid, not_found, unreachable, refused, timeout
--- ```lua
--- local list, code = require("trunkline.dns").srv("_irc._stream", "peer.mc")
--- print(list and (list[1].d .. ":" .. list[1].port) or code)
--- ```
---@async
---@param service string  Such as `"_irc._stream"`.
---@param domain string
---@param options? trunkline.dns.ResolveOptions  Default: every field's own default.
---@return trunkline.dns.Record[]? records
---@return string? code
---@return string? message
function dns.srv(service, domain, options) end

--- For `parseName`.
---@class trunkline.dns.ParseOptions
---@field wildcard? boolean  Allows `*` as the first label. Default false.

--- For `query`.
---@class trunkline.dns.QueryOptions
---@field timeout? number  Seconds. Default 5.
---@field rd? boolean  Ask the server to follow referrals. Default true.
---@field port? integer  Default 53.

--- For `resolve`, `resolveHost`, `mx` and `srv`.
---@class trunkline.dns.ResolveOptions
---@field timeout? number  Seconds per question. Default 5.
---@field server? string  Ask this server instead; nothing is remembered. Default: the interfaces'.
---@field noCache? boolean  Do not use a remembered answer. Default false.
---@field port? integer  Default 53.

--- A resource record.
--- Example: { port = 6667, p = 0, w = 0, d = "arcade.craft", t = "SRV", ttl = 300, n = "_irc._stream.arcade.craft" }
---@class trunkline.dns.Record
---@field n string  Name.
---@field t "A"|"CNAME"|"MX"|"SRV"|"TXT"|"NS"
---@field ttl integer  Seconds, 5 to 86400.
---@field a? string  Address. Missing unless A.
---@field s? string  Text, at most 1024 bytes. Missing unless TXT.
---@field d? string  Target name. Missing unless CNAME, NS, MX or SRV.
---@field p? integer  Priority. Missing unless MX or SRV.
---@field w? integer  Weight. Missing unless SRV.
---@field port? integer  Missing unless SRV.

--- A server's reply.
--- Example: { rc = "ok", aa = true, server = "10.255.0.53", an = { { n = "arcade.craft", t = "A", ttl = 300, a = "10.0.1.10" } }, ns = {}, ar = {} }
---@class trunkline.dns.Reply
---@field rc string  `ok`, `nxdomain`, `servfail`, `refused` or `format`.
---@field aa boolean  From the server which holds the zone.
---@field server string  Who answered.
---@field an trunkline.dns.Record[]  Answers.
---@field ns trunkline.dns.Record[]  Authority.
---@field ar trunkline.dns.Record[]  Additional.

--- One remembered answer.
--- Example: { name = "arcade.craft", type = "TXT", ttl = 300, records = { { s = "open daily", t = "TXT", ttl = 300, n = "arcade.craft" } } }
---@class trunkline.dns.CacheEntry
---@field name string
---@field type string
---@field ttl integer  Seconds left.
---@field records? trunkline.dns.Record[]  Missing for a remembered failure.
---@field code? string  Missing unless a failure was remembered.

return dns
