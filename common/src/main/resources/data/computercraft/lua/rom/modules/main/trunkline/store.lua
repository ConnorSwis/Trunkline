-- Trunkline: atomic, versioned, quota-checked file storage.
local store = {}

local function ensureParent(path)
  local dir = fs.getDir(path)
  if dir ~= "" and not fs.exists(dir) then fs.makeDir(dir) end
end

local function write(path, data)
  local handle, reason = fs.open(path, "wb")
  if not handle then error(reason or "cannot open " .. path, 0) end
  local ok, err = pcall(handle.write, data)
  handle.close()
  if not ok then error(err, 0) end
end

-- CC refuses to move a file onto a name which extends its own, so the helpers are hidden siblings.
local function sibling(path, suffix)
  return fs.combine(fs.getDir(path), "." .. fs.getName(path) .. suffix)
end

--- Replace a file so that a crash leaves either the old or the new contents.
function store.writeAtomic(path, data)
  local temp, backup = sibling(path, ".tmp"), sibling(path, ".bak")
  local ok, err = pcall(function()
    ensureParent(path)
    write(temp, data)
    if fs.exists(path) then
      fs.delete(backup)
      fs.move(path, backup)
    end
    fs.move(temp, path)
    fs.delete(backup)
  end)
  if not ok then
    pcall(fs.delete, temp)
    -- What the disk said, without the place in this file.
    return nil, "limit", (tostring(err):gsub("^.-%.lua:%d+: ", ""))
  end
  return true
end

--- File contents, recovering from an interrupted replace, or nil, "not_found".
function store.read(path)
  local backup = sibling(path, ".bak")
  if not fs.exists(path) and fs.exists(backup) then fs.move(backup, path) end
  if not fs.exists(path) or fs.isDir(path) then return nil, "not_found", "no such file: " .. path end
  local handle, reason = fs.open(path, "rb")
  if not handle then return nil, "denied", reason end
  local data = handle.readAll() or ""
  handle.close()
  return data
end

--- A configuration table from a textutils file, or the default when there is no file.
function store.readTable(path, default)
  local data = store.read(path)
  if not data then return default end
  local value = textutils.unserialise(data)
  if type(value) ~= "table" then return nil, "invalid", path .. " is not a valid table" end
  return value
end

function store.writeTable(path, value)
  return store.writeAtomic(path, textutils.serialise(value))
end

--- Change a table file in one step. change(value) gets the table in the file (default when there is no file) and
-- returns the table to write. It may not wait: it cannot yield, so nothing else can write between the read and the
-- write. Returns what was written, or nil, code, message and nothing written; also when change returns nil
-- ("unchanged").
function store.update(path, change, default)
  local data, code, message = store.read(path)
  local value = default
  if data then
    value = textutils.unserialise(data)
    if type(value) ~= "table" then return nil, "invalid", path .. " is not a valid table" end
  elseif code ~= "not_found" then
    return nil, code, message
  end
  local run = coroutine.create(change)
  local ok, result = coroutine.resume(run, value)
  if not ok then return nil, "invalid", tostring(result) end
  if coroutine.status(run) ~= "dead" then return nil, "invalid", "the change may not wait" end
  if result == nil then return nil, "unchanged", "nothing to write" end
  if type(result) ~= "table" then return nil, "invalid", "the change must return a table" end
  local written, text = pcall(textutils.serialise, result)
  if not written then return nil, "invalid", tostring(text) end
  local saved
  saved, code, message = store.writeAtomic(path, text)
  if not saved then return nil, code, message end
  return result
end

---------------------------------------------------------------------------- versioned directories
local Store = {}
Store.__index = Store

--- Options: quota in bytes (65536), version (1), migrate = {[fromVersion] = function(data) -> data}.
function store.open(dir, options)
  options = options or {}
  if not fs.exists(dir) then fs.makeDir(dir) end
  return setmetatable({
    dir = dir, quota = options.quota or 65536,
    version = options.version or 1, migrate = options.migrate or {},
  }, Store)
end

local function validName(name)
  return type(name) == "string" and #name <= 128 and name:match("^[%w_%-][%w_%-%.]*$") ~= nil
    and not name:match("%.tmp$") and not name:match("%.bak$")
end

function Store:path(name)
  if not validName(name) then return nil, "invalid", "bad record name" end
  return fs.combine(self.dir, name)
end

function Store:_read(name)
  local path, code, message = self:path(name)
  if not path then return nil, code, message end
  local data
  data, code, message = store.read(path)
  if not data then return nil, code, message end
  local record = textutils.unserialise(data)
  if type(record) ~= "table" or type(record.version) ~= "number" then
    return nil, "invalid", path .. " is damaged"
  end
  if record.version > self.version then
    return nil, "invalid", path .. " was written by a newer version"
  end
  return record
end

--- The stored value migrated to the current version; default when absent.
function Store:load(name, default)
  local record, code, message = self:_read(name)
  if not record then
    if code == "not_found" then return default end
    return nil, code, message
  end
  local value = record.data
  for version = record.version, self.version - 1 do
    local step = self.migrate[version]
    if step then value = step(value) end
  end
  return value
end

function Store:usage()
  local total = 0
  for _, name in ipairs(fs.list(self.dir)) do
    local path = fs.combine(self.dir, name)
    if not fs.isDir(path) then total = total + fs.getSize(path) end
  end
  return total
end

function Store:list()
  local out = {}
  for _, name in ipairs(fs.list(self.dir)) do
    if validName(name) and not fs.isDir(fs.combine(self.dir, name)) then out[#out + 1] = name end
  end
  return out
end

function Store:save(name, value)
  local path, code, message = self:path(name)
  if not path then return nil, code, message end
  local old, oldCode, oldMessage = self:_read(name)
  if not old and oldCode ~= "not_found" then return nil, oldCode, oldMessage end
  local data = textutils.serialise({ version = self.version, data = value }, { compact = true })
  local previous = fs.exists(path) and fs.getSize(path) or 0
  if self:usage() - previous + #data > self.quota then
    return nil, "limit", "storage quota exceeded in " .. self.dir
  end
  return store.writeAtomic(path, data)
end

function Store:delete(name)
  local path, code, message = self:path(name)
  if not path then return nil, code, message end
  fs.delete(path)
  return true
end

return store
