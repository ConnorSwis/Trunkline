-- The exchange's hook (open-platform-details section 4): <data>/hook.lua returns {ask = function(q), used =
-- function(u)}, both optional. It runs inside pbxd. ask may not wait. used may wait (it can call a peripheral such
-- as a change of a router's record with a requestId): it runs apart from the exchange's own work, one record at a time, and whoever runs the
-- exchange hands the computer's events to hook:event. What it has not been told yet is kept in <data>/used; what it has been told about numbers, addresses and call records in <data>/hooked.
-- Without the file nothing is asked and nothing is written.
local store = require("trunkline.store")

local hooks = {}
hooks.QUEUE = 256
hooks.SLOW_MS = 500
hooks.LIMIT_MS = 2000
-- How long one used() may take, waiting included.
hooks.USED_MS = 10000
local SLOW_TIMES = 3

local Hook = {}
Hook.__index = Hook

--- options: data (directory), log(line), clock() in seconds.
function hooks.new(options)
  return setmetatable({ data = options.data, log = options.log, clock = options.clock, name = "hook.lua",
    fail = "allow", slow = 0, logged = -math.huge }, Hook)
end

function Hook:_problem(text)
  self.failing = true
  -- An error may be any value, also one whose metatable fails when it is turned into text.
  if type(text) ~= "string" then text = "an error which is not text" end
  if self.clock() - self.logged < 60 then return end
  self.logged = self.clock()
  self.log("HOOK " .. text:sub(1, 160))
end

-- One call of the hook's code, in a coroutine of its own. An endless loop is ended after LIMIT_MS by a count
-- hook. ComputerCraft's own time limit is not enough: code which catches its first error runs on until the
-- computer is switched off, and two loops without a yield in between do the same.
-- Returns true and the first two results, or false; and whether it was slow.
function Hook:_run(f, ...)
  local start = os.epoch("utc")
  local run = coroutine.create(f)
  local function stop()
    if os.epoch("utc") - start < hooks.LIMIT_MS then return end
    debug.sethook(run, stop, "", 1) -- again at once, in whatever caught this
    error("the hook ran too long", 2)
  end
  debug.sethook(run, stop, "", 1000)
  local ok, a, b = coroutine.resume(run, ...)
  local slow = os.epoch("utc") - start > hooks.SLOW_MS
  if slow then
    self.slow = self.slow + 1
    if self.slow >= SLOW_TIMES then
      self.off, self.failing = true, true
      self.log("HOOK off until the file changes: too slow " .. SLOW_TIMES .. " times")
    end
  end
  if not ok then
    self:_problem(a)
  elseif coroutine.status(run) ~= "dead" then
    self:_problem("the hook may not wait")
    ok = false
  end
  return ok, slow, a, b
end

--- Loads the file again if its name or text changed.
function Hook:refresh(name, fail)
  self.name, self.fail = name or "hook.lua", fail or "allow"
  if not self.data then return end
  local path = fs.combine(self.data, self.name)
  local text = store.read(path)
  if text == self.text then return end
  self.text, self.functions, self.off, self.failing, self.slow, self.logged = text, nil, nil, nil, 0, -math.huge
  if not text then return end
  local env = setmetatable({ require = require }, { __index = _ENV })
  local chunk, problem = load(text, "@" .. self.name, "t", env)
  if not chunk then return self:_problem(problem) end
  local ok, _, value = self:_run(chunk)
  if not ok then return end
  -- rawget here and below: no code of the hook runs outside its coroutine.
  local ask, used
  if type(value) == "table" then ask, used = rawget(value, "ask"), rawget(value, "used") end
  if type(value) ~= "table" or (ask ~= nil and type(ask) ~= "function")
      or (used ~= nil and type(used) ~= "function") then
    return self:_problem("it must return {ask = function, used = function}")
  end
  self.functions = { ask = ask, used = used }
end

--- nil, or what the exchange's screen should say.
function Hook:status()
  if self.text and self.failing then return "HOOK failing" end
end

function Hook:_failed()
  if self.fail == "refuse" then return false, "the exchange cannot take this now" end
  return true
end

--- May this happen? Returns true and maxSeconds or nil; or false and a reason.
function Hook:ask(question)
  if not self.text then return true end
  if not self.functions or self.off then return self:_failed() end
  if not self.functions.ask then return true end
  local ok, _, a, b = self:_run(self.functions.ask, question)
  if not ok then return self:_failed() end
  local allow, reason, max = a, b, nil
  if type(a) == "table" then allow, reason, max = rawget(a, "allow"), rawget(a, "reason"), rawget(a, "maxSeconds") end
  if allow == nil then allow = true end
  if type(allow) ~= "boolean" or (reason ~= nil and type(reason) ~= "string")
      or (max ~= nil and (type(max) ~= "number" or not (max >= 1 and max <= 86400))) then
    self:_problem("ask returned something else than allowed")
    return self:_failed()
  end
  self.failing = self.off
  if not allow then return false, ((reason or "refused"):gsub("[^\32-\126]", "?"):sub(1, 60)) end
  return true, max and math.floor(max) or nil
end

---------------------------------------------------------------------------- what was used
--- True when there is somebody to tell: a hook with used(), or one which should work and does not.
function Hook:listens()
  return self.data ~= nil and self.text ~= nil and (not self.functions or self.functions.used ~= nil)
end

function Hook:_load()
  if self.queue then return end
  self.queue = store.readTable(fs.combine(self.data, "used"), {}) or {}
  local state = store.readTable(fs.combine(self.data, "hooked"), {}) or {}
  state.numbers, state.online = state.numbers or {}, state.online or {}
  self.state = state
end

function Hook:_add(record)
  self.queue[#self.queue + 1] = record
  local dropped = 0
  while #self.queue > hooks.QUEUE do
    table.remove(self.queue, 1)
    dropped = dropped + 1
  end
  if dropped > 0 then
    self.lost = (self.lost or 0) + dropped
    self.log("HOOK used() is behind: " .. self.lost .. " records dropped")
  end
  self.dirty = true
end

--- Writes the records first: cut off in between, something is told twice rather than never.
function Hook:save()
  if not self.dirty and not self.stateDirty then return end
  if self.dirty then
    local ok, _, problem = store.writeTable(fs.combine(self.data, "used"), self.queue)
    if not ok then return self:_problem(problem) end
    self.dirty = false
  end
  if self.stateDirty then
    local ok, _, problem = store.writeTable(fs.combine(self.data, "hooked"), self.state)
    if not ok then return self:_problem(problem) end
    self.stateDirty = false
  end
end

--- A call or text: {id, kind, from, to, seconds}.
function Hook:used(record)
  if not self:listens() then return end
  self:_load()
  self:_add(record)
  self:save()
end

local function idOf(...)
  local crypto = _G.trunkline.crypto
  return crypto.toHex(crypto.sha256(table.concat({ ... }, "\n"))):sub(1, 32)
end

--- current: {[number] = who holds it}. What changed since the hook was last told. A full queue waits.
function Hook:numbers(current)
  if not self:listens() then return end
  self:_load()
  local known = self.state.numbers
  local function tell(number, holder, state)
    if #self.queue >= hooks.QUEUE then return false end
    self:_add({ id = idOf("number", number, holder, state), kind = "number", number = number, state = state })
    self.stateDirty = true
    return true
  end
  for number, holder in pairs(known) do
    if current[number] ~= holder and tell(number, holder, "released") then
      known[number] = nil
      self.state.online[number], self.state.online[number .. "/texts"] = nil, nil
    end
  end
  for number, holder in pairs(current) do
    if known[number] == nil and tell(number, holder, "assigned") then known[number] = holder end
  end
  self:save()
end

--- A number logged in from address; told when that changes. use keeps a phone and a text program apart.
function Hook:online(number, address, use)
  if not self:listens() then return end
  self:_load()
  local key = use and (number .. "/" .. use) or number
  if self.state.online[key] == address then return end
  self.state.online[key] = address
  self.stateDirty = true
  self:_add({ id = idOf("online", key, address, tostring(os.epoch("utc"))), kind = "online", number = number,
    address = address })
  self:save()
end

--- Calls which have ended, from the exchange's call records (trunkline.cdr). From the moment there is a hook.
function Hook:calls(records, record)
  if not self:listens() then return end
  self:_load()
  if not self.state.calls then
    self.state.calls, self.stateDirty = records.closed.seq, true
  elseif records.closed.seq > self.state.calls and #self.queue < hooks.QUEUE then
    local rows, last = records:list({ since = self.state.calls, max = hooks.QUEUE - #self.queue })
    for _, row in ipairs(rows) do self:_add(record(row)) end
    self.state.calls, self.stateDirty = last, true
  end
  self:save()
end

-- used() runs in a coroutine which is resumed by hand, so that it can wait without the exchange waiting. A
-- stretch without waiting has ask's limit, the whole record hooks.USED_MS.
function Hook:_resume(job, ...)
  local start = os.epoch("utc")
  local function stop()
    local now = os.epoch("utc")
    if now - start < hooks.LIMIT_MS and now - job.started < hooks.USED_MS then return end
    debug.sethook(job.run, stop, "", 1)
    error("used() ran too long", 2)
  end
  debug.sethook(job.run, stop, "", 1000)
  local ok, value = coroutine.resume(job.run, ...)
  job.busy = job.busy + os.epoch("utc") - start
  if not ok then
    self:_problem(value)
  elseif coroutine.status(job.run) ~= "dead" then
    job.filter = value
    return
  end
  self:_finish(job, ok)
end

-- One which fails goes to the back and is tried again at the next tick. Time spent waiting is not slowness.
function Hook:_finish(job, ok)
  self.job = nil
  local slow = job.busy > hooks.SLOW_MS
  if slow then
    self.slow = self.slow + 1
    if self.slow >= SLOW_TIMES then
      self.off, self.failing = true, true
      self.log("HOOK off until the file changes: too slow " .. SLOW_TIMES .. " times")
    end
  end
  -- An overflow while it ran may have dropped the record already.
  for i = 1, #self.queue do
    if self.queue[i] == job.record then
      table.remove(self.queue, i)
      if ok then self.dirty = true else self.queue[#self.queue + 1] = job.record end
      break
    end
  end
  if ok then self.failing = self.off end
  -- After a slow one the computer has to yield before it can take another.
  job.again = ok and not slow
end

--- Tells the hook what waits, one record after another, until one waits, fails or nothing is left.
function Hook:deliver()
  local job = self.job
  if job then
    if os.epoch("utc") - job.started >= hooks.USED_MS then
      self:_problem("used() ran too long")
      self:_finish(job, false)
      self:save()
    end
    return
  end
  if not self.functions or not self.functions.used or self.off or not self:listens() then return end
  self:_load()
  while self.queue[1] and not self.off do
    local record, copy = self.queue[1], {}
    for key, value in pairs(record) do copy[key] = value end
    job = { record = record, run = coroutine.create(self.functions.used), started = os.epoch("utc"), busy = 0 }
    self.job = job
    self:_resume(job, copy)
    if self.job or not job.again then break end
  end
  self:save()
end

--- Every event of the computer, for a used() which waits.
function Hook:event(name, ...)
  local job = self.job
  if not job or job.filter and job.filter ~= name and name ~= "terminate" then return end
  self:_resume(job, name, ...)
  if self.job then return end
  self:save()
  if job.again then self:deliver() end
end

return hooks
