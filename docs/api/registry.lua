---@meta trunkline.registry
--- On: computer, turtle
---
--- Domain names at the registry: register, set records, delegate and renew.
--- A domain belongs to an Ed25519 key kept on the computer which registered it, in `/.trunkline/keys`. The stream
--- format is on the wire formats page. The registry is at `10.255.0.53` port 43 unless the setting
--- `trunkline.registry` or an option names another. Every call which talks to the registry may also fail with a code of `net.connect` (`refused`, `unreachable`, `no_route`, ...) or with one the registry sends: `exists`, `expired`, `storage_full`, `rate_limited`.

--- Calls to the registry.
---@class trunkline.registry
---@field ANYCAST string  "10.255.0.53".
---@field PORT integer  43.
---@field KEY_DIR string  Where owner keys are kept.
---@field DELEGATE_KEY string  File of this computer's helper key.
---@field CARE string  File listing domains of others looked after and domains not auto renewed.
---@field CONFIG string  "/etc/trunkline.cfg".
local registry = {}

--- The file of a domain's key.
--- ```lua
--- print(require("trunkline.registry").keyPath("arcade.craft"))
--- ```
---@param domain string
---@return string path
function registry.keyPath(domain) end

--- The stored key of a domain.
--- Fails: invalid, not_found
--- ```lua
--- local key, code = require("trunkline.registry").loadKey("nobody.craft")
--- print(key and "yes" or code)
--- ```
---@param domain string|nil
---@return trunkline.registry.Key? key
---@return string? code
---@return string? message
function registry.loadKey(domain) end

--- The key of a domain, made and saved if there is none. The second value is true when it is new.
--- Fails: invalid
--- ```lua
--- local key, new = require("trunkline.registry").createKey("station.craft")
--- print(#key.public, new)
--- ```
---@param domain string
---@return trunkline.registry.Key? key
---@return boolean|string new  On failure the code.
---@return string? message
function registry.createKey(domain) end

--- Deletes a domain's key from this computer. Without it the domain cannot be changed from here.
---@param domain string
function registry.deleteKey(domain) end

--- A connection to the registry, for several requests.
--- Fails: not_found, unreachable, timeout, refused, no_address, no_route, link_down
---@async
---@param options? trunkline.registry.Options  Default: every field's own default.
---@return trunkline.registry.Session? session
---@return string? code
---@return string? message
function registry.open(options) end

--- Whether a name is free.
--- Fails: invalid, timeout, refused, unreachable, no_route, no_address
--- ```lua norun: needs the registry of a world
--- local reply = assert(require("trunkline.registry").check("arcade.craft"))
--- print(reply.available and "free" or "taken")
--- ```
---@async
---@param domain string
---@param options? trunkline.registry.Options  Default: every field's own default.
---@return trunkline.registry.Reply? reply
---@return string? code
---@return string? message
function registry.check(domain, options) end

--- What the registry holds about a domain.
--- Fails: invalid, not_found, timeout, refused, unreachable, no_route, no_address
--- ```lua norun: needs the registry of a world
--- local reply = assert(require("trunkline.registry").info("arcade.craft"))
--- print(reply.expiresIn, #reply.records)
--- ```
---@async
---@param domain string|nil
---@param options? trunkline.registry.Options  Default: every field's own default.
---@return trunkline.registry.Reply? reply
---@return string? code
---@return string? message
function registry.info(domain, options) end

--- The exact text a signed request signs.
--- ```lua
--- print(require("trunkline.registry").signingText("renew", "arcade.craft", "ab12", "{}"))
--- ```
---@param op string
---@param domain string
---@param nonce string
---@param body string  JSON text.
---@return string text
function registry.signingText(op, domain, nonce, body) end

--- The public key, in hex, under which this computer helps with domains of others. Made on first use.
--- ```lua
--- print(require("trunkline.registry").delegateKey())
--- ```
---@return string? hex
---@return string? code
---@return string? message
function registry.delegateKey() end

--- Look after a domain owned elsewhere: renew it and set its records as far as its owner allowed.
--- Fails: invalid
--- ```lua
--- local registry = require("trunkline.registry")
--- registry.maintain("farm.craft")
--- print(registry.maintained()[1])
--- ```
---@param domain string
---@return true? ok
---@return string? code
---@return string? message
function registry.maintain(domain) end

