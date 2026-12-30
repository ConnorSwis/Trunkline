-- Trunkline: small tables on disk. Each table is one file, replaced as a whole, so that a crash leaves either
-- the old rows or the new ones. Failures return nil, code, message.
local store = require("trunkline.store")

local db = {}

db.MAX_ROWS = 500
db.MAX_BYTES = 131072
db.MAX_ROW_BYTES = 8192

--- In update(): take this field away.
db.NONE = setmetatable({}, { __name = "trunkline.db.NONE" })

local function copy(value)
  if type(value) ~= "table" then return value end
  local out = {}
  for k, v in pairs(value) do out[k] = copy(v) end
  return out
end

-- The serialised form, or nil when the value cannot be stored (functions, a table used twice).
local function serialise(value)
  local ok, text = pcall(textutils.serialise, value, { compact = true })
  if ok then return text end
  return nil, tostring(text)
end

local Table = {}
Table.__index = Table

function Table:_stamp()
  if not fs.exists(self.path) then return "none" end
  local attributes = fs.attributes(self.path)
  return attributes.modified .. ":" .. attributes.size
end

-- Read the file, and again when another program has changed it.
function Table:_load()
  if self.rows and self.stamp == self:_stamp() then return true end
  local text = store.read(self.path)
  local data = { next = 1, rows = {} }
  if text then
    data = textutils.unserialise(text)
    -- A damaged table is left as it is: writing over it would lose what can still be rescued.
    if type(data) ~= "table" or type(data.rows) ~= "table" or type(data.next) ~= "number" then
      return nil, "invalid", self.path .. " is damaged"
    end
  end
  self.rows, self.nextId, self.total = data.rows, data.next, 0
  self.index = {}
  for _, field in ipairs(self.indexed) do self.index[field] = {} end
  for id, row in pairs(self.rows) do
    self.total = self.total + 1
    self:_index(id, row, true)
  end
  self.stamp = self:_stamp()
  return true
end

function Table:_index(id, row, add)
  for field, byValue in pairs(self.index) do
    local value = row[field]
    if value ~= nil then
      local ids = byValue[value]
      if add then
        if not ids then
          ids = {}
          byValue[value] = ids
        end
        ids[id] = true
      elseif ids then
        ids[id] = nil
        if next(ids) == nil then byValue[value] = nil end
      end
    end
  end
end

-- The file, with every row under its id. textutils leaves the ids out while there is no gap among them, so the
-- file would grow when one is deleted, and a full table could not make room.
-- A row is never changed in place (a change makes a new table), so its text is kept until the table goes.
local texts = setmetatable({}, { __mode = "k" })

