-- Trunkline: the owner's desk (docs/DESK.md, platform contract section 2). Every service describes a
-- "section" (figures, lists, actions); the desk shows it on https pages and full screen at the computer.
--
-- A section:
--   desk.section{ id = "bank", title = "Bank", role = "staff",      -- "staff" (and owners) or "owner"
--     view = function(ctx) return {
--       figures = { desk.figure("Held", 100) }, notes = { "A line of text." },
--       lists = { { title = "Customers", empty = "None yet.", actions = { "open" },     -- buttons under the list
--                   rows = { { id = "ada", text = "ada", note = "30 coins", actions = { "freeze" } } } } } } end,
--     actions = {
--       freeze = { label = "Freeze", confirm = "Freeze this account?", run = function(values, ctx)
--         return "Frozen." end },                       -- or: return nil, "why not"
--       open = { label = "Open account", role = "owner",
--         fields = { { name = "name", label = "Name", required = true } }, run = ... } } }
--   field: name, label, type ("text", "password", "select"), options (select), value, required, max
--   ctx: who (name or nil at the computer), role, row (the id of the row an action was pressed on),
--        member (the signed-in member of the domain, if it is one)
--
-- Sections come from trunkline/desk/<name>.lua for the names in desk.BUILTIN and the names data packs add, from
-- the descriptions of installed packages (trunkline.packages), from /etc/desk/*.lua, and from running programs
-- which call desk.publish. A file returns a section, a list of sections, or a function(env) returning either
-- (nil: not on this computer).
local store = require("trunkline.store")

local desk = {}

desk.CONFIG = "/etc/desk.cfg"
desk.DATA = "/srv/desk"
desk.EXTRA = "/etc/desk"
-- Modules which give sections when their package is installed; a name without a dot is a data pack's
-- trunkline/desk/<name>.lua.
desk.BUILTIN = { "accounts.desk", "mailer.desk", "printing.desk", "ownerdesk.web" }
desk.MAX_SECTIONS = 24 -- published by running programs

local MAX_LISTS, MAX_ROWS, MAX_FIGURES, MAX_NOTES, MAX_ACTIONS, MAX_TEXT = 12, 200, 12, 8, 32, 200
-- A longer list is shown a page at a time, with buttons to move. A page fits what another computer may send.
desk.PAGE = 50
local MAX_ALL = 5000
-- Section id and list number -> the page being shown. Every program of this computer which shows the section
-- shares it: a running bank's section is one object for all of them, and so are its buttons.
local turned = rawget(_G, "trunkline_desk_pages") or {}
rawset(_G, "trunkline_desk_pages", turned)

local function validId(id)
  return type(id) == "string" and #id >= 1 and #id <= 32 and id:match("^[%w_%-]+$") ~= nil
end
desk.validId = validId

local function text(value, max)
  if value == nil then return nil end
  return (tostring(value):gsub("[%z\1-\31\127]", " "):sub(1, max or MAX_TEXT))
end
desk.text = text

function desk.figure(label, value) return { label = label, value = value } end

--- A password to hand to someone, without letters which are read wrongly.
function desk.password()
  local letters = "abcdefghjkmnpqrstuvwxyz23456789"
  local crypto = require("trunkline.net").raw().crypto
  local bytes, out = crypto.randomBytes(10), {}
  for i = 1, 10 do
    local at = bytes:byte(i) % #letters + 1
    out[i] = letters:sub(at, at)
  end
  return table.concat(out)
end

--- A problem with a section a programmer can read.
local function check(section)
  if type(section) ~= "table" then return nil, "a section is a table" end
  if not validId(section.id) then return nil, "a section needs an id of letters, digits, _ or -" end
  if type(section.view) ~= "function" then return nil, section.id .. ": view must be a function" end
  for name, action in pairs(section.actions or {}) do
    if not validId(name) or type(action) ~= "table" or type(action.run) ~= "function" then
      return nil, section.id .. ": action " .. tostring(name) .. " needs a run function"
    end
  end
  return true
end

--- Check a section and fill in the defaults.
function desk.section(section)
  local ok, problem = check(section)
  if not ok then error(problem, 2) end
  section.title = text(section.title or section.id, 24)
  section.role = section.role == "owner" and "owner" or "staff"
  section.actions = section.actions or {}
  return section
end

---------------------------------------------------------------------------- published sections
-- Shared by the programs of this computer.
local function published()
  local all = rawget(_G, "trunkline_desk")
  if not all then
    all = {}
    rawset(_G, "trunkline_desk", all)
  end
  return all
end

--- Show a section of a running program in this computer's desk until desk.unpublish(section.id) or a reboot.
-- Publishing an id again replaces it. true, or nil, code, message (invalid, limit).
function desk.publish(section)
  local ok, problem = check(section)
  if not ok then return nil, "invalid", problem end
  local all = published()
  if not all[section.id] then
    local count = 0
    for _ in pairs(all) do count = count + 1 end
    if count >= desk.MAX_SECTIONS then return nil, "limit", "too many sections are published on this computer" end
  end
  all[section.id] = desk.section(section)
  return true
end

function desk.unpublish(id)
  published()[id] = nil
end

---------------------------------------------------------------------------- settings
--- The settings: remote (off until turned on at the computer), approvals (dangerous actions from afar are also
-- confirmed on the phone), data, title, routerPassword.
function desk.config(path)
  local config, why, message = store.readTable(path or desk.CONFIG, {})
  if not config then return nil, why, message end
  config.data = type(config.data) == "string" and config.data or desk.DATA
  config.remote = config.remote == true
  config.approvals = config.approvals == true
  return config
end

function desk.saveConfig(changes, path)
  local config, why, message = store.readTable(path or desk.CONFIG, {})
  if not config then return nil, why, message end
  for key, value in pairs(changes) do config[key] = value end
  return store.writeTable(path or desk.CONFIG, config)
end

---------------------------------------------------------------------------- the journal
local function journalPath(config) return fs.combine(config.data, "journal.log") end

function desk.journal(config, who, what)
  require("trunkline.log").open(journalPath(config), { maxBytes = 16384 })
    :write(("%d %s: %s"):format(math.floor(os.epoch("utc") / 1000), text(who or "console", 64), text(what)))
end

--- The newest entries first: {at, line}.
function desk.history(config, count)
  local lines = {}
  for line in (store.read(journalPath(config)) or ""):gmatch("[^\n]+") do lines[#lines + 1] = line end
  local out = {}
  for i = #lines, math.max(1, #lines - (count or 30) + 1), -1 do
    local at, rest = lines[i]:match("^(%d+) (.*)$")
    out[#out + 1] = { at = tonumber(at), line = rest or lines[i] }
  end
  return out
end

-- What an installed package's description names: the section its running program published, a word that it is not
-- running, or nil when this computer has no such program.
local function installedSection(one)
  local running = published()[one.id]
  if running then return running end
  if not fs.exists(one.settings) then return nil end
  return desk.section({ id = one.id, title = one.title,
    view = function() return { notes = { "The " .. one.id .. " program is not running on this computer." } } end })
end

---------------------------------------------------------------------------- the desk
local Desk = {}
Desk.__index = Desk

function Desk:add(section)
  local ok, problem = check(section)
  if not ok then return nil, "invalid", problem end
  desk.section(section)
  if self.byId[section.id] then return nil, "exists", "there is already a section " .. section.id end
  self.sections[#self.sections + 1], self.byId[section.id] = section, section
  return true
end

function Desk:_take(made, env, from)
  if type(made) == "function" then made = made(env) end
  if made == nil or made == false then return end
  local list = made.id and { made } or made
  for _, section in ipairs(list) do
    local ok, _, problem = self:add(section)
    if not ok then self.problems[#self.problems + 1] = from .. ": " .. tostring(problem) end
  end
end

--- The sections of this computer and of the computers which joined it. options: config (from desk.config()),
-- builtin = false, remote = false, extra (folder).
function desk.open(options)
  options = options or {}
  local config = options.config or assert(desk.config())
  local self = setmetatable({ config = config, sections = {}, byId = {}, problems = {} }, Desk)
  local env = { desk = desk, config = config }
  if options.builtin ~= false then
    local names = { table.unpack(desk.BUILTIN) }
    local packages = require("trunkline.packages")
    local seen = {}
    for _, name in ipairs(names) do seen[name] = true end
    local installed = packages.desks()
    for _, one in ipairs(installed) do seen[one.id] = true end
    for _, name in ipairs(packages.deskSections()) do
      if not seen[name] then names[#names + 1] = name end
    end
    for _, name in ipairs(names) do
      local found, made = pcall(require, name:find(".", 1, true) and name or "trunkline.desk." .. name)
      if found then
        local ok, problem = pcall(self._take, self, made, env, name)
        if not ok then self.problems[#self.problems + 1] = name .. ": " .. tostring(problem) end
      elseif not tostring(made):find("not found", 1, true) then
        self.problems[#self.problems + 1] = name .. ": " .. tostring(made)
      end
    end
    for _, one in ipairs(installed) do
      if not self.byId[one.id] then
        local ok, problem = pcall(function() self:_take(installedSection(one), env, one.id) end)
        if not ok then self.problems[#self.problems + 1] = one.id .. ": " .. tostring(problem) end
      end
    end
  end
  local extra = options.extra or desk.EXTRA
  if fs.isDir(extra) then
    for _, name in ipairs(fs.list(extra)) do
      if name:match("%.lua$") then
        local globals = setmetatable({ require = require, package = package }, { __index = _G })
        local chunk, problem = loadfile("/" .. fs.combine(extra, name), "t", globals)
        local ok, made = false, problem
        if chunk then ok, made = pcall(chunk) end
        if ok then ok, made = pcall(self._take, self, made, env, name) end
        if not ok then self.problems[#self.problems + 1] = name .. ": " .. tostring(made) end
      end
    end
  end
  local running, ids = published(), {}
  for id in pairs(running) do
    if not self.byId[id] then ids[#ids + 1] = id end
  end
  table.sort(ids)
  for _, id in ipairs(ids) do self:add(running[id]) end
  if options.remote ~= false and fs.exists(fs.combine(config.data, "computers")) then
    for _, section in ipairs(require("ownerdesk.deskremote").sections(config)) do self:add(section) end
  end
  return self
end

function desk.allowed(needed, role)
  return role == "owner" or (role == "staff" and needed == "staff")
end

local function strings(list, max)
  local out = {}
  for i = 1, math.min(type(list) == "table" and #list or 0, max) do out[i] = text(list[i]) end
  return out
end

--- A view made safe and bounded, with only actions which exist and which this role may use.
function desk.clean(view, actions, role, maxRows)
  view = type(view) == "table" and view or {}
  local out = { figures = {}, notes = strings(view.notes, MAX_NOTES), lists = {} }
  local function usable(list)
    local names = {}
    for i = 1, math.min(type(list) == "table" and #list or 0, MAX_ACTIONS) do
      local action = actions[list[i]]
      if action and desk.allowed(action.role, role) then names[#names + 1] = list[i] end
    end
    return names
  end
  for i = 1, math.min(type(view.figures) == "table" and #view.figures or 0, MAX_FIGURES) do
    local figure = view.figures[i]
    if type(figure) == "table" then
      out.figures[#out.figures + 1] = { label = text(figure.label, 32) or "", value = text(figure.value, 64) or "" }
    end
  end
  for i = 1, math.min(type(view.lists) == "table" and #view.lists or 0, MAX_LISTS) do
    local list = view.lists[i]
    if type(list) == "table" then
      local made = { title = text(list.title, 40), empty = text(list.empty, 80), rows = {},
        actions = usable(list.actions) }
      for j = 1, math.min(type(list.rows) == "table" and #list.rows or 0, maxRows or MAX_ROWS) do
        local row = list.rows[j]
        if type(row) == "table" then
          made.rows[#made.rows + 1] = { id = text(row.id, 128), text = text(row.text or row.id) or "",
            note = text(row.note), actions = usable(row.actions) }
        end
      end
      out.lists[#out.lists + 1] = made
    end
  end
  return out
end

--- The section if this role may see it.
function Desk:get(id, role)
  local section = self.byId[id]
  if section and desk.allowed(section.role, role) then return section end
end

--- The sections a role may see, in order: {id, title}.
function Desk:list(role)
  local out = {}
  for _, section in ipairs(self.sections) do
    if desk.allowed(section.role, role) then out[#out + 1] = { id = section.id, title = section.title } end
  end
  return out
end

-- The button which turns the pages of list number i. It is an ordinary action of the section, so that the
-- pages, the screen and another computer's desk all offer it.
local function turner(section, i, by)
  local name = (by > 0 and "next-" or "prev-") .. i
  local key = section.id .. " " .. i
  section.actions[name] = section.actions[name] or { label = by > 0 and "Next page" or "Previous page", quiet = true,
    run = function()
      turned[key] = math.max(1, (turned[key] or 1) + by)
      return by > 0 and "Next page." or "Previous page."
    end }
  return name
end

-- Cut long lists to the page being shown. With all, keep every row (to look for the row an action names).
local function paged(section, view, all)
  if type(view) ~= "table" or type(view.lists) ~= "table" then return view end
  local lists = {}
  for i, list in ipairs(view.lists) do
    local rows = type(list) == "table" and type(list.rows) == "table" and list.rows
    if rows and #rows > desk.PAGE then
      local key = section.id .. " " .. i
      local pages = math.ceil(#rows / desk.PAGE)
      local at = math.min(pages, turned[key] or 1)
      turned[key] = at
      local first, last = (at - 1) * desk.PAGE + 1, math.min(#rows, at * desk.PAGE)
      local actions = {}
      for _, name in ipairs(list.actions or {}) do actions[#actions + 1] = name end
      if at < pages then actions[#actions + 1] = turner(section, i, 1) end
      if at > 1 then actions[#actions + 1] = turner(section, i, -1) end
      local shown = rows
      if not all then
        shown = {}
        for j = first, last do shown[#shown + 1] = rows[j] end
      end
      list = { title = ("%s %d-%d of %d"):format(tostring(list.title or "Rows"):sub(1, 20), first, last, #rows),
        empty = list.empty, rows = shown, actions = actions }
    end
    lists[i] = list
  end
  return { figures = view.figures, notes = view.notes, lists = lists }
end

--- The cleaned view of a section, or nil, code, message. ctx: {who, role}. all: every row, not one page.
function Desk:view(id, ctx, all)
  local section = self:get(id, ctx.role)
  if not section then return nil, "not_found", "no such section" end
  local ok, made = pcall(section.view, ctx)
  if not ok then return nil, "invalid", "This section failed: " .. text(made) end
  made = paged(section, made, all)
  local actions = {}
  for name, action in pairs(section.actions) do
    actions[name] = { role = action.role or section.role }
  end
  return desk.clean(made, actions, ctx.role, all and MAX_ALL or nil)
end

local function offered(view, name, row)
  for _, list in ipairs(view.lists) do
    if row == nil then
      for _, action in ipairs(list.actions) do
        if action == name then return true end
      end
    else
      for _, entry in ipairs(list.rows) do
        if entry.id == row then
          for _, action in ipairs(entry.actions) do
            if action == name then return true end
          end
        end
      end
    end
  end
  return false
end

--- The values of an action's fields from a form, or nil, message.
function desk.values(action, form)
  local values = {}
  for _, field in ipairs(action.fields or {}) do
    local value = form[field.name]
    if value ~= nil then value = tostring(value) end
    if value and field.type ~= "password" then value = value:match("^%s*(.-)%s*$") end
    local label = field.label or field.name
    if value == "" then value = nil end
    if field.required and not value then return nil, label .. " is needed." end
    if value and #value > (field.max or MAX_TEXT) then return nil, label .. " is too long." end
    if value and field.type == "select" then
      local known = false
      for _, option in ipairs(field.options or {}) do known = known or option == value end
      if not known then return nil, label .. " is not one of the choices." end
    end
    values[field.name] = value
  end
  return values
end

--- May this action be used on this row now? Returns the section and action, or nil, code, message.
function Desk:find(id, name, ctx)
  local section = self:get(id, ctx.role)
  -- A page button exists once its list has been looked at.
  if section and not section.actions[name] and (name:match("^next%-%d+$") or name:match("^prev%-%d+$")) then
    self:view(id, ctx, true)
  end
  local action = section and section.actions[name]
  if not action or not desk.allowed(action.role or section.role, ctx.role) then
    return nil, "denied", "Your account may not do that."
  end
  -- The page may have been turned since the button was shown, so every row counts.
  local view, why, message = self:view(id, ctx, true)
  if not view then return nil, why, message end
  if not offered(view, name, ctx.row) then return nil, "not_found", "That is not there any more." end
  return section, action
end

--- Do an action and write it down. Returns the message, or nil, code, message.
function Desk:perform(id, name, form, ctx)
  local section, action, problem = self:find(id, name, ctx)
  if not section then return nil, action, problem end
  local values, wrong = desk.values(action, form or {})
  if not values then return nil, "invalid", wrong end
  local ran, result, why = pcall(action.run, values, ctx)
  local label = id .. "." .. name .. (ctx.row and (" " .. ctx.row) or "") .. (values.name and (" " .. values.name) or "")
  if not ran then
    desk.journal(self.config, ctx.who, label .. " failed")
    return nil, "invalid", "That failed: " .. text(result)
  end
  if result == nil or result == false then
    desk.journal(self.config, ctx.who, label .. " refused")
    return nil, "invalid", text(why) or "That did not work."
  end
  if not action.quiet then desk.journal(self.config, ctx.who, label) end
  return type(result) == "string" and result or "Done."
end

return desk
