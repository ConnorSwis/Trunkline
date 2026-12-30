---@meta trunkline.verify
--- On: computer, turtle
---
--- Check an email address or phone number by sending it a 6 digit code from this computer's mail account or
--- phone number. A right answer shows that the person could read messages there at that moment, and nothing else.
--- The state is kept in one file, so limits hold across programs and restarts.

--- The verify module.
--- ```lua norun: needs a mail account or phone number on this computer
--- local verify = require("trunkline.verify")
--- local id = assert(verify.start("ann@town.mc", { name = "the guild hall" }))
--- write("Code: ")
--- print(verify.check(id, read()) and "You are in" or "Wrong code")
--- ```
---@class trunkline.verify
---@field DIR string  Where the state is kept, `/.trunkline/verify`.
---@field DIGITS integer  6.
---@field CODE_SECONDS integer  A code is good for 600 seconds.
---@field TRIES integer  Wrong answers for one code, 5.
---@field RESEND_SECONDS integer  Seconds between two codes for one target, 60.
---@field PERIOD integer  Seconds over which the next two are counted, 3600.
---@field PER_TARGET integer  Codes for one target in a period, 5.
---@field TOTAL integer  Codes from this computer in a period, 60.
local verify = {}

--- Sends a new code. Returns the request id, whether or not anybody has that address or number. A new code ends
--- the earlier ones for the same target and name. Sign-in codes (`signIn`) have limits of their own.
--- Fails: invalid, not_found, rate_limited, unreachable, timeout, denied, limit
---@async
---@param target string  Email address, or a phone number (`number` or `number@domain`).
---@param options? trunkline.verify.Options  Default: every field's own default.
---@return string? id
---@return string? code
---@return string? message
function verify.start(target, options) end

--- Whether the typed code is the one sent. `invalid` (not 6 digits) does not count as a try.
--- Fails: invalid, not_found, denied, expired, used_up
--- ```lua
--- local verify = require("trunkline.verify")
--- local ok, code = verify.check("no-such-request", "123456")
--- print(ok or code)
--- ```
---@param id string  From `start`.
---@param typed string  Spaces and dashes are ignored.
---@return true? ok
---@return string to  The address or number on success; else the code.
---@return string by  `mail` or `phone` on success; else the message.
function verify.check(id, typed) end

--- Options of `start`.
---@class trunkline.verify.Options
---@field name? string  What the code is for, 1 to 40 characters; shown in the message. Default `this service`.
---@field by? "mail"|"phone"  Default: told from the target.
---@field mail? table  A mail account as `trunkline.mail` gives. Default: the saved one.
---@field phone? table  Phone settings. Default: the saved ones.
---@field password? string  Of that account or number. Default: the saved one.
---@field signIn? boolean  A code asked after a right password. Default false.

return verify
