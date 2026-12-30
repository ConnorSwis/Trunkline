-- This example's "ask them on their phone", made of trunkline.confirm like anybody else's. It remembers which key
-- belongs to which account, keeps the list of requests which wait for one (the page /approvals shows it as
-- confirm links), and queues the event trunkline_approval when an answer arrives. The phone confirms only from a
-- page of an installed app, so the site also serves a web app manifest. Failures return nil, code, message.
local confirm = require("trunkline.confirm")
local store = require("trunkline.store")

local approve = {}

approve.PATH = "/.trunkline/confirm/"
approve.MANIFEST = "/.well-known/trunkline-app.json"

local Approve = {}
Approve.__index = Approve

--- dir keeps keys and requests. options: host (the site, required), name (of the app), identify(name), which
-- returns the uid@issuer of whoever holds a name now, so that a phone stays with its person. One object per dir.
function approve.new(dir, options)
  options = options or {}
  local requests, code, message = confirm.new(fs.combine(dir, "confirm"), { host = options.host })
  if not requests then return nil, code, message end
  local path = fs.combine(dir, "accounts")
  local saved = store.readTable(path, {}) or {}
  return setmetatable({ confirm = requests, host = options.host, name = tostring(options.name or options.host),
    identify = options.identify, path = path, keys = saved.keys or {}, asked = saved.asked or {} }, Approve)
end

function Approve:_save() assert(store.writeTable(self.path, { keys = self.keys, asked = self.asked })) end

function Approve:_key(account)
  return self.identify and self.identify(account) or account
end

-- Take over what has been answered: a new phone's key, and forget what is no longer waiting.
function Approve:_sweep()
  local changed = false
  for id, one in pairs(self.asked) do
    local state, proof = self.confirm:result(id)
    if state ~= "pending" then
      if one.enrol and state == "yes" and self.confirm:take(id) then
        self.keys[one.account] = { key = proof.key, name = one.name, created = os.epoch("utc") }
      end
      -- An answered payment stays readable until confirm forgets it ("expired" from then on).
      if one.enrol or state == "expired" then self.asked[id], changed = nil, true end
    end
  end
  if changed then self:_save() end
end

-- The phone reads the text and posts the answer at the request's own address.
function Approve:_serve(id)
  if not self.handlers then return end
  self.handlers[approve.PATH .. id] = function(request, response)
    self.confirm:handle(request, response)
    local state = self.confirm:result(id)
    if state ~= "pending" then
      self:_sweep()
      os.queueEvent("trunkline_approval", id, state)
    end
  end
end

-- One line of the sheet: a line break from somebody's note could pose as another field.
local function line(value, max)
  if type(value) ~= "string" or value:find("%c") then return false end
  local length = utf8.len(value)
  return length ~= nil and length <= max
end

local function cut(text, max)
  local at = utf8.len(text) and utf8.offset(text, max + 1)
  return at and text:sub(1, at - 1) or text
end

function Approve:_ask(account, name, text, options, enrol, title)
  local id, link, message = self.confirm:ask(text, options)
  if not id then return nil, link, message end
  self.asked[id] = { account = account, name = name, title = title, link = link, enrol = enrol or nil }
  self:_save()
  self:_serve(id)
  return id, link
end

--- A confirm link for a signed-in person: their phone's yes makes its key the account's. Returns the link.
function Approve:link(account)
  local key = self:_key(account)
  self:_sweep()
  -- One open link for each account: asking again and again must not fill the list for everybody.
  for _, one in pairs(self.asked) do
    if one.enrol and one.account == key then return one.link end
  end
  local id, link, message = self:_ask(key, account, "Link this phone to the account " .. account .. " at "
    .. self.host .. "?", { seconds = 300, next = "/" }, true, "Link this phone")
  if not id then return nil, link, message end
  return link
end

--- The linked phone of an account, or of all: {id, account, created}.
function Approve:links(account)
  self:_sweep()
  local wanted = account ~= nil and self:_key(account)
  local out = {}
  for key, entry in pairs(self.keys) do
    if not wanted or key == wanted then
      out[#out + 1] = { id = key, account = entry.name, created = entry.created }
    end
  end
  table.sort(out, function(a, b) return a.id < b.id end)
  return out
end

--- Forget the phone and everything which waits for it, for an account which is removed or has a new holder.
function Approve:unlinkAccount(account)
  local key = self:_key(account)
  local function of(id, name) return id == key or id == account or name == account end
  local count = 0
  for id, entry in pairs(self.keys) do
    if of(id, entry.name) then self.keys[id], count = nil, count + 1 end
  end
  for id, one in pairs(self.asked) do
    if of(one.account, one.name) then self.asked[id] = nil end
  end
  self:_save()
  return count
end

--- Ask the account's phone. request: {title, lines?, amount?, to?, expires? (seconds, 10 to 600)}.
function Approve:ask(account, request)
  self:_sweep()
  local key = self:_key(account)
  local phone = self.keys[key]
  if not phone then return nil, "not_found", "no phone is linked to " .. account end
  if type(request) ~= "table" or not line(request.title, 60) or request.title:match("^%s*$") then
    return nil, "invalid", "title: 1 to 60 characters on one line"
  end
  local lines = request.lines or {}
  if type(lines) ~= "table" or #lines > 6 then return nil, "invalid", "lines: at most 6" end
  for _, each in ipairs(lines) do
    if not line(each, 60) then return nil, "invalid", "each line is one line of at most 60 characters" end
  end
  if request.to ~= nil and not line(request.to, 60) then
    return nil, "invalid", "to: one line of at most 60 characters"
  end
  if request.amount ~= nil and not line(tostring(request.amount), 30) then
    return nil, "invalid", "amount: one line of at most 30 characters"
  end
  local text = { request.title }
  if request.to then text[#text + 1] = "To " .. request.to end
  if request.amount then text[#text + 1] = tostring(request.amount) end
  for _, each in ipairs(lines) do text[#text + 1] = each end
  local id, code, message = self:_ask(key, account, table.concat(text, "\n"),
    { key = phone.key, seconds = request.expires or 120, next = "/approvals" }, false, request.title)
  if not id then return nil, code, message end
  return id
end

--- "pending", "approved", "declined" or "expired", and the proof of an answer. A request which was forgotten
-- (the phone unlinked) is "expired".
function Approve:result(id)
  if not self.asked[id] then return "expired" end
  local state, proof = self.confirm:result(id)
  return state == "yes" and "approved" or state == "no" and "declined" or state, proof
end

--- What waits for this account's yes: {title, link}.
function Approve:waiting(account)
  self:_sweep()
  local key, out = self:_key(account), {}
  for id, one in pairs(self.asked) do
    if one.account == key and not one.enrol and self.confirm:result(id) == "pending" then
      out[#out + 1] = { title = one.title, link = one.link }
    end
  end
  table.sort(out, function(a, b) return a.link < b.link end)
  return out
end

--- Put the phone's calls and the app's manifest on your own https server: handlers as http.server takes them.
-- Requests asked later are added to the same table.
function Approve:mount(handlers)
  self.handlers = handlers
  handlers[approve.MANIFEST] = function(_, response)
    response:setHeader("Content-Type", "application/json")
    return require("trunkline.json").encode({ manifest = 1, name = cut(self.name, 24), start = "/" })
  end
  for id in pairs(self.asked) do self:_serve(id) end
  return handlers
end

return approve
