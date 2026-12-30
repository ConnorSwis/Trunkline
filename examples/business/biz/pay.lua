-- Trunkline: take payments through a bank which speaks the checkout protocol (docs/PAYMENTS.md). The buyer
-- goes to the bank's page and back; the site then asks for the bank's signed receipt and believes nothing else.
-- When the bank delivered the goods itself (docs/PAYMENTS.md) the order is "delivered" and claim() gives nothing,
-- so nothing is handed over twice.
--
-- A payment link says until when it may be paid (v=2&exp=), so a bank refuses a late one and may forget old
-- references. fulfil() hands a paid order over once, also across restarts, and resume() looks again for orders
-- whose buyer never came back.
-- Failures return nil, code, message.
local http = require("trunkline.http")
local db = require("trunkline.db")
local ops = require("trunkline.ops")
require("biz.events")

local pay = {}

pay.MAX_AMOUNT = 1000000
pay.KEEP = 3600000 -- an unpaid order is kept this long, in milliseconds
pay.PER_BUYER, pay.MAX_UNPAID = 5, 200
pay.MAX_ORDERS = 500
pay.MAX_BYTES, pay.ROOM = 196608, 8192 -- of the table of orders; ROOM is kept free for a new one
pay.EXPIRES = 3600           -- seconds a new payment link may be paid
pay.MAX_EXPIRES = 30 * 86400 -- a bank refuses a longer one
pay.CHECKS = 3               -- orders resume() asks the bank about at one time
pay.BACKOFF = { 30, 60, 120, 300, 600 }

local Pay = {}
Pay.__index = Pay

local function now() return os.epoch("utc") end

local function random()
  return _G.trunkline.crypto.toHex(_G.trunkline.crypto.randomBytes(16))
end

function Pay:_row(ref)
  local rows, code, message = self.table:find({ ref = ref })
  if not rows then return nil, code, message end
  if not rows[1] then return nil, "not_found", "no such order" end
  return rows[1]
end

-- Asking the bank takes a while, and another request for the same order runs meanwhile: what was read before may
-- be old. Only an order which is still in the state expected is moved on.
function Pay:_advance(ref, from, changes)
  local row, code, message = self:_row(ref)
  if not row or row.state ~= from then return row, code, message end
  local updated
  updated, code, message = self.table:update(row.id, changes)
  if not updated then return nil, code, message end
  return updated, nil, nil, true
end

function Pay:_receiptUrl(ref)
  return "https://" .. self.bank .. "/receipt?" .. http.buildQuery({ to = self.account, order = ref })
end

function Pay:_emit(kind, data, subject)
  if self.events then pcall(self.events.emit, self.events, kind, data, { subject = subject }) end
end

-- An order whose link can still be paid is not thrown away.
local function lapsed(row)
  return now() - row.created >= pay.KEEP and (not row.exp or now() > row.exp * 1000)
end

