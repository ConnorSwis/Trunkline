-- Trunkline: one account for a whole domain (docs/MEMBERS.md, platform contract section 1).
--
-- membersd keeps the people. Mail, phone, chat, print and web sites ask it, over a secure stream and signed with
-- a key of their own, to check a sign-in. Passwords and verifiers never leave it: it hands out only the salt, and
-- checks the usual challenge-login proof. Failures return nil, code, message.
--
-- Nothing is cached: every call reads the files again, so the daemon, its commands and web pages on the same
-- computer see each other's changes.
--
-- Every person has a uid (trunkline.id) which is never given out again. A name may be: what a program stores
-- about somebody is stored under the uid, and the name is only shown.
local net = require("trunkline.net")
local json = require("trunkline.json")
local auth = require("trunkline.auth")
local store = require("trunkline.store")
local limit = require("trunkline.limit")
local logs = require("trunkline.log")
local ids = require("trunkline.id")

local members = {}

members.PORT = 4433
members.CONFIG = "/etc/membersd.cfg"
members.DIR = "/.trunkline/members"
members.MAX_PEOPLE = 500
members.CODE_SECONDS = 600          -- a service's join code
members.INVITE_SECONDS = 7 * 86400
members.TRIES = 5
members.KEEP_MAIL_SECONDS = 7 * 86400
members.SYNC_SECONDS = 15           -- services ask this often, so a suspension closes sessions well within 60 s
members.STALE_SECONDS = 60
members.MAX_GONE = 200              -- removed names a service's computer remembers
members.PREFIX = "trunkline-members-v1"
-- The kinds of service, and the name each puts in its login proof.
members.SERVICES = { "mail", "phone", "chat", "print", "web" }
local PROOF = { mail = "mail", phone = "phone", chat = "irc", print = "print", web = "web" }

-- No 0, O, 1 or I: they are read wrongly.
local LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
local MAX_REPLY = 262144

local function crypto() return net.raw().crypto end
local function seconds() return math.floor(os.epoch("utc") / 1000) end
local function hex(bytes) return crypto().toHex(bytes) end
local function randomHex(n) return hex(crypto().randomBytes(n)) end
local function digest(text) return hex(crypto().sha256(text)) end

local function code(length)
  local bytes, out = crypto().randomBytes(length), {}
  for i = 1, length do
    local at = bytes:byte(i) % #LETTERS + 1
    out[i] = LETTERS:sub(at, at)
  end
  return table.concat(out)
end

--- A code as a person typed it: capitals, without spaces or dashes.
function members.cleanCode(text)
  return type(text) == "string" and #text <= 64 and text:upper():gsub("[%s%-]", "") or ""
end

--- True for a name an account may have: it has to do as a mail address, a phone account and a chat nick.
function members.validName(name)
  return type(name) == "string" and #name <= 16 and name:match("^[a-z][a-z0-9_%-]*$") ~= nil
    and name ~= "mailer-daemon"
end

local function validRole(role)
  return type(role) == "string" and #role <= 16 and role:match("^[a-z][a-z0-9%-]*$") ~= nil
end

local function cleanDisplay(text, fallback)
  if type(text) ~= "string" then return fallback end
  text = text:gsub("[%z\1-\31\127]", " "):match("^%s*(.-)%s*$"):sub(1, 40)
  return text ~= "" and text or fallback
end

local function serviceSet(list)
  local out = {}
  for _, name in ipairs(members.SERVICES) do
    if list == nil or list[name] then out[name] = true end
  end
  return out
end

local function roleList(roles)
  local out, seen = {}, {}
  for _, role in ipairs(roles or { "member" }) do
    if not validRole(role) then return nil, "invalid", "a role is a short word of small letters" end
    if not seen[role] and #out < 8 then out[#out + 1], seen[role] = role, true end
  end
  if #out == 0 then out[1] = "member" end
  return out
end

function members.hasRole(person, role)
  for _, each in ipairs(person and person.roles or {}) do
    if each == role then return true end
  end
  return false
end

--- Where a code for this member goes, by "mail" or "phone": name@domain or number@domain, or nil.
function members.target(person, domain, by)
  if by == "mail" and person.services.mail then return person.name .. "@" .. domain end
  if by == "phone" and person.services.phone and person.number then return person.number .. "@" .. domain end
end

--- Whether the member has answered a code sent to the mail address or number they have now.
function members.confirmed(person, domain, by)
  local target = members.target(person, domain, by)
  return target ~= nil and person.confirmed ~= nil and person.confirmed[by] == target
end

---------------------------------------------------------------------------- settings
function members.defaults()
  return {
    domain = "", host = "", data = "/srv/members", port = members.PORT, open = false,
    numbers = { first = 600, last = 999 }, iterations = auth.ITERATIONS,
    -- Codes sent from this computer (trunkline.verify): a second step at web sign-in ("off", "mail" or "phone"),
    -- and whether members can confirm their mail address and number on the account page.
    secondStep = "off", confirm = false,
  }
end

--- The settings of the members server kept on this computer, or nil.
function members.loadConfig(path)
  path = path or members.CONFIG
  local config, why, message = store.readTable(path, {})
  if not config then return nil, why, message end
  for key, value in pairs(members.defaults()) do
    if config[key] == nil then config[key] = value end
    if type(config[key]) ~= type(value) then return nil, "invalid", path .. ": bad " .. key end
  end
  if config.secondStep ~= "off" and config.secondStep ~= "mail" and config.secondStep ~= "phone" then
    return nil, "invalid", path .. ": secondStep is off, mail or phone"
  end
  if config.domain == "" or config.host == "" then
    return nil, "not_found", "no members here yet; run 'membersd init'"
  end
  return config
end

---------------------------------------------------------------------------- the people (the server side)
local Db = {}
Db.__index = Db

