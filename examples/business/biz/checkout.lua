-- Trunkline: the bank's side of the checkout protocol (docs/PAYMENTS.md), ready to put on your own web server:
-- paying, receipts, refunds, payments between banks, delivery from stock, and agreements by which a seller takes
-- up to an agreed amount each period. The books are a biz.ledger, the customer's yes comes from their
-- phone (biz.approve), and who is signed in comes from your accounts. Deposits, withdrawals, staff pages
-- and fees are the bank's own business. Asking and doing once is biz.agree's.
-- Failures return nil, code, message.
local agree = require("biz.agree")
require("biz.events")
local holdings = require("biz.holdings")
local http = require("trunkline.http")
local ledgers = require("biz.ledger")
local limit = require("trunkline.limit")
local web = require("trunkline.web")

local checkout = {}

checkout.MAX_PENDING = 200 -- questions asked and not yet answered
checkout.MAX_OUTBOX = 100  -- payments to other banks not yet answered
checkout.BACKOFF = { 30, 60, 300, 900, 3600 } -- seconds a bank which does not answer is left alone
checkout.EXPIRES_IN = agree.EXPIRES -- seconds a phone has to answer

local e = http.escapeHtml

local function now() return os.epoch("utc") end
local function random(n) return _G.trunkline.crypto.toHex(_G.trunkline.crypto.randomBytes(n)) end
local function whole(value, low, high)
  value = tonumber(value)
  if value and value % 1 == 0 and value >= low and value <= high then return value end
end
local function validRef(ref) return type(ref) == "string" and ref:match("^%x+$") ~= nil and #ref <= 32 end
local function validBack(back)
  return type(back) == "string" and back:match("^https://[%w%.%-]+/[%w%-]*$") ~= nil
end

local function page(response, title, ...)
  response:write("<title>", e(title), "</title><h1>", e(title), "</h1>", ...)
end

local function link(address, text) return '<p><a href="' .. e(address) .. '">' .. e(text) .. "</a></p>" end
local function hidden(name, value)
  return '<input type="hidden" name="' .. name .. '" value="' .. e(tostring(value)) .. '">'
end
local function form(action, token, button, ...)
  return '<form method="post" action="' .. action .. '">' .. hidden("_token", token) .. table.concat({ ... })
    .. '<input type="submit" value="' .. e(button) .. '"></form>'
end

local function span(seconds)
  if seconds % 86400 == 0 then
    local days = seconds / 86400
    return days == 1 and "day" or ("%d days"):format(days)
  end
  if seconds % 3600 == 0 then
    local hours = seconds / 3600
    return hours == 1 and "hour" or ("%d hours"):format(hours)
  end
  return ("%d minutes"):format(math.floor(seconds / 60))
end

local Desk = {}
Desk.__index = Desk

function Desk:_emit(kind, data, subject)
  if self.events then pcall(self.events.emit, self.events, kind, data, { subject = subject }) end
end

-- The account id of a name, as "uid@bank" when your accounts know ids.
function Desk:_who(name)
  local uid = self.accounts.uid and self.accounts:uid(name)
  return uid and (uid .. "@" .. self.domain) or name
end

function Desk:_cash(amount)
  return amount .. " " .. (amount == 1 and self.unit:gsub("s$", "") or self.unit)
end

function Desk:_known(account)
  local settings = self.ledger.settings
  return account ~= "cash" and (settings.business[account] ~= nil or settings.seen[account] ~= nil
    or self.accounts:exists(account) == true)
end

function Desk:_mayUse(name, account)
  local business = self.ledger.settings.business[account]
  if business then return business.people[name] ~= nil end
  return name == account
end

function Desk:_sign(purpose, payload)
  return self.sign(self.cert, purpose, payload, 600)
end

