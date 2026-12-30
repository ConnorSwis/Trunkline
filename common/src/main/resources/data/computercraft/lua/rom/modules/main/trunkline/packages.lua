-- trunkline.packages: what installed packages add. Two kinds: manifests of data packs, /rom/trunkline/packages/
-- <id>.lua, each returning {id, version, api = 1, roles, templates, deskSections, programs}, and what 'pkg install'
-- recorded in /etc/pkg.cfg, whose package may name one netsetup choice and one desk section for its own program.
-- All of it is data: nothing is run by listing. A broken manifest is skipped with one line, and so is each broken
-- entry. Limits: 16 manifests of 8 kB, 32 roles, 32 templates, 16 desk sections, 32 programs.
local packages = {}

packages.RECORD = "/etc/pkg.cfg"

packages.DIR = "/rom/trunkline/packages"
packages.MAX_MANIFESTS, packages.MAX_BYTES = 16, 8192
packages.MAX_ROLES, packages.MAX_TEMPLATES, packages.MAX_SECTIONS, packages.MAX_PROGRAMS = 32, 32, 16, 32

local function short(value, max)
  if type(value) == "string" and #value >= 1 and #value <= max and not value:find("%c") then return value end
end

local function name(value)
  value = short(value, 32)
  if value and value:match("^[%w_%-]+$") then return value end
end

local function port(value)
  return type(value) == "number" and value % 1 == 0 and value >= 1 and value <= 65535 and value or nil
end

local function list(value) return type(value) == "table" and value or {} end

