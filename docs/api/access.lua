---@meta trunkline.access
--- On: computer, turtle
---
--- Grants: who may use what, for how long or how often. A grant is for a subject (an account id) and a thing you
--- name. Time and uses add up on a live grant of the same kind; the same operation id never grants or takes twice.
--- Nothing runs by itself: `tick` says what ran out.

--- The access module.
--- ```lua
--- local access = require("trunkline.access").open("/station")
--- access:grant({ subject = "ann", what = "platform", uses = 3, op = "ticket-1" })
--- print(access:use("ann", "platform", "ride-1") .. " rides left")
--- ```
---@class trunkline.access
---@field MAX integer  Grants kept, 500.
---@field OPS integer  Operation ids remembered in one grant, 32.
---@field MAX_BYTES integer  Bytes of the table, 196608.
---@field ROOM integer  Bytes kept free for a new grant, 8192.
---@field MAX_SECONDS integer  Longest grant, 10 years.
local access = {}

--- The grants kept in a folder.
--- Fails: invalid
---@param dir string
---@param options? trunkline.access.Options  Default: every field's own default.
---@return trunkline.access.Access? grants
---@return string? code
---@return string? message
function access.open(dir, options) end

--- Settings of `open`.
---@class trunkline.access.Options
---@field events? trunkline.events.Journal  Told of grants. Default: none.
---@field max? integer  Most grants, up to 500. Default 500.

--- The grants of one folder.
--- Probe: require("trunkline.access").open("/probe-access")
---@class trunkline.access.Access
---@field private table any
---@field private events? any
---@field private max integer
local Access = {}

---@private
function Access:_emit(kind, row, extra) end
---@private
function Access:_rows(subject, what) end
---@private
function Access:_room() end
---@private
function Access:_best(subject, what) end

--- Gives or extends. The same `op` again returns the grant as it is.
--- Fails: invalid, limit
---@param grant trunkline.access.GrantOptions
---@return trunkline.access.Grant? grant
---@return string? code
---@return string? message
function Access:grant(grant) end

--- The grant which allows it now.
--- Fails: invalid, not_found, expired, used_up, revoked
---@param subject string
---@param what string
---@return trunkline.access.Grant? grant
---@return string? code
---@return string? message
function Access:check(subject, what) end

--- Takes one use, once for each `op`. Returns how many are left, or true when uses are not counted.
--- Fails: invalid, not_found, expired, used_up, revoked, limit
---@param subject string
---@param what string
---@param op string  1 to 64 characters.
---@return integer|true|nil left
---@return string? code
---@return string? message
function Access:use(subject, what, op) end

--- Ends a grant now.
--- Fails: invalid, not_found, limit
---@param id string  Grant id.
---@param by? string  Who did. Default "".
---@return true? ok
---@return string? code
---@return string? message
function Access:revoke(id, by) end

--- The grants of a subject, with revoked and ended ones still kept.
--- Fails: invalid
---@param subject? string  Without it all.
---@return trunkline.access.Grant[]? grants
---@return string? code
---@return string? message
function Access:list(subject) end

--- Tells the journal of grants which ran out, once each. Returns when the next one does.
--- Fails: invalid
---@return integer? nextAt  Milliseconds since 1970; nil when none will.
---@return string? code
---@return string? message
function Access:tick() end

--- What to give: `seconds` or `until`, `uses`, or both a time and `uses`.
---@class trunkline.access.GrantOptions
---@field subject string  1 to 80 characters.
---@field what string  1 to 40 characters.
---@field op string  1 to 64 characters; the same one grants once.
---@field seconds? integer  Default: none.
---@field until? integer  Milliseconds since 1970, later than now. Default: none.
---@field uses? integer  1 to 1000000. Default: uses are not counted.

--- One grant.
--- Example: { id = "a1058fd5076121fe", subject = "ann", what = "arcade", ["until"] = 1798346523654, op = "ticket-1" }
---@class trunkline.access.Grant
---@field id string
---@field subject string
---@field what string
---@field until? integer  Milliseconds since 1970. Missing when not timed.
---@field uses? integer  Uses left. Missing when not counted.
---@field op? string  The last operation id which granted. Missing when none.
---@field revoked? integer  When, milliseconds since 1970. Missing unless revoked.
---@field by? string  Who revoked. Missing unless revoked.

return access