local function fileText(nextId, rows)
  local ids, out = {}, {}
  for id in pairs(rows) do ids[#ids + 1] = id end
  table.sort(ids)
  for i, id in ipairs(ids) do
    local row, problem = texts[rows[id]], nil
    if not row then
      row, problem = serialise(rows[id])
      if not row then return nil, problem end
      texts[rows[id]] = row
    end
    out[i] = "[" .. id .. "]=" .. row .. ","
  end
  return "{next=" .. nextId .. ",rows={" .. table.concat(out) .. "},}"
end

-- The whole table may not grow past cap bytes (nil: whatever it takes).
function Table:_save(cap)
  local text, problem = fileText(self.nextId, self.rows)
  local ok, code, message = nil, "invalid", problem
  if text then
    if cap and #text > cap then
      code, message = "limit", "the table " .. self.name .. " is full"
    else
      ok, code, message = store.writeAtomic(self.path, text)
    end
  end
  if not ok then
    self.rows = nil -- read the file again: it is what counts
    return nil, code, message
  end
  self.stamp = self:_stamp()
  return true
end

local function checkRow(row, max)
  if type(row) ~= "table" then return nil, "a row is a table" end
  for key in pairs(row) do
    if type(key) ~= "string" then return nil, "field names are strings" end
  end
  local text, problem = serialise(row)
  if not text then return nil, problem end
  if #text > max then return nil, "the row is too large" end
  return true
end

--- Add a row; returns its id. The row gets `id` and `created` (milliseconds).
function Table:insert(row)
  local ok, problem = checkRow(row, self.maxRow)
  if not ok then return nil, "invalid", problem end
  local loaded, code, message = self:_load()
  if not loaded then return nil, code, message end
  if self.total >= self.max then return nil, "limit", "the table " .. self.name .. " is full" end
  local id = self.nextId
  local stored = copy(row)
  stored.id, stored.created = id, stored.created or os.epoch("utc")
  self.rows[id], self.nextId, self.total = stored, id + 1, self.total + 1
  self:_index(id, stored, true)
  ok, code, message = self:_save(self.maxBytes)
  if not ok then return nil, code, message end
  return id
end

function Table:get(id)
  local loaded, code, message = self:_load()
  if not loaded then return nil, code, message end
  local row = self.rows[tonumber(id) or 0]
  if not row then return nil, "not_found", "no such row" end
  return copy(row)
end

-- The rows which match: a table of field values, a function(row), or nothing for all.
function Table:_matching(query)
  local out, candidates = {}, nil
  if type(query) == "table" then
    for field, value in pairs(query) do
      if self.index[field] then
        candidates = self.index[field][value] or {}
        break
      end
    end
  end
  for key, other in pairs(candidates or self.rows) do
    local row = candidates and self.rows[key] or other
    local match = true
    if type(query) == "function" then
      match = query(copy(row)) and true or false
    elseif query then
      for field, value in pairs(query) do
        if row[field] ~= value then match = false break end
      end
    end
    if match then out[#out + 1] = row end
  end
  return out
end

--- Rows matching the query. options: sort (field, default "id"), desc, limit, offset.
function Table:find(query, options)
  local loaded, code, message = self:_load()
  if not loaded then return nil, code, message end
  options = options or {}
  local field, desc = options.sort or "id", options.desc
  local found = self:_matching(query)
  table.sort(found, function(a, b)
    local x, y = a[field], b[field]
    if x == y then x, y = a.id, b.id end
    if type(x) ~= type(y) or (type(x) ~= "number" and type(x) ~= "string") then x, y = tostring(x), tostring(y) end
    if desc then return x > y end
    return x < y
  end)
  local out, first = {}, math.max(0, math.floor(tonumber(options.offset) or 0))
  local limit = tonumber(options.limit) or #found
  for i = first + 1, math.min(#found, first + limit) do out[#out + 1] = copy(found[i]) end
  return out
end

--- Change some fields of a row (db.NONE takes one away). Returns the new row. maxBytes stops inserts; a row which
-- is there may still grow into a quarter more, and past that with must (a revocation, which must not be refused).
function Table:update(id, changes, must)
  if type(changes) ~= "table" then return nil, "invalid", "the changes are a table" end
  local loaded, code, message = self:_load()
  if not loaded then return nil, code, message end
  id = tonumber(id) or 0
  local row = self.rows[id]
  if not row then return nil, "not_found", "no such row" end
  local changed = copy(row)
  for key, value in pairs(changes) do
    if key ~= "id" then
      if value == db.NONE then changed[key] = nil else changed[key] = copy(value) end
    end
  end
  local ok, problem = checkRow(changed, self.maxRow)
  if not ok then return nil, "invalid", problem end
  self:_index(id, row, false)
  self.rows[id] = changed
  self:_index(id, changed, true)
  ok, code, message = self:_save(not must and self.maxBytes + math.floor(self.maxBytes / 4) or nil)
  if not ok then return nil, code, message end
  return copy(changed)
end

function Table:delete(id)
  local loaded, code, message = self:_load()
  if not loaded then return nil, code, message end
  id = tonumber(id) or 0
  local row = self.rows[id]
  if not row then return nil, "not_found", "no such row" end
  self:_index(id, row, false)
  self.rows[id], self.total = nil, self.total - 1
  return self:_save()
end

--- The size of the table on disk.
function Table:bytes()
  return fs.exists(self.path) and fs.getSize(self.path) or 0
end

function Table:count(query)
  local loaded, code, message = self:_load()
  if not loaded then return nil, code, message end
  if not query then return self.total end
  return #self:_matching(query)
end

local Database = {}
Database.__index = Database

--- A table of the database. options: index (list of fields), max (rows, 500), maxBytes, maxRow.
function Database:table(name, options)
  if type(name) ~= "string" or #name > 32 or not name:match("^[%w_%-]+$") then
    error("a table name is 1-32 letters, digits, _ or -", 2)
  end
  local existing = self.tables[name]
  if existing then return existing end
  options = options or {}
  local made = setmetatable({
    name = name, path = fs.combine(self.dir, name), indexed = options.index or {}, max = options.max or db.MAX_ROWS,
    maxBytes = options.maxBytes or db.MAX_BYTES, maxRow = options.maxRow or db.MAX_ROW_BYTES,
  }, Table)
  self.tables[name] = made
  return made
end

--- The tables kept in a directory.
function db.open(dir)
  if not fs.exists(dir) then fs.makeDir(dir) end
  return setmetatable({ dir = dir, tables = {} }, Database)
end

return db