---------------------------------------------------------------------------- who is at the page
-- The session, and the signed-in name. Without accounts.who the module has its own sign-in form.
function Desk:_session(request, response)
  local session = self.sessions:get(request, response)
  local name
  if self.accounts.who then
    name = self.accounts.who(request, response)
  else
    name = session.data.name
    if name then
      -- The sign-in was for whoever had the name then: removed, or somebody else's now, it is over.
      local uid = self.accounts.uid and self.accounts:uid(name) or nil
      if self.accounts:exists(name) ~= true or uid ~= session.data.uid then
        session.data.name, session.data.uid, name = nil, nil, nil
      end
    end
  end
  return session, name and name:lower()
end

-- A page for a signed-in person, with the form token checked on everything which changes something.
function Desk:_signed(work)
  return function(request, response)
    local session, name = self:_session(request, response)
    local posted = request.method == "POST"
    if posted and not web.checkToken(session, request) then
      response.status = 403
      return page(response, "Expired", "<p>That form is old. Go back and reload.</p>")
    end
    local signing = posted and request.form.signin ~= nil and not self.accounts.who
    if signing then
      local given = tostring(request.form.name or ""):lower()
      local ok, _, message = self.accounts:check(given, request.form.password or "", request.remoteAddress)
      if not ok then return self:_signInPage(request, response, session, message or "Wrong name or password.") end
      self.sessions:renew(session, request, response)
      session.data.name, name = given, given
      session.data.uid = self.accounts.uid and self.accounts:uid(given) or nil
      local address = request.path .. (request.queryString ~= "" and "?" .. request.queryString or "")
      return response:redirect(address)
    end
    if not name then return self:_signInPage(request, response, session) end
    local uid = self.accounts.uid and self.accounts:uid(name)
    -- Somebody new under an old name gets none of the money: the account freezes for the owner to decide.
    if uid then self.ledger:bind(name, uid) end
    return work(request, response, session, name)
  end
end

function Desk:_signInPage(request, response, session, note)
  local action = e(request.path .. (request.queryString ~= "" and "?" .. request.queryString or ""))
  if self.accounts.who then
    response.status = 403
    return page(response, "Sign in", "<p>Sign in at the bank first, then open this page again.</p>")
  end
  page(response, "Sign in at " .. self.name, note and "<p>" .. e(note) .. "</p>" or "",
    form(action, session.token, "Sign in", hidden("signin", "yes"),
      '<p>Name <input type="text" name="name"></p><p>Password <input type="password" name="password"></p>'))
end

---------------------------------------------------------------------------- the phone's yes
function Desk:_carryOut(p)
  local ledger = self.ledger
  if p.kind == "mandate" then
    local made, why = ledger:addMandate(p.mandate)
    if not made then return nil, why end
    self:_emit("mandate.created", { mandate = made.id, payee = made.to, subject = self:_who(made.from),
      cap = made.cap, every = made.every / 1000, by = made.by }, self:_who(made.from))
    return true
  end
  local by = ledger.settings.business[p.from] and p.payer or nil
  local fresh = not ledger.done[p.id]
  local entry, why = ledger:post(p.id, p.from, p.to, p.amount, p.memo,
    { by = by, items = p.items, expires = p.expires, exp = p.exp })
  if not entry then
    if p.kind == "pay" then
      self:_emit("payment.failed", { ref = p.ref, amount = p.amount,
        code = why == "That payment link has expired." and "expired" or "denied" })
    end
    return nil, why
  end
  if fresh then
    if p.kind == "refund" then
      self:_emit("payment.refunded", { ref = p.ref, amount = p.amount, payee = p.from, payer = self:_who(p.to) },
        self:_who(p.to))
    else
      self:_emit("payment.settled", { ref = p.ref, amount = p.amount, payee = p.to, payer = self:_who(p.from) },
        self:_who(p.from))
    end
  end
  return true
end

function Desk:_settle(p) return self.agreed:settle(p) end

--- The answer of a phone arrived (the event trunkline_approval): act on it now. run() does this.
function Desk:approved(approval) return self.agreed:approved(approval) end

function Desk:_ask(p, title, shown, lines)
  local asked, _, message = self.agreed:ask(p, { title = title, amount = shown, to = p.to, lines = lines })
  if not asked then return nil, message end
  return asked
