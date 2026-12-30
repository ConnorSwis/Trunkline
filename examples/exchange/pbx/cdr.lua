-- trunkline.cdr: call records of an exchange (internet contract section 4). The phones say how long they were
-- connected (CDR messages, from the state of the call itself); the exchange keeps one record per call leg. A
-- record holds numbers, times and how the call ended: no words, no sound, no contacts.
-- Independent of the exchange program: it tells the store which calls it redirected (introduced), hands it the
-- reports of registered phones (report) and calls tick. Failures return nil, code, message.
local store = require("trunkline.store")
local ids = require("trunkline.id")

local cdr = {}

cdr.MAX_OPEN = 64           -- calls being recorded at once; more still connect, unrecorded
cdr.MAX_CLOSED = 500        -- finished records kept ...
cdr.MAX_BYTES = 65536       -- ... in at most this much; the oldest go first
cdr.MAX_INTRODUCED = 256    -- redirected calls remembered in memory until they are answered
cdr.INTRODUCED_SECONDS = 3600
cdr.MAX_SIDS = 1024
cdr.LOST_SECONDS = 150      -- no report for this long closes a record as "lost"
cdr.GRACE_SECONDS = 10      -- after one side ended, how long the other side's report is waited for
cdr.FLUSH_SECONDS = 60      -- progress of running calls is written at most this often

local Records = {}
Records.__index = Records

local function copy(value)
  if type(value) ~= "table" then return value end
  local out = {}
  for key, each in pairs(value) do out[key] = copy(each) end
  return out
end

local function count(map)
  local n = 0
  for _ in pairs(map) do n = n + 1 end
  return n
end

local function isCall(text)
  return type(text) == "string" and #text >= 8 and #text <= 36 and text:match("^[0-9a-f%-]+$") ~= nil
end

local function isParty(text)
  return type(text) == "string" and #text >= 1 and #text <= 128 and not text:find("[^\32-\126]")
end

local function numberOf(party) return party:match("^([^@]*)") end

local function whole(value)
  return type(value) == "number" and value % 1 == 0 and value >= 0 and value <= 7 * 86400
end

local function table_(path)
  local value, code, message = store.readTable(path, {})
  if not value then return nil, code, message end
  return value
end

--- options: events (a trunkline.events, told of answered, ended and attempted calls), clock (seconds),
-- maxOpen, maxClosed, maxBytes. Returns the store, or nil, code, message when its files are damaged.
function cdr.open(dir, options)
  options = options or {}
  if not fs.exists(dir) then fs.makeDir(dir) end
  local self = setmetatable({
    dir = dir, events = options.events,
    clock = options.clock or function() return os.epoch("utc") / 1000 end,
    maxOpen = options.maxOpen or cdr.MAX_OPEN, maxClosed = options.maxClosed or cdr.MAX_CLOSED,
    maxBytes = options.maxBytes or cdr.MAX_BYTES,
    introducedCalls = {}, unrecorded = 0, dirty = false, flushed = 0,
  }, Records)
  local open, code, message = table_(fs.combine(dir, "open"))
  if not open then return nil, code, message end
  local closed
  closed, code, message = table_(fs.combine(dir, "closed"))
  if not closed then return nil, code, message end
  closed.rows, closed.seq, closed.dropped = closed.rows or {}, closed.seq or 0, closed.dropped or 0
  self.running, self.closed = open, closed
  -- Cut off between writing a finished record and taking it off the running ones.
  for _, row in ipairs(closed.rows) do
    if self.running[row.call] then self.running[row.call] = nil end
  end
  return self
end

function Records:_saveRunning()
  local ok, code, message = store.writeTable(fs.combine(self.dir, "open"), self.running)
  if ok then self.dirty, self.flushed = false, self.clock() end
  return ok, code, message
end

function Records:_emit(type_, data, options)
  local events = self.events
  -- Events are hints; the record is what counts, so a journal which refuses changes nothing here.
  if events then pcall(events.emit, events, type_, data, options) end
end

--- The exchange redirected this call: only such calls are recorded.
function Records:introduced(call, from, to)
  if not isCall(call) or not isParty(from) or not isParty(to) then return nil, "invalid", "a call, from and to" end
  local now, size, oldest = self.clock(), 0, nil
  for id, entry in pairs(self.introducedCalls) do
    if now - entry.at > cdr.INTRODUCED_SECONDS then
      self.introducedCalls[id] = nil
    else
      size = size + 1
      if not oldest or entry.at < self.introducedCalls[oldest].at then oldest = id end
    end
  end
  if size >= cdr.MAX_INTRODUCED and oldest and not self.introducedCalls[call] then
    self.introducedCalls[oldest] = nil
  end
  self.introducedCalls[call] = self.introducedCalls[call] or { from = from, to = to, at = now }
  return true
end

--- A call which was only asked for. result: a short word, such as "redirected", "busy" or "not_found".
function Records:attempted(call, from, to, result)
  self:_emit("call.attempted", { call = call, from = from, to = to, result = result }, { key = from })
