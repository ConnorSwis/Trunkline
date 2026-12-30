-- Trunkline: invoices, repeated invoices and agreed charges, for the one who is paid. An invoice has three
-- separate answers: approval (did the payer say yes), settlement (was it paid: through the bank, or marked by a
-- person) and fulfillment (was it delivered). Prices, grace periods and what an unpaid invoice means are yours.
-- Money moves through biz.pay and the bank's mandates (docs/PAYMENTS.md). Nothing runs by itself: call
-- tick(). Times are in ms, "every" in seconds. Failures return nil, code, message.
local db = require("trunkline.db")
local http = require("trunkline.http")
local ops = require("trunkline.ops")
require("biz.events")

local billing = {}

billing.MAX_INVOICES, billing.MAX_MANDATES, billing.MAX_CHARGES = 500, 200, 500
billing.KEEP = 30 * 86400000 -- a finished record is not dropped sooner, and only when room is needed
billing.MIN_EVERY = 3600
billing.CHECKS = 3           -- banks asked by one tick()
billing.BACKOFF = { 30, 60, 120, 300, 600, 3600 }
billing.CHARGE_LIFE = 86400  -- seconds a signed charge stays good
billing.MAX_REFS = 4

local function now() return os.epoch("utc") end
local function random(n) return _G.trunkline.crypto.toHex(_G.trunkline.crypto.randomBytes(n)) end
local function whole(value, low, high)
  return type(value) == "number" and value % 1 == 0 and value >= low and value <= high
end

local Billing = {}
Billing.__index = Billing

function Billing:_emit(kind, data, subject)
  if self.events then pcall(self.events.emit, self.events, kind, data, { subject = subject }) end
end

---------------------------------------------------------------------------- invoices
function Billing:_invoice(id)
  local rows, code, message = self.invoices:find({ key = id })
  if not rows then return nil, code, message end
  if not rows[1] then return nil, "not_found", "no such invoice" end
  return rows[1]
end

local function view(row)
  return { id = row.key, subject = row.subject, amount = row.amount, what = row.what, due = row.due,
    every = row.every, info = row.info, approval = row.approval, settlement = row.settlement,
    fulfillment = row.fulfillment, cancelled = row.cancelled, period = row.period, next = row.nextAt,
    ref = row.paidRef, by = row.by, note = row.note, paidTwice = row.double }
end

local function finished(row)
  if row.every then return false end
  return row.fulfillment == "done" or row.settlement == "refunded"
    or row.cancelled ~= nil and row.settlement == "open"
end

-- Make room: the oldest finished row past KEEP goes. What is owed either way stays.
local function room(table_, most, done)
  if (table_:count() or 0) < most then return true end
  local old = table_:find(function(row)
    return done(row) and now() - (row.ended or row.created) >= billing.KEEP
  end, { limit = 1 })
  if not old or not old[1] then return nil, "limit", "there is no room for more" end
  return table_:delete(old[1].id)
end