-- A netsetup choice: program (a service netsetup enables) or start (a program which asks its own questions).
local function role(entry)
  if type(entry) ~= "table" then return nil end
  local order = entry.order
  if type(order) ~= "number" or order % 1 ~= 0 or order < 1 or order > 999 or not short(entry.label, 40) then
    return nil
  end
  local out = { order = order, label = entry.label, port = port(entry.port), next = {} }
  if entry.program ~= nil then
    out.program = name(entry.program)
    if not out.program then return nil end
    out.settings = type(entry.settings) == "string" and entry.settings:match("^/[%w_%-%./]+$") or nil
    out.init = entry.init == true and out.settings ~= nil
  else
    out.start = type(entry.start) == "string" and entry.start:match("^/[%w_%-/]+$") or nil
    out.name = name(entry.name)
    if not out.start or not out.name then return nil end
  end
  for i = 1, math.min(#list(entry.next), 4) do
    local line = short(entry.next[i], 80)
    if line then out.next[#out.next + 1] = line end
  end
  return out
end

local function template(entry)
  if type(entry) ~= "table" or not name(entry.name) then return nil end
  return { name = entry.name, text = short(entry.text, 40) or "" }
end

local function program(entry)
  if type(entry) ~= "table" or not name(entry[1]) then return nil end
  return { entry[1], short(entry[2], 40) or "" }
end

--- The netsetup choice a package may name for its own program, checked: {order, label, service?, port?,
-- settings?, init?, next}. nil for anything else.
function packages.packageRole(entry)
  if type(entry) ~= "table" then return nil end
  local order = entry.order
  if type(order) ~= "number" or order % 1 ~= 0 or order < 1 or order > 999 or not short(entry.label, 40) then
    return nil
  end
  local settings = type(entry.settings) == "string" and entry.settings:match("^/etc/[%w_%-]+%.cfg$") or nil
  local out = { order = order, label = entry.label, service = entry.service == true, port = port(entry.port),
    settings = settings, init = entry.init == true and settings ~= nil, next = {} }
  for i = 1, math.min(#list(entry.next), 4) do
    local line = short(entry.next[i], 80)
    if line then out.next[#out.next + 1] = line end
  end
  return out
end

--- The desk section a package may name for its own program: {id, title, settings}. The running program hands the
-- section out (trunkline.staff.publish); settings is the file which shows the program is set up here.
function packages.packageDesk(entry)
  if type(entry) ~= "table" or not name(entry.id) or not short(entry.title, 24) then return nil end
  local settings = type(entry.settings) == "string" and entry.settings:match("^/etc/[%w_%-]+%.cfg$")
  if not settings then return nil end
  return { id = entry.id, title = entry.title, settings = settings }
end

local function read(path)
  if fs.getSize(path) > packages.MAX_BYTES then return nil, "it is too large" end
  local file = fs.open(path, "r")
  if not file then return nil, "it cannot be read" end
  local source = file.readAll()
  file.close()
  local chunk, problem = load(source, "@" .. path, "t", {})
  if not chunk then return nil, problem end
  local ran, made = pcall(chunk)
  if not ran then return nil, tostring(made) end
  if type(made) ~= "table" or not name(made.id) or made.api ~= 1 then return nil, "not a package of api 1" end
  return made
end

local cache, cachedDir

-- The manifests, read once for each program which asks: they are part of the ROM.
local function all()
  if cache and cachedDir == packages.DIR then return cache end
  local out = { list = {}, byId = {}, roles = {}, templates = {}, deskSections = {}, programs = {} }
  local dir = packages.DIR
  local files = fs.isDir(dir) and fs.list(dir) or {}
  table.sort(files)
  local orders, seen = {}, {}
  local function add(target, max, entry, key)
    if entry and #target < max and not seen[target] then seen[target] = {} end
    if not entry or #target >= max or seen[target][key] then return end
    seen[target][key] = true
    target[#target + 1] = entry
  end
  local count = 0
  for _, file in ipairs(files) do
    if file:match("%.lua$") and count < packages.MAX_MANIFESTS then
      count = count + 1
      local made, problem = read(fs.combine(dir, file))
      if not made then
        printError("Skipped package " .. file .. ": " .. tostring(problem))
      elseif not out.byId[made.id] then
        local info = { id = made.id, version = short(made.version, 32) or "?", api = made.api }
        out.byId[made.id] = info
        out.list[#out.list + 1] = info
        for _, entry in ipairs(list(made.roles)) do
          local one = role(entry)
          if one and not orders[one.order] and #out.roles < packages.MAX_ROLES then
            orders[one.order] = true
            out.roles[#out.roles + 1] = one
          end
        end
        for _, entry in ipairs(list(made.templates)) do
          local one = template(entry)
          add(out.templates, packages.MAX_TEMPLATES, one, one and one.name)
        end
        for _, entry in ipairs(list(made.deskSections)) do
          local one = name(entry)
          add(out.deskSections, packages.MAX_SECTIONS, one, one)
        end
        for _, entry in ipairs(list(made.programs)) do
          local one = program(entry)
          add(out.programs, packages.MAX_PROGRAMS, one, one and one[1])
        end
      end
    end
  end
  table.sort(out.roles, function(a, b) return a.order < b.order end)
  cache, cachedDir = out, dir
  return out
end

local function copy(value)
  if type(value) ~= "table" then return value end
  local out = {}
  for key, one in pairs(value) do out[key] = copy(one) end
  return out
end

-- What 'pkg install' recorded, read each time: it changes while programs run.
local function recorded()
  local value = require("trunkline.store").readTable(packages.RECORD, {})
  local entries = value and type(value.installed) == "table" and value.installed or {}
  local names = {}
  for key, entry in pairs(entries) do
    if name(key) and type(entry) == "table" then names[#names + 1] = key end
  end
  table.sort(names)
  local out = {}
  for i = 1, #names do
    local entry = entries[names[i]]
    local command = name(entry.command) or names[i]
    local one = { name = names[i], command = command, version = short(entry.version, 32) or "?", type = entry.type,
      title = short(entry.title, 60) or "" }
    -- Only a program which is on this computer offers anything.
    if entry.type == "program" and fs.exists("/pkg/bin/" .. command .. ".lua") then
      one.runs = true
      one.role = packages.packageRole(entry.role)
      one.desk = packages.packageDesk(entry.desk)
    end
    out[#out + 1] = one
  end
  return out
end

--- Installed packages and manifests: {id, version, api}.
function packages.list()
  local out = copy(all().list)
  for _, each in ipairs(recorded()) do out[#out + 1] = { id = each.name, version = each.version, api = 1 } end
  return out
end

--- Whether one is installed.
function packages.installed(id)
  if all().byId[id] ~= nil then return true end
  for _, each in ipairs(recorded()) do
    if each.name == id then return true end
  end
  return false
end

--- The netsetup choice of one installed package, or nil: {order, label, program? | start, name, port?, settings?,
-- init?, next}.
local function choice(each)
  local role = each.role
  if not role then return nil end
  local out = { order = role.order, label = role.label, port = role.port, next = copy(role.next) }
  if role.service then
    out.program, out.settings, out.init = each.command, role.settings, role.init
  else
    out.start, out.name = "/pkg/" .. each.name .. "/" .. each.command, each.command
  end
  return out
end

function packages.role(id)
  for _, each in ipairs(recorded()) do
    if each.name == id then return choice(each) end
  end
end

--- netsetup roles of all packages, by order, as packages.role gives them.
function packages.roles()
  local out = copy(all().roles)
  for _, each in ipairs(recorded()) do
    local one = choice(each)
    if one and #out < packages.MAX_ROLES then out[#out + 1] = one end
  end
  table.sort(out, function(a, b)
    if a.order ~= b.order then return a.order < b.order end
    return a.label < b.label
  end)
  return out
end

--- Site templates: {name, text}.
function packages.templates()
  local out = copy(all().templates)
  for _, each in ipairs(recorded()) do
    if each.type == "template" and #out < packages.MAX_TEMPLATES and fs.isDir("/pkg/templates/" .. each.name) then
      out[#out + 1] = { name = each.name, text = each.title:sub(1, 40) }
    end
  end
  return out
end

--- Names of the desk sections of data packs (trunkline/desk/<name>.lua).
function packages.deskSections()
  local out = copy(all().deskSections)
  for _, one in ipairs(packages.desks()) do out[#out + 1] = one.id end
  return out
end

--- Desk sections of installed packages, in the order of their netsetup choices: {id, title, settings}.
function packages.desks()
  local found = {}
  for _, each in ipairs(recorded()) do
    if each.desk and #found < packages.MAX_SECTIONS then
      found[#found + 1] = { order = each.role and each.role.order or 1000, desk = each.desk }
    end
  end
  table.sort(found, function(a, b)
    if a.order ~= b.order then return a.order < b.order end
    return a.desk.id < b.desk.id
  end)
  local out = {}
  for i, each in ipairs(found) do out[i] = copy(each.desk) end
  return out
end

--- Programs to list in "trunkline": {name, text}.
function packages.programs()
  local out = copy(all().programs)
  for _, each in ipairs(recorded()) do
    if each.runs and #out < packages.MAX_PROGRAMS then
      out[#out + 1] = { each.command, each.title:sub(1, 40):lower() }
    end
  end
  return out
end

return packages
