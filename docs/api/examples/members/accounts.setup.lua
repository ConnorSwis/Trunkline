---@meta accounts.setup
--- Not part of the mod: this module is in `examples/members/`. With the folder in `/pkg/members`, set
--- `package.path = "/pkg/members/?.lua;" .. package.path` before `require("accounts.setup")`.
---
--- On: computer, turtle
---
--- "Set up this phone": a signed-in member asks for a code, and the phone exchanges it once for a password of its
--- own for the phone exchange. The `db` argument is the member store of `accounts.members`.

--- The setup module.
---@class accounts.setup
---@field SECONDS integer  A code is good for 600 seconds.
---@field MAX_DEVICES integer  Phones for one member, 5.
---@field MAX_CODES integer  Codes waiting at once, 100.
---@field LENGTH integer  Characters of a code, 12.
local setup = {}

--- A single-use code for a member. It replaces the one before.
--- Fails: denied, limit
---@param db table  The member store.
---@param name string  Member name.
---@return string? code
---@return string? error
---@return string? message
function setup.code(db, name) end

--- What a code would set up. The code stays. A wrong code gives `code`, or `rate_limited` after 5 wrong ones from
--- one address (60 in all) in 10 minutes.
--- Fails: code, denied, rate_limited
---@param db table
---@param text string  The code; case is ignored.
---@param address string  Who asks, for the limit.
---@return accounts.setup.Offer? offer
---@return string? code
---@return string? message
function setup.look(db, text, address) end

--- Uses a code. The passwords are returned once and stored only as verifiers.
--- Fails: code, denied, rate_limited, limit
---@param db table
---@param text string
---@param want accounts.setup.WantOptions
---@param address string
---@return accounts.setup.Result? result
---@return string? code
---@return string? message
function setup.take(db, text, want, address) end

--- The phones set up for a member.
---@param db table
---@param name string
---@return accounts.setup.Device[] devices
function setup.devices(db, name) end

--- Takes back one phone's passwords, or all of them.
--- Fails: not_found
---@param db table
---@param name string
---@param id? string  Device id. Without it, all.
---@return true? ok
---@return string? code
---@return string? message
function setup.revoke(db, name, id) end

--- What a phone asks to have.
---@class accounts.setup.WantOptions
---@field number? boolean  Default false.

--- What a code offers.
--- Example: { ok = true, domain = "town.mc", name = "ann", number = "600", full = false }
---@class accounts.setup.Offer
---@field ok boolean
---@field domain string
---@field name string
---@field number? string  Missing when there is no number to give.
---@field full boolean  The member has 5 phones already.

--- What a code gave.
--- Example: { ok = true, domain = "town.mc", name = "ann", number = { number = "600", account = "ann", password = "106b35ca4ea3a47984e6ff3722e830a9" } }
---@class accounts.setup.Result
---@field ok boolean
---@field domain string
---@field name string
---@field number? accounts.setup.Number  Missing when not asked for or not available.

--- A phone login made for the phone.
--- Example: { number = "600", account = "ann", password = "106b35ca4ea3a47984e6ff3722e830a9" }
---@class accounts.setup.Number
---@field number string
---@field account string
---@field password string

--- One phone which was set up.
--- Example: { id = "a2bb5110b883ea0e", created = 1798342923 }
---@class accounts.setup.Device
---@field id string
---@field created integer  Seconds since 1970.

return setup