end

function Records:_closedRow(call)
  local rows = self.closed.rows
  for i = #rows, 1, -1 do
    if rows[i].call == call then return rows[i] end
  end
end

-- What is billed: the smaller of the sides which ended properly. When neither did, the smaller of those which
-- were still reporting at the end.
local function settle(record)
  local out, into = record.out, record["in"]
  local latest = math.max(out and out.seen or 0, into and into.seen or 0)
  local function better(chosen, side)
    if side and (not chosen or side.talk < chosen.talk) then return side end
    return chosen
  end
  local chosen
  if out and out.done then chosen = better(chosen, out) end
  if into and into.done then chosen = better(chosen, into) end
  local ended = chosen ~= nil
  if not ended then
    if out and out.seen >= latest - 90 then chosen = better(chosen, out) end
    if into and into.seen >= latest - 90 then chosen = better(chosen, into) end
  end
  local reason = "lost"
  if ended then reason = out and out.done and out.reason or into and into.done and into.reason or "hangup" end
  return chosen and chosen.talk or 0, chosen and chosen.held or 0, reason, latest
end

function Records:_close(record)
  local talk, held, reason, latest = settle(record)
  local closed = self.closed
  local row = { seq = closed.seq + 1, call = record.call, from = record.from, to = record.to, sid = record.sid,
    at = record.at, ended = math.floor(latest * 1000), talkSec = talk, heldSec = held, reason = reason,
    conference = record.conference or nil, prev = record.prev }
  local rows, dropped = {}, closed.dropped
  for i, each in ipairs(closed.rows) do rows[i] = each end
  rows[#rows + 1] = row
  while #rows > self.maxClosed do
    table.remove(rows, 1)
    dropped = dropped + 1
  end
  local text = textutils.serialise({ seq = row.seq, dropped = dropped, rows = rows }, { compact = true })
  while #text > self.maxBytes and #rows > 1 do
    for _ = 1, math.max(1, math.floor(#rows / 10)) do
      if #rows <= 1 then break end
      table.remove(rows, 1)
      dropped = dropped + 1
    end
    text = textutils.serialise({ seq = row.seq, dropped = dropped, rows = rows }, { compact = true })
  end
  -- The record stays with the running ones until it is safely written.
  if not store.writeAtomic(fs.combine(self.dir, "closed"), text) then return false end
  self.closed = { seq = row.seq, dropped = dropped, rows = rows }
  self.running[record.call] = nil
  self:_saveRunning()
  self:_emit("call.ended", { call = row.call, from = row.from, to = row.to, sid = row.sid, at = row.at,
    talkSec = talk, heldSec = held, reason = reason, conference = record.conference and true or false,
    prev = row.prev })
  return true
end

--- One report of a phone. message: the decoded CDR datagram {call, from, peer, side = "out"|"in",
-- state = "answered"|"up"|"ended", talk, held, reason?, prev?, conference?}. number: the number which the
-- sending address and port are registered for, checked by the exchange. info: {sid?, verified?}.
-- "not_found" for a call this exchange did not redirect; "denied" for a side which is not the sender's.
function Records:report(message, number, info)
  info = info or {}
  if type(message) ~= "table" or not isCall(message.call) or not isParty(message.from)
      or not isParty(message.peer) or (message.side ~= "out" and message.side ~= "in")
      or (message.state ~= "answered" and message.state ~= "up" and message.state ~= "ended")
      or not whole(message.talk) or not whole(message.held) or type(number) ~= "string" then
    return nil, "invalid", "not a call record"
  end
  local call, side = message.call, message.side
  if numberOf(message.from) ~= number then return nil, "denied", "not your number" end
  local record = self.running[call]
  if not record then
    -- Late news of a finished call changes nothing.
    if self:_closedRow(call) then return true end
    local known = self.introducedCalls[call]
    if not known then return nil, "not_found", "no such call here" end
    if side == "out" and numberOf(known.from) ~= number then return nil, "denied", "not your call" end
    if count(self.running) >= self.maxOpen then
      self.unrecorded = self.unrecorded + 1
      return nil, "limit", "too many calls to record"
    end
    record = { call = call, from = known.from, to = known.to, since = known.at,
      at = math.floor(self.clock() * 1000) }
    self.running[call] = record
    record.fresh = true
  elseif side == "out" and numberOf(record.from) ~= number then
    return nil, "denied", "not your call"
  end
  if side == "in" then
    if record.inNumber and record.inNumber ~= number then return nil, "denied", "not your call" end
    record.inNumber = number
  end
  local now = self.clock()
  -- Nobody has been connected for longer than the call has existed here.
  local most = math.max(0, math.ceil(now - record.since) + 5)
  local entry = record[side] or { talk = 0, held = 0 }
  if not entry.done then
    entry.talk = math.max(entry.talk, math.min(message.talk, most))
    entry.held = math.max(entry.held, math.min(message.held, most))
    entry.seen = now
    if message.state == "ended" then
      entry.done = true
      local reason = message.reason
      entry.reason = type(reason) == "string" and #reason <= 32 and reason:match("^[a-z_]+$") or "hangup"
      record.closeAt = record.closeAt or now + cdr.GRACE_SECONDS
    end
  end
  record[side] = entry
  if message.conference == true then record.conference = true end
  if isCall(message.prev) then record.prev = message.prev end
  -- The caller's number is the one that pays, so its subscriber id is the record's.
  if info.sid and side == "out" then record.sid = info.sid end

  local fresh = record.fresh
  record.fresh = nil
  if fresh then
    self:_saveRunning()
    self:_emit("call.answered", { call = call, from = record.from, to = record.to, sid = record.sid,
      at = record.at, verified = info.verified == true })
  else
    self.dirty = true
  end
  if record.out and record.out.done and record["in"] and record["in"].done then
    self:_close(record)
  elseif message.state == "ended" then
    self:_saveRunning()
  end
  return true
end

--- Close what is due and write progress. Returns when (in clock seconds) to call again, or nil while there is
-- nothing to wait for.
function Records:tick()
  local now, due = self.clock(), {}
  for _, record in pairs(self.running) do
    local latest = math.max(record.out and record.out.seen or 0, record["in"] and record["in"].seen or 0)
    if record.closeAt and now >= record.closeAt or now - latest >= cdr.LOST_SECONDS then
      due[#due + 1] = record
    end
  end
  table.sort(due, function(a, b) return a.at < b.at end)
  for _, record in ipairs(due) do self:_close(record) end
  if self.dirty and now - self.flushed >= cdr.FLUSH_SECONDS then self:_saveRunning() end
  local next_
  local function at(time)
    -- What could not be written is tried again in a while, not at once.
    if time <= now then time = now + cdr.GRACE_SECONDS end
    if not next_ or time < next_ then next_ = time end
  end
  for _, record in pairs(self.running) do
    local latest = math.max(record.out and record.out.seen or 0, record["in"] and record["in"].seen or 0)
    at(latest + cdr.LOST_SECONDS)
    if record.closeAt then at(record.closeAt) end
  end
  if self.dirty then at(self.flushed + cdr.FLUSH_SECONDS) end
  return next_
end

--- Write what is only in memory; call it when the exchange stops.
function Records:flush()
  if self.dirty then return self:_saveRunning() end
  return true
end

--- The record of one call: a finished one, or a running one (without talkSec), or nil.
function Records:get(call)
  local found = self:_closedRow(call) or self.running[call]
  if not found then return nil, "not_found", "no record of that call" end
  return copy(found)
end

--- Finished records after sequence number since (0 for all kept), oldest first, at most max (50), optionally of
-- one number (as caller or as called). Returns the list, the sequence number to ask from next time, and whether
-- records after since are already gone.
function Records:list(options)
  options = options or {}
  local since, max, number = options.since or 0, options.max or 50, options.number
  local out, last = {}, since
  local rows = self.closed.rows
  local first = rows[1] and rows[1].seq or self.closed.seq + 1
  for _, row in ipairs(rows) do
    if row.seq > since then
      if #out >= max then break end
      last = row.seq
      if not number or numberOf(row.from) == number or numberOf(row.to) == number then out[#out + 1] = copy(row) end
    end
  end
  return out, last, since + 1 < first
end

--- {running, kept, dropped, unrecorded} and the limits {maxRunning, maxKept, maxBytes}.
function Records:stats()
  return { running = count(self.running), kept = #self.closed.rows, dropped = self.closed.dropped,
    unrecorded = self.unrecorded, maxRunning = self.maxOpen, maxKept = self.maxClosed, maxBytes = self.maxBytes }
end

---------------------------------------------------------------------------- subscriber ids
--- The subscriber id (16 hex) of this assignment of a number. holder: what tells one assignment from another,
-- such as the member's uid or the account and the time of sign-up. A new holder gets a new id.
function Records:sid(number, holder)
  if type(number) ~= "string" or not number:match("^%d+$") or #number > 16 or type(holder) ~= "string"
      or #holder < 1 or #holder > 128 then
    return nil, "invalid", "a number and who holds it"
  end
  local path = fs.combine(self.dir, "sids")
  local list, code, message = table_(path)
  if not list then return nil, code, message end
  local entry = list[number]
  if entry and entry.holder == holder then return entry.sid end
  if not entry and count(list) >= cdr.MAX_SIDS then return nil, "limit", "too many numbers" end
  list[number] = { sid = ids.new():sub(2), holder = holder }
  local ok
  ok, code, message = store.writeTable(path, list)
  if not ok then return nil, code, message end
  return list[number].sid
end

--- The number was given up: whoever gets it next is another subscriber.
function Records:release(number)
  local path = fs.combine(self.dir, "sids")
  local list, code, message = table_(path)
  if not list then return nil, code, message end
  if not list[number] then return true end
  list[number] = nil
  return store.writeTable(path, list)
end

return cdr
