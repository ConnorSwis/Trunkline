-- One signed-in web site for people. Local accounts (web.users), the domain's members and "Sign in with" (both
-- trunkline.portal's); sessions, form tokens, a wrapper for pages which need a signed-in person, and ids which
-- stay with a person when a name is given to somebody else. Local accounts are always asked first.
local portal = require("accounts.portal")

local site = {}
site.SIGNUPS, site.SIGNUP_SECONDS = 5, 3600 -- new accounts from one address
site.MAX_SEEN = 2000 -- members and visitors remembered by name, without books

local Site = {}
Site.__index = Site

local function staff() return require("biz.staff") end

--- One site. options:
--   host        the site's name (required)
--   dir         data folder for local accounts and who was seen (not needed with users and no dir)
--   config      the program's settings (members = false, signInWith), name: title of the pages
--   users       a web.users object (default: dir/users, at most `max`); sessions: a web.sessions object
--   cookie      name of the session cookie ("site")
--   owner       a name only a member with the owner role may take, and nobody may open
--   open        whether anybody may open an account: true, false or a function; closed: what to say when not
--   books       a biz.ledger: business accounts are names, and money left under a name which now is
--               somebody else's is frozen. place ("the site"): whose owner to ask then
--   taken(name) further names nobody may take; forget(name): drop what an earlier holder of a name left
--   home(response, session, note)  your front page (default: a sign-in form)
--   page(response, title, ...)     how pages are written
function site.new(options)
  if not options or type(options.host) ~= "string" then return nil, "invalid", "a host" end
  local web = require("trunkline.web")
  local store = require("trunkline.store")
  local config = options.config or {}
  local books, dir = options.books, options.dir
  local users = options.users
  if not users then
    if not dir then return nil, "invalid", "users, or dir" end
    users = web.users(dir .. "/users", { max = options.max or 100 })
  end
  local self = setmetatable({
    host = options.host, name = options.name or options.host, users = users,
    sessions = options.sessions or web.sessions({ name = options.cookie or "site" }),
    members = portal.accounts(config, options.host), owner = options.owner, books = books,
    place = options.place or "the site", open = options.open, closed = options.closed,
    taken = options.taken, forget = options.forget, home_ = options.home, page = options.page,
    signups = require("trunkline.limit").new(site.SIGNUPS, site.SIGNUP_SECONDS),
  }, Site)
  if books then
    self.seen, self.saveSeen = books.settings.seen, function() books:save() end
  else
    local path = dir and dir .. "/seen"
    self.seen = path and store.readTable(path, {}) or {}
    self.saveSeen = function() if path then assert(store.writeTable(path, self.seen)) end end
  end
  -- What biz.checkout wants to know about accounts.
  self.checkout = {
    exists = function(_, name) return self:known(name) end,
    uid = function(_, name) return self:holder(name) end,
    who = function(request, response) return self:who(request, response) end,
  }
  return self
end

function Site:_business(name) return self.books ~= nil and self.books.settings.business[name] ~= nil end

--- Whether there is somebody (or a business) of this name, so that others may pay or send to it.
function Site:known(name)
  return self:_business(name) or self.seen[name] ~= nil or self.users:exists(name) == true
end

--- The stable id of whoever has a name now: a local account first, then a member. nil when nobody can tell.
function Site:holder(name)
  if self.users:exists(name) then return (self.users:uid(name)) end
  return self.members:uid(name)
end

--- "uid@host" of a name and, for a member, when they were added: give it to approve.new as identify, so that a
-- phone stays with its person, not with a name which may be given to somebody else later.
function Site:identify(name)
  if self.users:exists(name) then
    local uid = self.users:uid(name)
    return uid and uid .. "@" .. self.host
  end
  local person = self.members:person(name)
  if person and person.uid then return person.uid .. "@" .. self.host, person.since end
end

--- The signed-in name of a request, or nil.
function Site:who(request, response) return self.sessions:get(request, response).data.name end

function Site:_page(response, ...) return (self.page or staff().page)(response, ...) end

function Site:refuse(response, title, why)
  response.status = 403
  return self:_page(response, title, "<p>", require("trunkline.http").escapeHtml(why), "</p>", staff().link("/", "Back"))
end

function Site:_mayOpen()
  if type(self.open) == "function" then return self.open() end
  return self.open ~= false
end

--- The front page: yours, or a sign-in form.
function Site:home(response, session, note)
  if self.home_ then return self.home_(response, session, note) end
  local s = staff()
  self:_page(response, self.name, s.note(note))
  if session.data.name then
    return response:write("<p>", require("trunkline.http").escapeHtml(session.data.name), "</p>",
      s.form("/out", session.token, "Sign out"))
  end
  response:write(s.form("/", session.token, "Sign in", s.input("Name", "name"),
    s.input("Password", "password", "password")), self.members:link(),
    self:_mayOpen() and '<p><a href="/open">Open an account</a></p>' or "")
end

