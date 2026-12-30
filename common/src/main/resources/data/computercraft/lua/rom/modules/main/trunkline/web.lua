-- Trunkline: helpers for web applications: sessions, users and forms. Sessions live in memory, so a restart of
-- the server signs everyone out; users are stored on disk.
local http = require("trunkline.http")
local store = require("trunkline.store")
local auth = require("trunkline.auth")
local limit = require("trunkline.limit")
local ids = require("trunkline.id")

local web = {}

local function crypto() return _G.trunkline.crypto end
local function random() return crypto().toHex(crypto().randomBytes(16)) end

---------------------------------------------------------------------------- sessions
local Sessions = {}
Sessions.__index = Sessions

local registry = {}

--- One session store per cookie name, shared by every app of a site.
-- Options: name ("sid"), ttl seconds of inactivity (1800), max (256).
function web.sessions(options)
  options = options or {}
  local name = options.name or "sid"
  if not registry[name] then
    registry[name] = setmetatable({
      name = name, ttl = options.ttl or 1800, max = options.max or 256,
      byId = {}, count = 0, clock = os.clock,
    }, Sessions)
  end
  return registry[name]
end

function Sessions:_drop(id)
  if self.byId[id] then
    self.byId[id] = nil
    self.count = self.count - 1
  end
end

function Sessions:_add(session, response)
  if self.count >= self.max then
    -- Anybody can make a session by asking for a page: those go first, so that a flood signs nobody out.
    local now, oldest, signed = self.clock(), nil, nil
    for id, other in pairs(self.byId) do
      if other.expires <= now then
        self:_drop(id)
      elseif other.signed then
        if not signed or other.expires < self.byId[signed].expires then signed = id end
      elseif not oldest or other.expires < self.byId[oldest].expires then
        oldest = id
      end
    end
    if self.count >= self.max and (oldest or signed) then self:_drop(oldest or signed) end
  end
  -- A session made over https is never used over http.
  session.secure = response.secure
  self.byId[session.id] = session
  self.count = self.count + 1
  response:setCookie(self.name, session.id, { httpOnly = true })
end

--- The visitor's session {id, token, data}, creating one when there is none.
function Sessions:get(request, response)
  local id = request.cookies[self.name]
  local session = id and self.byId[id]
  local now = self.clock()
  if session and session.expires <= now then
    self:_drop(id)
    session = nil
  end
  if session and session.secure and not request.secure then session = nil end
  if not session then
    session = { id = random(), token = random(), data = {} }
    self:_add(session, response)
    request.cookies[self.name] = session.id
  end
  session.expires = now + self.ttl
  return session
end

--- The visitor's session if there is one; never makes one.
function Sessions:peek(request)
  local session = request.cookies[self.name] and self.byId[request.cookies[self.name]]
  local now = self.clock()
  if not session or session.expires <= now or session.secure and not request.secure then return nil end
  session.expires = now + self.ttl
  return session
end

--- A new id for the same data. Call after signing someone in.
function Sessions:renew(session, request, response)
  self:_drop(session.id)
  session.id, session.token, session.signed = random(), random(), true
  self:_add(session, response)
  request.cookies[self.name] = session.id
  return session
end

function Sessions:destroy(request, response)
  local id = request.cookies[self.name]
  if id then self:_drop(id) end
  request.cookies[self.name] = nil
  response:setCookie(self.name, "", { maxAge = 0 })
end

---------------------------------------------------------------------------- users
local Users = {}
Users.__index = Users

-- How many removed names are remembered beside the accounts.
web.MAX_REMOVED = 200

--- Accounts stored as PBKDF2 verifiers, each with a uid (trunkline.id). Options: max (200), attempts per minute
-- and name (5), iterations.
function web.users(dir, options)
  options = options or {}
  return setmetatable({
    data = store.open(dir, { quota = 262144 }), max = options.max or 200, iterations = options.iterations or 4000,
    attempts = limit.new(options.attempts or 5, 60),
  }, Users)
end

local function validUser(name)
  return type(name) == "string" and #name >= 1 and #name <= 32 and name:match("^[%w_%-]+$") ~= nil
end

function Users:exists(name)
  return validUser(name) and self.data:load(name:lower()) ~= nil
end

function Users:register(name, password)
  if not validUser(name) then return nil, "invalid", "Use 1-32 letters, digits, _ or - for the name." end
  if type(password) ~= "string" or #password < 6 or #password > 128 then
    return nil, "invalid", "The password needs 6 to 128 characters."
  end
  if self:exists(name) then return nil, "exists", "That name is taken." end
  if #self.data:list() >= self.max then return nil, "limit", "No more accounts can be created." end
  local record, code, message = auth.register(password, self.iterations)
  if not record then return nil, code, message end
  record.uid = ids.new()
  return self.data:save(name:lower(), record)
end

--- The uid of the account which has this name now, or nil, code, message.
function Users:uid(name)
  if not validUser(name) then return nil, "not_found", "no such account" end
  local record = self.data:load(name:lower())
  if type(record) ~= "table" then return nil, "not_found", "no such account" end
  return record.uid
