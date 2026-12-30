-- Trunkline: the skeleton of a web application: routes, sign-in, roles, forms, messages, pages of lists and
-- JSON. Use it from app/_site.lua and return app:handler(). docs/WEB_DEVELOPMENT.md.
local http = require("trunkline.http")
local web = require("trunkline.web")
local db = require("trunkline.db")
local store = require("trunkline.store")
local limit = require("trunkline.limit")
local json = require("trunkline.json")
local ids = require("trunkline.id")

local app = {}

local e = http.escapeHtml

local function crypto() return _G.trunkline.crypto end
local function random() return crypto().toHex(crypto().randomBytes(16)) end

-- Only a path of this site is a place to go back to.
local function localPath(path)
  return type(path) == "string" and #path <= 512 and not path:find("[%c\\]")
    and path:sub(1, 1) == "/" and path:sub(2, 2) ~= "/"
end

---------------------------------------------------------------------------- the request
local Context = {}
Context.__index = Context

function Context:session()
  local session = self.app.sessions:get(self.request, self.response)
  return session
end

local function peek(c)
  return c.app.sessions:peek(c.request)
end

--- The hidden field every form which posts needs.
function Context:token()
  return '<input type="hidden" name="_token" value="' .. self:session().token .. '">'
end

--- A form which posts: one button, and {name = value} sent along unseen. Everything given is escaped.
function Context:button(path, label, fields)
  local out, names = { '<form method="post" action="', e(tostring(path)), '">', self:token() }, {}
  for name in pairs(fields or {}) do names[#names + 1] = name end
  table.sort(names)
  for _, name in ipairs(names) do
    out[#out + 1] = '<input type="hidden" name="' .. e(tostring(name)) .. '" value="' .. e(tostring(fields[name])) .. '">'
  end
  out[#out + 1] = '<input type="submit" value="' .. e(tostring(label)) .. '"></form>'
  return table.concat(out)
end

--- A message for the next page the visitor sees.
function Context:flash(message)
  local data = self:session().data
  data.flash = data.flash or {}
  if #data.flash < 4 then data.flash[#data.flash + 1] = tostring(message) end
end

--- The waiting messages as HTML, and forgets them.
function Context:messages()
  local session = peek(self)
  local waiting = session and session.data.flash
  if not waiting then return "" end
  session.data.flash = nil
  local out = {}
  for _, message in ipairs(waiting) do out[#out + 1] = require("trunkline.layout").note(message) end
  return table.concat(out)
end

--- Signed in, and owner, or holding this role? "user" means anybody signed in.
function Context:is(role)
  local user = self.user
  if not user then return false end
  return role == nil or role == "user" or user.roles[role] == true or user.roles.owner == true
end

function Context:redirect(url, status)
  self.response:redirect(url, status)
end

--- The full address of a path of this site.
function Context:url(path)
  return (self.request.secure and "https://" or "http://") .. self.request.host .. path
end

--- Write a template of the site. Pages see `c`, and the values given.
function Context:render(page, vars)
  self.request.context = self
  self.response:write(self.request.render(page, vars))
end

--- Write HTML of your own inside the site's layout.
function Context:page(title, ...)
  self.request.context = self
  self.response:write(self.request.wrap(title, table.concat({ ... })))
end

function Context:notFound()
  self.response.status = 404
  self:page("Not found", "<p>That is not here.</p>", '<p><a href="/">Home</a></p>')
end

function Context:json(value, status)
  local text = assert(json.encode(value))
  self.response.status = status or 200
  self.response:setHeader("Content-Type", "application/json")
  self.response:send(text)
end

--- The values of a form which passed its checks, or nil; self.errors then says why.
function Context:check(spec)
  local values, errors = web.validate(spec, self.request.form)
  self.errors = errors
  return values
end

--- HTML of a form, with its token, refilled and with the errors of check().
function Context:formHtml(spec)
  return web.form(spec, self:session().token, self.request.method == "POST" and self.request.form or nil,
    self.errors)
end

--- One screenful of a list: the items of the page asked for with ?page=, and {page, pages, links}.
function Context:paginate(list, size)
  size = size or 5
  local pages = math.max(1, math.ceil(#list / size))
  local page = math.max(1, math.min(pages, math.floor(tonumber(self.query.page) or 1)))
  local items = {}
  for i = (page - 1) * size + 1, math.min(#list, page * size) do items[#items + 1] = list[i] end
  local links = {}
  if page > 1 then links[#links + 1] = '<a href="?page=' .. (page - 1) .. '">Previous</a>' end
  if page < pages then links[#links + 1] = '<a href="?page=' .. (page + 1) .. '">Next</a>' end
  local html = #links > 0 and ("<p>" .. table.concat(links, " ") .. " (" .. page .. "/" .. pages .. ")</p>") or ""
  return items, { page = page, pages = pages, links = html }
end

---------------------------------------------------------------------------- sign-in
local App = {}
App.__index = App

-- Roles are kept by name and belong to the uid saved with them.
function App:_row(name)
  local rows, code, message = self.roles:find({ name = name })
  if not rows then return nil, code, message end
  return rows[1] or false
end

--- The uid of whoever has this name now: an account of this site first, then a member. nil when nobody does, or
-- when it cannot be told (another domain's name, an older members server).
function App:uidOf(name)
  if type(name) ~= "string" or name:find("@", 1, true) then return nil end
  if self.users:exists(name) then return (self.users:uid(name)) end
  local members = self.members
  if not members then return nil end
  if members.uid then return members:uid(name) end
  local person = members:active(name)
  return person and person.uid
end

-- A row written for a name nobody had yet, or one of another domain, goes to whoever has the name.
function App:_bind(row, uid)
  self.roles:update(row.id, { uid = uid, pre = db.NONE })
  return row.roles
end

-- The roles of a name for somebody with this uid (nil when it is not known).
function App:_roles(name, uid)
  local row = self:_row(name)
  if not row then return {} end
  if row.uid then
    -- Somebody else's by now. A name of another domain has no uid to look up; there the row is what there is.
    local foreign = name:find("@", 1, true) ~= nil
    if uid and uid ~= row.uid then
      -- Another domain's name has a new holder: noted, so that setting a role starts from nothing for them.
      if foreign and row.seen ~= uid then self.roles:update(row.id, { seen = uid }) end
      return {}
    end
    if not uid and not foreign then return {} end
    if uid and row.seen then self.roles:update(row.id, { seen = db.NONE }) end
    return row.roles
  end
  if uid then return self:_bind(row, uid) end
  return row.roles
end

--- The roles of whoever has this name now, as a set.
function App:rolesOf(name)
  return self:_roles(name, self:uidOf(name))
end

--- Give or take a role (words of letters and digits); "owner" may do everything. A role given to a name nobody
-- has yet goes to the first one who takes it.
function App:setRole(name, role, on)
  if type(role) ~= "string" or not role:match("^[%w_%-]+$") then return nil, "invalid", "a role is one word" end
  local row, code, message = self:_row(name)
  if row == nil then return nil, code, message end
  local uid = self:uidOf(name)
  local foreign = type(name) == "string" and name:find("@", 1, true) ~= nil
  if row and row.uid and not uid and not foreign and not self.users:wasRemoved(name)
      and not (self.members and self.members.wasRemoved and self.members:wasRemoved(name)) then
    -- Writing now could take the roles from their holder.
    return nil, "busy", "who has that name cannot be told just now"
  end
  local roles = {}
  -- Somebody else signed in under a name of another domain: the role is for them, and only this one.
  local successor = row and foreign and row.seen or nil
  if successor then
    uid = successor
  elseif row then
    -- What the present holder has: an earlier holder's roles do not come along.
    for each, held in pairs(self:_roles(name, uid)) do roles[each] = held end
    row = self:_row(name)
  end
  roles[role] = on ~= false or nil
  if uid == nil and foreign and row then uid = row.uid end
  if next(roles) == nil then
    -- Nothing left to hold: the row goes, and with it whose it was.
    if not row then return true end
    return self.roles:delete(row.id)
  end
  local pre = uid == nil and not foreign
  if not row then return self.roles:insert({ name = name, roles = roles, uid = uid, pre = pre or nil }) end
  return self.roles:update(row.id, { roles = roles, uid = uid or db.NONE, pre = pre or db.NONE, seen = db.NONE })
end

local function setOf(list)
  local out = {}
  for key, value in pairs(list or {}) do
    if type(key) == "number" then out[value] = true elseif value then out[key] = true end
  end
  return out
end

-- Who the session belongs to, checked: a removed or suspended account is signed out.
function App:_user(session, request)
  local who = session and session.data.user
  if not who then return nil end
  local person
  if who.via == "local" then
    if not self.users:exists(who.name) or (who.uid and self.users:uid(who.name) ~= who.uid) then
      session.data.user = nil
      return nil
    end
  elseif who.via == "members" then
    -- Asked every time: a suspension or a new password ends the session. trunkline.members keeps it cheap and
    -- answers nil when the members server has not been heard from for a minute.
    person = self.members and self.members:active(who.name)
    if not person or who.tag and person.tag ~= who.tag or who.uid and person.uid and person.uid ~= who.uid then
      session.data.user = nil
      return nil
    end
    who.display, who.uid = person.display, who.uid or person.uid
  end
  local roles = setOf(self:_roles(who.name, who.uid, person and person.since))
  for role in pairs(setOf(person and person.roles)) do roles[role] = true end
  return { name = who.name, uid = who.uid, display = who.display or who.name, roles = roles, via = who.via }
end

function Context:_enter(user)
  local session = self.app.sessions:renew(self:session(), self.request, self.response)
  session.data.user = user
  self.user = self.app:_user(session, self.request)
end

--- Sign in with a name and password: an account of this site first, then of the members of the domain.
function Context:signIn(name, password)
  local this = self.app
  name = tostring(name or "")
  if this.users:exists(name) or not this.members then
    local ok, code, message = this.users:check(name, password)
    if not ok then return nil, code, message end
    self:_enter({ name = name:lower(), uid = this.users:uid(name), via = "local" })
    return true
  end
  -- A member's password must never cross the network in the open.
  if not self.request.secure then
    return nil, "insecure", "Members sign in over https only."
  end
  local found, code, message = this.members:check(name, password, self.request.remoteAddress)
  if not found then return nil, code, message or "Wrong name or password." end
  self:_enter({ name = found.name, uid = found.uid, display = found.display, tag = found.tag, via = "members" })
  return true
end

--- Make an account of this site and sign in. Only where signup is on.
function Context:register(name, password)
  local this = self.app
  if not this.signup then return nil, "denied", "This site does not take new accounts." end
  if not this.signups:take(tostring(self.request.remoteAddress)) then
    return nil, "rate_limited", "Too many new accounts from here. Try later."
  end
  name = tostring(name or ""):lower()
  -- A suspended member's name stays theirs: a local account would win over it, with its roles.
  local site = this.members
  if site and (site.taken and site:taken(name) or not site.taken and site:active(name)) then
    return nil, "exists", "That name is taken."
  end
  local ok, code, message = this.users:register(name, password)
  if not ok then return nil, code, message end
  self:_enter({ name = name, uid = this.users:uid(name), via = "local" })
  return true
end

function Context:signOut()
  self.app.sessions:destroy(self.request, self.response)
  self.user = nil
end

local signInForm = { submit = "Sign in", fields = {
  { name = "name", label = "Name", required = true, max = 64 },
  { name = "password", label = "Password", type = "password", required = true, max = 128 } } }

-- A built-in page's heading where the site's layout would not show one.
local function heading(c, title)
  return c.request.hasLayout and c.request.hasLayout() and "<h2>" .. title .. "</h2>" or ""
end

function App:_signInPage(c, message)
  local parts = { heading(c, "Sign in") }
  if message then parts[#parts + 1] = "<p><b>" .. e(message) .. "</b></p>" end
  if self.signInWith then
    parts[#parts + 1] = '<p><a href="/signin/go">Sign in with ' .. e(self.signInWith) .. "</a></p>"
  end
  parts[#parts + 1] = c:formHtml(signInForm)
  if self.signup then parts[#parts + 1] = '<p><a href="/join">Open an account</a></p>' end
  c:page("Sign in", table.concat(parts))
end

local function after(c)
  local session = c:session()
  local wanted = session.data.next
  session.data.next = nil
  return c:redirect(localPath(wanted) and wanted or "/")
end

-- The built-in pages; false when the path is not one of them.
function App:_builtin(c)
  local path, post = c.request.path, c.request.method == "POST"
  if path == "/signin" then
    if not post then
      if localPath(c.query.next) then c:session().data.next = c.query.next end
      self:_signInPage(c)
      return true
    end
    local values = c:check(signInForm)
    if not values then
      self:_signInPage(c)
      return true
    end
    local ok, _, message = c:signIn(values.name, values.password)
    if not ok then self:_signInPage(c, message) else after(c) end
    return true
  elseif path == "/signout" and post then
    c:signOut()
    c:redirect("/")
    return true
  elseif path == "/join" and self.signup then
    local message
    if post then
      local values = c:check(signInForm)
      if values then
        local ok, _, why = c:register(values.name, values.password)
        if ok then
          after(c)
          return true
        end
        message = why
      end
    end
    c:page("Open an account", heading(c, "Open an account"), message and "<p><b>" .. e(message) .. "</b></p>" or "",
      c:formHtml({ submit = "Open", fields = signInForm.fields }))
    return true
  elseif self.signInWith and path == "/signin/go" then
    local session = c:session()
    session.data.nonce = random()
    c:redirect("https://" .. self.signInWith .. "/signin?" .. http.buildQuery({
      site = c.request.host, nonce = session.data.nonce, back = "/signin/return" }))
    return true
  elseif self.signInWith and path == "/signin/return" then
    local session = peek(c)
    local nonce = session and session.data.nonce
    if session then session.data.nonce = nil end -- once
    local payload, issuer = self.verify(c.query.signin, "login")
    local domain = self.signInWith:match("([^.]+%.[^.]+)$") or self.signInWith
    local sub = payload and type(payload.sub) == "string" and payload.sub:lower() or ""
    local name = sub:match("^([%w_%-]+)@")
    -- Signed by the members of that domain, for this site and this visit, about one of its own people.
    if not nonce or not payload or issuer ~= self.signInWith or payload.aud ~= c.request.host
        or payload.nonce ~= nonce or not name or sub ~= name .. "@" .. domain then
      c.response.status = 403
      c:page("Not signed in", "<p>That sign-in did not work.</p>", '<p><a href="/signin">Try again</a></p>')
      return true
    end
    c:_enter({ name = sub, uid = ids.isUid(payload.uid) and payload.uid or nil, display = name, via = "remote" })
    after(c)
    return true
  end
  return false
end

---------------------------------------------------------------------------- routes
local function pieces(path)
  local out = {}
  for piece in path:gmatch("[^/]+") do out[#out + 1] = piece end
  return out
end

function App:_route(method, pattern, role, work)
  if type(role) == "function" then role, work = nil, role end
  self.routes[#self.routes + 1] = { method = method, parts = pieces(pattern), role = role, work = work }
  return self
end

--- app:get(path, [role,] function(c)). A part such as :id is put in c.params.
function App:get(pattern, role, work) return self:_route("GET", pattern, role, work) end

function App:post(pattern, role, work) return self:_route("POST", pattern, role, work) end

--- Receive events which other computers send with trunkline.hooks, signed with this key.
function App:hook(path, key, work)
  self.hooks[path] = require("trunkline.hooks").receiver(key, work)
  return self
end

function App:_match(method, path)
  local given = pieces(path)
  for _, route in ipairs(self.routes) do
    if route.method == method and #route.parts == #given then
      local params, found = {}, true
      for i, part in ipairs(route.parts) do
        if part:sub(1, 1) == ":" then
          params[part:sub(2)] = http.urldecode(given[i])
        elseif part ~= given[i] then
          found = false
          break
        end
      end
      if found then return route, params end
    end
  end
end

--- This app's trunkline.confirm object, kept in its data folder. The app answers the phone's calls itself.
function App:confirm()
  if not self.confirms then
    local confirm = require("trunkline.confirm")
    self.confirms = assert(confirm.new(fs.combine(self.data, "confirm"), { host = false }))
  end
  return self.confirms
end

function App:_dispatch(request, response)
  local hook = self.hooks[request.path]
  if hook then return hook(request, response) end
  -- The phone posts without a session or a form token; its signature is the proof.
  if request.path:sub(1, 20) == "/.trunkline/confirm/" and not self:_match(request.method, request.path) then
    return self:confirm():handle(request, response)
  end
  local c = setmetatable({ app = self, request = request, response = response, query = request.query,
    form = request.form, params = {}, db = self.db, config = self.config }, Context)
  request.context = c
  c.user = self:_user(peek(c), request)
  local post = request.method == "POST"
  -- Every form which changes something carries the session's token.
  if post then
    local session = peek(c)
    if not session or not web.checkToken(session, request) then
      response.status = 403
      return c:page("That form is old", "<p>Go back, reload the page and send it again.</p>")
    end
  end
  local route, params = self:_match(post and "POST" or "GET", request.path)
  if not route then
    if self:_builtin(c) then return end
    return http.PASS
  end
  if route.role and not c:is(route.role) then
    if not c.user then
      if not post then c:session().data.next = request.path end
      return c:redirect("/signin")
    end
    response.status = 403
    return c:page("Not allowed", "<p>Your account may not do that.</p>", '<p><a href="/">Home</a></p>')
  end
  c.params = params
  local result = route.work(c)
  if type(result) == "string" then response:write(result) end
end

--- What app/_site.lua returns.
function App:handler()
  return function(request, response)
    return self:_dispatch(request, response)
  end
end

-- options.auth: your own sign-in. auth(name, password, address) returns
-- {name, display?, roles?, uid?, tag?} or nil and why. active(name) returns the same for somebody who may stay
-- signed in; without it, whoever auth accepted stays until the server restarts.
local function authority(auth, active)
  local seen = {}
  return {
    check = function(_, name, password, address)
      local person, why = auth(name, password, address)
      if not person then return nil, "denied", why or "Wrong name or password." end
      person.name = person.name or name:lower()
      seen[person.name] = person
      return person
    end,
    active = function(_, name)
      if active then return active(name) end
      return seen[name]
    end,
  }
end

--- options: name (of the data folder and cookie), data (folder, /srv/sites/<name>), users (account folder),
-- cookie, signup (visitors may open accounts), auth and active (your own sign-in, see above), members, signInWith (the members host of another
-- domain, such as members.acme.craft).
function app.new(options)
  options = options or {}
  local name = tostring(options.name or "site"):gsub("[^%w_%-]", "_")
  local data = options.data or ("/srv/sites/" .. name)
  local config = store.readTable(fs.combine(data, "config"), {}) or {}
  local database = db.open(fs.combine(data, "db"))
  -- People from elsewhere: options.auth, or the accounts program of this computer (trunkline.accounts). With
  -- neither, visitors are guests until they sign in with an account of this site. members = false turns it off;
  -- or give an object with check(name, password, address) and active(name), returning {name, display, roles, tag}
  -- or nil.
  local members = options.members
  if members == nil then members = config.members end
  if options.auth then
    members = authority(options.auth, options.active)
  elseif members == nil or members == true then
    members = require("trunkline.accounts").site()
  end
  local signup = options.signup
  if signup == nil then signup = config.signup end
  return setmetatable({
    name = name, data = data, config = config, db = database,
    users = web.users(options.users or fs.combine(data, "users")),
    roles = database:table("_roles", { index = { "name" } }),
    sessions = web.sessions({ name = options.cookie or ("s_" .. name) }),
    signup = signup and true or false, signups = limit.new(5, 3600), members = members or nil,
    signInWith = options.signInWith or config.signInWith,
    verify = function(...) return require("trunkline.secure").verifySigned(...) end,
    routes = {}, hooks = {},
  }, App)
end

return app