--- Wrap a page: work(request, response, session) runs for a signed-in person (anonymous: for anybody), and a
-- POST only with the form token of the session. After signing in the visitor comes back.
function Site:guard(work, anonymous)
  return function(request, response)
    local session = self.sessions:get(request, response)
    if request.method == "POST" and not require("trunkline.web").checkToken(session, request) then
      response.status = 403
      return self:_page(response, "Expired", "<p>That form is old. Go back and reload.</p>")
    end
    -- A member's sign-in ends when the members server says so.
    if session.data.member and not self.members:person(session.data.name, session.data.member, session.data.uid) then
      session.data.name, session.data.member = nil, nil
    end
    if session.data.foreign and not self.members.with then session.data.name, session.data.foreign = nil, nil end
    if not anonymous and not session.data.name then
      session.data.next = request.path .. (request.queryString ~= "" and "?" .. request.queryString or "")
      return self:home(response, session, "Sign in first.")
    end
    return work(request, response, session)
  end
end

-- Members have no account of the site's own: the name is remembered, so that others can find them, with the time.
-- Somebody added to the members later is somebody else: they get nothing of the earlier one's. nil, or why not.
function Site:_welcome(name, since)
  local books, seen = self.books, self.seen
  local at = seen[name]
  if at == true and books then at = books:firstSeen(name) end
  if at and portal.newer(since, at) then
    if self.forget then self.forget(name) end
    local start = os.epoch("utc")
    if books then
      books:forget(name)
      -- What the earlier one left is held. Money sent here after the new member was added is the new one's.
      if books:balance(name) ~= 0 and books:balance(name, since * 1000) ~= 0 or books:heldBefore(name, since * 1000) then
        books:freeze(name, "bank", "money or goods of an earlier member of this name", true)
        return "This name still holds an earlier member's money or things. Ask the owner of " .. self.place .. "."
      end
      -- When the earlier one left money, the new statement starts after it was taken away.
      if books:balance(name, since * 1000) == 0 then start = since * 1000 end
    end
    seen[name] = start
    self.saveSeen()
  elseif not at then
    if not books then
      local count = 0
      for _ in pairs(seen) do count = count + 1 end
      if count >= site.MAX_SEEN then return "Too many people have signed in here. Ask the owner." end
    end
    seen[name] = os.epoch("utc")
    self.saveSeen()
  end
end

--- Sign a person in whom you have checked yourself, and send them on. member: the tag of a member; foreign: from
-- another domain; since and uid: what the members said.
function Site:enter(request, response, session, name, member, foreign, since, uid)
  if member or foreign then
    local refused = self:_welcome(name, since)
    if refused then
      session.data.name, session.data.member, session.data.foreign = nil, nil, nil
      return self:home(response, session, refused)
    end
  end
  -- Somebody new under an old name may look, but the money freezes until the owner decides.
  if self.books then
    if uid then self.books:bind(name, uid) else self.books:holds(name) end
  end
  self.sessions:renew(session, request, response)
  session.data.name, session.data.member, session.data.foreign = name, member, foreign
  session.data.uid = uid
  local wanted = session.data.next
  session.data.next = nil
  return response:redirect(wanted or "/")
end

--- Put the pages into the handlers of your server: "/" (front page and signing in), "/out", "/open" and, with
-- signInWith, "/signin/go" and "/signin/return".
function Site:mount(handlers)
  local members = self.members

  handlers["/"] = self:guard(function(request, response, session)
    if request.method ~= "POST" then return self:home(response, session) end
    local name = (request.form.name or ""):lower()
    -- An account of the site wins over a member of the same name.
    if members.members and not self.users:exists(name) and not self:_business(name) and name ~= "cash" then
      local person, why = members:check(name, request.form.password, request.remoteAddress, self.owner)
      if not person then return self:home(response, session, why) end
      return self:enter(request, response, session, person.name, person.tag, nil, person.since, person.uid)
    end
    local ok, _, why = self.users:check(name, request.form.password or "")
    if not ok then return self:home(response, session, why) end
    return self:enter(request, response, session, name)
  end, true)

  if members.with then
    handlers["/signin/go"] = self:guard(function(_, response, session)
      return response:redirect(members:go(session))
    end, true)

    handlers["/signin/return"] = self:guard(function(request, response, session)
      local name, since, uid = members:accept(session, request.query.signin)
      if not name then return self:home(response, session, "Sign-in failed.") end
      return self:enter(request, response, session, name, nil, true, since, uid)
    end, true)
  end

  handlers["/open"] = self:guard(function(request, response, session)
    local s = staff()
    if not self:_mayOpen() then
      return self:refuse(response, "Not open", self.closed or "Ask the owner for an account.")
    end
    if request.method == "POST" then
      local name = (request.form.name or ""):lower()
      if name == "cash" or name == self.owner or self:known(name) or members:taken(name)
          or self.taken and self.taken(name) then
        return self:_page(response, "Taken", "<p>That name is taken.</p>", s.link("/open", "Try another"))
      end
      if not self.signups:take(tostring(request.remoteAddress)) then
        return self:refuse(response, "Later", "Too many new accounts from here.")
      end
      local ok, _, why = self.users:register(name, request.form.password or "")
      if ok then return self:enter(request, response, session, name) end
      response:write(s.note(why))
    end
    self:_page(response, "Open an account", s.form("/open", session.token, "Open",
      s.input("Name", "name"), s.input("Password", "password", "password")))
  end, true)

  handlers["/out"] = self:guard(function(request, response)
    self.sessions:destroy(request, response)
    return response:redirect("/")
  end, true)
  return handlers
end

return site
