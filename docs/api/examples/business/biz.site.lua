---@meta biz.site
--- Not part of the mod: this module is in `examples/business/`. With the folder in `/pkg/business`, set
--- `package.path = "/pkg/business/?.lua;" .. package.path` before `require("biz.site")`.
---
--- On: computer
---
--- One signed-in web site for people: local accounts, the domain's members and "Sign in with".
--- Sessions, form tokens, a wrapper for pages which need a signed-in person, and ids which stay with a person when a
--- name is given to somebody else. Local accounts are asked first. Also needs `/pkg/members` on `package.path`.

--- A site.
--- ```lua
--- local site = require("biz.site")
--- local club = assert(site.new({ host = "club.mc",
---   dir = "/club" }))
--- local handlers = club:mount({})
--- print(handlers["/"] ~= nil, club:known("ada"))
--- ```
---@class biz.site
---@field SIGNUPS integer  New accounts from one address: 5.
---@field SIGNUP_SECONDS integer  In this time: 3600.
---@field MAX_SEEN integer  Members and visitors remembered without books: 2000.
local site = {}

--- One site.
--- Fails: invalid
---@param options biz.site.Options
---@return biz.site.Site? site
---@return string? code
---@return string? message
function site.new(options) end

--- For `site.new`.
---@class biz.site.Options
---@field host string  The site's name.
---@field dir? string  Data folder for local accounts and who was seen. Without it `users` is needed.
---@field config? table  `members = false`, `signInWith`. Default {}.
---@field name? string  Title of the pages. Default: the host.
---@field users? trunkline.web.Users  Default: `dir/users`.
---@field max? integer  Local accounts of the default `users`. Default 100.
---@field sessions? trunkline.web.Sessions  Default: new ones.
---@field cookie? string  Default "site".
---@field owner? string  A name only a member with the owner role may take. Default none.
---@field books? biz.ledger.Ledger  Business accounts are names; money under a name now somebody else's is frozen. Default none.
---@field place? string  Whose owner to ask then. Default "the site".
---@field open? boolean|fun(): boolean  Whether anybody may open an account. Default true.
---@field closed? string  Said when not. Default "Ask the owner for an account.".
---@field taken? fun(name: string): boolean  Further names nobody may take. Default none.
---@field forget? fun(name: string)  Drops what an earlier holder of a name left. Default none.
---@field home? fun(response: trunkline.web.Response, session: trunkline.web.Session, note?: string)  Your front page. Default: a sign-in form.
---@field page? function  Writes pages, as `staff.page`. Default `staff.page`.

--- The `accounts` of `biz.checkout`.
--- No example: they are functions.
---@class biz.site.Checkout
---@field exists fun(self: table, name: string): boolean
---@field uid fun(self: table, name: string): string?
---@field who fun(request: trunkline.web.Request, response: trunkline.web.Response): string?

--- One site.
--- Probe: require("biz.site").new({ host = "probe.mc", dir = "/probe-site" })
---@class biz.site.Site
---@field host string
---@field name string
---@field users trunkline.web.Users
---@field sessions trunkline.web.Sessions
---@field members accounts.portal.Accounts
---@field owner? string  Missing unless given.
---@field books? biz.ledger.Ledger  Missing unless given.
---@field place string
---@field open? boolean|function  Missing unless given.
---@field closed? string  Missing unless given.
---@field taken? function  Missing unless given.
---@field forget? function  Missing unless given.
---@field home_? function  Missing unless given.
---@field page? function  Missing unless given.
---@field signups trunkline.limit.Limit
---@field seen table<string, integer|boolean>  Who was seen.
---@field saveSeen function
---@field checkout biz.site.Checkout
local Site = {}

---@private
function Site:_business(name) end
---@private
function Site:_page(response, ...) end
---@private
function Site:_mayOpen() end
---@private
function Site:_welcome(name, since) end

--- Whether there is somebody (or a business) of this name, so that others may pay or send to it.
---@param name string
---@return boolean known
function Site:known(name) end

--- The stable id of whoever has a name now: a local account first, then a member.
---@async
---@param name string
---@return string? uid
function Site:holder(name) end

--- "uid@host" of a name and, for a member, when they were added: give it to `approve.new` as `identify`.
---@async
---@param name string
---@return string? identity
---@return number? since
function Site:identify(name) end

--- The signed-in name of a request.
---@param request trunkline.web.Request
---@param response trunkline.web.Response
---@return string? name
function Site:who(request, response) end

--- Answers 403 with a page saying why.
---@param response trunkline.web.Response
---@param title string
---@param why string
function Site:refuse(response, title, why) end

--- The front page: yours, or a sign-in form.
---@param response trunkline.web.Response
---@param session trunkline.web.Session
---@param note? string  Default none.
function Site:home(response, session, note) end

--- Wraps a page: it runs for a signed-in person, and a POST only with the session's form token. After signing in
--- the visitor comes back.
---@param work fun(request: trunkline.web.Request, response: trunkline.web.Response, session: trunkline.web.Session): any
---@param anonymous? boolean  Also for anybody. Default false.
---@return fun(request: trunkline.web.Request, response: trunkline.web.Response): any handler
function Site:guard(work, anonymous) end

--- Signs in a person you have checked yourself, and sends them on.
---@async
---@param request trunkline.web.Request
---@param response trunkline.web.Response
---@param session trunkline.web.Session
---@param name string
---@param member? string  The tag of a member. Default: not a member.
---@param foreign? boolean  From another domain. Default false.
---@param since? number  When the member was added, seconds. Default unknown.
---@param uid? string  The member's uid. Default none.
function Site:enter(request, response, session, name, member, foreign, since, uid) end

--- Puts the pages into your server's handlers: "/", "/out", "/open" and, with `signInWith`, "/signin/go" and
--- "/signin/return".
---@param handlers table<string, function>
---@return table<string, function> handlers
function Site:mount(handlers) end

return site
