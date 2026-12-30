-- Trunkline: an operation which happens once, across restarts. What is about to be done is written down before
-- it is done; after a stop in between, "verify" looks at the world and says whether it happened. When nothing
-- can tell, a person decides (review), with what is known as evidence. Failures return nil, code, message.
local items = require("trunkline.items")
local store = require("trunkline.store")

local ops = {}

ops.MAX = 200        -- operations not yet finished
ops.MAX_REVIEW = 50
ops.MAX_RESULTS = 200 -- finished ones which keep their result
ops.MAX_DONE = 1000  -- finished ids remembered
ops.KEEP = 7 * 86400000 -- ms: a finished id is not forgotten sooner, unless its owner calls forget()
ops.MAX_MARKS = 512  -- inventory and item pairs whose last move is remembered
ops.MAX_DATA, ops.MAX_RESULT, ops.MAX_EVIDENCE = 2048, 1024, 512

local function now() return os.epoch("utc") end

local function serialise(value)
  local ok, text = pcall(textutils.serialise, value, { compact = true })
  if ok then return text end
end

local Ops = {}
Ops.__index = Ops

local running = {} -- "dir id" -> true while this program is at work on it

function Ops:_load()
  local records, code, message = store.readTable(self.path, {})
  if not records then return nil, code, message end
  return records
end

function Ops:_save(records)
  return store.writeTable(self.path, records)
end