end

-- Beside the accounts' folder, which holds nothing but accounts.
function Users:_removedPath()
  return fs.combine(fs.getDir(self.data.dir), fs.getName(self.data.dir) .. ".removed")
end

--- Whether an account of this name was removed, as far as the records go back.
function Users:wasRemoved(name)
  if not validUser(name) then return false end
  local removed = store.readTable(self:_removedPath(), {})
  return removed ~= nil and removed[name:lower()] ~= nil
end

--- true when the password is right.
function Users:check(name, password)
  if not validUser(name) or type(password) ~= "string" or #password > 128 then
    return nil, "denied", "Wrong name or password."
  end
  local allowed, wait = self.attempts:take(name:lower())
  if not allowed then return nil, "rate_limited", "Too many attempts. Wait " .. wait .. "s." end
  local record = self.data:load(name:lower())
  if record then
    local verifier, code, message = auth.verifier(password, crypto().fromHex(record.salt), record.iterations)
    if not verifier then return nil, code, message end
    if crypto().equals(verifier, crypto().fromHex(record.verifier)) then return true end
  end
  return nil, "denied", "Wrong name or password."
end

function Users:remove(name)
  if not validUser(name) then return nil, "invalid", "bad name" end
  name = name:lower()
  if self.data:load(name) ~= nil then
    local removed = store.readTable(self:_removedPath(), {}) or {}
    removed[name] = os.epoch("utc")
    local count, oldest = 0, nil
    for other, at in pairs(removed) do
      count = count + 1
      if other ~= name and (not oldest or at < removed[oldest]) then oldest = other end
    end
    if count > web.MAX_REMOVED and oldest then removed[oldest] = nil end
    -- On a full disk the account still goes: removing is what matters.
    store.writeTable(self:_removedPath(), removed)
  end
  return self.data:delete(name)
end

---------------------------------------------------------------------------- forms
--- HTML for a form. spec: {action?, submit?, fields = {{name, label?, type?, value?, options?, checked?}}}.
-- token adds the hidden anti-forgery field; values refills fields; errors lists messages by field name.
function web.form(spec, token, values, errors)
  local e = http.escapeHtml
  local out = { '<form method="post"', spec.action and (' action="' .. e(spec.action) .. '"') or "", ">" }
  local function add(...)
    for i = 1, select("#", ...) do out[#out + 1] = select(i, ...) end
  end
  if token then add('<input type="hidden" name="_token" value="', e(token), '">') end
  for _, field in ipairs(spec.fields) do
    local kind, name = field.type or "text", e(field.name)
    local value = values and values[field.name]
    if value == nil then value = field.value or "" end
    if errors and errors[field.name] then add('<p><font color="red">', e(errors[field.name]), "</font></p>") end
    add("<p>", e(field.label or field.name), " ")
    if kind == "textarea" then
      add('<textarea name="', name, '" rows="', tostring(field.rows or 3), '">', e(value), "</textarea>")
    elseif kind == "select" then
      add('<select name="', name, '">')
      for _, option in ipairs(field.options) do
        add("<option", option == value and " selected" or "", ">", e(option), "</option>")
      end
      add("</select>")
    elseif kind == "checkbox" then
      local checked = field.checked
      if values then checked = values[field.name] ~= nil end
      add('<input type="checkbox" name="', name, '"', checked and " checked" or "", ">")
    elseif kind == "radio" then
      for _, option in ipairs(field.options) do
        add('<input type="radio" name="', name, '" value="', e(option), '"',
          option == value and " checked" or "", "> ", e(option), " ")
      end
    else
      add('<input type="', e(kind), '" name="', name, '" value="', kind == "password" and "" or e(value), '">')
    end
    add("</p>")
  end
  add('<input type="submit" value="', e(spec.submit or "Send"), '"></form>')
  return table.concat(out)
end

--- Check a submitted form. Returns values, or nil, errors by field name. Fields may set required, max.
function web.validate(spec, form)
  local values, errors = {}, {}
  for _, field in ipairs(spec.fields) do
    local value = form[field.name]
    local label = field.label or field.name
    if field.type ~= "password" and type(value) == "string" then value = value:match("^%s*(.-)%s*$") end
    if field.required and (value == nil or value == "") then
      errors[field.name] = label .. " is required."
    elseif value and #value > (field.max or 1024) then
      errors[field.name] = label .. " is too long."
    elseif value and value ~= "" and (field.type == "select" or field.type == "radio") then
      local known = false
      for _, option in ipairs(field.options) do known = known or option == value end
      if not known then errors[field.name] = label .. " is not one of the choices." end
    end
    values[field.name] = value
  end
  if next(errors) then return nil, errors, values end
  return values
end

--- True when a POST carries the session's token.
function web.checkToken(session, request)
  local given = request.form._token
  return type(given) == "string" and #given == #session.token and crypto().equals(given, session.token)
end

return web