--- Stops looking after it.
--- Fails: invalid
---@param domain string
---@return true? ok
---@return string? code
---@return string? message
function registry.unmaintain(domain) end

--- Domains of others which this computer looks after.
---@return string[] domains
function registry.maintained() end

--- Whether `autoRenew` renews this domain.
--- Fails: invalid
---@param domain string
---@param enabled boolean
---@return true? ok
---@return string? code
---@return string? message
function registry.setAutoRenew(domain, enabled) end

--- What `/etc/trunkline.cfg` says about renewing.
--- ```lua
--- print(require("trunkline.registry").autoRenewSettings().domains)
--- ```
---@return trunkline.registry.RenewSettings settings
function registry.autoRenewSettings() end

--- Takes a free domain. The key is made on this computer.
--- Fails: invalid, limit, denied, timeout, unreachable, no_route, no_address
--- ```lua norun: needs the registry of a world
--- local reply, code, message = require("trunkline.registry").register("arcade.craft")
--- print(reply and "yours" or message)
--- ```
---@async
---@param domain string|nil  `name.tld` with a known ending, such as `craft`, `net` or `mc`.
---@param options? trunkline.registry.Options  Default: every field's own default.
---@return trunkline.registry.Reply? reply
---@return string? code
---@return string? message
function registry.register(domain, options) end

--- Replaces the records the registry holds for the domain.
--- Fails: invalid, not_found, denied, limit, too_large, timeout
--- ```lua norun: needs the registry of a world
--- assert(require("trunkline.registry").setRecords("arcade.craft", {
---   { n = "arcade.craft", t = "A", ttl = 300, a = "10.0.1.10" },
---   { n = "www.arcade.craft", t = "CNAME", ttl = 300, d = "arcade.craft" },
--- }))
--- ```
---@async
---@param domain string|nil
---@param records trunkline.dns.Record[]  At most 64; names inside the domain; TXT text at most 512 bytes.
---@param options? trunkline.registry.Options  Default: every field's own default.
---@return trunkline.registry.Reply? reply
---@return string? code
---@return string? message
function registry.setRecords(domain, records, options) end

--- Hands the domain's names to your own name servers.
--- Fails: invalid, not_found, denied, limit, timeout
---@async
---@param domain string
---@param servers trunkline.registry.NameServer[]  At most 8.
---@param options? trunkline.registry.Options  Default: every field's own default.
---@return trunkline.registry.Reply? reply
---@return string? code
---@return string? message
function registry.setNs(domain, servers, options) end

--- Gives the domain to another key. The helpers are removed.
--- Fails: invalid, not_found, denied, limit, timeout
---@async
---@param domain string
---@param newPublicHex string  64 hex digits.
---@param options? trunkline.registry.Options  Default: every field's own default.
---@return trunkline.registry.Reply? reply
---@return string? code
---@return string? message
function registry.transfer(domain, newPublicHex, options) end

--- Starts the lease again.
--- Fails: invalid, not_found, denied, timeout
---@async
---@param domain string
---@param options? trunkline.registry.Options  Default: every field's own default.
---@return trunkline.registry.Reply? reply
---@return string? code
---@return string? message
function registry.renew(domain, options) end

--- The helpers of a domain.
--- Fails: invalid, not_found, timeout
---@async
---@param domain string
---@param options? trunkline.registry.Options  Default: every field's own default.
---@return trunkline.registry.Delegate[]? delegates
---@return string? code
---@return string? message
function registry.delegates(domain, options) end

--- Lets the computer with a `delegateKey()` renew the domain or change records; with neither it is removed.
--- Only the owner can, for at most four helpers.
--- Fails: invalid, not_found, denied, limit, timeout
--- ```lua norun: needs the registry of a world
--- local registry = require("trunkline.registry")
--- assert(registry.delegate("arcade.craft", "<the helper's delegateKey()>", { renew = true }))
--- ```
---@async
---@param domain string
---@param pub string  64 hex digits.
---@param rights? trunkline.registry.RightsOptions  Without it, the helper is removed.
---@param options? trunkline.registry.Options  Default: every field's own default.
---@return trunkline.registry.Reply? reply
---@return string? code
---@return string? message
function registry.delegate(domain, pub, rights, options) end

