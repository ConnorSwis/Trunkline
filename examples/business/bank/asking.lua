-- The bank: sign-in, and everything which waits for a yes on a phone.
local B = ...
local web = require("trunkline.web")
local secure = require("trunkline.secure")
local approve = require("biz.approve")
local ledger = require("biz.ledger")
local sites = require("biz.site")
local agree = require("biz.agree")
local trade = require("biz.trade")
local staff = require("biz.staff")
local page = staff.page
local config, domain, owner, DATA, users, books = B.config, B.domain, B.owner, B.DATA, B.users, B.books
local settings, money, unit, cash, names, itemNote = B.settings, B.money, B.unit, B.cash, B.names, B.itemNote
local things, trueName, mayOpen, actsFor, label, mayMoveItems = B.things, B.trueName, B.mayOpen, B.actsFor, B.label, B.mayMoveItems
local payOut, handOut = B.payOut, B.handOut

---------------------------------------------------------------------------- published prices
-- Buying, selling and swapping are biz.trade's, out of the bank's till.
local TILL = ledger.TILL
local market = assert(trade.new({ ledger = books, names = names, unit = unit,
  money = function(key) return money().value[key] end, place = "The bank" }))

---------------------------------------------------------------------------- the certificate, the site and the phones
local function certificate()
  return secure.loadCert(domain) or assert(secure.newCert(domain))
end
certificate()

-- The account id of whoever has a name now: a local account first, then a member.

local sessions = web.sessions({ name = "bank" })
local phone, asking

-- A new holder of a name gets nothing of the earlier one: not their phones, not what waits on them.
local function forget(name)
  -- By name: the earlier one's phones are linked under their uid, which the name no longer leads to.
  phone:unlinkAccount(name)
  for id, p in pairs(asking.pending) do
    if p.payer == name then asking:forget(id) end
  end
  for id, p in pairs(B.desk.pending) do
    if p.payer == name then B.desk.agreed:forget(id) end
  end
end

-- Sign-in, members and pages which need a signed-in person are biz.site's.
local site = assert(sites.new({ host = domain, name = config.name or domain, config = config, users = users,
  sessions = sessions, owner = owner, open = mayOpen, closed = "Ask at the counter for an account.", books = books,
  place = "the bank", forget = forget, page = page,
  home = function(response, session, note) return B.home(response, session, note) end }))

-- A phone stays with its account, not with a name which may be given to somebody else later.
phone = assert(approve.new(DATA .. "/phones",
  { host = domain, name = config.name or domain, identify = function(name) return site:identify(name) end }))

---------------------------------------------------------------------------- things waiting for a yes
-- id -> { payer (whose phone), from, to, amount, items, kind, approval, state = "asked"|"paid"|"declined"|"failed" }
-- biz.agree keeps them, asks the phone and carries out once.
-- A request can wait while people are taken off accounts: the rights are looked at again when it is carried out.
local function stillMay(p)
  local account, items = p.from, p.items or p.key
  if p.kind == "offer" then account, items = p.offer.from, p.offer.give.key
  elseif p.kind == "swap" then
    local offer = settings.offers[p.offer]
    account, items = p.from, offer and offer.want and offer.want.key
  elseif p.kind == "standing" then account = p.order.from
  elseif p.kind == "shop" or p.kind == "gift" then items = true
  elseif p.kind == "trade" then account, items = p.account, p.selling
  elseif p.kind == nil then items = false -- a payment: goods move to the payer
  end
  if not actsFor(p.payer, account) then return false end
  return not items or mayMoveItems(p.payer, account)
end

