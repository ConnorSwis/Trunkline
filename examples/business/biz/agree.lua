-- Trunkline: ask a person on their phone and do something once if they say yes. A request has an id of yours; it
-- is checked again at the moment it is carried out, the same id is not done twice, and with a file the results
-- survive a restart. The phone is a biz.approve object. Failures return nil, code, message.
-- docs/LUA_API.md.
local store = require("trunkline.store")

local agree = {}

agree.EXPIRES = 180 -- seconds a phone has to answer
agree.MAX = 200     -- questions asked and not yet answered
agree.KEEP = 50     -- answered ones remembered, so that a page can still say what happened

local Agree = {}
Agree.__index = Agree

--- options:
--   approve      biz.approve object (required)
--   run(p)       do it: true, or nil and why (required). Make it safe to meet the same p.id twice.
--   check(p)     asked again just before run: true, or nil and why
--   done(id)     whether that id has happened already, so that it is not asked again
--   path         file which keeps requests and their results across restarts (left out: memory only)
--   max, keep    bounds (max = false: only the phone's own limits)
--   fromOthers   requests with p.other which may wait for one payer (nil: no limit)
--   unlinked     what to say when the payer has no phone linked
--   broke        what p.why says when run raised an error
--   expires      seconds the phone has to answer
function agree.new(options)
  if not options or not options.approve or type(options.run) ~= "function" then
    return nil, "invalid", "approve and run(p)"
  end
  local self = setmetatable({
    approve = options.approve, run_ = options.run, check = options.check, done = options.done, path = options.path,
    max = options.max == nil and agree.MAX or options.max, keep = options.keep or agree.KEEP,
    fromOthers = options.fromOthers, unlinked = options.unlinked or "Link your phone first.",
    broke = options.broke or "It could not be done.", expires = options.expires or agree.EXPIRES,
    pending = {}, byApproval = {},
  }, Agree)
  for id, p in pairs(self.path and store.readTable(self.path, {}) or {}) do
    -- Cut off in the middle: done if your books say so, else nobody can tell.
    if p.state == "paying" then
      if self.done and self.done(id) then p.state = "paid"
      else p.state, p.why = "failed", "It was cut off. Look before you ask again." end
    end
    self.pending[id], self.byApproval[p.approval] = p, p
  end
  return self
end

function Agree:_save()
  if self.path then assert(store.writeTable(self.path, self.pending)) end
end

--- The request with this id: state "asked", "paying", "paid", "declined" or "failed" (why says why).
function Agree:get(id) return self.pending[id] end

--- Forget a request; nothing is done when its answer arrives.
function Agree:forget(id)
  local p = self.pending[id]
  if not p then return end
  self.pending[id], self.byApproval[p.approval] = nil, nil
  self:_save()
end

--- Act on the answer of p, if there is one by now.
function Agree:settle(p)
  if p.state ~= "asked" then return end
  local state = self.approve:result(p.approval)
  if state == "pending" then return end
  if state ~= "approved" then
    p.state = state == "declined" and "declined" or "failed"
    return self:_save()
  end
  p.state = "paying" -- so that nobody else carries it out as well
  self:_save()
  local ran, ok, why = pcall(function()
    if self.check then
      local may, refused = self.check(p)
      if not may then return nil, refused end
    end
    return self.run_(p)
  end)
  p.state = ran and ok and "paid" or "failed"
  if ran then p.why = why else p.why = self.broke end
  self:_save()
  if not ran then error(ok, 0) end
end

--- The answer of a phone arrived (the event trunkline_approval). run() does this.
function Agree:approved(approval)
  local p = self.byApproval[approval]
  if p then self:settle(p) end
end

function Agree:_waitingFrom(payer)
  local n = 0
  for _, p in pairs(self.pending) do
    if p.other and p.payer == payer then
      self:settle(p)
      if p.state == "asked" then n = n + 1 end
    end
  end
  return n
end

--- Ask p.payer, on their phone, to agree. p: {id, payer, ...your fields}; p.other marks a request which was not
-- started by the payer. shown: {title, amount (the price or the things), to, lines?}. Text longer than the phone
-- shows is cut, not refused: title and to at 60, amount at 30, the first 6 lines at 60 each. Where cut text
-- would mislead, check the lengths before you ask.
-- Returns p (p.state "asked"), the earlier request with this id, or {id, state = "paid"} when done(id) says so;
-- or nil, code, message.
function Agree:ask(p, shown)
  if self.done and self.done(p.id) then return { id = p.id, state = "paid" } end
  local old = self.pending[p.id]
  if old and (old.state == "asked" or old.state == "paying") then
    if old.payer ~= p.payer then return nil, "busy", "Somebody else is paying that at this moment." end
    return old
  end
  if p.other and self.fromOthers and self:_waitingFrom(p.payer) >= self.fromOthers then
    return nil, "limit", "They already have requests waiting. Try again later."
  end
  local size, count = 0, 0
  for _, one in pairs(self.pending) do
    if self.max then self:settle(one) end
    size = size + 1
    if one.state == "asked" then count = count + 1 end
  end
  if size > self.keep then
    for id, one in pairs(self.pending) do
      if one.state ~= "asked" and one.state ~= "paying" then self:forget(id) end
    end
  end
  if self.max and count >= self.max then return nil, "limit", "Too many requests are waiting. Try again later." end
  local lines = {}
  for i = 1, math.min(6, #(shown.lines or {})) do lines[i] = shown.lines[i]:sub(1, 60) end
  local approval, code, message = self.approve:ask(p.payer, { title = shown.title:sub(1, 60),
    amount = shown.amount and shown.amount:sub(1, 30), to = shown.to and shown.to:sub(1, 60), lines = lines,
    expires = self.expires })
  if not approval then return nil, code, code == "not_found" and self.unlinked or message end
  p.approval, p.state = approval, "asked"
  self.pending[p.id], self.byApproval[approval] = p, p
  self:_save()
  return p
end

local SAID = { asked = "Now approve it on the phone.", paying = "Working.", declined = "Declined. Nothing was moved." }

--- The sentence for a page which waits. p.said, when run set it, is what a success says.
function Agree:say(p)
  if p.state == "paid" then return p.said or "Done." end
  if p.state == "failed" then return "Not done. " .. (p.why or "It was not answered in time.") end
  return SAID[p.state]
end

--- Act on phone answers as they arrive; give it the program's scheduler (net.scheduler()).
function Agree:run(scheduler)
  scheduler:spawn(function()
    while true do
      local _, approval = os.pullEvent("trunkline_approval")
      self:approved(approval)
    end
  end)
end

return agree