-- A buyer may have paid without coming back, so an old order is only thrown away when the bank says so.
function Pay:_room(buyer)
  local mine, all, old = 0, 0, {}
  for _, row in ipairs(self.table:find({ state = "new" }) or {}) do
    if lapsed(row) then
      old[#old + 1] = row
    else
      all = all + 1
      if row.buyer == buyer then mine = mine + 1 end
    end
  end
  for i = 1, math.min(#old, 3) do
    local reply = self.fetch(self:_receiptUrl(old[i].ref))
    if reply and reply.status == 404 then
      self.table:delete(old[i].id)
    elseif reply and (reply.status == 200 or reply.status == 409) then
      self:check(old[i].ref)
    end
  end
  -- Only finished orders go, the oldest first, when rows or bytes run out. One waiting for goods or for a person
  -- stays.
  while (self.table:count() or 0) >= pay.MAX_ORDERS or self.table:bytes() > pay.MAX_BYTES - pay.ROOM do
    local done = self.table:find(function(row)
      return row.state == "done" or row.state == "refunded" or row.state == "delivered"
    end, { limit = 1 })
    if not done or not done[1] or not self.table:delete(done[1].id) then break end
  end
  if (self.table:count() or 0) >= pay.MAX_ORDERS then return false end
  return mine < pay.PER_BUYER and all < pay.MAX_UNPAID
end

--- Start a payment. options: back (optional: https page of this site, one path part, where the bank sends the
-- buyer with ?order=), buyer (who asks, such as request.remoteAddress), info (kept with the order), what (a few words the
-- bank shows beside the price), subject (whom it is for: an account id), expires (seconds the link may be paid,
-- 3600). Returns the order
-- {ref, amount, state, url, exp}: send the buyer to url.
function Pay:request(amount, options)
  options = options or {}
  if type(amount) ~= "number" or amount % 1 ~= 0 or amount < 1 or amount > pay.MAX_AMOUNT then
    return nil, "invalid", "The price must be a whole number of coins."
  end
  local back = options.back
  if back ~= nil and (type(back) ~= "string" or not back:match("^https://[%w%.%-]+/[%w%-]*$")) then
    return nil, "invalid", "Paying needs https: give this site a padlock (cert <name>)."
  end
  local buyer = tostring(options.buyer or "")
  if not self:_room(buyer) then return nil, "limit", "Too many unpaid orders. Pay one, or try again later." end
  -- Money is not taken for what could not be noted as handed over.
  local free, why = self.ops:room()
  if not free and why == "limit" then
    return nil, "limit", "No new orders just now: too many wait to be handed over."
  end
  local seconds = options.expires or self.expires
  if type(seconds) ~= "number" or seconds % 1 ~= 0 or seconds < 60 or seconds > pay.MAX_EXPIRES then
    return nil, "invalid", "A payment link lasts from a minute to 30 days."
  end
  local ref = random()
  local exp = math.floor(now() / 1000) + seconds
  local id, code, message = self.table:insert({ ref = ref, amount = amount, state = "new", buyer = buyer,
    info = options.info, exp = exp, subject = options.subject })
  if not id then return nil, code, message end
  local order = self.table:get(id)
  order.url = "https://" .. self.bank .. "/pay?" .. http.buildQuery({
    to = self.account, amount = tostring(amount), order = ref, back = back, v = "2", exp = ("%d"):format(exp),
    what = options.what and tostring(options.what):sub(1, 40) or nil })
  return order
end

--- The order, asking the bank while it is not paid. state: "new", "paid", "fulfilling", "review" (a person has
-- to look), "done" (handed over), "delivered" (the bank put the goods in the buyer's account) or "refunded".
function Pay:check(ref)
  local row, code, message = self:_row(ref)
  if not row or row.state ~= "new" then return row, code, message end
  local reply = self.fetch(self:_receiptUrl(ref))
  if reply and reply.status == 409 then
    local proof = self.fetch(self:_receiptUrl(ref) .. "&kind=delivery")
    local said, who = nil, nil
    if proof and proof.status == 200 then said, who = self.verify(proof.body, "delivery") end
    if said and who == self.bank and said.order == ref and said.to == self.account and said.amount == row.amount then
      return (self:_advance(ref, "new", { state = "delivered", paid = now() }))
    end
    return row
  end
  if not reply or reply.status ~= 200 then return row end
  local receipt, issuer = self.verify(reply.body, "receipt")
  -- Signed by our bank, for this order, to us, for the right amount.
  if not receipt or issuer ~= self.bank or receipt.order ~= ref or receipt.to ~= self.account
      or receipt.amount ~= row.amount then
    return row
  end
  local paid, problem, detail, mine = self:_advance(ref, "new", { state = "paid", paid = now() })
  if mine then
    self:_emit("payment.settled", { ref = ref, amount = row.amount, payee = self.account,
      invoice = type(row.info) == "table" and row.info.invoice or nil }, row.subject)
  end
  return paid, problem, detail
end

-- True when the bank says, signed, that the seller gave the money back.
function Pay:_refunded(ref)
  local reply = self.fetch(self:_receiptUrl(ref) .. "&kind=refund")
  if not reply or reply.status ~= 200 then return false end
  local said, who = self.verify(reply.body, "refund")
  return said ~= nil and said ~= false and who == self.bank and said.order == ref and said.to == self.account
end

--- The paid order, the first time only: it is marked done before you hand anything over. Otherwise nil.
function Pay:claim(ref)
  local row, code, message = self:check(ref)
  if not row then return nil, code, message end
  if row.state == "delivered" then return nil, "delivered", "the bank has put it in the buyer's account" end
  if row.state ~= "paid" then return nil, row.state == "done" and "done" or "unpaid", "nothing to hand over" end
  if self:_refunded(ref) then
    local _, _, _, mine = self:_advance(ref, "paid", { state = "refunded" })
    if mine then self:_emit("payment.refunded", { ref = ref, amount = row.amount, payee = self.account }, row.subject) end
    return nil, "refunded", "the money was given back"
  end
  local done, why, problem, mine = self:_advance(ref, "paid", { state = "done" })
  if mine then return done end
  if not done then return nil, why, problem end
  return nil, "done", "nothing to hand over"
end

---------------------------------------------------------------------------- handing over once
-- The operation which hands this order over. A release() after it starts another.
local function operation(row)
  return "order:" .. row.ref .. (row.round and ":" .. row.round or "")
end

local function steps(self, ref, handler)
  local apply, verify = handler, nil
  if type(handler) == "table" then apply, verify = handler.apply, handler.verify end
  return {
    apply = function()
      local order = assert(self:_row(ref))
      local ok, why = apply(order)
      if ok then return true end
      return false, "invalid", why or "the order was not handed over"
    end,
    verify = verify and function() return verify(assert(self:_row(ref))) end or nil,
  }
end

--- Hand a paid order over, once. handler(order) returns true when it did, or false and why when it did nothing.
-- Give {apply = handler, verify = function(order) -> "done"|"not_done"|"unknown"} when the world can be looked
-- at after a stop in the middle; without verify such an order goes to "review". Returns the order, then "done",
-- or nil, code, message ("done" when it was handed over before).
function Pay:fulfil(ref, handler)
  if type(handler) ~= "function" and not (type(handler) == "table" and type(handler.apply) == "function") then
    error("fulfil needs a function", 2)
  end
  local row, code, message = self:check(ref)
  if not row then return nil, code, message end
  if row.state == "delivered" then return nil, "delivered", "the bank has put it in the buyer's account" end
  if row.state == "refunded" then return nil, "refunded", "the money was given back" end
  if row.state == "done" then return nil, "done", "nothing to hand over" end
  if row.state == "review" then return nil, "review", "a person has to look at this order" end
  if row.state == "new" then return nil, "unpaid", "nothing to hand over" end
  if row.state == "paid" then
    if self:_refunded(ref) then
      self:_advance(ref, "paid", { state = "refunded" })
      return nil, "refunded", "the money was given back"
    end
    local claimed, why, problem, mine = self:_advance(ref, "paid", { state = "fulfilling" })
    if not mine then
      if not claimed then return nil, why, problem end
      return nil, "busy", "that order is being handled"
    end
    row = claimed
  end
  local op = operation(row)
  if row.op ~= op then row = self.table:update(row.id, { op = op }) or row end
  local ok, result, why = self.ops:run(op, "order", { ref = ref }, steps(self, ref, handler))
  local after = self:_row(ref)
  if not after then return nil, "not_found", "no such order" end
  if ok then
    -- When this cannot be written, the row stays "fulfilling" and the next call finds the operation done.
    if after.state == "fulfilling" then
      after = self.table:update(after.id, { state = "done", done = now() }) or after
    end
    -- The order says it from here on: the operation need not take room for a week.
    if after.state == "done" then self.ops:forget(op) end
    return after, "done"
  end
  if result == "review" then
    local _, _, _, mine = self:_advance(ref, "fulfilling", { state = "review" })
    if mine then self:_emit("order.review", { op = op, kind = "order", ref = ref, reason = tostring(why):sub(1, 80) }) end
  elseif result ~= "busy" then
    -- Nothing happened: paid and waiting again.
    self:_advance(ref, "fulfilling", { state = "paid" })
  end
  return nil, result, why
end

--- Orders which need a person, with what is known.
function Pay:review()
  local out = self.table:find({ state = "review" }) or {}
  for _, row in ipairs(out) do
    local record = self.ops:get(row.op)
    row.evidence = record and record.evidence
  end
  return out
end

--- What a person found about an order under review: "done", "retry" (nothing was handed over) or "refunded".
function Pay:resolve(ref, outcome, by, note)
  local row, code, message = self:_row(ref)
  if not row then return nil, code, message end
  if row.state ~= "review" and row.state ~= "fulfilling" then return nil, "conflict", "there is nothing to decide" end
  local ok
  ok, code, message = self.ops:resolve(row.op, outcome, by, note)
  if not ok and code ~= "not_found" then return nil, code, message end
  local updated
  updated, code, message = self.table:update(row.id, { state = outcome == "retry" and "paid" or outcome })
  if updated and outcome ~= "retry" then self.ops:forget(row.op) end
  return updated, code, message
end

--- Look again, without the buyer: asks the bank about unpaid orders (at most 3 at a time, after 30 s, a minute,
-- 2, 5, 10 minutes, then hourly until the link has lapsed) and, with a handler as for fulfil(), hands over what
-- is paid or was left in the middle. Call it at the start and every 30 s. Returns how many orders it handed over
-- and how many it asked about. Orders of an invoice are left to biz.billing.
function Pay:resume(handler)
  local asked, handed = 0, 0
  local function asking(row)
    return now() <= (row.exp and row.exp * 1000 or row.created + pay.KEEP) + 86400000
  end
  -- What was paid while this program was not running for long is asked about once after it starts, however old.
  if not self.unasked then
    self.unasked = {}
    for _, row in ipairs(self.table:find(function(row) return row.state == "new" and not asking(row) end) or {}) do
      self.unasked[row.id] = true
    end
  end
  local waiting = self.table:find(function(row)
    if row.state ~= "new" then return false end
    if self.unasked[row.id] then return true end
    return (row.nextCheck or row.created + pay.BACKOFF[1] * 1000) <= now() and asking(row)
  end) or {}
  -- The one looked at longest ago first.
  table.sort(waiting, function(a, b) return (a.nextCheck or a.created) < (b.nextCheck or b.created) end)
  for i = 1, math.min(#waiting, pay.CHECKS) do
    local row = waiting[i]
    local checks = (row.checks or 0) + 1
    local pause = now() - row.created < pay.KEEP and pay.BACKOFF[math.min(checks + 1, #pay.BACKOFF)] or 3600
    self.table:update(row.id, { checks = checks, nextCheck = now() + pause * 1000 })
    self:check(row.ref)
    self.unasked[row.id] = nil
    asked = asked + 1
  end
  if handler then
    local open = self.table:find(function(row)
      return (row.state == "fulfilling" or row.state == "paid")
        and not (type(row.info) == "table" and row.info.invoice)
    end) or {}
    -- The one which failed longest ago first.
    table.sort(open, function(a, b)
      if (a.tried or 0) ~= (b.tried or 0) then return (a.tried or 0) < (b.tried or 0) end
      return a.id < b.id
    end)
    for i = 1, math.min(#open, 8) do
      if self:fulfil(open[i].ref, handler) then
        handed = handed + 1
      else
        self.table:update(open[i].id, { tried = now() })
      end
    end
  end
  return handed, asked
end

--- After claim(), when handing over failed: the order is paid and waiting again.
function Pay:release(ref)
  local row = self:_row(ref)
  if row and row.state == "done" then
    return self.table:update(row.id, { state = "paid", round = row.op and (row.round or 0) + 1 or nil })
  end
  return nil, "invalid", "that order was not claimed"
end

--- Orders, newest first. query as for db find, such as {state = "paid"}.
function Pay:orders(query)
  return self.table:find(query, { sort = "created", desc = true })
end

--- options: bank (its host name), account (yours at that bank), data (folder) or db, events (a
-- trunkline.events journal to tell), expires (seconds a payment link may be paid, 3600).
function pay.new(options)
  if type(options) ~= "table" or type(options.bank) ~= "string" or type(options.account) ~= "string" then
    error("pay.new needs bank and account", 2)
  end
  local data = options.data or "/srv/pay"
  local database = options.db or db.open(fs.combine(data, "db"))
  return setmetatable({
    bank = options.bank:lower(), account = options.account:lower(),
    events = options.events, expires = options.expires or pay.EXPIRES,
    ops = options.ops or assert(ops.open(options.db and fs.combine(options.db.dir, "ops") or fs.combine(data, "ops"))),
    table = database:table("_orders", { index = { "ref", "state" }, max = pay.MAX_ORDERS + 1, maxBytes = pay.MAX_BYTES }),
    fetch = options.fetch or function(url) return (http.request({ url = url, timeout = 8 })) end,
    verify = options.verify or function(...) return require("trunkline.secure").verifySigned(...) end,
  }, Pay)
end

return pay