--- {subject (who owes), amount, what (40), due = ms, every = seconds, info}. Returns the invoice.
function Billing:create(invoice)
  if type(invoice) ~= "table" or type(invoice.subject) ~= "string" or #invoice.subject < 1
      or #invoice.subject > 80 or not whole(invoice.amount, 1, 1000000) then
    return nil, "invalid", "a subject and a whole amount"
  end
  local what, due, every = invoice.what, invoice.due, invoice.every
  if what ~= nil and (type(what) ~= "string" or #what > 40) or due ~= nil and type(due) ~= "number"
      or every ~= nil and not whole(every, billing.MIN_EVERY, 366 * 86400) then
    return nil, "invalid", "what: 40 characters; due: ms; every: an hour or more, in seconds"
  end
  if invoice.info ~= nil then
    local ok, text = pcall(textutils.serialise, invoice.info, { compact = true })
    if not ok or #text > 1024 then return nil, "invalid", "info is too large" end
  end
  local ok, code, message = room(self.invoices, self.max, finished)
  if not ok then return nil, code, message end
  local row = { key = random(8), subject = invoice.subject, amount = invoice.amount, what = what, due = due,
    every = every, info = invoice.info, approval = "none", settlement = "open", fulfillment = "none", period = 1,
    nextAt = every and (due or now()) + every * 1000 or nil, refs = {} }
  local id
  id, code, message = self.invoices:insert(row)
  if not id then return nil, code, message end
  self:_emit("invoice.created", { invoice = row.key, subject = row.subject, amount = row.amount, due = row.due,
    period = 1 }, row.subject)
  return view(row)
end

function Billing:get(id)
  local row, code, message = self:_invoice(id)
  if not row then return nil, code, message end
  return view(row)
end

--- Invoices, oldest first. filter: field values, such as {subject = uid, settlement = "open"}.
function Billing:list(filter)
  local rows, code, message = self.invoices:find()
  if not rows then return nil, code, message end
  local out = {}
  for _, row in ipairs(rows) do
    local one, fits = view(row), true
    for name, value in pairs(filter or {}) do fits = fits and one[name] == value end
    if fits then out[#out + 1] = one end
  end
  return out
end

function Billing:_change(row, changes)
  local updated, code, message = self.invoices:update(row.id, changes)
  if not updated then return nil, code, message end
  return updated
end

--- The payer said yes. subject must be the one the invoice is for.
function Billing:approve(id, subject)
  local row, code, message = self:_invoice(id)
  if not row then return nil, code, message end
  if subject ~= row.subject then return nil, "denied", "that invoice is for somebody else" end
  if row.cancelled then return nil, "revoked", "that invoice is cancelled" end
  if row.approval == "approved" then return view(row) end
  row, code, message = self:_change(row, { approval = "approved", approvedAt = now() })
  if not row then return nil, code, message end
  self:_emit("invoice.approved", { invoice = row.key, subject = row.subject, amount = row.amount,
    period = row.period }, row.subject)
  return view(row)
end

--- The page at the bank where this invoice is paid; back: an https page of yours. While one link can still be
-- paid it is given again, so that an invoice is not paid twice.
function Billing:link(id, back)
  if not self.pay then return nil, "invalid", "billing.open needs pay for links" end
  local row, code, message = self:_invoice(id)
  if not row then return nil, code, message end
  if row.cancelled then return nil, "revoked", "that invoice is cancelled" end
  if row.settlement ~= "open" then return nil, "conflict", "that invoice is settled" end
  for _, ref in ipairs(row.refs or {}) do
    local order = self.pay:check(ref)
    if order and order.state ~= "new" and order.state ~= "refunded" then
      self:settle(id)
      return nil, "conflict", "that invoice is paid"
    end
  end
  if row.url and row.urlExp and now() < row.urlExp * 1000 then return row.url end
  local order
  order, code, message = self.pay:request(row.amount, { back = back, buyer = row.subject, subject = row.subject,
    what = row.what, info = { invoice = row.key, period = row.period } })
  if not order then return nil, code, message end
  local refs = {}
  for i = math.max(1, #(row.refs or {}) - billing.MAX_REFS + 2), #(row.refs or {}) do refs[#refs + 1] = row.refs[i] end
  refs[#refs + 1] = order.ref
  local updated
  updated, code, message = self:_change(row, { refs = refs, url = order.url, urlExp = order.exp,
    checks = 0, nextCheck = now() + billing.BACKOFF[1] * 1000 })
  if not updated then return nil, code, message end
  return order.url
end

-- A paid invoice takes its order, so that nothing else hands it over, and learns of a refund.
function Billing:_take(row)
  if not self.pay or not row.paidRef then return row end
  if row.settlement ~= "paid" then return row end
  if not row.claimed then
    local order, why = self.pay:claim(row.paidRef)
    if order or why == "done" or why == "delivered" then
      return self:_change(row, { claimed = true }) or row
    elseif why == "refunded" then
      return self:_change(row, { settlement = "refunded", claimed = true, ended = now() }) or row
    end
  elseif self.pay:_refunded(row.paidRef) then
    row = self:_change(row, { settlement = "refunded", ended = now() }) or row
    self:_emit("payment.refunded", { ref = row.paidRef, amount = row.amount, payee = self.account,
      invoice = row.key }, row.subject)
  end
  return row
end

--- Ask the bank and note what it says: paid, or given back. Returns the invoice.
function Billing:settle(id)
  local row, code, message = self:_invoice(id)
  if not row then return nil, code, message end
  if not self.pay then return view(row) end
  if row.settlement == "open" or row.settlement == "manual" or row.settlement == "paid" then
    -- Every link is looked at: a second payment is for a person to give back.
    for _, ref in ipairs(row.refs or {}) do
      local order = ref ~= row.paidRef and self.pay:check(ref)
      if order and (order.state == "paid" or order.state == "done" or order.state == "delivered") then
        if row.settlement == "open" then
          -- Written here before the order is taken: a stop in between is made up by the next call.
          row, code, message = self:_change(row, { settlement = "paid", paidRef = ref, paidAt = now() })
          if not row then return nil, code, message end
        elseif not row.double then
          row = self:_change(row, { double = ref }) or row
          self:_emit("order.review", { kind = "invoice", ref = ref, op = "invoice:" .. row.key,
            reason = row.settlement == "manual" and "marked paid by hand and paid at the bank as well"
              or "paid twice at the bank" }, row.subject)
        end
      end
    end
  end
  return view(self:_take(row))
end

--- Paid outside the bank (cash, a swap): noted with who says so.
function Billing:settleManual(id, by, note)
  if type(by) ~= "string" or by == "" then return nil, "invalid", "say who took the payment" end
  local row, code, message = self:_invoice(id)
  if not row then return nil, code, message end
  if row.cancelled then return nil, "revoked", "that invoice is cancelled" end
  if row.settlement ~= "open" then return nil, "conflict", "that invoice is settled" end
  row, code, message = self:_change(row, { settlement = "manual", by = by:sub(1, 64), paidAt = now(),
    note = note and tostring(note):sub(1, 120) or nil })
  if not row then return nil, code, message end
  self:_emit("payment.settled", { invoice = row.key, amount = row.amount, manual = true, payee = self.account },
    row.subject)
  return view(row)
end

local function operation(row) return "invoice:" .. row.key .. ":" .. row.period end

--- Deliver a paid invoice, once. handler(invoice) returns true, or false and why when it did nothing; or
-- {apply, verify} as for pay:fulfil. Returns the invoice, or nil, code, message.
function Billing:fulfil(id, handler)
  local apply, verify = handler, nil
  if type(handler) == "table" then apply, verify = handler.apply, handler.verify end
  if type(apply) ~= "function" then error("fulfil needs a function", 2) end
  local row, code, message = self:_invoice(id)
  if not row then return nil, code, message end
  row = self:_take(row)
  if row.fulfillment == "done" then return nil, "done", "that was delivered before" end
  if row.fulfillment == "review" then return nil, "review", "a person has to look at this invoice" end
  if row.settlement ~= "paid" and row.settlement ~= "manual" then return nil, "unpaid", "that invoice is not paid" end
  local op = operation(row)
  row, code, message = self:_change(row, { fulfillment = "fulfilling" })
  if not row then return nil, code, message end
  local ok, result, why = self.ops:run(op, "invoice", { ref = row.key }, {
    apply = function()
      local done, problem = apply(view(assert(self:_invoice(id))))
      if done then return true end
      return false, "invalid", problem or "not delivered"
    end,
    verify = verify and function() return verify(view(assert(self:_invoice(id)))) end or nil,
  })
  row, code, message = self:_invoice(id)
  if not row then return nil, code, message end
  if ok then
    if row.fulfillment ~= "done" then
      row, code, message = self:_change(row, { fulfillment = "done", ended = now() })
      if not row then return nil, code, message end
      self:_emit("invoice.fulfilled", { invoice = row.key, subject = row.subject, amount = row.amount,
        period = row.period, op = op }, row.subject)
    end
    -- The invoice says it from here on: the operation need not take room for a week.
    self.ops:forget(op)
    return view(row)
  end
  if result == "review" then
    self:_change(row, { fulfillment = "review" })
    self:_emit("order.review", { op = op, kind = "invoice", ref = row.key, reason = tostring(why):sub(1, 80) },
      row.subject)
  elseif result ~= "busy" then
    self:_change(row, { fulfillment = "none" })
  end
  return nil, result, why
end

--- What a person found about a delivery under review: "done", "retry" or "refunded".
function Billing:resolve(id, outcome, by, note)
  local row, code, message = self:_invoice(id)
  if not row then return nil, code, message end
  if row.fulfillment ~= "review" and row.fulfillment ~= "fulfilling" then
    return nil, "conflict", "there is nothing to decide"
  end
  local ok
  ok, code, message = self.ops:resolve(operation(row), outcome, by, note)
  if not ok and code ~= "not_found" then return nil, code, message end
  local changes = outcome == "retry" and { fulfillment = "none" }
    or outcome == "done" and { fulfillment = "done", ended = now() }
    or { fulfillment = "none", settlement = "refunded", ended = now() }
  local op = operation(row)
  row, code, message = self:_change(row, changes)
  if not row then return nil, code, message end
  if outcome ~= "retry" then self.ops:forget(op) end
  return view(row)
end

--- Stop it: no further periods, no more paying. Money already paid is not given back by this.
function Billing:cancel(id, by)
  local row, code, message = self:_invoice(id)
  if not row then return nil, code, message end
  if row.cancelled then return view(row) end
  row, code, message = self:_change(row, { cancelled = now(), cancelledBy = tostring(by or ""):sub(1, 64),
    every = db.NONE, nextAt = db.NONE, ended = now() })
  if not row then return nil, code, message end
  self:_emit("invoice.cancelled", { invoice = row.key, subject = row.subject, amount = row.amount,
    period = row.period }, row.subject)
  return view(row)
end

--- Where the payee gives a paid invoice back (docs/PAYMENTS.md, refunds).
function Billing:refundLink(id, back)
  local row, code, message = self:_invoice(id)
  if not row then return nil, code, message end
  if row.settlement ~= "paid" or not row.paidRef then return nil, "invalid", "nothing was paid through the bank" end
  if type(back) ~= "string" or not back:match("^https://[%w%.%-]+/[%w%-]*$") then
    return nil, "invalid", "back is an https page of yours"
  end
  return "https://" .. self.bank .. "/refund?" .. http.buildQuery({ to = self.account, order = row.paidRef,
    back = back })
end

---------------------------------------------------------------------------- agreed charges (mandates)
function Billing:_certificate(domain)
  if self.cert then return self.cert end
  local cert = domain and require("trunkline.secure").loadCert(domain)
  if not cert then return nil, "invalid", "no certificate for " .. tostring(domain) end
  return cert
end

-- A signed question to the bank. Returns the reply, or nil, code, message.
function Billing:_ask(path, purpose, payload)
  if not self.bank or not self.domain then return nil, "invalid", "billing.open needs pay and domain" end
  local cert, code, message = self:_certificate(self.domain)
  if not cert then return nil, code, message end
  payload.iss, payload.aud = self.domain, self.bank
  local token
  token, code, message = self.sign(cert, purpose, payload, 600)
  if not token then return nil, code, message end
  local reply = self.post("https://" .. self.bank .. path, token, { ["Content-Type"] = "text/plain" })
  if not reply then return nil, "busy", "the bank does not answer" end
  return reply
end

--- The page where a customer agrees that you may take up to cap each period. {ref (1-32 hex), cap, every =
-- seconds (3600 or more), back = https page of yours, what (40)}.
function Billing:mandateUrl(request)
  if not self.bank then return nil, "invalid", "billing.open needs pay" end
  local ref, cap, every, back = request.ref, request.cap, request.every, request.back
  if type(ref) ~= "string" or not ref:match("^%x+$") or #ref > 32 or not whole(cap, 1, 1000000)
      or not whole(every, billing.MIN_EVERY, 366 * 86400) or type(back) ~= "string"
      or not back:match("^https://[%w%.%-]+/[%w%-]*$") then
    return nil, "invalid", "ref, cap, every (seconds) and back"
  end
  self.domain = self.domain or back:match("^https://([%w%.%-]+)/")
  local rows = self.mandates:find({ ref = ref })
  if not rows or not rows[1] then
    local ok, code, message = room(self.mandates, billing.MAX_MANDATES, function(row) return row.state == "cancelled" end)
    if not ok then return nil, code, message end
    ok, code, message = self.mandates:insert({ ref = ref, cap = cap, every = every, state = "asked" })
    if not ok then return nil, code, message end
  end
  return "https://" .. self.bank .. "/mandate?" .. http.buildQuery({ to = self.account, ref = ref,
    cap = ("%d"):format(cap), every = ("%d"):format(every), back = back,
    what = request.what and tostring(request.what):sub(1, 40) or nil })
end

--- What the bank says of an agreement: {mandate, ref, payer, cap, every, used, state}, by your ref.
function Billing:mandate(ref)
  if type(ref) ~= "string" then return nil, "invalid", "a ref" end
  local reply, code, message = self:_ask("/mandate/status", "mandate-status", { to = self.account, ref = ref })
  if not reply then return nil, code, message end
  if reply.status == 404 then return nil, "not_found", "nobody has agreed to that yet" end
  if reply.status ~= 200 then return nil, "busy", "the bank does not answer" end
  local said, issuer = self.verify(reply.body, "mandate")
  if not said or issuer ~= self.bank or said.aud ~= self.domain or said.ref ~= ref then
    return nil, "denied", "that answer is not from the bank"
  end
  local rows = self.mandates:find({ ref = ref })
  if rows and rows[1] then
    self.mandates:update(rows[1].id, { state = said.state, mandate = said.mandate,
      ended = said.state == "cancelled" and now() or nil })
  end
  return { mandate = said.mandate, ref = said.ref, payer = said.payer, cap = said.cap, every = said.every,
    used = said.used, state = said.state }
end

local REFUSED = { cap = "limit", cancelled = "revoked", funds = "denied", frozen = "denied", expired = "expired",
  rate_limited = "rate_limited", conflict = "conflict", limit = "limit" }

-- Sends one noted charge. "paid", or nil, code, message.
function Billing:_send(row)
  local reply, code, message = self:_ask("/charge", "charge", { mandate = row.mandate, to = self.account,
    ref = row.ref, amount = row.amount, exp = row.exp })
  local function later(why)
    self.charges:update(row.id, { nextCheck = now() + 60000 })
    return nil, "busy", why .. " Ask again with the same ref."
  end
  if not reply then
    if code == "busy" then return later("The bank does not answer.") end
    return nil, code, message
  end
  if reply.status == 409 then
    local word = reply.body:match("^[%a_]+") or "conflict"
    self.charges:update(row.id, { state = "refused", why = word, ended = now() })
    if word ~= "rate_limited" then
      self:_emit("payment.failed", { ref = row.ref, amount = row.amount, code = REFUSED[word] or "conflict" })
    end
    return nil, REFUSED[word] or "conflict", "the bank refused: " .. word
  end
  if reply.status ~= 200 then return later("The bank could not do it now.") end
  local receipt, issuer = self.verify(reply.body, "receipt")
  if not receipt or issuer ~= self.bank or receipt.order ~= row.ref or receipt.to ~= self.account
      or receipt.amount ~= row.amount then
    return later("The receipt is not right.")
  end
  self.charges:update(row.id, { state = "paid", ended = now() })
  self:_emit("payment.settled", { ref = row.ref, amount = row.amount, payee = self.account, mandate = row.mandate })
  return "paid"
end

--- Take amount under an agreement. ref (1-32 hex) names this charge: the same ref is never taken twice, so
-- after "busy" call again with it. Returns "paid", or nil, "limit" (over the cap), "revoked", "denied" (no
-- money), "rate_limited", "expired", "busy".
function Billing:charge(mandate, ref, amount)
  if type(mandate) ~= "string" or type(ref) ~= "string" or not ref:match("^%x+$") or #ref > 32
      or not whole(amount, 1, 1000000) then
    return nil, "invalid", "an agreement, a hex ref and a whole amount"
  end
  local rows, code, message = self.charges:find({ ref = ref })
  if not rows then return nil, code, message end
  local row = rows[1]
  if row then
    if row.mandate ~= mandate or row.amount ~= amount then return nil, "conflict", "that ref is another charge" end
    if row.state == "paid" then return "paid" end
    if row.state == "refused" then
      local exp = now() / 1000 < row.exp and row.exp or math.floor(now() / 1000) + billing.CHARGE_LIFE
      row, code, message = self.charges:update(row.id, { state = "sent", exp = exp })
      if not row then return nil, code, message end
    end
  else
    local ok
    ok, code, message = room(self.charges, billing.MAX_CHARGES, function(one) return one.state ~= "sent" end)
    if not ok then return nil, code, message end
    -- Noted before it is sent: a stop after the bank has taken the money is made up by tick().
    local id
    id, code, message = self.charges:insert({ ref = ref, mandate = mandate, amount = amount, state = "sent",
      exp = math.floor(now() / 1000) + billing.CHARGE_LIFE })
    if not id then return nil, code, message end
    row = self.charges:get(id)
  end
  return self:_send(row)
end

--- End an agreement.
function Billing:stopMandate(mandate)
  local reply, code, message = self:_ask("/mandate/cancel", "mandate-cancel", { mandate = mandate })
  if not reply then return nil, code, message end
  if reply.status == 404 then return nil, "not_found", "no such agreement" end
  if reply.status ~= 200 then return nil, "busy", "the bank could not do it now" end
  local rows = self.mandates:find({ mandate = mandate })
  if rows and rows[1] then self.mandates:update(rows[1].id, { state = "cancelled", ended = now() }) end
  return true
end

---------------------------------------------------------------------------- what is due
--- Ask the bank about open links (3 at a time) and unanswered charges, and begin the next period of repeated
-- invoices which were paid and delivered (never more than one open, none made up for). Returns when more is due
-- (ms), or nil.
function Billing:tick()
  local rows, code, message = self.invoices:find()
  if not rows then return nil, code, message end
  local next_, asked = nil, 0
  local function at(when)
    if not next_ or when < next_ then next_ = when end
  end
  for _, row in ipairs(rows) do
    if self.pay and row.settlement == "paid" and not row.claimed then
      row = self:_take(row)
    end
    if self.pay and row.settlement == "open" and row.nextCheck and #(row.refs or {}) > 0 then
      -- A link which has lapsed for a day is not asked about any more.
      if now() > (row.urlExp or 0) * 1000 + 86400000 then
        self:_change(row, { nextCheck = db.NONE })
      elseif row.nextCheck <= now() and asked < billing.CHECKS then
        asked = asked + 1
        local checks = (row.checks or 0) + 1
        local when = now() + billing.BACKOFF[math.min(checks + 1, #billing.BACKOFF)] * 1000
        self:_change(row, { checks = checks, nextCheck = when })
        self:settle(row.key)
        at(when)
      else
        at(row.nextCheck)
      end
    end
    if row.every and not row.cancelled and row.fulfillment == "done"
        and (row.settlement == "paid" or row.settlement == "manual") then
      if row.nextAt <= now() then
        local nextAt = row.nextAt
        while nextAt <= now() do nextAt = nextAt + row.every * 1000 end
        local updated = self:_change(row, { period = row.period + 1, approval = row.approval, settlement = "open",
          fulfillment = "none", due = row.nextAt, nextAt = nextAt, refs = {}, url = db.NONE, urlExp = db.NONE,
          paidRef = db.NONE, claimed = db.NONE, nextCheck = db.NONE, by = db.NONE, note = db.NONE,
          double = db.NONE, ended = db.NONE, last = { ref = row.paidRef, period = row.period } })
        if updated then
          self:_emit("invoice.created", { invoice = updated.key, subject = updated.subject, amount = updated.amount,
            due = updated.due, period = updated.period }, updated.subject)
        end
      else
        at(row.nextAt)
      end
    end
  end
  local sent = self.charges:find({ state = "sent" }) or {}
  table.sort(sent, function(a, b) return (a.nextCheck or 0) < (b.nextCheck or 0) end)
  local retried = 0
  for _, row in ipairs(sent) do
    if (row.nextCheck or 0) <= now() and retried < billing.CHECKS then
      retried = retried + 1
      self:_send(row)
    else
      at(math.max(row.nextCheck or 0, now()))
    end
  end
  return next_
end

--- options: pay (a biz.pay object: the bank and your account), events, domain (your host, which signs
-- charges), cert (else the stored one of domain). sign, verify and post are given by tests.
function billing.open(dir, options)
  options = options or {}
  if type(dir) ~= "string" or dir == "" then return nil, "invalid", "a directory" end
  local database = db.open(dir)
  local pay = options.pay
  return setmetatable({
    pay = pay, events = options.events, domain = options.domain, cert = options.cert,
    bank = pay and pay.bank or options.bank, account = pay and pay.account or options.account,
    max = math.min(options.max or billing.MAX_INVOICES, billing.MAX_INVOICES),
    invoices = database:table("invoices", { index = { "key" }, max = billing.MAX_INVOICES, maxBytes = 196608 }),
    mandates = database:table("mandates", { index = { "ref" }, max = billing.MAX_MANDATES }),
    charges = database:table("charges", { index = { "ref", "state" }, max = billing.MAX_CHARGES, maxBytes = 131072 }),
    ops = assert(ops.open(fs.combine(dir, "ops"))),
    sign = options.sign or function(...) return require("trunkline.secure").sign(...) end,
    verify = options.verify or function(...) return require("trunkline.secure").verifySigned(...) end,
    post = options.post or function(url, body, headers)
      return (http.request({ url = url, method = "POST", body = body, headers = headers, timeout = 8 }))
    end,
  }, Billing)
end

return billing