--- Domains this computer holds a key for.
--- ```lua
--- local registry = require("trunkline.registry")
--- registry.createKey("museum.craft")
--- print(table.concat(registry.owned(), ", "))
--- ```
---@return string[] domains
function registry.owned() end

--- Renews every domain of this computer which has less than a third of its lease left.
---@async
---@param options? trunkline.registry.Options  Default: every field's own default.
---@return trunkline.registry.RenewResult[] results
---@return number seconds  After which to look again.
function registry.autoRenew(options) end

--- Gives the domain up and deletes its key.
--- Fails: invalid, not_found, denied, timeout
---@async
---@param domain string
---@param options? trunkline.registry.Options  Default: every field's own default.
---@return trunkline.registry.Reply? reply
---@return string? code
---@return string? message
function registry.release(domain, options) end

--- For calls which go to the registry.
---@class trunkline.registry.Options
---@field server? string  Default: the setting `trunkline.registry`, else 10.255.0.53.
---@field port? integer  Default 43; read by `open` only.
---@field timeout? number  Seconds. Default 10.
---@field serial? integer  `setRecords` only. Default: the time in milliseconds; it must grow.

--- For `delegate`.
---@class trunkline.registry.RightsOptions
---@field renew? boolean  Default false.
---@field records? boolean  Default false.

--- A registry connection.
--- No probe: it needs a registry.
---@class trunkline.registry.Session
---@field conn trunkline.net.Conn
---@field timeout number
local Session = {}

--- Sends one request object and reads the reply object.
--- Fails: invalid, too_large, timeout, closed, reset
---@async
---@param message table  A request as on the wire formats page.
---@return trunkline.registry.Reply? reply
---@return string? code
---@return string? message
function Session:request(message) end

--- Closes the connection.
function Session:close() end

--- A domain's key, as raw bytes.
--- No example: raw key bytes are not readable.
---@class trunkline.registry.Key
---@field seed string  Private, 32 bytes.
---@field public public string  32 bytes.

--- What the registry answers. Which fields come depends on the request.
--- Example: { ok = true, domain = "arcade.craft", expiresIn = 7776000, lease = 7776000 }
---@class trunkline.registry.Reply
---@field ok true
---@field domain? string  Missing in the answer to `nonce`.
---@field available? boolean  `check` only. Missing otherwise.
---@field nonce? string  `nonce` only. Missing otherwise.
---@field pub? string  Owner key in hex; `info` only. Missing otherwise.
---@field expiresIn? integer  Seconds left. Missing where no lease is told.
---@field lease? integer  Seconds of a whole lease; 0 never ends. Missing where no lease is told.
---@field serial? integer  Of the records. Missing where not told.
---@field records? trunkline.dns.Record[]  `info` only. Missing otherwise.
---@field ns? trunkline.registry.NameServer[]  `info` only. Missing otherwise.
---@field delegates? trunkline.registry.Delegate[]  `info` and `set-delegates`. Missing otherwise.

--- A name server of a delegated domain.
--- Example: { host = "ns.farm.craft", a = "10.0.1.10" }
---@class trunkline.registry.NameServer
---@field host string
---@field a string  Its address.

--- A helper of a domain.
--- Example: { renew = true, pub = "738eeb72b67714d00ba207938afb4cf7b9cd741ccb3e3596ebac9e9fa17082d3", records = false }
---@class trunkline.registry.Delegate
---@field pub string
---@field renew boolean
---@field records boolean

--- The settings in `/etc/trunkline.cfg`, field `autoRenew`.
--- Example: { domains = true, certificates = true }
---@class trunkline.registry.RenewSettings
---@field domains boolean
---@field certificates boolean

--- One domain of `autoRenew`.
--- Example: { domain = "arcade.craft", renewed = false }
---@class trunkline.registry.RenewResult
---@field domain string
---@field renewed boolean
---@field code? string  Missing when nothing went wrong.

return registry