--- The people kept under config.data.
function members.open(config)
  local db = setmetatable({
    config = config,
    people = store.open(fs.combine(config.data, "people"), { quota = 800000 }),
    data = store.open(config.data, { quota = 700000 }),
    attempts = limit.new(members.TRIES, 60),
    failures = limit.new(20, 60, 1024),
    guesses = limit.new(members.TRIES, members.CODE_SECONDS),
    allGuesses = limit.new(60, members.CODE_SECONDS),
    signups = limit.new(3, 3600),
    requests = limit.new(600, 60),
  }, Db)
  db:_giveUids()
  return db
end

function Db:journal(who, what)
  logs.open(fs.combine(self.config.data, "journal.log"), { maxBytes = 16384 })
    :write(("%d %s: %s"):format(seconds(), who or "console", what))
end

--- The last lines of the journal: who did what, and when (in seconds).
function Db:history(count)
  local data = store.read(fs.combine(self.config.data, "journal.log")) or ""
  local lines = {}
  for line in data:gmatch("[^\n]+") do lines[#lines + 1] = line end
  while #lines > (count or 20) do table.remove(lines, 1) end
  return lines
end

function Db:_meta()
  local meta = self.data:load("meta") or {}
  meta.seq, meta.removed, meta.trimmed = meta.seq or 0, meta.removed or {}, meta.trimmed or 0
  return meta
end

-- A uid for a person saved before there were any. It counts as a change, so that services learn it.
function Db:_giveUid(person)
  local meta = self:_meta()
  meta.seq = meta.seq + 1
  -- The number is used up first: cut off here, the person is simply given one next time.
  if not self.data:save("meta", meta) then return false end
  person.uid, person.seq = ids.new(), meta.seq
  if not self.people:save(person.name, person) then
    person.uid = nil
    return false
  end
  return true
end

-- Once, for people of an older world. Interrupted, it goes on the next time.
function Db:_giveUids()
  if self:_meta().uids then return end
  for _, name in ipairs(self.people:list()) do
    local person = self.people:load(name)
    if type(person) == "table" and not person.uid and not self:_giveUid(person) then return end
  end
  local meta = self:_meta()
  meta.uids = true
  self.data:save("meta", meta)
end

function Db:get(name)
  if not members.validName(name) then return nil, "not_found", "no such member" end
  local person = self.people:load(name)
  if type(person) ~= "table" then return nil, "not_found", "no such member: " .. name end
  if not person.uid then self:_giveUid(person) end
  return person
end

--- Whether an account of this name was removed, as far as the records go back.
function Db:wasRemoved(name)
  for _, gone in ipairs(self:_meta().removed) do
    if gone.name == name then return true end
  end
  return false
end

function Db:list()
  local out = {}
  for _, name in ipairs(self.people:list()) do out[#out + 1] = self:get(name) end
  table.sort(out, function(a, b) return a.name < b.name end)
  return out
end

-- Save a change, numbered so that services can ask for what is new.
function Db:_save(person, who, what)
  local meta = self:_meta()
  meta.seq = meta.seq + 1
  person.seq = meta.seq
  local ok, why, message = self.data:save("meta", meta)
  if ok then ok, why, message = self.people:save(person.name, person) end
  if not ok then return nil, why, message end
  self:journal(who, what)
  return person
end

-- A number for a new member: the lowest free one in the configured range.
function Db:_number(wanted, except)
  local used = {}
  for _, person in ipairs(self:list()) do
    if person.number and person.name ~= except then used[person.number] = true end
  end
  if type(wanted) == "string" and wanted ~= "" then
    if #wanted > 16 or not wanted:match("^%d+$") then return nil, "invalid", "a phone number is digits" end
    if used[wanted] then return nil, "exists", wanted .. " belongs to someone else" end
    return wanted
  end
  local range = self.config.numbers
  for number = range.first, math.min(range.last, range.first + 2000) do
    if not used[tostring(number)] then return tostring(number) end
  end
  return nil, "limit", "no phone numbers are left"
end

-- Takes back every invitation reserved for a name: it was for the account as it was then.
local function uninvite(self, name)
  local invites, changed = self.data:load("invites") or {}, false
  for key, entry in pairs(invites) do
    if entry.name == name then invites[key], changed = nil, true end
  end
  if changed then return self.data:save("invites", invites) end
  return true
end

local function setPassword(self, person, password)
  if type(password) ~= "string" or #password < 6 or #password > 128 then
    return nil, "invalid", "The password needs 6 to 128 characters."
  end
  if person.devices and person.salt then
    -- A phone's own password is checked with the same salt (trunkline.setup), so the salt has to stay.
    local verifier = auth.verifier(password, crypto().fromHex(person.salt), person.iterations)
    if not verifier then return nil, "invalid", "The password cannot be used." end
    person.verifier = hex(verifier)
  else
    local login, why, message = auth.register(password, self.config.iterations)
    if not login then return nil, why, message end
    person.salt, person.iterations, person.verifier = login.salt, login.iterations, login.verifier
  end
  -- Changes with the password, so that services drop what was signed in with the old one.
  person.tag = randomHex(8)
  return true
end

--- Whether this name can be given out: not taken, and not one whose mail is still being kept.
function Db:free(name)
  if not members.validName(name) then
    return nil, "invalid", "Use 1-16 small letters, digits, _ or -, starting with a letter."
  end
  local person = self.people:load(name)
  if person and person.state ~= "invited" then return nil, "exists", "That name is taken." end
  for _, gone in ipairs(self:_meta().removed) do
    if gone.name == name and gone.mail == "keep" and seconds() - gone.at < members.KEEP_MAIL_SECONDS then
      return nil, "exists", "That name is being kept for a while."
    end
  end
  return true, person
end

--- Add a member. fields: {name, password?, display?, roles?, services?, number? ("" picks one, false for
-- none)}. Without a password the member is "invited". The first member is the owner.
function Db:add(fields, who)
  local ok, existing, message = self:free(fields.name)
  if not ok then return nil, existing, message end
  if not existing and #self.people:list() >= members.MAX_PEOPLE then return nil, "limit", "too many members" end
  local roles = fields.roles
  if #self.people:list() == 0 and not roles then roles = { "owner" } end
  local list, why
  list, why, message = roleList(roles)
  if not list then return nil, why, message end
  local person = existing or { name = fields.name, created = seconds() }
  person.uid = person.uid or ids.new()
  person.display = cleanDisplay(fields.display, fields.name)
  person.roles, person.services = list, serviceSet(fields.services)
  person.number = nil
  if person.services.phone and fields.number ~= false then
    person.number, why, message = self:_number(fields.number, fields.name)
    if not person.number then return nil, why, message end
  end
  person.state = "invited"
  if fields.password then
    ok, why, message = setPassword(self, person, fields.password)
    if not ok then return nil, why, message end
    person.state = "active"
  end
  return self:_save(person, who, "added " .. person.name)
end

function Db:setPassword(name, password, who)
  local person, why, message = self:get(name)
  if not person then return nil, why, message end
  local ok
  ok, why, message = setPassword(self, person, password)
  if not ok then return nil, why, message end
  if person.state == "invited" then person.state = "active" end
  ok, why, message = uninvite(self, name)
  if not ok then return nil, why, message end
  return self:_save(person, who or name, "new password for " .. name)
end

--- Note that the member answered a code sent to their mail address or number (by: "mail" or "phone").
function Db:confirm(name, by, target)
  local person, why, message = self:get(name)
  if not person then return nil, why, message end
  if not target or members.target(person, self.config.domain, by) ~= target then
    return nil, "conflict", "that is not their address or number any more"
  end
  person.confirmed = person.confirmed or {}
  person.confirmed[by] = target
  return self:_save(person, name, "confirmed their " .. (by == "mail" and "mail address" or "number"))
end

-- Another active owner besides this one?
function Db:_otherOwner(name)
  for _, person in ipairs(self:list()) do
    if person.name ~= name and person.state == "active" and members.hasRole(person, "owner") then return true end
  end
  return false
end

local function lastOwner(self, person)
  return members.hasRole(person, "owner") and person.state == "active" and not self:_otherOwner(person.name)
end

-- actor is nil at the computer itself, which may do anything an owner may.
local function mayManage(self, actor, person)
  if actor == nil then return true end
  local by = self:get(actor)
  if not by or by.state ~= "active" then return nil, "denied", "not allowed" end
  if members.hasRole(by, "owner") then return true end
  if members.hasRole(by, "staff") and not members.hasRole(person, "owner") and not members.hasRole(person, "staff") then
    return true
  end
  return nil, "denied", "not allowed"
end

local function setState(self, name, state, actor)
  local person, why, message = self:get(name)
  if not person then return nil, why, message end
  local ok
  ok, why, message = mayManage(self, actor, person)
  if not ok then return nil, why, message end
  if state == "suspended" and lastOwner(self, person) then
    return nil, "denied", "the last owner cannot be suspended"
  end
  if state == "active" and not person.verifier then state = "invited" end
  person.state = state
  return self:_save(person, actor, (state == "suspended" and "suspended " or "resumed ") .. name)
end

function Db:suspend(name, actor) return setState(self, name, "suspended", actor) end
function Db:resume(name, actor) return setState(self, name, "active", actor) end

--- Only owners change roles, and there is always one owner.
function Db:setRoles(name, roles, actor)
  local person, why, message = self:get(name)
  if not person then return nil, why, message end
  if actor ~= nil then
    local by = self:get(actor)
    if not by or by.state ~= "active" or not members.hasRole(by, "owner") then
      return nil, "denied", "only an owner changes roles"
    end
  end
  local list
  list, why, message = roleList(roles)
  if not list then return nil, why, message end
  if lastOwner(self, person) and not members.hasRole({ roles = list }, "owner") then
    return nil, "denied", "the last owner keeps that role"
  end
  person.roles = list
  return self:_save(person, actor, "roles of " .. name .. ": " .. table.concat(list, " "))
end

--- mail: "keep" (for 7 days, the default) or "delete".
function Db:remove(name, mail, actor)
  local person, why, message = self:get(name)
  if not person then return nil, why, message end
  local ok
  ok, why, message = mayManage(self, actor, person)
  if not ok then return nil, why, message end
  if lastOwner(self, person) then return nil, "denied", "the last owner cannot be removed" end
  mail = mail == "delete" and "delete" or "keep"
  local meta = self:_meta()
  meta.seq = meta.seq + 1
  meta.removed[#meta.removed + 1] = { name = name, uid = person.uid, mail = mail, seq = meta.seq, at = seconds() }
  while #meta.removed > 200 do meta.trimmed = table.remove(meta.removed, 1).seq end
  ok, why, message = self.data:save("meta", meta)
  if not ok then return nil, why, message end
  self.people:delete(name)
  uninvite(self, name)
  self:journal(actor, "removed " .. name .. ", mail: " .. mail)
  return true
end

--- true and the member when the password is right. For web pages on this computer.
function Db:check(name, password, address)
  local wrong = "Wrong name or password."
  if type(name) ~= "string" or type(password) ~= "string" or #password > 128 then return nil, "denied", wrong end
  name = name:lower()
  local allowed, wait = self.attempts:take(tostring(address or "") .. " " .. name:sub(1, 16))
  if not allowed then return nil, "rate_limited", "Too many attempts. Wait " .. wait .. "s." end
  local person = self:get(name)
  if person and person.state == "active" and person.verifier then
    local verifier = auth.verifier(password, crypto().fromHex(person.salt), person.iterations)
    if verifier and crypto().equals(verifier, crypto().fromHex(person.verifier)) then return person end
  end
  return nil, "denied", wrong
end

---------------------------------------------------------------------------- invitations
local function live(list)
  local time = seconds()
  for key, entry in pairs(list) do
    if entry.expires <= time then list[key] = nil end
  end
  return list
end

local function size(list)
  local n = 0
  for _ in pairs(list) do n = n + 1 end
  return n
end

--- A single-use code, good for 7 days. options: {name? (reserved for them), roles?, services?, number?}.
function Db:invite(options, who)
  options = options or {}
  local invites = live(self.data:load("invites") or {})
  if size(invites) >= 100 then return nil, "limit", "too many invitations are waiting" end
  if options.name then
    local person = self.people:load(options.name)
    if not person then
      local made, why, message = self:add({ name = options.name, roles = options.roles,
        services = options.services, number = options.number }, who)
      if not made then return nil, why, message end
    elseif person.state ~= "invited" then
      return nil, "exists", "That name is taken."
    else
      -- A code for this name sets its password: only for somebody who may manage the account.
      local may, why, message = mayManage(self, who, person)
      if not may then return nil, why, message end
    end
  end
  local list, why, message = roleList(options.roles)
  if not list then return nil, why, message end
  local text = code(10)
  invites[digest(text)] = { name = options.name, roles = list, services = serviceSet(options.services),
    expires = seconds() + members.INVITE_SECONDS, tries = 0 }
  local ok
  ok, why, message = self.data:save("invites", invites)
  if not ok then return nil, why, message end
  self:journal(who, "made an invitation" .. (options.name and (" for " .. options.name) or ""))
  return text
end

--- The waiting invitations {key, name?, roles, expires}, and taking one back.
function Db:invites()
  local out = {}
  for key, entry in pairs(live(self.data:load("invites") or {})) do
    out[#out + 1] = { key = key, name = entry.name, roles = entry.roles, expires = entry.expires }
  end
  table.sort(out, function(a, b) return a.expires < b.expires end)
  return out
end

function Db:revoke(key, who)
  local invites = live(self.data:load("invites") or {})
  if not invites[key] then return nil, "not_found", "no such invitation" end
  invites[key] = nil
  local ok, why, message = self.data:save("invites", invites)
  if not ok then return nil, why, message end
  self:journal(who, "took back an invitation")
  return true
end

local function guess(self, address)
  if not self.guesses:take(tostring(address or "console")) or not self.allGuesses:take("all") then
    return nil, "rate_limited", "Too many tries. Wait a few minutes."
  end
  return true
end

--- The invitation behind a code, or nil. A wrong code counts against the address.
function Db:invitation(text, address)
  local invites = live(self.data:load("invites") or {})
  local entry = invites[digest(members.cleanCode(text))]
  if entry then return entry, invites end
  local ok, why, message = guess(self, address)
  if not ok then return nil, why, message end
  return nil, "denied", "That invitation is not valid (any more)."
end

--- Use an invitation: the person picks a name (unless it was reserved) and a password.
function Db:accept(text, name, password, address, display)
  local entry, invites, message = self:invitation(text, address)
  if not entry then return nil, invites, message end
  local key = digest(members.cleanCode(text))
  local person, why
  name = entry.name or (type(name) == "string" and name:lower())
  local waiting = entry.name and self:get(entry.name)
  if entry.name and not (waiting and waiting.state == "invited") then
    why, message = "denied", "That invitation is not valid (any more)."
  elseif entry.name then
    person, why, message = self:setPassword(entry.name, password, entry.name)
    if person and display and display ~= "" then
      person.display = cleanDisplay(display, person.display)
      person = self:_save(person, entry.name, "joined by invitation")
    end
  elseif type(password) ~= "string" or #password < 6 or #password > 128 then
    why, message = "invalid", "The password needs 6 to 128 characters."
  elseif self.people:load(name or "") then
    why, message = "exists", "That name is taken."
  else
    person, why, message = self:add({ name = name, password = password, display = display, roles = entry.roles,
      services = entry.services }, name)
  end
  if person then
    invites[key] = nil
    ---@cast invites table
    for other, one in pairs(invites) do
      if one.name == person.name then invites[other] = nil end
    end
  else
    entry.tries = entry.tries + 1
    if entry.tries >= members.TRIES then invites[key] = nil end
  end
  self.data:save("invites", invites)
  if not person then return nil, why, message end
  return person
end

--- Sign up without an invitation, when the owner switched that on.
function Db:signup(name, password, address, display)
  if not self.config.open then return nil, "denied", "Sign-up is by invitation here." end
  if not self.signups:take(tostring(address)) then
    return nil, "rate_limited", "Too many new accounts from your computer."
  end
  name = type(name) == "string" and name:lower()
  if self.people:load(name or "") then return nil, "exists", "That name is taken." end
  if type(password) ~= "string" then return nil, "invalid", "The password needs 6 to 128 characters." end
  return self:add({ name = name, password = password, display = display, roles = { "member" } }, name)
end

---------------------------------------------------------------------------- service keys
--- A code a service types in to join: single use, 10 minutes. preset and seconds are for a program on this
-- computer which hands a code it was given itself to the other computer (the demonstration).
function Db:joinCode(service, who, preset, seconds_)
  if not PROOF[service] then return nil, "invalid", "services: " .. table.concat(members.SERVICES, " ") end
  local codes = live(self.data:load("codes") or {})
  local text = preset and members.cleanCode(preset) or code(8)
  if #text < 8 then return nil, "invalid", "a join code has 8 characters or more" end
  codes[digest(text)] = { service = service, expires = seconds() + (seconds_ or members.CODE_SECONDS), tries = 0 }
  local ok, why, message = self.data:save("codes", codes)
  if not ok then return nil, why, message end
  self:journal(who, "made a join code for " .. service)
  return text
end

--- The service keys: {[id] = {service, key, from, added}}.
function Db:keys()
  return self.data:load("keys") or {}
end

function Db:addKey(service, key, from)
  local keys = self:keys()
  if size(keys) >= 32 then return nil, "limit", "too many service keys; remove one" end
  local id = randomHex(8)
  keys[id] = { service = service, key = key, from = from, added = seconds() }
  local ok, why, message = self.data:save("keys", keys)
  if not ok then return nil, why, message end
  self:journal(from, "joined as " .. service .. " service")
  return id
end

function Db:dropKey(id, who)
  local keys = self:keys()
  if not keys[id] then return nil, "not_found", "no such key" end
  keys[id] = nil
  local ok, why, message = self.data:save("keys", keys)
  if not ok then return nil, why, message end
  self:journal(who, "removed service key " .. id)
  return true
end

---------------------------------------------------------------------------- the protocol
local function signedText(host, op, time, body)
  return table.concat({ members.PREFIX, host, op, ("%.0f"):format(time), body }, "\n")
end

local function failure(why, message) return { ok = false, code = why, message = message } end

local function verified(key, text, signature)
  local public, sig = crypto().fromHex(key or ""), crypto().fromHex(signature or "")
  return public ~= nil and sig ~= nil and #public == 32 and #sig == 64
    and crypto().ed25519Verify(public, text, sig) == true
end

function Db:_secret()
  local secret = self.data:load("secret")
  if not secret then
    secret = randomHex(32)
    self.data:save("secret", secret)
  end
  return secret
end

-- May this member use this service now?
local function allowed(person, service)
  return person ~= nil and person.state == "active" and person.services[service] == true and person.verifier ~= nil
end

local operations = {}

function operations.challenge(self, key, body)
  local name = body.account
  if type(name) ~= "string" or #name > 64 then return failure("invalid", "bad account") end
  local person = self:get(name)
  if not allowed(person, key.service) then
    -- A stable made-up salt, so that names cannot be probed.
    local made = hex(crypto().hmacSha256(crypto().fromHex(self:_secret()), name)):sub(1, 32)
    return { ok = true, salt = made, iterations = self.config.iterations }
  end
  return { ok = true, salt = person.salt, iterations = person.iterations }
end

-- The account a login proof names: mail signs in with the whole address, everything else with the name.
local function proofAccount(service, serverName, name)
  return service == "mail" and (name .. "@" .. serverName) or name
end

-- The member's password, or one of a phone's own for this service (trunkline.setup).
local function proven(person, service, body, name)
  local account = proofAccount(service, body.server, name)
  local function matches(verifier)
    return auth.check(verifier, PROOF[service], body.server, account, body.nonce, body.proof)
  end
  if matches(person.verifier) then return true end
  for _, device in ipairs(person.devices or {}) do
    if device[service] and matches(device[service]) then return true end
  end
  return false
end

function operations.verify(self, key, body)
  local name = body.account
  if type(name) ~= "string" or #name > 64 or type(body.server) ~= "string" or #body.server > 253
      or type(body.nonce) ~= "string" or #body.nonce > 128 or type(body.proof) ~= "string" then
    return failure("invalid", "bad request")
  end
  local bucket = key.service .. " " .. name
  local person = self:get(name)
  if not self.failures:take(bucket) then return failure("rate_limited", "too many failed logins, wait a minute") end
  if not allowed(person, key.service) or not proven(person, key.service, body, name) then
    return failure("denied", "wrong name or password")
  end
  -- A good login costs nothing.
  local tokens = self.failures.buckets[bucket]
  if tokens then tokens.tokens = tokens.tokens + 1 end
  return { ok = true, name = person.name, uid = person.uid, display = person.display, tag = person.tag,
    since = person.created,
    roles = json.array(person.roles), number = person.number }
end

-- What one service needs to know about one person. Nothing secret is here.
local function view(person, service)
  local out = { name = person.name, uid = person.uid, on = allowed(person, service),
    has = person.services[service] == true }
  if out.has then
    out.display, out.tag = person.display, person.tag
    if service == "web" then out.since = person.created end
    if service == "phone" then out.number = person.number end
    if service == "web" then out.roles = json.array(person.roles) end
  end
  return out
end

function operations.list(self, key, body)
  local since = tonumber(body.since) or 0
  local meta = self:_meta()
  local full = since <= 0 or since > meta.seq or since < meta.trimmed
  local people, removed = {}, {}
  for _, person in ipairs(self:list()) do
    if full or person.seq > since then people[#people + 1] = view(person, key.service) end ---@diagnostic disable-line: undefined-field
  end
  for _, gone in ipairs(meta.removed) do
    if gone.seq > since and not self.people:load(gone.name) then
      removed[#removed + 1] = { name = gone.name, uid = gone.uid,
        mail = key.service == "mail" and gone.mail or nil }
    end
  end
  return { ok = true, seq = meta.seq, full = full, domain = self.config.domain, people = json.array(people),
    removed = json.array(removed) }
end

--- Answer one request of a service: {id, op, time, body (JSON text), sig}. A join carries the new key in its
-- body instead of an id.
function Db:handle(request, address)
  if type(request) ~= "table" or type(request.op) ~= "string" or type(request.body) ~= "string"
      or type(request.time) ~= "number" or type(request.sig) ~= "string" or #request.body > 4096 then
    return failure("invalid", "bad request")
  end
  local body = json.decode(request.body, 4096)
  if type(body) ~= "table" then return failure("invalid", "bad request") end
  if math.abs(request.time - seconds()) > 60 then return failure("expired", "that request is too old") end
  local text = signedText(self.config.host, request.op, request.time, request.body)
  if request.op == "join" then
    local ok, why, message = guess(self, address)
    if not ok then return failure(why, message) end
    local codes = live(self.data:load("codes") or {})
    local at = digest(members.cleanCode(body.code))
    local entry = codes[at]
    if not entry or entry.service ~= body.service then return failure("code", "that code is not valid") end
    if type(body.key) ~= "string" or not verified(body.key, text, request.sig) then
      return failure("denied", "bad signature")
    end
    codes[at] = nil
    self.data:save("codes", codes)
    local id
    id, why, message = self:addKey(entry.service, body.key, address)
    if not id then return failure(why, message) end
    return { ok = true, id = id, domain = self.config.domain }
  end
  local key = type(request.id) == "string" and self:keys()[request.id]
  if not key or not verified(key.key, text, request.sig) then return failure("denied", "unknown service key") end
  if not self.requests:take(request.id) then return failure("rate_limited", "too many requests") end
  local operation = operations[request.op]
  if not operation then return failure("invalid", "unknown request") end
  -- A key speaks only for its own kind of service.
  if body.service ~= nil and body.service ~= key.service then
    return failure("denied", "this key is for " .. key.service)
  end
  return operation(self, key, body)
end

--- Serve the members port on a net scheduler with the site's certificate. Returns the server, or nil, code, message.
function members.serve(db, scheduler, log)
  local secure = require("trunkline.secure")
  local config = db.config
  local cert, why, message = secure.loadCert(config.host)
  if not cert then return nil, why, message end
  return net.serve(config.port, function(conn)
    local current = secure.loadCert(config.host)
    if not current or not secure.wrapServer(conn, current, 10) then return end
    local line = conn:readLine(10, 8192)
    if not line then return end
    local handled, reply = pcall(db.handle, db, json.decode(line, 8192), conn.remoteAddress)
    if not handled then
      if log then log(tostring(reply)) end
      reply = failure("unreachable", "the members server could not do that")
    end
    conn:send((json.encode(reply) or "{}") .. "\n", 30)
  end, { scheduler = scheduler, maxClients = 8, idleTimeout = 15 })
end

---------------------------------------------------------------------------- a service's side
local Client = {}
Client.__index = Client

local function clientPath(service) return members.DIR .. "/" .. service end

local function exchange(host, port, request)
  local secure = require("trunkline.secure")
  local away = "the members server " .. host .. " is not answering"
  local conn = secure.connect(host, port, 8)
  if not conn then return nil, "unreachable", away end
  local reply
  if conn:send(json.encode(request) .. "\n", 8) then
    local line = conn:readLine(15, MAX_REPLY)
    reply = line and json.decode(line, MAX_REPLY)
  end
  conn:close()
  if type(reply) ~= "table" then return nil, "unreachable", away end
  if not reply.ok then return nil, tostring(reply.code), tostring(reply.message) end
  return reply
end

local function signedRequest(host, seed, id, op, body)
  local text, time = json.encode(body), seconds()
  if next(body) == nil then text = "{}" end
  return { id = id, op = op, time = time, body = text,
    sig = hex(crypto().ed25519Sign(crypto().fromHex(seed), signedText(host, op, time, text))) }
end

function Client:_call(op, body)
  body.service = self.service
  return exchange(self.host, self.port, signedRequest(self.host, self.seed, self.id, op, body))
end

function Client:challenge(name)
  return self:_call("challenge", { account = name })
end

--- The member {name, uid, display, roles, tag, number} when the proof is right.
function Client:verify(name, serverName, nonce, proof)
  return self:_call("verify", { account = name, server = serverName, nonce = nonce, proof = proof })
end

--- For a service which was given the password itself, such as a web form over https.
function Client:check(name, password)
  if type(name) ~= "string" or type(password) ~= "string" or #password > 128 then
    return nil, "denied", "Wrong name or password."
  end
  name = name:lower()
  local challenge, why, message = self:challenge(name)
  if not challenge then return nil, why, message end
  local nonce = auth.nonce()
  local proof = auth.respond(password, challenge.salt, challenge.iterations, PROOF[self.service], self.domain,
    proofAccount(self.service, self.domain, name), nonce)
  if not proof then return nil, "denied", "Wrong name or password." end
  return self:verify(name, self.domain, nonce, proof)
end

local function settings(client)
  return { service = client.service, domain = client.domain, host = client.host, port = client.port,
    id = client.id, seed = client.seed, seq = client.seq, people = client.people, gone = client.gone }
end

-- Names seen to leave, kept so that what an older program stored by name is not given to a successor.
local function remember(client, name)
  client.gone = client.gone or {}
  client.gone[name] = seconds()
  local count, oldest = 0, nil
  for other, at in pairs(client.gone) do
    count = count + 1
    if other ~= name and (not oldest or at < client.gone[oldest]) then oldest = other end
  end
  if count > members.MAX_GONE and oldest then client.gone[oldest] = nil end
end

--- Whether an account of this name was seen to be removed or given to somebody else.
function Client:wasRemoved(name)
  return self.gone ~= nil and self.gone[name] ~= nil
end

function Client:save()
  return store.writeTable(clientPath(self.service), settings(self))
end

--- Ask what changed. Returns the removed people {name, mail?}, or nil, code, message.
function Client:sync()
  local reply, why, message = self:_call("list", { since = self.seq })
  if not reply then return nil, why, message end
  local removed = reply.removed or {}
  local changed = #removed > 0 or reply.seq ~= self.seq
  -- A name which is somebody else's since the last answer.
  for _, person in ipairs(reply.people) do
    local before = self.people[person.name]
    if before and before.uid and person.uid and before.uid ~= person.uid then remember(self, person.name) end
  end
  if reply.full then
    local seen = {}
    for _, person in ipairs(reply.people) do seen[person.name] = true end
    for name in pairs(self.people) do
      if not seen[name] then removed[#removed + 1] = { name = name, mail = "keep" } end
    end
    local old = self.people
    self.people = {}
    for _, person in ipairs(reply.people) do
      local before = old[person.name]
      if before and before.tag == person.tag then person.salt, person.iterations = before.salt, before.iterations end
      self.people[person.name] = person
    end
  else
    for _, person in ipairs(reply.people) do
      local before = self.people[person.name]
      if before and before.tag == person.tag then person.salt, person.iterations = before.salt, before.iterations end
      self.people[person.name] = person
    end
  end
  for _, gone in ipairs(removed) do
    self.people[gone.name] = nil
    remember(self, gone.name)
  end
  self.seq, self.synced = reply.seq, os.clock()
  if changed then self:save() end
  return removed
end

--- The cached entry {name, uid?, on, has, display, tag, number?, roles?} of a member, or nil. uid is missing
-- from a members server older than this.
function Client:person(name)
  return type(name) == "string" and self.people[name:lower()] or nil
end

--- Keep in step for ever; call changed(removed) after each answer. For a scheduler or parallel task.
function Client:watch(changed)
  while true do
    local removed = self:sync()
    if removed and changed then changed(removed) end
    sleep(members.SYNC_SECONDS)
  end
end

--- This computer's membership for one kind of service, or nil when it has not joined.
function members.client(service)
  local data = store.readTable(clientPath(service), {})
  if not data or type(data.host) ~= "string" or type(data.seed) ~= "string" then return nil end
  data.people, data.seq, data.gone = data.people or {}, data.seq or 0, data.gone or {}
  return setmetatable(data, Client)
end

local function hostsFor(text)
  local dns = require("trunkline.dns")
  local name = dns.parseName(text or "")
  if not name or not name:find(".", 1, true) then return nil end
  if select(2, name:gsub("%.", "")) >= 2 then return { name } end
  return { "members." .. name, name }
end

--- Make these the accounts of every program on this computer (trunkline.accounts).
local function use(path)
  return require("trunkline.accounts").configure("accounts.members", path or "/pkg/members/?.lua")
end

--- Join the members of a domain with a code from 'membersd code <service>'.
function members.join(service, domain, joinCode)
  if not PROOF[service] then return nil, "invalid", "unknown service" end
  local hosts = hostsFor(domain)
  if not hosts then return nil, "invalid", "give a domain like acme.craft" end
  local seed, public = crypto().ed25519KeyPair()
  seed, public = hex(seed), hex(public)
  local why, message
  for _, host in ipairs(hosts) do
    local request = signedRequest(host, seed, nil, "join",
      { service = service, code = members.cleanCode(joinCode), key = public })
    local reply
    reply, why, message = exchange(host, members.PORT, request)
    if reply then
      local client = setmetatable({ service = service, domain = reply.domain, host = host, port = members.PORT,
        id = reply.id, seed = seed, seq = 0, people = {}, gone = {} }, Client)
      local ok
      ok, why, message = client:save()
      if not ok then return nil, why, message end
      use()
      return client
    end
    if why ~= "unreachable" then break end
  end
  return nil, why, message
end

--- Join a service on the computer which keeps the members itself; no code is needed there.
function members.joinLocal(service, config)
  if not PROOF[service] then return nil, "invalid", "unknown service" end
  local db = members.open(config)
  local old = members.client(service)
  if old and old.host == config.host and db:keys()[old.id] then return old end
  local seed, public = crypto().ed25519KeyPair()
  local id, why, message = db:addKey(service, hex(public), "this computer")
  if not id then return nil, why, message end
  local client = setmetatable({ service = service, domain = config.domain, host = config.host, port = config.port,
    id = id, seed = hex(seed), seq = 0, people = {}, gone = {} }, Client)
  local ok
  ok, why, message = client:save()
  if not ok then return nil, why, message end
  use()
  return client
end

function members.leave(service)
  fs.delete(clientPath(service))
  return true
end

--- The '<program> members ...' command of a service. Returns the client after a join.
function members.command(service, program, argv)
  local what = argv[2]
  if what == "join" and argv[3] and argv[4] then
    local client, why, message = members.join(service, argv[3], table.concat(argv, "", 4))
    if not client then
      printError("Could not join: " .. tostring(message))
      print("Ask for a new code: membersd code " .. service)
      return nil, why, message
    end
    print("Joined " .. client.domain .. ".")
    print("Restart " .. program .. " if it is running.")
    return client
  elseif what == "leave" then
    members.leave(service)
    print("Left. Only local accounts now.")
  else
    local client = members.client(service)
    print(client and ("Members of " .. client.domain) or "Not joined to any members.")
    print(program .. " members join <domain> <code>")
    print(program .. " members leave")
  end
end

---------------------------------------------------------------------------- web sites
local Site = {}
Site.__index = Site

--- How a web application signs members in: from the store when membersd keeps them on this computer, else
-- with the key 'webd members join' got. options: {host = this site's own name, needed for "Sign in with"}.
function members.site(options)
  options = options or {}
  local self = setmetatable({ host = options.host and options.host:lower() }, Site)
  local config = members.loadConfig()
  if config then
    self.db, self.domain = members.open(config), config.domain
  else
    self.client = members.client("web")
    self.domain = self.client and self.client.domain
  end
  return self
end

local function webPerson(person)
  return { name = person.name, uid = person.uid, display = person.display, roles = person.roles, tag = person.tag,
    since = person.since or person.created }
end

--- The member {name, uid, display, roles} when the password is right.
function Site:check(name, password, address)
  if self.db then
    local person, why, message = self.db:check(name, password, address)
    if not person or not person.services.web then return nil, why or "denied", message or "Wrong name or password." end
    return webPerson(person)
  end
  if not self.client then return nil, "not_found", "Members are not set up here." end
  local reply, why, message = self.client:check(name, password)
  if not reply then return nil, why, message end
  return webPerson(reply)
end

--- The member as they are now, or nil when suspended, removed, or nothing is known for a minute.
function Site:active(name)
  if self.db then
    local person = self.db:get(name)
    if person and person.state == "active" and person.services.web then return webPerson(person) end
    return nil
  end
  if not self.client then return nil end
  if not self.client.synced or os.clock() - self.client.synced > members.SYNC_SECONDS then self.client:sync() end
  if not self.client.synced or os.clock() - self.client.synced > members.STALE_SECONDS then return nil end
  local person = self.client:person(name)
  if person and person.on then return webPerson(person) end
end

--- The uid of the member who has this name now, or nil.
function Site:uid(name)
  if type(name) ~= "string" then return nil end
  if self.db then
    local person = self.db:get(name:lower())
    return person and person.uid
  end
  if not self.client then return nil end
  if not self.client.synced then self.client:sync() end
  local person = self.client:person(name)
  return person and person.uid
end

--- Whether an account of this name is on record as removed.
function Site:wasRemoved(name)
  if self.db then return self.db:wasRemoved(name) end
  return self.client ~= nil and self.client:wasRemoved(name)
end

local function sessions()
  return require("trunkline.web").sessions({ name = "msid" })
end

--- Sign a member in on this visitor's session (after check or accept).
function Site:signIn(request, response, person)
  local store_ = sessions()
  local session = store_:renew(store_:get(request, response), request, response)
  session.data.name, session.data.tag, session.data.uid = person.name, person.tag, person.uid
  return session
end

function Site:signOut(request, response)
  sessions():destroy(request, response)
end

--- The signed-in member of this visit, or nil. Checked every time, so a suspension ends it.
function Site:user(request, response)
  local session = sessions():get(request, response)
  local data = session.data
  if data.foreign then return data.foreign, session end
  if not data.name then return nil, session end
  local person = self:active(data.name)
  if not person or (data.tag and person.tag ~= data.tag) or (data.uid and person.uid ~= data.uid) then
    data.name, data.tag, data.uid = nil, nil, nil
    return nil, session
  end
  return person, session
end

--- Whether a name is a member's, suspended ones included. True too while this computer has not yet heard from
-- the members server, since nothing is known then.
function Site:taken(name)
  if self.db then return self.db:get(name) ~= nil end
  if not self.client then return false end
  if not self.client.synced then self.client:sync() end
  return not self.client.synced or self.client:person(name) ~= nil
end

---------------------------------------------------------------------------- "Sign in with <domain>"
local function validBack(path)
  return type(path) == "string" and #path <= 200 and path:sub(1, 1) == "/" and path:sub(1, 2) ~= "//"
    and not path:find("[%z\1-\32\\#\127]")
end
members.validBack = validBack

--- Where to send a visitor to sign in with another domain's members. options: host (their members host),
-- back (the path here to return to).
function Site:signInUrl(request, response, options)
  assert(self.host, "members.site{host = ...} is needed")
  assert(validBack(options.back or "/"), "back is a path on this site")
  local http = require("trunkline.http")
  local session = sessions():get(request, response)
  session.data.nonce = { value = auth.nonce(), from = options.host }
  return "https://" .. options.host .. "/signin?site=" .. http.urlencode(self.host) .. "&nonce="
    .. session.data.nonce.value .. "&back=" .. http.urlencode(options.back or "/")
end

--- On the page named by back: check the signed token in ?signin= and sign the visitor in. Returns
-- {name = "ada@acme.craft", uid?, domain, foreign = true}. The token works once, here, for this visitor.
function Site:accept(request, response)
  assert(self.host, "members.site{host = ...} is needed")
  local secure = require("trunkline.secure")
  local token = request.query and request.query.signin
  local session = sessions():get(request, response)
  local asked = session.data.nonce
  if type(token) ~= "string" or not asked then return nil, "invalid", "not a sign-in" end
  local payload, issuer, message = secure.verifySigned(token, "login")
  if not payload then return nil, issuer, message end
  local domain = secure.domainOf(asked.from)
  local sub = type(payload.sub) == "string" and payload.sub or ""
  if issuer ~= asked.from or payload.aud ~= self.host or payload.nonce ~= asked.value
      or sub:sub(-#domain - 1) ~= "@" .. domain then
    return nil, "untrusted", "that sign-in was not for this visit"
  end
  session.data.nonce = nil
  local store_ = sessions()
  session = store_:renew(session, request, response)
  local person = { name = sub, uid = ids.isUid(payload.uid) and payload.uid or nil, display = sub, domain = domain,
    foreign = true, roles = {} }
  session.data.name, session.data.foreign = nil, person
  return person
end

--- Local accounts and members behind one object with the interface of web.users. A local account wins.
function members.users(dir, options)
  local web = require("trunkline.web")
  local own = web.users(dir, options)
  local site = members.site()
  local users = {}
  local function isMember(name)
    if type(name) ~= "string" then return false end
    if site.db then return site.db:get(name:lower()) ~= nil end
    if site.client then
      if not site.client.synced then site.client:sync() end
      return site.client:person(name) ~= nil
    end
    return false
  end
  function users:exists(name) return own:exists(name) or isMember(name) end
  function users:uid(name)
    if own:exists(name) then return own:uid(name) end
    return site:uid(name)
  end
  function users:wasRemoved(name)
    return own:wasRemoved(name) or ((site.db or site.client) and site:wasRemoved(name)) or false
  end
  function users:register(name, password)
    if not own:exists(name) and isMember(name) then return nil, "exists", "That name is taken." end
    return own:register(name, password)
  end
  function users:check(name, password)
    if own:exists(name) or not (site.db or site.client) then return own:check(name, password) end
    local person, why, message = site:check(name, password)
    if not person then return nil, why, message end
    return true
  end
  function users:remove(name) return own:remove(name) end
  return users
end

--- One of the pages of the members application: "signin", "join" or "account". In a secure webd
-- site, app/signin.lua holds: return require("accounts.members").page("signin")
function members.page(name)
  return require("accounts.memberpages")[name]
end

--- Whether a site's folder is a trunkline.app site, which signs members in at its own /signin.
function members.ownSignIn(root)
  local site = store.read(fs.combine(root, "app", "_site.lua"))
  return site ~= nil and site:find("trunkline.app", 1, true) ~= nil
end

--- The address where an invitation code is typed; nil when this computer's webd serves no join page for it.
--- Without webd, membersd serves the page itself.
function members.joinLink(config, code)
  local web = fs.exists("/etc/webd.cfg") and store.readTable("/etc/webd.cfg", {})
  if web then
    local site = web.sites and web.sites[config.host]
    if type(site) ~= "table" or not fs.exists(fs.combine(site.root or "/www", "app/join.lua")) then return nil end
  end
  return "https://" .. config.host .. "/join?code=" .. code
end

--- Write the application files into a site's directory.
function members.mount(root)
  -- These pages would take over such a site's /signin, and it could not tell who signed in: each keeps its
  -- own session.
  if members.ownSignIn(root) then
    return nil, "exists", root .. " signs members in itself (trunkline.app); no pages were added"
  end
  local made = {}
  for _, name in ipairs({ "signin", "join", "account" }) do
    local path = fs.combine(root, "app", name .. ".lua")
    local call = 'return require("accounts.members").page("' .. name .. '")\n'
    local text = 'package.path = "/pkg/members/?.lua;" .. package.path\n' .. call
    local there = fs.exists(path) and store.read(path)
    -- What the mod wrote when accounts were a part of it is replaced.
    if not there or there == 'return require("trunkline.members").page("' .. name .. '")\n' then
      local ok, why, message = store.writeAtomic(path, text)
      if not ok then return nil, why, message end
      made[#made + 1] = "/" .. path
    elseif there ~= text then
      return nil, "exists", "/" .. path .. " is already something else"
    end
  end
  return made
end

return members
