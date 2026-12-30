-- Trunkline: what a site asks about people who are not its own: the domain's members (docs/MEMBERS.md) and
-- "Sign in with" another domain where the owner sets signInWith; and whether a name now belongs to somebody
-- else. docs/LUA_API.md.
local portal = {}

local Accounts = {}
Accounts.__index = Accounts

---------------------------------------------------------------------------- the domain's one account
--- What a site asks about people who are not its own: members of the domain (docs/MEMBERS.md) and, where the
-- settings name signInWith, those of another domain. config: the program's settings (members = false switches members off; signInWith = their members host).
-- host: this site's own name.
function portal.accounts(config, host)
  local site
  if config.members ~= false then
    site = require("trunkline.accounts").site({ host = host })
  end
  local with = type(config.signInWith) == "string" and config.signInWith ~= "" and config.signInWith:lower() or nil
  local self = setmetatable({ members = site, with = with, host = host }, Accounts)
  self.on = site ~= nil or with ~= nil
  return self
end

local function owns(person)
  for _, role in ipairs(person.roles or {}) do
    if role == "owner" then return true end
  end
  return false
end
portal.owns = owns

--- True when this member was added after the time `at` (milliseconds): somebody new under an old name, who must
-- not get what the earlier one had. since is the member's `since`, in seconds.
function portal.newer(since, at)
  return type(since) == "number" and type(at) == "number" and since * 1000 > at
end

--- The member {name, uid, roles, tag} when the password is right. reserved is the name the settings give the owner:
-- only a member with the owner role may take it.
function Accounts:check(name, password, address, reserved)
  if not self.members then return nil, "Wrong name or password." end
  local person, _, message = self.members:check(name, password or "", address)
  if not person then return nil, message or "Wrong name or password." end
  if person.name == reserved and not owns(person) then
    return nil, "That name is the owner's here. Only a member with the owner role may use it."
  end
  return person
end

--- The member as they are now, or nil: suspended, removed, the password changed since tag, or the name now
-- belongs to another uid.
function Accounts:person(name, tag, uid)
  local person = self.members and self.members:active(name)
  if person and (not tag or person.tag == tag) and (not uid or not person.uid or person.uid == uid) then
    return person
  end
end

--- The uid of the member who has this name now, or nil.
function Accounts:uid(name)
  local site = self.members
  return site and site.uid and site:uid(name) or nil
end

--- Whether a member has this name, so that no local account is opened under it.
function Accounts:taken(name)
  local site = self.members
  if not site or type(name) ~= "string" then return false end
  if site.db then return site.db:get(name:lower()) ~= nil end
  if not site.client.synced then site.client:sync() end
  return site.client:person(name) ~= nil
end

--- The address to send a visitor to for "Sign in with". The answer comes back to /signin/return.
function Accounts:go(session)
  local nonce = require("trunkline.auth").nonce()
  session.data.nonce = nonce
  return "https://" .. self.with .. "/signin?" .. require("trunkline.http").buildQuery({
    site = self.host, nonce = nonce, back = "/signin/return" })
end

--- "name@their.domain" for a token which their members signed for this site and this visit, once; or nil.
-- The second result is when they added that person (seconds) and the third their uid, when they say so.
function Accounts:accept(session, token)
  local nonce = session.data.nonce
  session.data.nonce = nil
  if not self.with or not nonce or type(token) ~= "string" then return nil end
  local secure = require("trunkline.secure")
  local payload, issuer = secure.verifySigned(token, "login")
  local domain = secure.domainOf(self.with)
  local sub = payload and type(payload.sub) == "string" and payload.sub:lower() or ""
  local name = sub:match("^([%w_%-]+)@")
  if not payload or issuer ~= self.with or payload.aud ~= self.host or payload.nonce ~= nonce
      or not name or #name > 16 or sub ~= name .. "@" .. domain then
    return nil
  end
  local uid = require("trunkline.id").isUid(payload.uid) and payload.uid or nil
  return sub, type(payload.since) == "number" and payload.since or nil, uid
end

function Accounts:link()
  return self.with and '<p><a href="/signin/go">Sign in with ' .. self.with .. "</a></p>" or ""
end

return portal