end

-- A choice of account for somebody who has business accounts; their own first.
local function choose(ledger, name)
  local businesses = ledger:businessesOf(name)
  if #businesses == 0 then return "" end
  local out = { '<p>From <select name="from"><option selected>' .. e(name) .. "</option>" }
  for _, account in ipairs(businesses) do out[#out + 1] = "<option>" .. e(account) .. "</option>" end
  return table.concat(out) .. "</select></p>"
end

local function waiting(response, p)
  return response:redirect("/wait?id=" .. p.id)
end

---------------------------------------------------------------------------- goods kept at the bank
-- What the shop says about its order, over https from the site the account's owner named.
function Desk:_orderAt(to, order, amount)
  local site = self.shop and self.shop(to)
  if not site then return {} end
  local reply = self.get("https://" .. site .. "/order?order=" .. order)
  if reply and reply.status == 404 then return {} end
  local said = reply and reply.status == 200 and #reply.body < 2048 and textutils.unserialiseJSON(reply.body)
  if type(said) ~= "table" then return nil, "The shop does not answer. Try again in a moment." end
  if said.amount ~= amount then return nil, "The price does not match the shop's. Go back to the shop." end
  if said.item ~= nil then
    local count = said.count
    if not holdings.valid(said.item) or type(count) ~= "number" or count % 1 ~= 0 or count < 1 or count > 1728 then
      return nil, "The shop asks for something this bank cannot do."
    end
    if self.ledger.items:count(to, said.item) < count then return nil, "Sold out." end
    return { item = said.item, count = count }
  end
  return { what = type(said.what) == "string" and said.what:sub(1, 40) or nil }
end

---------------------------------------------------------------------------- between banks
--- Pay someone at another bank from an account here (check first that whoever asks may spend from it). id names the payment (letters, digits, -). The money
-- leaves now; tick() tells the other bank, and gives it back when that bank refuses. true, or nil and why.
function Desk:sendToBank(id, from, peer, to, amount)
  local ledger, known = self.ledger, self.peers[peer]
  if not known then return nil, "denied", "no dealings with that bank" end
  if type(id) ~= "string" or #id > 40 or not id:match("^[%w%-]+$") then return nil, "invalid", "an id" end
  if ledger.done[id] then return true end
  local waiting = 0
  for _ in pairs(ledger.settings.outbox) do waiting = waiting + 1 end
  if waiting >= checkout.MAX_OUTBOX and not ledger.settings.outbox[id] then
    return nil, "limit", "Too many payments to other banks are waiting. Try again later."
  end
  local fee = ledger.settings.fee
  -- Noted before the money leaves: tick() drops a note whose money never left.
  ledger.settings.outbox[id] = { id = id, peer = peer, to = to, amount = amount, from = from, fee = fee }
  ledger:save()
  local ok, why = ledger:post(id, from, "#peer:" .. peer, amount, "to " .. to .. "@" .. peer, { fee = fee })
  if not ok then
    ledger.settings.outbox[id] = nil
    ledger:save()
    return nil, "denied", why
  end
  return true
end

local function deliver(self)
  local ledger = self.ledger
  local outbox = ledger.settings.outbox
  local ids = {}
  for id in pairs(outbox) do ids[#ids + 1] = id end
  table.sort(ids)
  for _, id in ipairs(ids) do
    local item = outbox[id]
    if not item then -- answered meanwhile
    elseif not ledger.done[id] then
      outbox[id] = nil -- never paid for
      ledger:save()
    elseif self.peers[item.peer] and (self.quiet[item.peer] and self.quiet[item.peer].at or 0) <= now() then
      local token = self:_sign("settle",
        { iss = self.domain, aud = item.peer, id = id, to = item.to, amount = item.amount })
      local reply = token and self.post("https://" .. item.peer .. "/settle", token)
      -- A bank which does not answer is asked less often; its other payments wait with this one.
      local answered = false
      if reply and reply.status == 409 then
        answered = true
        ledger:post(id .. "-back", "#peer:" .. item.peer, item.from, item.amount,
          "returned: " .. reply.body:sub(1, 40), { force = true })
        -- Nothing was done, so nothing is charged.
        if (item.fee or 0) > 0 then
          ledger:post(id .. "-back-fee", self.fees, item.from, item.fee, "fee returned", { force = true })
        end
        outbox[id] = nil
        ledger:save()
      elseif reply and reply.status == 200 then
        local answer, issuer = self.verify(reply.body, "settled")
        if answer and issuer == item.peer and answer.id == id then
          answered = true
          outbox[id] = nil
          ledger:save()
        end
      end
      if answered then
        self.quiet[item.peer] = nil
      elseif token then
        local tries = (self.quiet[item.peer] and self.quiet[item.peer].tries or 0) + 1
        self.quiet[item.peer] = { tries = tries,
          at = now() + checkout.BACKOFF[math.min(tries, #checkout.BACKOFF)] * 1000 }
      end
    end
  end
end

--- What is owed to other banks is told to them. Call it now and then; run() does it every 30 s.
function Desk:tick()
  deliver(self)
end

--- Loops which act on phone answers and tick() every 30 s; give it the program's scheduler (net.scheduler()).
function Desk:run(scheduler)
  scheduler:spawn(function()
    while true do
      local _, approval = os.pullEvent("trunkline_approval")
      self:approved(approval)
    end
  end)
  scheduler:spawn(function()
    while true do
      sleep(30)
      self:tick()
    end
  end)
end

---------------------------------------------------------------------------- the pages
local function handlersOf(self)
  local handlers = {}
  local ledger = self.ledger

  local function notAPayment(response)
    response.status = 400
    return page(response, "Not a payment", "<p>That link is not a payment this bank can make.</p>")
  end

  -- The account, reference and page back of a payment link; back may be left out.
  local function parts(q)
    local to, order, back = (q.to or ""):lower(), q.order or "", q.back
    if back == "" then back = nil end
    if not self:_known(to) or not validRef(order) or back ~= nil and not validBack(back) then return nil end
    return to, order, back
  end

  handlers["/pay"] = self:_signed(function(request, response, session, name)
    local q = request.method == "POST" and request.form or request.query
    local to, order, back = parts(q)
    local amount = whole(q.amount, 1, 1000000)
    if not to or not amount then return notAPayment(response) end
    local onward = back and link(back .. "?order=" .. order, "Continue") or ""
    local id = "order-" .. to .. "-" .. order
    if ledger.done[id] then return page(response, "Paid", "<p>This order is paid.</p>", onward) end
    local expires
    if q.v == "2" or q.exp ~= nil then
      expires = whole(q.exp, 1, math.floor(now() / 1000) + ledgers.MAX_EXPIRES + 60)
      if not expires then return notAPayment(response) end
      if now() > expires * 1000 then
        response.status = 410
        return page(response, "Expired", "<p>This payment link has expired. Go back to the shop for a new one. "
          .. "Nothing was paid.</p>", onward)
      end
    end
    local goods, why = self:_orderAt(to, order, amount)
    if goods and q.deliver == "1" and not goods.item then
      goods, why = nil, "This bank is not set up to deliver for this shop. Nothing was paid."
    end
    if not goods then return page(response, "Not possible", "<p>", e(why), "</p>", onward) end
    if request.method == "POST" and request.form.pay then
      local from = (request.form.from or name):lower()
      if not self:_mayUse(name, from) then
        response.status = 403
        return page(response, "Not yours", "<p>You may not use that account.</p>")
      end
      local p = { id = id, kind = "pay", ref = order, payer = name, from = from, to = to, amount = amount,
        expires = expires, memo = "Order " .. order:sub(1, 8) }
      local lines = { p.memo }
      if goods.item then
        p.items = { { from = to, to = from, key = goods.item, count = goods.count } }
        lines = { p.memo, goods.count .. " x " .. self.itemName(goods.item), "Item id: " .. goods.item,
          "Into the account of " .. from }
      end
      if from ~= name then lines[#lines + 1] = "From " .. from end
      for i, line in ipairs(lines) do lines[i] = line:sub(1, 60) end
      local asked, refused = self:_ask(p, "Pay " .. to, self:_cash(amount), lines)
      if not asked then return page(response, "Not asked", "<p>", e(refused), "</p>") end
      asked.back = back and back .. "?order=" .. order
      return waiting(response, asked)
    end
    local what = goods.item and goods.count .. " x " .. self.itemName(goods.item) or goods.what
      or q.what and tostring(q.what):sub(1, 40)
    page(response, "Pay " .. to, what and "<p>" .. e(what) .. "</p>" or "", "<p>", e(self:_cash(amount)), "</p>",
      goods.item and "<p>Goes into your account here.</p>" or "",
      form("/pay", session.token, "Ask my phone", hidden("pay", "yes"), hidden("to", to), hidden("amount", amount),
        hidden("order", order), back and hidden("back", back) or "",
        expires and hidden("v", "2") .. hidden("exp", ("%d"):format(expires)) or "",
        q.deliver == "1" and hidden("deliver", "1") or "", choose(ledger, name)))
  end)

  -- A seller gives back a payment. Only someone who may spend from the seller's account can.
  handlers["/refund"] = self:_signed(function(request, response, session, name)
    local q = request.method == "POST" and request.form or request.query
    local to, order, back = parts(q)
    local entry = to and ledger.done["order-" .. to .. "-" .. order]
    if not entry or entry.to ~= to then return notAPayment(response) end
    if not self:_mayUse(name, to) then
      response.status = 403
      return page(response, "Not yours", "<p>Sign in as someone who may spend from " .. e(to) .. ".</p>")
    end
    local onward = back and link(back .. "?order=" .. order, "Back") or ""
    local id = "refund-" .. to .. "-" .. order
    if ledger.done[id] then return page(response, "Refunded", "<p>That was given back before.</p>", onward) end
    if request.method == "POST" and request.form.refund then
      local p, why = self:_ask({ id = id, kind = "refund", ref = order, payer = name, from = to, to = entry.from,
        amount = entry.amount, exp = entry.exp, memo = "Refund " .. order:sub(1, 8) }, "Refund " .. entry.from,
        self:_cash(entry.amount), { "Refund " .. order:sub(1, 8), "From " .. to })
      if not p then return page(response, "Not asked", "<p>", e(why), "</p>") end
      p.back = back and back .. "?order=" .. order
      return waiting(response, p)
    end
    page(response, "Refund", entry.items and "<p>The goods stay with the buyer.</p>" or "", "<p>",
      e(self:_cash(entry.amount)), " from ", e(to), " back to ", e(entry.from), "</p>",
      form("/refund", session.token, "Ask my phone", hidden("refund", "yes"), hidden("to", to),
        hidden("order", order), back and hidden("back", back) or ""), back and link(back, "Do not refund") or "")
  end)

  handlers["/wait"] = self:_signed(function(request, response, _, name)
    local p = self.pending[request.query.id or ""]
    if not p or p.payer ~= name then
      return page(response, "Over", "<p>That is over. Look at your statement.</p>")
    end
    self:_settle(p)
    page(response, "Payment", "<p>", e(self.agreed:say(p)), "</p>")
    if p.state == "asked" or p.state == "paying" then
      response:write(link("/approvals", "Confirm on your phone"), link("/wait?id=" .. p.id, "Check again"))
    elseif p.back then
      response:write(link(p.back, "Continue"))
    end
  end)

  handlers["/link"] = self:_signed(function(request, response, session, name)
    if request.method == "POST" then
      local confirm, _, message = self.approve:link(name)
      if not confirm then return page(response, "Not now", "<p>", e(message), "</p>") end
      return page(response, "Link your phone", link("trunkline:install", "Install this app"),
        link(confirm, "Link this phone"))
    end
    page(response, "Link your phone", form("/link", session.token, "Link a phone"))
  end)

  ---------------------------------------------------------------- agreements (mandates)
  handlers["/mandate"] = self:_signed(function(request, response, session, name)
    local q = request.method == "POST" and request.form or request.query
    local to, ref, back = (q.to or ""):lower(), q.ref or "", q.back
    local cap, every = whole(q.cap, 1, 1000000), whole(q.every, 3600, 366 * 86400)
    local site = validBack(back) and back:match("^https://([%w%.%-]+)/")
    if not self:_known(to) or not validRef(ref) or not cap or not every or not site then
      return notAPayment(response)
    end
    local from = (request.method == "POST" and request.form.from or name):lower()
    if not self:_mayUse(name, from) then
      response.status = 403
      return page(response, "Not yours", "<p>You may not use that account.</p>")
    end
    local onward = link(back, "Continue")
    local have = ledger:findMandate(to, ref, from)
    if have and not have.cancelled then
      return page(response, "Agreed", "<p>You agreed to this before.</p>", onward)
    end
    local terms = "up to " .. self:_cash(cap) .. " every " .. span(every)
    if request.method == "POST" and request.form.agree then
      local p, why = self:_ask({ id = "agree-" .. to .. "-" .. ref, kind = "mandate", payer = name, from = from,
        to = to, mandate = { id = "m" .. random(8), from = from, to = to, cap = cap, every = every * 1000,
          by = name, iss = site:lower(), ref = ref, what = q.what and tostring(q.what):sub(1, 40) or nil } },
        "Let " .. to .. " take money", terms,
        { (site .. " may take it"):sub(1, 60), terms:sub(1, 60), "From " .. from,
          "Until you or they cancel" })
      if not p then return page(response, "Not asked", "<p>", e(why), "</p>") end
      p.back = back
      return waiting(response, p)
    end
    page(response, "Let " .. to .. " take money", q.what and "<p>" .. e(tostring(q.what):sub(1, 40)) .. "</p>" or "",
      "<p>", e(site), " may take ", e(terms), " from your account, without asking again, until you cancel it.</p>",
      form("/mandate", session.token, "Ask my phone", hidden("agree", "yes"), hidden("to", to), hidden("ref", ref),
        hidden("cap", cap), hidden("every", every), hidden("back", back),
        q.what and hidden("what", tostring(q.what):sub(1, 40)) or "", choose(ledger, name)), link(back, "No"))
  end)

  local signedCalls = limit.new(120, 60)
  -- A request from a seller's computer: the signed statement it sent, checked for this purpose.
  local function said(request, response, purpose)
    response:setHeader("Content-Type", "text/plain")
    if request.method ~= "POST" or not signedCalls:take(tostring(request.remoteAddress)) then
      response.status = 429
      return nil
    end
    local payload, issuer = self.verify(request.body, purpose)
    if not payload or payload.aud ~= self.domain then
      response.status = 403
      return nil
    end
    return payload, issuer
  end

  local function refusal(response, status, word)
    response.status = status
    return word
  end

  handlers["/charge"] = function(request, response)
    local p, issuer = said(request, response, "charge")
    if not p then return "refused" end
    local mandate = type(p.mandate) == "string" and ledger:mandate(p.mandate)
    if not mandate then return refusal(response, 409, "cancelled") end
    if issuer ~= mandate.iss or p.to ~= mandate.to or not validRef(p.ref) then
      return refusal(response, 403, "refused")
    end
    local entry, fresh = ledger:charge(mandate.id, p.ref, p.amount, p.exp)
    if not entry then
      -- Then fresh is the word. A full disk passes: the seller asks again.
      return refusal(response, fresh == "limit" and 503 or 409, fresh)
    end
    if fresh then
      self:_emit("payment.settled", { ref = p.ref, amount = entry.amount, payee = entry.to,
        payer = self:_who(entry.from), mandate = mandate.id }, self:_who(entry.from))
    end
    return self:_sign("receipt", { iss = self.domain, order = p.ref, to = entry.to, amount = entry.amount,
      at = entry.at })
  end

  local function cancelled(mandate, by)
    self:_emit("mandate.cancelled", { mandate = mandate.id, payee = mandate.to, subject = self:_who(mandate.from),
      cap = mandate.cap, every = mandate.every / 1000, by = by }, self:_who(mandate.from))
  end

  local customerCancel = self:_signed(function(request, response, session, name)
    if request.method == "POST" then
      local mandate = ledger:mandate(request.form.mandate or "")
      if not mandate or not self:_mayUse(name, mandate.from) then
        response.status = 403
        return page(response, "Not yours", "<p>That agreement is not yours.</p>")
      end
      local _, changed = ledger:cancelMandate(mandate.id, name)
      if changed then cancelled(mandate, name) end
      return page(response, "Cancelled", "<p>", e(mandate.to), " may take nothing more.</p>",
        link("/mandate/cancel", "Back"))
    end
    local accounts = ledger:businessesOf(name)
    table.insert(accounts, 1, name)
    local out = {}
    for _, account in ipairs(accounts) do
      for _, mandate in ipairs(ledger:mandatesOf(account)) do
        local _, used = ledger:mandate(mandate.id)
        out[#out + 1] = "<p>" .. e(mandate.iss .. " for " .. mandate.to .. ": up to " .. self:_cash(mandate.cap)
          .. " every " .. span(mandate.every / 1000) .. " from " .. account .. ", " .. used .. " taken now") .. "</p>"
          .. form("/mandate/cancel", session.token, "Cancel " .. mandate.to, hidden("mandate", mandate.id))
      end
    end
    page(response, "Who may take money", #out > 0 and table.concat(out) or "<p>Nobody.</p>")
  end)

  handlers["/mandate/cancel"] = function(request, response)
    if request.method ~= "POST" or request.form._token then return customerCancel(request, response) end
    local p, issuer = said(request, response, "mandate-cancel")
    if not p then return "refused" end
    local mandate = type(p.mandate) == "string" and ledger:mandate(p.mandate)
    if not mandate or mandate.iss ~= issuer then return refusal(response, 404, "unknown") end
    local _, changed = ledger:cancelMandate(mandate.id, issuer)
    if changed then cancelled(mandate, issuer) end
    return "cancelled"
  end

  handlers["/mandate/status"] = function(request, response)
    local p, issuer = said(request, response, "mandate-status")
    if not p then return "refused" end
    local mandate
    if type(p.mandate) == "string" then
      mandate = ledger:mandate(p.mandate)
    elseif type(p.ref) == "string" and type(p.to) == "string" then
      mandate = ledger:findMandate(p.to, p.ref)
    end
    if not mandate or mandate.iss ~= issuer then return refusal(response, 404, "unknown") end
    local _, used, state = ledger:mandate(mandate.id)
    return self:_sign("mandate", { iss = self.domain, aud = issuer, mandate = mandate.id, ref = mandate.ref,
      payer = mandate.from, cap = mandate.cap, every = mandate.every / 1000, used = used, state = state })
  end

  ---------------------------------------------------------------- what other sites and banks ask
  handlers["/receipt"] = function(request, response)
    local to, order = request.query.to or "", request.query.order or ""
    local kind = request.query.kind
    local refund = kind == "refund"
    local entry = ledger.done[(refund and "refund-" or "order-") .. to .. "-" .. order]
    response:setHeader("Content-Type", "text/plain")
    local delivered = entry and not refund and entry.items
    if not entry or kind == "delivery" and not delivered then
      response.status = 404
      return refund and "not refunded" or "not paid"
    end
    if delivered and kind ~= "delivery" then
      response.status = 409
      return "paid; the bank delivered the goods"
    end
    local payload = { iss = self.domain, order = order, to = to, amount = entry.amount, at = entry.at }
    if delivered then payload.item, payload.count = entry.items[1].key, entry.items[1].count end
    return self:_sign(refund and "refund" or delivered and "delivery" or "receipt", payload)
  end

  handlers["/stock"] = function(request, response)
    local asked, issuer = said(request, response, "stock")
    if not asked then return "refused" end
    local account = type(asked.to) == "string" and asked.to
    if not account or not self.shop or self.shop(account) ~= issuer then return refusal(response, 403, "not your stock") end
    local list = {}
    for key, count in pairs(ledger.items:of(account)) do
      list[#list + 1] = { key = key, name = self.itemName(key), count = count }
    end
    table.sort(list, function(a, b) return a.key < b.key end)
    return textutils.serialiseJSON({ items = list })
  end

  handlers["/settle"] = function(request, response)
    local order, issuer = said(request, response, "settle")
    if not order then return "refused" end
    local peer = self.peers[issuer]
    if not peer or not peer.theirs or type(order.id) ~= "string" or #order.id > 40
        or not order.id:match("^[%w%-]+$") or type(order.to) ~= "string" then
      return refusal(response, 403, "not an instruction for this bank")
    end
    local id = "settle-" .. issuer .. "-" .. order.id
    if not ledger.done[id] then
      local to = order.to:lower()
      if not self:_known(to) then return refusal(response, 409, "no such account") end
      local ok, why = ledger:post(id, peer.theirs:lower(), to, order.amount, "from " .. issuer)
      if not ok then return refusal(response, 409, why) end
    end
    return self:_sign("settled", { iss = self.domain, id = order.id, aud = issuer })
  end

  handlers["/approvals"] = self:_signed(function(_, response, _, name)
    page(response, "Waiting for your yes")
    for _, one in ipairs(self.approve.waiting and self.approve:waiting(name) or {}) do
      response:write(link(one.link, one.title))
    end
  end)
  if self.approve.mount then self.approve:mount(handlers) end
  return handlers
end

--- The handlers of a bank by path, and the object which runs it (run, approved, tick, sendToBank).
-- options: ledger (biz.ledger), approve (biz.approve), cert, domain, accounts (web.users, or
-- {exists(self, name), who(request, response), uid?}; with uid(self, name) an account keeps to who holds it,
-- so give it), and optionally events, name, unit, peers, shop(account)
-- -> the site which may deliver from it, itemName(key). sign, verify, get and post are given by tests.
function checkout.handlers(options)
  options = options or {}
  local ledger, approve, domain, accounts = options.ledger, options.approve, options.domain, options.accounts
  if not ledger or not approve or not options.cert or type(domain) ~= "string" or not accounts or not accounts.exists
      or not (accounts.who or accounts.check) then
    return nil, "invalid", "ledger, approve, cert, domain and accounts"
  end
  local self = setmetatable({
    ledger = ledger, approve = approve, cert = options.cert, domain = domain:lower(), accounts = accounts,
    events = options.events, name = options.name or domain, unit = options.unit or "coins",
    peers = options.peers or {}, shop = options.shop, fees = ledgers.FEES,
    itemName = options.itemName or holdings.pretty,
    sessions = web.sessions({ name = "checkout" }), quiet = {},
    sign = options.sign or function(...) return require("trunkline.secure").sign(...) end,
    verify = options.verify or function(...) return require("trunkline.secure").verifySigned(...) end,
    get = options.get or function(url) return (http.request({ url = url, timeout = 8 })) end,
    post = options.post or function(url, token)
      return (http.request({ url = url, method = "POST", body = token,
        headers = { ["Content-Type"] = "text/plain" }, timeout = 8 }))
    end,
  }, Desk)
  self.agreed = agree.new({ approve = approve, max = checkout.MAX_PENDING, keep = 0, expires = checkout.EXPIRES_IN,
    unlinked = "Link your phone first (the page /link).", broke = "The bank could not do it.",
    check = function(p)
      if self:_mayUse(p.payer, p.from) then return true end
      return nil, "You no longer have permission for this action."
    end,
    run = function(p) return self:_carryOut(p) end })
  -- The requests themselves, for a program which drops those of somebody who left.
  self.pending, self.byApproval = self.agreed.pending, self.agreed.byApproval
  if accounts.uid then
    ledger:identify(function(name) return (accounts:uid(name)) end)
  end
  return handlersOf(self), self
end

return checkout
