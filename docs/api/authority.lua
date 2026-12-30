---@meta trunkline.authority
--- On: computer, turtle
---
--- Running an authority which vouches for other domains. The program `certd` uses it.
--- A request is proved with a TXT record and then waits for the operator.

--- Makes authority objects.
---@class trunkline.authority
---@field RECORD string  "_trunkline-endorse.", before the domain.
---@field DAYS integer  Days an endorsement holds, 90.
---@field MAX_REQUESTS integer  100.
---@field PER_DOMAIN integer  Open requests per domain, 3.
local authority = {}

--- The authority run on this computer.
--- ```lua
--- local guild = require("trunkline.authority").new("guild.craft")
--- local request = assert(guild:start("shop.craft", "Ann's Stall"))
--- print(request.record)
--- ```
---@param host string  The authority's own host name.
---@param dir? string  Where requests are kept. Default "/srv/certd".
---@return trunkline.authority.Authority authority
function authority.new(host, dir) end

--- An authority's requests and endorsements.
--- Probe: require("trunkline.authority").new("guild.craft")
---@class trunkline.authority.Authority
---@field host string
---@field dir string
local Authority = {}

---@private
function Authority:_load() end

---@private
function Authority:_save(all) end

--- A new request. Publish `value` in a TXT record at `record`, then call `check`.
--- Fails: invalid, limit
---@param domain string  Such as "shop.craft".
---@param name string  Business name.
---@param note? string  Default none.
---@return trunkline.authority.Started? started
---@return string? code
---@return string? message
function Authority:start(domain, name, note) end

---@private
function Authority:_find(id) end

--- Looks for the TXT record; with it the request waits for the operator.
--- Fails: not_found
---@async
---@param id string
---@return string? state  `proved`, or the state it already had.
---@return string? code
---@return string? message
function Authority:check(id) end

--- State of a request, and the token once approved.
--- Fails: not_found
---@param id string
---@return trunkline.authority.Status? status
---@return string? code
---@return string? message
function Authority:status(id) end

--- Every request, oldest first.
---@return trunkline.authority.Request[] requests
function Authority:list() end

--- The operator's yes: the proof is checked again and the endorsement signed. Needs a certificate of `host`.
--- Fails: not_found, invalid, denied
---@async
---@param id string
---@return trunkline.authority.Request? request
---@return string? code
---@return string? message
function Authority:approve(id) end

--- The operator's no.
--- Fails: not_found, invalid
---@param id string
---@return true? ok
---@return string? code
---@return string? message
function Authority:refuse(id) end

--- Withdraws an endorsement. It stays listed until it would have run out.
--- Fails: not_found, invalid
---@param id string
---@return true? ok
---@return string? code
---@return string? message
function Authority:revoke(id) end

--- Ids of withdrawn endorsements.
---@return string[] ids
function Authority:revoked() end

--- Web handlers: POST `/request` and GET `/revoked`, for a site of `trunkline.http`.
---@return table<string, function> handlers
function Authority:handlers() end

--- What `start` returns.
--- Example: { id = "1364c337", value = "0ed0b468aea4eeb87aa70bc6008c0c4e", record = "_trunkline-endorse.shop.craft" }
---@class trunkline.authority.Started
---@field id string
---@field record string  Name of the TXT record.
---@field value string  Text of the record.

--- A request.
--- Example: { state = "proved", note = "stall 4", name = "Ann's Shop test", expires = 1798947733990, value = "0ed0b468aea4eeb87aa70bc6008c0c4e", created = 1798342933535, domain = "shop.craft", id = "1364c337" }
---@class trunkline.authority.Request
---@field id string
---@field domain string
---@field name string
---@field note? string  Missing when none was given.
---@field value string
---@field state "open"|"proved"|"approved"|"refused"|"revoked"
---@field created number  Milliseconds since 1970.
---@field expires number  Milliseconds since 1970.
---@field token? string  Once approved. Missing before.

--- What `status` returns.
--- No example: the token is a long signed statement.
---@class trunkline.authority.Status
---@field state string
---@field token? string  Missing unless approved.

return authority
