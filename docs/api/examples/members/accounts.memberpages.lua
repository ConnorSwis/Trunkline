---@meta accounts.memberpages
--- Not part of the mod: this module is in `examples/members/`. With the folder in `/pkg/members`, set
--- `package.path = "/pkg/members/?.lua;" .. package.path` before `require("accounts.memberpages")`.
---
--- On: computer
---
--- The web pages of the members application: sign in, invitations and the own account. `members.page(name)` gives
--- one of them for a `webd` site; `membersd` serves them itself.

--- Page handlers, each taking a request and a response.
--- ```lua norun: needs a set up members server
--- local pages = require("accounts.memberpages")
--- local handlers = { ["/signin"] = pages.signin,
---   ["/join"] = pages.join, ["/account"] = pages.account }
--- ```
---@class accounts.memberpages
local memberpages = {}

--- The sign-in page, with "Sign in with" for other sites.
---@async
---@param request trunkline.web.Request
---@param response trunkline.web.Response
function memberpages.signin(request, response) end

--- The page to join, with or without an invitation.
---@async
---@param request trunkline.web.Request
---@param response trunkline.web.Response
function memberpages.join(request, response) end

--- The own account: password, phones and confirmations. Also answers a phone which is being set up.
---@async
---@param request trunkline.web.Request
---@param response trunkline.web.Response
function memberpages.account(request, response) end

--- Answers 404, for `app/approve.lua` of an older site.
---@param request trunkline.web.Request
---@param response trunkline.web.Response
function memberpages.approve(request, response) end

return memberpages
