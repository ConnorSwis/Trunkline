-- Trunkline: who may use what, for how long or how often. A grant is for a subject (an account id) and a thing
-- you name. Time and uses add up on a live grant of the same kind, and the same operation id never grants or
-- takes twice. Nothing runs by itself: tick() says what has run out and when to call it again.
-- Failures return nil, code, message.
local db = require("trunkline.db")

local access = {}

access.MAX = 500      -- grants
access.OPS = 32       -- operation ids remembered in one grant, of each kind
access.MAX_BYTES, access.ROOM = 196608, 8192 -- of the table of grants; ROOM is kept free for a new one
access.MAX_SECONDS = 3650 * 86400

local function now() return os.epoch("utc") end

local Access = {}
Access.__index = Access

local function has(list, value)
  for _, one in ipairs(list or {}) do
    if one == value then return true end
  end
  return false
end

local function remember(list, value)
  local out = {}
  for i = math.max(1, #(list or {}) - access.OPS + 2), #(list or {}) do out[#out + 1] = list[i] end
  out[#out + 1] = value
  return out
end

-- nil when the grant is good now, else why not.
local function over(grant)
  if grant.revoked then return "revoked" end
  if grant.ends and grant.ends <= now() then return "expired" end
  if grant.uses and grant.uses < 1 then return "used_up" end
end

local function view(row)
  return { id = row.ref, subject = row.subject, what = row.what, ["until"] = row.ends, uses = row.uses,
    op = row.op, revoked = row.revoked, by = row.by }
end

function Access:_emit(kind, row, extra)
  if not self.events then return end
  local data = { grant = row.ref, subject = row.subject, what = row.what }
  for name, value in pairs(extra or {}) do data[name] = value end
  pcall(self.events.emit, self.events, kind, data, { subject = row.subject })
end

function Access:_rows(subject, what)
  local rows, code, message = self.table:find(subject and { subject = subject } or nil)
  if not rows then return nil, code, message end
  if what == nil then return rows end
  local out = {}
  for _, row in ipairs(rows) do
    if row.what == what then out[#out + 1] = row end
  end
  return out
end

-- Grants which are over go first, the oldest first, when the count or the bytes run out; live ones never.
function Access:_room()
  while (self.table:count() or 0) >= self.max or self.table:bytes() > access.MAX_BYTES - access.ROOM do
    local dead = self.table:find(function(row) return over(row) ~= nil end, { limit = 1 })
    if not dead or not dead[1] then break end
    local ok, code, message = self.table:delete(dead[1].id)
    if not ok then return nil, code, message end
    -- Its end is told when it is forgotten, if it never was.
    if over(dead[1]) == "expired" and not dead[1].told then
      self:_emit("service.expired", dead[1], { reason = "time" })
    end
  end
  if (self.table:count() or 0) >= self.max then return nil, "limit", "too many live grants" end
  return true
end

local function validName(value, most)
  return type(value) == "string" and #value >= 1 and #value <= most and not value:find("%c")
end

--- Give or extend: {subject, what, seconds = n or ["until"] = ms, uses = n, op = id}. Returns the grant
-- {id, subject, what, until?, uses?}. The same op again returns the grant as it is now.
function Access:grant(grant)
  if type(grant) ~= "table" or not validName(grant.subject, 80) or not validName(grant.what, 40)
      or not validName(grant.op, 64) then
    return nil, "invalid", "subject, what and op"
  end
  local seconds, ends, uses = grant.seconds, grant["until"], grant.uses
  if seconds ~= nil and (type(seconds) ~= "number" or seconds % 1 ~= 0 or seconds < 1 or seconds > access.MAX_SECONDS)
      or ends ~= nil and (type(ends) ~= "number" or ends <= now())
      or uses ~= nil and (type(uses) ~= "number" or uses % 1 ~= 0 or uses < 1 or uses > 1000000)
      or seconds ~= nil and ends ~= nil or seconds == nil and ends == nil and uses == nil then
    return nil, "invalid", "give seconds or until, uses, or both"
  end
  local rows, code, message = self:_rows(grant.subject, grant.what)
  if not rows then return nil, code, message end
  local live
  for _, row in ipairs(rows) do
    if has(row.ops, grant.op) then return view(row) end
    -- One of the same kind: by time, by uses, or by both.
    if not over(row) and (row.ends ~= nil) == (seconds ~= nil or ends ~= nil) and (row.uses ~= nil) == (uses ~= nil) then
      live = row
    end
  end
  local row
  if live then
    local changes = { ops = remember(live.ops, grant.op), op = grant.op }
    if seconds then changes.ends = math.max(now(), live.ends) + seconds * 1000 end
    if ends then changes.ends = math.max(live.ends, ends) end
    if uses then changes.uses = live.uses + uses end
    if changes.ends then changes.told = db.NONE end
    -- A full list of ids does not grow: the oldest makes room, so this is never refused for the bytes.
    row, code, message = self.table:update(live.id, changes, #(live.ops or {}) >= access.OPS)
    if not row then return nil, code, message end
  else
    local ok
    ok, code, message = self:_room()
    if not ok then return nil, code, message end
    local ref = _G.trunkline.crypto.toHex(_G.trunkline.crypto.randomBytes(8))
    local id
    id, code, message = self.table:insert({ ref = ref, subject = grant.subject, what = grant.what,
      ends = seconds and now() + seconds * 1000 or ends, uses = uses, op = grant.op, ops = { grant.op } })
    if not id then return nil, code, message end
    row = self.table:get(id)
  end
  self:_emit("service.activated", row, { ["until"] = row.ends, uses = row.uses, op = grant.op })
  return view(row)
end

-- The live grant which lasts longest: unlimited uses before counted ones, then the later end.
function Access:_best(subject, what)
  local rows, code, message = self:_rows(subject, what)
  if not rows then return nil, code, message end
  local best, why = nil, "not_found"
  local function rank(row) return row.uses and 0 or 1, row.ends or math.huge end
  for _, row in ipairs(rows) do
    local ended = over(row)
    if ended then
      why = ended
    elseif not best then
      best = row
    else
      local a, b = rank(row)
      local c, d = rank(best)
      if a > c or a == c and b > d then best = row end
    end
  end
  if best then return best end
  return nil, why, "no access"
end

--- The grant which allows it now, or nil, "not_found"|"expired"|"used_up"|"revoked".
function Access:check(subject, what)
  if type(subject) ~= "string" or type(what) ~= "string" then return nil, "invalid", "a subject and a thing" end
  local row, code, message = self:_best(subject, what)
  if not row then return nil, code, message end
  return view(row)
end

--- Take one use, once for each op. Returns how many are left, or true when uses are not counted.
function Access:use(subject, what, op)
  if type(subject) ~= "string" or type(what) ~= "string" or not validName(op, 64) then
    return nil, "invalid", "a subject, a thing and an op"
  end
  local rows, code, message = self:_rows(subject, what)
  if not rows then return nil, code, message end
  for _, row in ipairs(rows) do
    if has(row.used, op) then return row.uses or true end
  end
  local row
  row, code, message = self:_best(subject, what)
  if not row then return nil, code, message end
  if not row.uses then return true end
  local updated
  updated, code, message = self.table:update(row.id, { uses = row.uses - 1, used = remember(row.used, op) },
    #(row.used or {}) >= access.OPS)
  if not updated then return nil, code, message end
  return updated.uses
end

--- End a grant now. by: who did.
function Access:revoke(id, by)
  local rows, code, message = self.table:find({ ref = id })
  if not rows then return nil, code, message end
  local row = rows[1]
  if not row then return nil, "not_found", "no such grant" end
  if row.revoked then return true end
  local updated
  updated, code, message = self.table:update(row.id, { revoked = now(), by = tostring(by or ""):sub(1, 64) }, true)
  if not updated then return nil, code, message end
  self:_emit("service.revoked", updated, { reason = "revoked" })
  return true
end

--- The grants of a subject (nil: all), with revoked and ended ones which are still kept.
function Access:list(subject)
  local rows, code, message = self:_rows(subject)
  if not rows then return nil, code, message end
  local out = {}
  for i, row in ipairs(rows) do out[i] = view(row) end
  return out
end

--- Tell of grants which have run out, once each. Returns when the next one does (ms), or nil.
function Access:tick()
  local rows, code, message = self.table:find()
  if not rows then return nil, code, message end
  local next_
  for _, row in ipairs(rows) do
    if row.ends and not row.revoked and not row.told then
      if row.ends <= now() then
        -- Written first: a stop here loses one hint, never tells it twice. The grant stays the truth.
        if self.table:update(row.id, { told = true }, true) then
          self:_emit("service.expired", row, { reason = "time" })
        else
          -- The disk refuses: look again in a minute.
          next_ = math.min(next_ or math.huge, now() + 60000)
        end
      elseif not next_ or row.ends < next_ then
        next_ = row.ends
      end
    end
  end
  return next_
end

--- The grants kept in dir. options: events (a trunkline.events journal to tell), max (500).
function access.open(dir, options)
  options = options or {}
  if type(dir) ~= "string" or dir == "" then return nil, "invalid", "a directory" end
  return setmetatable({
    table = db.open(dir):table("grants", { index = { "ref", "subject" }, max = access.MAX, maxBytes = access.MAX_BYTES }),
    events = options.events, max = math.min(options.max or access.MAX, access.MAX),
  }, Access)
end

return access
