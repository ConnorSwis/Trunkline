---@meta biz.approve
--- Not part of the mod: this module is in `examples/business/`. With the folder in `/pkg/business`, set
--- `package.path = "/pkg/business/?.lua;" .. package.path` before `require("biz.approve")`.
---
--- On: computer
---
--- Asks an account's phone for a yes, made of `trunkline.confirm`.
--- It remembers which key belongs to which account, keeps the list of requests which wait, and queues the event
--- `trunkline_approval` (id, state) when an answer arrives. The phone confirms only from a page of an installed app,
--- so the site also serves a web app manifest: see `Approve:mount`.

--- Phones of a site's accounts.
--- ```lua
--- local approve = require("biz.approve")
--- local phones = assert(approve.new("/inn/phones",
---   { host = "inn.mc" }))
--- print(select(3, phones:ask("ada", { title = "Open?" })))
--- ```
---@class biz.approve
---@field PATH string  "/.trunkline/confirm/".
---@field MANIFEST string  "/.well-known/trunkline-app.json".
local approve = {}

--- Keys and requests kept in `dir`. One object for each dir.
--- Fails: invalid
---@param dir string
---@param options? biz.approve.Options  Without it `host` is missing and the call fails.
---@return biz.approve.Approve? phones
---@return string? code
---@return string? message
function approve.new(dir, options) end

--- For `approve.new`.
---@class biz.approve.Options
---@field host? string|boolean  The site's name, as for `trunkline.confirm.new`. Without it the call fails.
---@field name? string  Name of the app. Default: the host.
---@field identify? fun(name: string): string?  The `uid@issuer` of whoever holds a name now, so that a phone stays with its person. Default: the name.

--- What the phone is asked.
---@class biz.approve.AskOptions
---@field title string  1 to 60 characters on one line.
---@field lines? string[]  At most 6 of 60 characters. Default none.
---@field amount? string|number  At most 30 characters. Default none.
---@field to? string  At most 60 characters. Default none.
---@field expires? number  Seconds to answer, 10 to 600. Default 120.

--- Where a request stands.
---@alias biz.approve.State "pending"|"approved"|"declined"|"expired"

--- A linked phone.
--- No example: written when a phone answers.
---@class biz.approve.Link
---@field id string  The account, as `identify` names it.
---@field account string  The name it was linked under.
---@field created integer  Milliseconds since 1970.

--- A request which waits for an account.
--- No example: its link is made for each request.
---@class biz.approve.Waiting
---@field title string
---@field link string

--- The phones and requests of one site.
--- Probe: require("biz.approve").new("/probe-approve", { host = "probe.mc" })
---@class biz.approve.Approve
---@field confirm trunkline.confirm.Store
---@field host string|boolean
---@field name string
---@field identify? function  Missing unless given.
---@field path string  File of keys and requests.
---@field keys table<string, table>  Linked phones by account.
---@field asked table<string, table>  Waiting requests by id.
---@field handlers? table<string, function>  Missing until `mount`.
local Approve = {}

---@private
function Approve:_save() end
---@private
function Approve:_key(account) end
---@private
function Approve:_sweep() end
---@private
function Approve:_serve(id) end
---@private
function Approve:_ask(account, name, text, options, enrol, title) end

--- A confirm link for a signed-in person: their phone's yes makes its key the account's. An open link is given
--- again.
--- Fails: invalid, not_found, limit
---@param account string
---@return string? link
---@return string? code
---@return string? message
function Approve:link(account) end

--- The linked phone of an account, or of all.
---@param account? string  Default: all.
---@return biz.approve.Link[] links
function Approve:links(account) end

--- Forgets the phone and everything which waits for it, for an account which is removed or has a new holder.
---@param account string
---@return integer count  Phones forgotten.
function Approve:unlinkAccount(account) end

--- Asks the account's phone. Returns the id of the request.
--- Fails: not_found, invalid, limit
---@param account string
---@param request biz.approve.AskOptions
---@return string? id
---@return string? code
---@return string? message
function Approve:ask(account, request) end

--- Where a request stands. A forgotten one is "expired".
---@param id string
---@return biz.approve.State state
---@return trunkline.confirm.Proof? proof
function Approve:result(id) end

--- What waits for this account's yes.
---@param account string
---@return biz.approve.Waiting[] waiting
function Approve:waiting(account) end

--- Puts the phone's calls and the app's manifest into the handlers of your https server. Requests asked later are
--- added to the same table.
---@param handlers table<string, function>  As `http.server` takes them.
---@return table<string, function> handlers
function Approve:mount(handlers) end

return approve
