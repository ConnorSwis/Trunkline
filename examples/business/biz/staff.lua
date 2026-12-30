-- Trunkline: what the business programs (bank, shop, isp) share: simple pages, the journal of what staff did,
-- the owner's desk with its own sign-in, and a short guided setup. docs/BUSINESS.md.
local http = require("trunkline.http")
local web = require("trunkline.web")
local store = require("trunkline.store")
local limit = require("trunkline.limit")
local layout = require("trunkline.layout")

local staff = {}

local e = http.escapeHtml
staff.e = e

---------------------------------------------------------------------------- pages
-- staff.frame() puts the foot of the shared layout under every page which started here.
function staff.page(response, title, ...)
  response.framed = true
  response:write(layout.top(title, staff.site), ...)
end

--- Wrap a program's handlers so that its pages end in the shared foot: the related sites and who is signed in.
function staff.frame(handlers, site, extra, who)
  staff.site = site
  for path, work in pairs(handlers) do
    handlers[path] = function(request, response)
      local result = work(request, response)
      if response.framed and result == nil then
        response.framed = nil
        response:write(layout.bottom(request.host, extra, who and who(request, response)))
      end
      return result
    end
  end
  return handlers
end

---------------------------------------------------------------------------- the owner's desk elsewhere
--- The host of the owner's desk this computer has joined ('desk join'), or nil.
function staff.deskHost()
  local saved = require("ownerdesk.deskremote").settings()
  return saved and saved.host
end

--- When there is a desk, the program's own staff pages only point there. true when they did.
function staff.elsewhere(response)
  local host = staff.deskHost()
  if not host then return false end
  staff.page(response, "Staff work", "<p>Staff and owner work is done at the owner's desk.</p>",
    staff.link("https://" .. host .. "/desk", "Open the desk"), staff.link("/", "Back"))
  return true
end

--- Offer a section (docs/DESK.md) to the desk on this computer while the program runs: trunkline/desk/<name>.lua
-- hands it out.
function staff.publish(name, section)
  local all = rawget(_G, "trunkline_desk") or {}
  all[name] = section
  rawset(_G, "trunkline_desk", all)
end

--- What trunkline/desk/<name>.lua returns: the running program's section, a word that it is not running, or nil
-- when this computer has no such program.
function staff.section(env, name, title, settings)
  local all = rawget(_G, "trunkline_desk")
  if all and all[name] then return all[name] end
  if not fs.exists(settings) then return nil end
  return env.desk.section({ id = name, title = title,
    view = function() return { notes = { "The " .. name .. " program is not running on this computer." } } end })
end

--- Run a program's scheduler; its section is taken back when it stops, however it stops.
function staff.run(name, scheduler)
  local ok, problem = pcall(scheduler.run, scheduler)
  staff.publish(name, nil)
  if not ok then error(problem, 0) end
end

function staff.hidden(name, value)
  return '<input type="hidden" name="' .. name .. '" value="' .. e(tostring(value)) .. '">'
end

function staff.form(action, token, button, ...)
  return table.concat({ '<form method="post" action="', action, '">', staff.hidden("_token", token), ... })
    .. '<input type="submit" value="' .. e(button) .. '"></form>'
end

function staff.input(label, name, kind, value)
  return "<p>" .. e(label) .. ' <input name="' .. name .. '" type="' .. (kind or "text") .. '"'
    .. (value ~= nil and ' value="' .. e(tostring(value)) .. '"' or "") .. "></p>"
end

function staff.link(href, text)
  return '<p><a href="' .. e(href) .. '">' .. e(text) .. "</a></p>"
end

function staff.note(text)
  return layout.note(text)
end

--- A whole number from a form field, or nil.
function staff.whole(text, least, most)
  local n = tonumber(text)
  if not n or n % 1 ~= 0 or n < (least or 1) or n > (most or 1000000) then return nil end
  return n
end

function staff.ago(at)
  local minutes = math.max(0, math.floor((os.epoch("utc") - at) / 60000))
  if minutes < 60 then return minutes .. " min ago" end
  if minutes < 1440 then return math.floor(minutes / 60) .. " h ago" end
  local days = math.floor(minutes / 1440)
  return days == 1 and "1 day ago" or days .. " days ago"