local function carryOut(p)
  if p.kind == "standing" then return books:addStanding(p.order) end
  if p.kind == "offer" then return books:addOffer(p.offer) end
  if p.kind == "swap" then return books:acceptOffer(p.offer, p.payer) end
  if p.kind == "shop" then
    settings.shops[p.from] = p.domain
    books:save()
    books:log(p.payer, "let " .. p.domain .. " deliver from " .. p.from)
    return true
  end
  if p.kind == "cashout" then
    local moved, why
    if p.key then moved, why = handOut(p.id, p.from, p.key, p.count, "withdrawal at the counter", p.by)
    else moved, why = payOut(p.id, p.from, p.amount, p.memo, p.by) end
    if not moved then return nil, why end
    books:log(p.by, "handed out " .. moved .. (p.key and " x " .. p.key or "") .. " at the counter from " .. p.from)
    return true
  end
  if p.kind == "trade" then
    local by
    if not p.selling and settings.business[p.account] then by = p.payer end
    local entry, _, why = market:carry(p, by)
    return entry, why
  end
  local by = settings.business[p.from] and p.payer or nil
  -- A gift to somebody else waits until they take it.
  if p.kind == "gift" and not actsFor(p.payer, p.to) then
    local move = p.items[1]
    p.said = "Offered to " .. p.to .. ". It stays yours until they take it."
    return books:addOffer({ id = p.id, from = p.from, to = p.to, give = { key = move.key, count = move.count } })
  end
  if p.kind == "peer" then
    local item = { id = p.id, peer = p.peer, to = p.peerTo, amount = p.amount, from = p.from, fee = settings.fee }
    settings.outbox[p.id] = item
    books:save()
    local ok, why = books:post(p.id, p.from, p.to, p.amount, p.memo, { by = by, fee = settings.fee })
    if not ok then
      settings.outbox[p.id] = nil
      books:save()
    end
    return ok, why
  end
  return books:post(p.id, p.from, p.to, p.amount, p.memo, { by = by, fee = p.fee, items = p.items })
end

-- A phone holds only a few waiting requests. Those somebody else started get a smaller share, so that nobody
-- can fill it and stop the customer's own payments.
local FROM_OTHERS = 2

asking = assert(agree.new({ approve = phone, run = carryOut, fromOthers = FROM_OTHERS, max = false, keep = 100,
  check = function(p)
    if stillMay(p) then return true end
    return nil, "You no longer have permission for this action."
  end,
  done = function(id) return books.done[id] end }))

-- Ask p.payer, on their phone, to agree. Nothing moves until they approve. p.other marks a request which was
-- not started by them.
local function ask(p, title, lines)
  lines = lines or { p.memo }
  if p.from ~= p.payer and p.kind ~= "swap" then lines[#lines + 1] = "From " .. label(p.from) end
  if (p.fee or 0) > 0 then lines[#lines + 1] = "Fee: " .. p.fee end
  local keys = {}
  if p.offer and type(p.offer) == "table" then
    keys = { p.offer.give.key, p.offer.want and p.offer.want.key }
  elseif p.kind == "swap" then
    local offer = settings.offers[p.offer]
    keys = offer and { offer.give.key, offer.want and offer.want.key } or {}
  end
  for _, move in ipairs(p.items or {}) do keys[#keys + 1] = move.key end
  keys[#keys + 1] = p.key
  local seen, at = {}, 2
  for _, key in pairs(keys) do
    if trueName(key) and not seen[key] then
      seen[key] = true
      table.insert(lines, math.min(at, #lines + 1), ("Item id: " .. trueName(key)):sub(1, 60))
      at = at + 1
    end
  end
  -- agree cuts long lines; a bank does not ask with half a sentence.
  for i = 1, math.min(6, #lines) do
    if #lines[i] > 60 then return nil, "each line is at most 60 characters" end
  end
  local asked, _, message = asking:ask(p, { title = title, amount = p.show or cash(p.amount),
    to = label(p.peerTo or p.to), lines = lines })
  return asked, message
end

-- A request to sell to the bank or buy from it. Price and number are fixed here: what the phone shows is what
-- happens, whatever the owner publishes meanwhile.
local function tradeRequest(who, account, key, count, selling)
  local quote, _, why = market:quote(account, key, count, selling)
  if not quote then return nil, why end
  local lines = { (selling and "The bank pays " or "You pay ") .. cash(quote.amount), cash(quote.price) .. " each" }
  if itemNote(key) then lines[#lines + 1] = itemNote(key) end
  ---@cast quote table
  quote.kind, quote.payer = "trade", who
  return ask(quote, ((selling and "Sell " or "Buy ") .. things(count, key)), lines)
end

B.TILL, B.market, B.certificate, B.sessions, B.phone, B.site = TILL, market, certificate, sessions, phone, site
B.asking, B.ask, B.tradeRequest = asking, ask, tradeRequest
