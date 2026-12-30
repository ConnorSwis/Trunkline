---@meta accounts.portal
--- Not part of the mod: this module is in `examples/members/`. With the folder in `/pkg/members`, set
--- `package.path = "/pkg/members/?.lua;" .. package.path` before `require("accounts.portal")`.
---
--- On: computer
---
--- What a site asks about people who are not its own: the domain's members, and "Sign in with" another domain.

--- The domain's one account.
--- ```lua
--- local portal = require("accounts.portal")
--- local accounts = portal.accounts({ members = false }, "inn.mc")
--- print(accounts.on, accounts:link())
--- print(portal.newer(2000, 1000000))
--- ```
---@class accounts.portal
local portal = {}

--- Accounts for a site, from the program's settings: `members = false` switches members off; `signInWith` is
--- another domain's members host.
---@param config table  The settings.
---@param host string  This site's own name.
---@return accounts.portal.Accounts accounts
function portal.accounts(config, host) end

--- Whether a person has the owner role.
---@param person table
---@return boolean owner
function portal.owns(person) end

--- Whether a member was added after `at`: somebody new under an old name, who must not get what the earlier one had.
---@param since? number  The member's `since`, seconds. Without it false.
---@param at? number  Milliseconds. Without it false.
---@return boolean newer
function portal.newer(since, at) end

--- What `portal.accounts` gives.
--- Probe: require("accounts.portal").accounts({ members = false, signInWith = "members.a.mc" }, "b.mc")
---@class accounts.portal.Accounts
---@field members? accounts.members.Site  Missing without members.
---@field with? string  The `signInWith` host. Missing unless set.
---@field host string
---@field on boolean  Whether anything is asked at all.
local Accounts = {}

--- The member when the password is right; else nil and words for the visitor. `reserved` is a name which only a
--- member with the owner role may take.
---@async
---@param name string
---@param password? string  Default "".
---@param address string  The visitor's, for the limit of tries.
---@param reserved? string  Default none.
---@return accounts.members.WebPerson? person
---@return string? message
function Accounts:check(name, password, address, reserved) end

--- The member as they are now, or nil: suspended, removed, the password changed since `tag`, or the name belongs to
--- another uid.
---@async
---@param name string
---@param tag? string  Default: not compared.
---@param uid? string  Default: not compared.
---@return accounts.members.WebPerson? person
function Accounts:person(name, tag, uid) end

--- The uid of the member who has this name now.
---@async
---@param name string
---@return string? uid
function Accounts:uid(name) end

--- Whether a member has this name, so that no local account is opened under it.
---@async
---@param name string
---@return boolean taken
function Accounts:taken(name) end

--- The address to send a visitor to for "Sign in with"; the answer comes back to `/signin/return`.
---@param session trunkline.web.Session
---@return string url
function Accounts:go(session) end

--- `name@their.domain` for a token their members signed for this site and this visit, once. The second value is
--- when they added that person (seconds), the third their uid.
---@async
---@param session trunkline.web.Session
---@param token string
---@return string? identity
---@return number? since
---@return string? uid
function Accounts:accept(session, token) end

--- The "Sign in with" link as HTML, or "".
---@return string html
function Accounts:link() end

return portal