end

---------------------------------------------------------------------------- the journal of actions
-- One line per action: when, who, what. No passwords go here.
local KEEP_BYTES = 65536

function staff.log(path, who, what)
  if fs.exists(path) and fs.getSize(path) > KEEP_BYTES then
    fs.delete(path .. ".old")
    -- CC refuses to move "x" straight to "x.old", so go by way of another name.
    local step = fs.combine(fs.getDir(path), ".rotate")
    fs.delete(step)
    fs.move(path, step)
    fs.move(step, path .. ".old")
  end
  local file = fs.open(path, "a")
  if not file then return end
  file.write(textutils.serialiseJSON({ at = os.epoch("utc"), by = tostring(who), what = tostring(what):sub(1, 200) })
    .. "\n")
  file.close()
end

--- The newest `count` actions, newest first.
function staff.actions(path, count)
  local lines = {}
  for line in (store.read(path) or ""):gmatch("[^\n]+") do lines[#lines + 1] = line end
  local out = {}
  for i = #lines, math.max(1, #lines - count + 1), -1 do
    local entry = textutils.unserialiseJSON(lines[i])
    if type(entry) == "table" then out[#out + 1] = entry end
  end
  return out
end

function staff.actionList(path, count)
  local out = {}
  for _, entry in ipairs(staff.actions(path, count or 10)) do
    out[#out + 1] = "<p>" .. e(entry.by) .. ": " .. e(entry.what) .. " (" .. staff.ago(entry.at) .. ")</p>"
  end
  return #out > 0 and table.concat(out) or "<p>Nothing yet.</p>"
end

---------------------------------------------------------------------------- guided setup
--- Ask the questions at the computer and save the answers. questions: { {key, prompt, default} }.
function staff.setup(path, title, questions)
  if not read then error("no settings file " .. path, 0) end
  print(title .. " - first start")
  print("Press Enter to keep what is in [ ].")
  local config = {}
  for _, question in ipairs(questions) do
    local answer
    repeat
      write(question[2] .. (question[3] and " [" .. question[3] .. "]" or "") .. ": ")
      answer = read()
      if answer == "" then answer = question[3] end
    until answer
    config[question[1]] = answer
  end
  assert(store.writeTable(path, config))
  print("Saved in " .. path .. ". Edit it any time.")
  return config
end

--- At the computer: give a name an account with a password, if it has none yet.
function staff.firstPassword(users, name)
  if not name or users:exists(name) or not read then return end
  print("Choose a password for " .. name .. " (6 or more letters).")
  repeat
    write("Password: ")
    local ok, _, why = users:register(name, read("*"))
    if not ok then printError(why) end
  until ok
end

---------------------------------------------------------------------------- the owner's desk
local Desk = {}
Desk.__index = Desk

--- options: dir (data folder), title, owner (account name, or nil: the desk is off), accounts (trunkline.signin:
-- members with the owner or staff role may sign in as well).
function staff.desk(options)
  local self = setmetatable({ dir = options.dir, title = options.title, owner = options.owner,
    accounts = options.accounts }, Desk)
  self.users = web.users(options.dir .. "/staff", { max = 20 })
  self.sessions = web.sessions({ name = "desk" })
  self.journal = options.dir .. "/audit"
  self.tries = limit.new(10, 60)
  return self
end

function Desk:log(who, what) staff.log(self.journal, who, what) end

local function signInPage(self, response, session, message)
  staff.page(response, self.title .. " desk", staff.note(message), staff.form("/desk", session.token, "Sign in",
    staff.input("Name", "name"), staff.input("Password", "password", "password")), staff.link("/", "Back to the site"))
end

-- Local staff first; a member counts only while they hold the owner or staff role. Either way the session ends
-- when the name has become somebody else's.
function Desk:_who(session)
  local name, uid = session.data.name, session.data.uid
  if not name then return nil end
  if not session.data.member then
    if not self.users:exists(name) or (uid and self.users:uid(name) ~= uid) then return nil end
    return { name = name, uid = uid, owner = name == self.owner }
  end
  local person = self.accounts and self.accounts:person(name, session.data.member, uid)
  if not person then return nil end
  for _, role in ipairs(person.roles) do
    if role == "owner" then return { name = name, uid = person.uid, owner = true } end
    if role == "staff" then return { name = name, uid = person.uid, owner = false } end
  end
end

--- A desk page: only signed-in staff, only over https, forms only with their token.
-- work(request, response, session, who) where who = {name, uid, owner}.
function Desk:guard(work, ownerOnly)
  return function(request, response)
    if staff.elsewhere(response) then return end
    if not self.owner then
      response.status = 404
      return staff.page(response, "Desk is off", "<p>Set an owner in the settings file at the computer.</p>")
    end
    if not request.secure then
      response.status = 403
      return staff.page(response, "Needs https", "<p>Open this page with https.</p>")
    end
    local session = self.sessions:get(request, response)
    if request.method == "POST" and not web.checkToken(session, request) then
      response.status = 403
      return staff.page(response, "Expired", "<p>That form is old. Go back and reload.</p>")
    end
    local who = self:_who(session)
    if not who then return signInPage(self, response, session) end
    if ownerOnly and not who.owner then
      response.status = 403
      return staff.page(response, "Owner only", "<p>Ask the owner to do this.</p>", staff.link("/desk", "Back"))
    end
    return work(request, response, session, who)
  end
end

--- Adds /desk (sign-in, then home(response, session, who)), /desk/out and /desk/staff to the handlers.
function Desk:mount(handlers, home)
  local inside = self:guard(function(_, response, session, who) return home(response, session, who) end)
  handlers["/desk"] = function(request, response)
    if request.method == "POST" and request.form.password and self.owner and request.secure and not staff.deskHost() then
      local session = self.sessions:get(request, response)
      if web.checkToken(session, request) then
        local name = (request.form.name or ""):lower()
        local ok, _, why
        local member
        if not self.tries:take(tostring(request.remoteAddress)) then
          why = "Too many tries. Wait a minute."
        elseif self.accounts and self.accounts.members and not self.users:exists(name) then
          member, why = self.accounts:check(name, request.form.password, request.remoteAddress, self.owner)
          ok = member ~= nil
        else
          ok, _, why = self.users:check(name, request.form.password)
        end
        if not ok then return signInPage(self, response, session, why) end
        self.sessions:renew(session, request, response)
        session.data.name, session.data.member = name, member and member.tag
        if member then session.data.uid = member.uid else session.data.uid = self.users:uid(name) end
        return response:redirect("/desk")
      end
    end
    return inside(request, response)
  end
  handlers["/desk/out"] = function(request, response)
    if request.method == "POST" then self.sessions:destroy(request, response) end
    return response:redirect("/")
  end
  handlers["/desk/staff"] = self:guard(function(request, response, session, who)
    local note
    if request.method == "POST" then
      local name = (request.form.name or ""):lower()
      if request.form.remove then
        if name ~= self.owner and self.users:exists(name) then
          self.users:remove(name)
          self:log(who.name, "removed staff " .. name)
          note = name .. " is no longer staff."
        end
      else
        local ok, _, why = self.users:register(name, request.form.password or "")
        if ok then self:log(who.name, "added staff " .. name) end
        note = ok and name .. " can sign in at /desk." or why
      end
    end
    staff.page(response, "Staff", staff.note(note))
    for _, name in ipairs(self.users.data:list()) do
      response:write("<p>", e(name), name == self.owner and " (owner)" or "", "</p>")
      if name ~= self.owner then
        response:write(staff.form("/desk/staff", session.token, "Remove " .. name, staff.hidden("name", name),
          staff.hidden("remove", "yes")))
      end
    end
    response:write("<h2>Add</h2>", staff.form("/desk/staff", session.token, "Add", staff.input("Name", "name"),
      staff.input("Password", "password", "password")), "<h2>Done lately</h2>", staff.actionList(self.journal),
      staff.link("/desk", "Back"))
  end, true)
end

--- The bottom of a desk home page.
function Desk:footer(session, who)
  return (who.owner and staff.link("/desk/staff", "Staff and journal") or "")
    .. staff.form("/desk/out", session.token, "Sign out")
end

return staff