local function counts(records)
  local open, review, done = 0, 0, {}
  for id, one in pairs(records) do
    if one.state == "done" then done[#done + 1] = { id = id, at = one.at, result = one.result ~= nil }
    else
      open = open + 1
      if one.state == "review" then review = review + 1 end
    end
  end
  table.sort(done, function(a, b)
    if a.at ~= b.at then return a.at < b.at end
    return a.id < b.id
  end)
  return open, review, done
end

-- Room for one more. Nothing unfinished goes, except what failed: that did not happen, and may be asked again.
function Ops:_room(records)
  local open, review, done = counts(records)
  if review >= ops.MAX_REVIEW then return nil, "limit", "too many operations wait for a person" end
  if open >= self.max then
    local oldest
    for id, one in pairs(records) do
      -- One which moved a part is not nothing: forgetting it would move that part again.
      if one.state == "failed" and not (type(one.data) == "table" and (one.data.moved or 0) > 0)
          and (not oldest or one.at < records[oldest].at) then
        oldest = id
      end
    end
    if not oldest then return nil, "limit", "too many unfinished operations" end
    records[oldest] = nil
  end
  local i = 1
  while #done - i + 1 >= self.maxDone and done[i] and now() - done[i].at >= ops.KEEP do
    records[done[i].id], i = nil, i + 1
  end
  if #done - i + 1 >= self.maxDone then return nil, "limit", "too many operations this week" end
  -- Results are kept for the newest only.
  for j = i, #done - ops.MAX_RESULTS do records[done[j].id].result = nil end
  return true
end

--- Whether one more operation could be noted now: true, or nil, "limit", why. Writes nothing.
function Ops:room()
  local records, code, message = self:_load()
  if not records then return nil, code, message end
  return self:_room(records)
end

function Ops:_done(records, id, record, result, outcome)
  local kept = result
  if kept ~= nil and #(serialise(kept) or string.rep("x", ops.MAX_RESULT + 1)) > ops.MAX_RESULT then kept = nil end
  records[id] = { kind = record.kind, state = "done", at = now(), result = kept, outcome = outcome,
    by = record.by, note = record.note }
  return self:_save(records)
end

function Ops:_review(records, id, record, evidence)
  record.state, record.at, record.evidence = "review", now(), tostring(evidence):sub(1, ops.MAX_EVIDENCE)
  local ok, code, message = self:_save(records)
  if not ok then return nil, code, message end
  if self.events then
    pcall(self.events.emit, self.events, "order.review",
      { op = id, kind = record.kind, ref = type(record.data) == "table" and record.data.ref or nil,
        reason = record.evidence:sub(1, 80) })
  end
  return nil, "review", record.evidence
end

--- Drop a finished record at once: for a caller which has written the outcome down itself (an order marked done),
-- so that finished work does not count against the room for new operations.
function Ops:forget(id)
  local records, code, message = self:_load()
  if not records then return nil, code, message end
  local record = records[id]
  if not record then return true end
  if record.state ~= "done" then return nil, "conflict", "that operation is not finished" end
  records[id] = nil
  return self:_save(records)
end

local function ask(verify, data, id)
  if not verify then return "unknown", "nothing can tell whether it happened" end
  local ok, verdict, evidence = pcall(verify, data, id)
  if not ok then return "unknown", "the check failed: " .. tostring(verdict) end
  if verdict == "done" or verdict == "not_done" then return verdict, evidence end
  return "unknown", evidence or "the check cannot tell"
end

function Ops:_run(id, kind, data, steps)
  local records, code, message = self:_load()
  if not records then return nil, code, message end
  local record = records[id]
  if record and record.kind ~= kind then return nil, "conflict", "that id belongs to another operation" end
  if record and record.state == "done" then
    if record.outcome == "refunded" then return nil, "conflict", "that was refunded" end
    return true, record.result
  end
  if record and record.state == "review" then return nil, "review", record.evidence end
  if record and record.state == "doing" then
    -- Stopped in the middle: what happened?
    local verdict, evidence = ask(steps.verify, record.data, id)
    if verdict == "done" then
      local ok
      ok, code, message = self:_done(records, id, record, nil)
      if not ok then return nil, code, message end
      return true
    elseif verdict ~= "not_done" then
      return self:_review(records, id, record, evidence)
    end
  end
  if not record then
    local ok
    ok, code, message = self:_room(records)
    if not ok then return nil, code, message end
    record = { kind = kind }
    records[id] = record
  end
  if data ~= nil then record.data = data end
  local size = serialise(record.data or {})
  if not size or #size > ops.MAX_DATA then return nil, "invalid", "the data cannot be kept" end
  record.state, record.at = "doing", now()
  local saved
  saved, code, message = self:_save(records)
  if not saved then return nil, code, message end

  local ran, done, result, why = pcall(steps.apply, record.data, id)
  -- The disk as it is now: another program may have written while this one was at work.
  records = assert(self:_load())
  record = records[id] or record
  records[id] = record
  if not ran then
    local verdict, evidence = ask(steps.verify, record.data, id)
    if verdict == "done" then
      self:_done(records, id, record, nil)
      return true
    elseif verdict == "not_done" then
      record.state, record.at = "failed", now()
      self:_save(records)
      return nil, "invalid", tostring(done)
    end
    return self:_review(records, id, record, evidence or done)
  end
  if done then
    -- The effect happened even when this cannot be written: the record then stays "doing" for verify.
    local kept = self:_done(records, id, record, result)
    return true, result, not kept and "unsaved" or nil
  end
  record.state, record.at = "failed", now()
  self:_save(records)
  return nil, result or "invalid", why
end

--- Do something once. steps.apply(data, id) returns true and a result, or nothing done: false, code, message.
-- steps.verify(data, id), asked after a stop in the middle, returns "done", "not_done" or "unknown", evidence.
-- Returns true and the result (again, when it was done before), or nil, code, message; code "review" means a
-- person has to look, "busy" that it is running now.
function Ops:run(id, kind, data, steps)
  if type(id) ~= "string" or #id < 1 or #id > 64 or type(kind) ~= "string" or #kind > 32 then
    return nil, "invalid", "an id and a kind"
  end
  if type(steps) ~= "table" or type(steps.apply) ~= "function" then return nil, "invalid", "steps.apply is missing" end
  local lock = self.path .. " " .. id
  if running[lock] then return nil, "busy", "that is being done" end
  running[lock] = true
  local out = table.pack(pcall(self._run, self, id, kind, data, steps))
  running[lock] = nil
  if not out[1] then error(out[2], 0) end
  return table.unpack(out, 2, out.n)
end

--- The record {id, kind, state, at, data?, result?, evidence?, outcome?}.
function Ops:get(id)
  local records, code, message = self:_load()
  if not records then return nil, code, message end
  local record = records[id]
  if not record then return nil, "not_found", "no such operation" end
  record.id = id
  return record
end

--- Operations which need a person: {id, kind, at, data, evidence}, oldest first.
function Ops:review()
  local records, code, message = self:_load()
  if not records then return nil, code, message end
  local out = {}
  for id, one in pairs(records) do
    if one.state == "review" then
      out[#out + 1] = { id = id, kind = one.kind, at = one.at, data = one.data, evidence = one.evidence }
    end
  end
  table.sort(out, function(a, b)
    if a.at ~= b.at then return a.at < b.at end
    return a.id < b.id
  end)
  return out
end

--- What a person found: "done" (it happened), "retry" (it did not: the next run does it), "refunded".
function Ops:resolve(id, outcome, by, note)
  if outcome ~= "done" and outcome ~= "retry" and outcome ~= "refunded" then
    return nil, "invalid", "done, retry or refunded"
  end
  if type(by) ~= "string" or by == "" then return nil, "invalid", "say who decided" end
  local records, code, message = self:_load()
  if not records then return nil, code, message end
  local record = records[id]
  if not record then return nil, "not_found", "no such operation" end
  if record.state ~= "review" and record.state ~= "failed" and record.state ~= "doing"
      or running[self.path .. " " .. id] then
    return nil, "conflict", "there is nothing to decide"
  end
  record.by, record.note = by:sub(1, 64), note and tostring(note):sub(1, 120) or nil
  if outcome == "retry" then
    record.state, record.at, record.evidence = "pending", now(), nil
    return self:_save(records)
  end
  return self:_done(records, id, record, nil, outcome == "refunded" and "refunded" or nil)
end

---------------------------------------------------------------------------- moving real things
local function count(name, key)
  local inventory = peripheral.wrap(name)
  if not inventory then return nil end
  local total = 0
  for _, stack in ipairs(items.stacks(inventory)) do
    if stack.key == key then total = total + stack.count end
  end
  return total
end

---------------------------------------------------------------------------- which move touched what last
-- Counts say what happened only while no other move of the same item has touched either inventory since. Each
-- move leaves its mark on both before anything goes; a file beside the operations keeps the last mark of each.
local function marksOf(self)
  return store.readTable(self.path .. "-moves", {})
end

local function sides(d)
  return d.from .. " " .. d.item, d.to .. " " .. d.item
end

function Ops:_mark(d)
  local marks, code, message = marksOf(self)
  if not marks then return nil, code, message end
  -- The time first, so that the oldest mark sorts first.
  local mark = ("%015d-%s"):format(now(), _G.trunkline.crypto.toHex(_G.trunkline.crypto.randomBytes(6)))
  local a, b = sides(d)
  marks[a], marks[b] = mark, mark
  local keys = {}
  for key in pairs(marks) do keys[#keys + 1] = key end
  if #keys > ops.MAX_MARKS then
    -- A move whose mark is gone can only be decided by a person.
    table.sort(keys, function(x, y) return marks[x] < marks[y] end)
    for i = 1, #keys - ops.MAX_MARKS do marks[keys[i]] = nil end
  end
  local ok
  ok, code, message = store.writeTable(self.path .. "-moves", marks)
  if not ok then return nil, code, message end
  d.mark = mark
  return true
end

local function checkMove(self, d)
  -- The mark is written before anything moves.
  if not d.mark then return "not_done" end
  local marks = marksOf(self) or {}
  local a, b = sides(d)
  if marks[a] ~= d.mark or marks[b] ~= d.mark then
    return "unknown", ("%s x %d: another move touched %s or %s since it began"):format(d.item,
      d.count - d.moved, d.from, d.to)
  end
  local nowFrom, nowTo = count(d.from, d.item), count(d.to, d.item)
  if not nowFrom or not nowTo then return "unknown", "an inventory is not there" end
  local out, into, rest = d.before.from - nowFrom, nowTo - d.before.to, d.count - d.moved
  if out == 0 and into == 0 then return "not_done" end
  if out == rest and into == rest then return "done" end
  return "unknown", ("%s x %d: %d left %s and %d arrived in %s since it began")
    :format(d.item, rest, out, d.from, into, d.to)
end

--- Decide the moves an earlier run left in the middle, while the inventories are still as it left them. Call it
-- at the start, before anything new moves. One whose inventories are not there yet is left for later.
function Ops:settle()
  local records, code, message = self:_load()
  if not records then return nil, code, message end
  local ids = {}
  for id, one in pairs(records) do
    if one.state == "doing" and one.kind == "move" and not running[self.path .. " " .. id] then ids[#ids + 1] = id end
  end
  table.sort(ids)
  for _, id in ipairs(ids) do
    local record = records[id]
    local d = record.data
    if type(d) == "table" and d.from and d.to and d.item and count(d.from, d.item) and count(d.to, d.item) then
      local verdict, evidence = checkMove(self, d)
      if verdict == "done" then
        self:_done(records, id, record, nil)
      elseif verdict == "not_done" then
        record.state, record.at = "failed", now()
        self:_save(records)
      else
        self:_review(records, id, record, evidence)
      end
    end
  end
  return true
end

--- Move items between two inventories on the network, once. transfer: id, from, to (peripheral names), item
-- ("mod:name", or "mod:name@hash"), count. Returns true and how many, or nil, code, message. With the code "full"
-- a fourth value says how many of count have been moved by now; the rest can be tried again. After a restart the counts decide only when no other move of that item has
-- touched either inventory since; otherwise, and when they fit neither way, a person looks.
function Ops:move(transfer)
  if type(transfer) ~= "table" then return nil, "invalid", "a transfer is a table" end
  local from, to, item, wanted = transfer.from, transfer.to, transfer.item, transfer.count
  if type(from) ~= "string" or type(to) ~= "string" or from == to or not items.valid(item)
      or type(wanted) ~= "number" or wanted % 1 ~= 0 or wanted < 1 or wanted > items.MAX_COUNT then
    return nil, "invalid", "from, to, item and count"
  end
  local known = self:get(transfer.id)
  local moved = known and known.data and known.data.moved or 0
  local had = count(from, item)
  local there = count(to, item)
  local data = known and known.data
  if not known or known.state == "failed" or known.state == "pending" then
    if not had or not there then return nil, "not_found", "an inventory is not there" end
    data = { from = from, to = to, item = item, count = wanted, moved = moved,
      before = { from = had, to = there } }
  end
  local ops_, sofar = self, nil
  local ok, result, why = self:run(transfer.id, "move", data, {
    apply = function(d, id)
      local source = peripheral.wrap(d.from)
      if not source then return false, "not_found", "the inventory is gone" end
      -- Marked, and the mark kept with the record, before anything goes.
      local marked, code, message = ops_:_mark(d)
      if not marked then return false, code, message end
      local records = ops_:_load()
      if not records or not records[id] then return false, "invalid", "the operations cannot be read" end
      records[id].data.mark = d.mark
      marked, code, message = ops_:_save(records)
      if not marked then return false, code, message end
      local left = d.count - d.moved
      for _, stack in ipairs(items.stacks(source)) do
        if left <= 0 then break end
        if stack.key == d.item then
          left = left - (tonumber(source.pushItems(d.to, stack.slot, math.min(left, stack.count))) or 0)
        end
      end
      if left <= 0 then return true, d.count end
      sofar = d.count - left
      -- Some did not go: remember how many did, so that a retry moves only the rest.
      records = ops_:_load()
      if records and records[id] then
        -- The counts to compare with after a stop move along: what went before is not "the rest".
        local kept = records[id].data
        local newly = d.count - left - d.moved
        kept.before = { from = kept.before.from - newly, to = kept.before.to + newly }
        kept.moved = d.count - left
        ops_:_save(records)
      end
      return false, "full", left .. " could not be moved"
    end,
    verify = function(d) return checkMove(ops_, d) end,
  })
  if result == "full" then return nil, result, why, sofar end
  if not ok then return nil, result, why end
  return true, wanted
end

--- options: max (unfinished operations, 200), events (told of operations which need a person).
function ops.open(dir, options)
  options = options or {}
  if type(dir) ~= "string" or dir == "" then return nil, "invalid", "a directory" end
  if not fs.exists(dir) then fs.makeDir(dir) end
  return setmetatable({ dir = dir, path = fs.combine(dir, "ops"), max = options.max or ops.MAX,
    maxDone = options.maxDone or ops.MAX_DONE, events = options.events }, Ops)
end

return ops
