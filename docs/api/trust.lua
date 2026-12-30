---@meta trunkline.trust
--- On: computer, turtle
---
--- Who vouches for a secure site. An authority you chose to trust can add a business name to a domain's padlock.
--- Nothing is trusted at first. Other codes: `untrusted`.

--- The authorities this computer trusts, the endorsements a site keeps, and the checks a visitor makes.
---@class trunkline.trust
---@field FILE string  File of trusted authorities.
---@field DIR string  Folder of endorsements a site serves.
---@field PATH string  URL path a site serves them at.
---@field MAX_AUTHORITIES integer  16.
---@field MAX_ENDORSEMENTS integer  4.
---@field TTL integer  Seconds answers are kept, 600.
local trust = {}

--- The trusted authorities' names, sorted.
--- ```lua
--- print(#require("trunkline.trust").authorities())
--- ```
---@return string[] names
function trust.authorities() end

--- Whether an authority is trusted.
---@param authority string
---@return boolean trusted
function trust.isTrusted(authority) end

--- Trusts an authority. The browser's padlock page does this for a person.
--- Fails: invalid, limit
--- ```lua
--- local trust = require("trunkline.trust")
--- assert(trust.add("guild.craft"))
--- print(trust.isTrusted("guild.craft"))
--- ```
---@param authority string  A host name.
---@return true? ok
---@return string? code
---@return string? message
function trust.add(authority) end

--- Stops trusting it.
---@param authority string
---@return true? ok
---@return string? code
---@return string? message
function trust.remove(authority) end

--- The endorsement tokens this computer serves for a host.
---@param host string
---@return string[] tokens
function trust.stored(host) end

--- Keeps an endorsement for a domain: one per authority, four at most, newest first.
--- Fails: invalid
---@param domain string
---@param token string  From an authority.
---@return true? ok
---@return string? code
---@return string? message
function trust.saveEndorsement(domain, token) end

--- A business name as it is shown: printable, without brackets, shortened.
--- ```lua
--- print(require("trunkline.trust").cleanName("  Ann's (shop)\n "))
--- ```
---@param text any
---@param max? integer  Bytes. Default 60.
---@return string? name  nil when nothing is left.
function trust.cleanName(text, max) end

--- Checks one endorsement: the authority's signature and that the domain still has the same owner.
--- It does not say the authority is trusted.
--- Fails: invalid, not_found, timeout, unreachable
---@async
---@param token string
---@param host string
---@return trunkline.trust.Endorsement? entry
---@return string? code
---@return string? message
function trust.check(token, host) end

--- Forgets the remembered lists.
function trust.flush() end

--- The ids an authority has withdrawn, asked at most every ten minutes.
--- Fails: invalid, not_found, timeout, unreachable, refused
---@async
---@param authority string
---@param fresh? boolean  Ask now. Default false.
---@return table<string, boolean>? ids
---@return string? code
---@return string? message
function trust.revoked(authority, fresh) end

--- The endorsement tokens a secure site serves.
--- Fails: invalid, not_found, timeout, unreachable, refused
---@async
---@param host string
---@param port? integer  Default 443.
---@param fresh? boolean  Ask now. Default false.
---@return string[]? tokens
---@return string? code
---@return string? message
function trust.fetch(host, port, fresh) end

--- Every valid endorsement a site shows.
--- Fails: invalid, not_found, timeout, unreachable, refused
--- ```lua norun: needs a secure site with an endorsement
--- for _, entry in ipairs(require("trunkline.trust").inspect("shop.craft") or {}) do
---   print(entry.name, entry.authority, entry.trusted)
--- end
--- ```
---@async
---@param host string
---@param port? integer  Default 443.
---@param options? trunkline.trust.InspectOptions  Default: none set.
---@return trunkline.trust.Endorsement[]? entries
---@return string? code
---@return string? message
function trust.inspect(host, port, options) end

--- The business name a trusted authority gives a host and has not withdrawn, or nil.
--- ```lua
--- print(require("trunkline.trust").identity("shop.craft"))
--- ```
---@async
---@param host string
---@param port? integer  Default 443.
---@return trunkline.trust.Endorsement? entry
function trust.identity(host, port) end

--- For `inspect`.
---@class trunkline.trust.InspectOptions
---@field fresh? boolean  Ask now. Default false.
---@field trustedOnly? boolean  Only of trusted authorities. Default false.

--- A checked endorsement.
--- Example: { expires = 1806118934339, note = "stall 4", name = "Ann's Shop test", id = "1364c337", domain = "shop.craft", authority = "arcade.craft" }
---@class trunkline.trust.Endorsement
---@field name string  Business name.
---@field note? string  Missing when the authority wrote none.
---@field domain string
---@field authority string  Who vouches.
---@field id string  The authority's id of it.
---@field expires number  Milliseconds since 1970.
---@field trusted? boolean  Set by `inspect` and `identity`. Missing from `check`.
---@field withdrawn? boolean  Missing when the authority is not trusted or could not be asked.

return trust
