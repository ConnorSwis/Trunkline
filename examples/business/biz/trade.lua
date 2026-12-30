-- Trunkline: buying, selling and swapping on the books of a biz.ledger. The owner publishes what is paid
-- and charged for an item; trade goes out of a till, an account in the same books: what it pays is money somebody
-- put there, what it sells are things it holds there. No money is ever made up. A quote fixes price and number;
-- carrying it out is one journal line, so goods and money move together or not at all. Asking the person first is
-- yours (biz.agree). Failures return nil, code, message. docs/LUA_API.md, docs/BUSINESS.md.
local holdings = require("biz.holdings")
local ledgers = require("biz.ledger")

local trade = {}

trade.MAX_PRICES = 32

local Trade = {}
Trade.__index = Trade

--- options: ledger (required); names (holdings.names); unit (word or function, "coins"); money(item) -> whether
-- it is money, which has no price; place ("The shop"), who the messages speak of; till (ledger.TILL).
-- The prices live in ledger.settings.prices and are saved with the books.
function trade.new(options)
  if not options or not options.ledger then return nil, "invalid", "a ledger" end
  local unit = options.unit or "coins"
  local books = options.ledger
  books.settings.prices = books.settings.prices or {} -- item key -> { pays, charges, limit (most the till holds) }
  return setmetatable({
    books = books, names = options.names or holdings.names(),
    unit = type(unit) == "function" and unit or function() return unit end,
    money = options.money or function() return false end,
    place = options.place or "The shop", till = options.till or ledgers.TILL,
  }, Trade)
end

local function newId(kind) return kind .. "-" .. _G.trunkline.crypto.toHex(_G.trunkline.crypto.randomBytes(8)) end

function Trade:_cash(amount) return holdings.amount(amount, self.unit()) end

--- {pays?, charges?, limit} of an item key, or nil.
function Trade:price(key) return self.books.settings.prices[key] end

--- The keys with a price, by name.
function Trade:list()
  local keys = {}
  for key in pairs(self.books.settings.prices) do keys[#keys + 1] = key end
  return self.names:sort(keys)
end

--- "pays 4 coins, charges 5 coins".
function Trade:text(key)
  local price, out = self:price(key) or {}, {}
  if price.pays then out[#out + 1] = "pays " .. self:_cash(price.pays) end
  if price.charges then out[#out + 1] = "charges " .. self:_cash(price.charges) end
  return table.concat(out, ", ")
end

--- Publish a price. by: written in the audit log. true, or nil, code, message.
function Trade:setPrice(key, pays, charges, limit, by)
  if not holdings.valid(key) or self.money(key) then return nil, "invalid", "Choose an item which is not money." end
  if not pays and not charges then
    return nil, "invalid", "Say what " .. self.place:lower() .. " pays, what it charges, or both."
  end
  if pays and charges and charges < pays then
    return nil, "invalid", "The sell price must cover the buy price."
  end
  if not limit then return nil, "invalid", "Say how many " .. self.place:lower() .. " holds at most." end
  if not self:price(key) and #self:list() >= trade.MAX_PRICES then return nil, "limit", "That is enough prices." end
  self.books.settings.prices[key] = { pays = pays, charges = charges, limit = limit }
  self.books:save()
  self.books:log(by or "?", "set the price of " .. self.names:name(key) .. ": " .. self:text(key) .. ", holds " .. limit)
  return true
end

function Trade:dropPrice(key, by)
  if not self:price(key) then return nil, "not_found", "That has no price." end
  self.books.settings.prices[key] = nil
  self.books:save()
  self.books:log(by or "?", "took away the price of " .. self.names:name(key))
  return true
end

--- What it would be for `account` to sell (selling) or buy `count` of an item now. The result keeps price and
-- number whatever is published meanwhile: show it, get a yes, carry(it).
-- -> {id, account, key, count, selling, price, amount, limit, from, to, memo, items} (from pays to the amount)
function Trade:quote(account, key, count, selling)
  local offer = self:price(key)
  local price
  if offer then
    if selling then price = offer.pays else price = offer.charges end
  end
  if not price then
    return nil, "not_found", self.place .. (selling and " does not buy that." or " does not sell that.")
  end
  if not count then return nil, "invalid", "How many?" end
  local books, till = self.books, self.till
  local amount, stock = price * count, books.items:count(till, key)
  if amount > ledgers.MAX then return nil, "limit", "That is too much at once." end
  if selling then
    if books.items:count(account, key) < count then
      return nil, "not_enough", "Not enough items in this account."
    end
    if stock + count > offer.limit then
      return nil, "limit", self.place .. " takes " .. math.max(0, offer.limit - stock) .. " more of those."
    end
    if books:balance(till) < amount then
      return nil, "not_enough", self.place .. " cannot pay that much now. It can buy "
        .. math.floor(books:balance(till) / price) .. "."
    end
  else
    if stock < count then return nil, "not_enough", self.place .. " has " .. stock .. " to sell." end
    if books:balance(account) < amount then return nil, "not_enough", "Not enough money." end
  end
  local from, to = account, till
  if selling then from, to = till, account end
  return { id = newId("trade"), account = account, key = key, count = count, selling = selling, price = price,
    amount = amount, limit = offer.limit, from = from, to = to,
    memo = (selling and "sold " or "bought ") .. self.names:things(count, key),
    items = { { from = to, to = from, key = key, count = count } } }
end

--- Carry a quote out, once per id. by: who did it for a business account. -> the journal entry.
function Trade:carry(quote, by)
  local books, move = self.books, quote.items[1]
  if books.done[quote.id] then return books.done[quote.id] end
  if quote.selling then
    local price = self:price(move.key)
    local limit = price and price.limit or quote.limit
    if books.items:count(self.till, move.key) + move.count > limit then
      return nil, "limit", self.place .. " has enough of those by now."
    end
    if books:balance(self.till) < quote.amount then
      return nil, "not_enough", self.place .. " cannot pay that now."
    end
  end
  local entry, why = books:post(quote.id, quote.from, quote.to, quote.amount, quote.memo,
    { by = by, items = quote.items })
  if not entry then return nil, "denied", why end
  return entry
end

--- Money from an account into the till (into) or out of the till to it. -> what the till holds now.
function Trade:fund(account, amount, into, by)
  local from, to = self.till, account
  if into then from, to = account, self.till end
  local ok, why = self.books:post(newId("till"), from, to, amount, into and "into the till" or "out of the till",
    { by = by })
  if not ok then return nil, "denied", why end
  self.books:log(by or "?", "moved " .. amount .. (into and " into" or " out of") .. " the till")
  return self.books:balance(self.till)
end

--- Stock between an account and the till. -> how many the till holds now.
function Trade:stock(account, key, count, into, by)
  if not count or not holdings.valid(key) then return nil, "invalid", "How many?" end
  local from, to = self.till, account
  if into then from, to = account, self.till end
  local ok, why = self.books:post(newId("till"), from, to, 0, into and "into the till" or "out of the till",
    { by = by, items = { { from = from, to = to, key = key, count = count } } })
  if not ok then return nil, "denied", why end
  self.books:log(by or "?", "moved " .. self.names:things(count, key) .. (into and " into" or " out of") .. " the till")
  return self.books.items:count(self.till, key)
end

---------------------------------------------------------------------------- swaps between two accounts
--- One side of a swap in words: {amount = n} or {key = k, count = n}.
function Trade:half(side)
  return side.amount and self:_cash(side.amount) or self.names:exactly(side.count, side.key)
end

--- An offer to swap, checked; nothing is published or set aside. give and want are {amount = n} or
-- {key = k, count = n}. After the giver's yes: ledger:addOffer(offer). The other side: ledger:offersOf(name), and
-- after their yes ledger:acceptOffer(offer.id, name), which moves both sides in one line or nothing.
function Trade:offer(from, to, give, want)
  if not (give.amount or give.count) or not (want.amount or want.count) then
    return nil, "invalid", "Enter both sides of the trade."
  end
  if give.amount and want.amount then return nil, "invalid", "One side of a swap is an item." end
  if from == to then return nil, "invalid", "That is the same account." end
  if give.key and self.books.items:count(from, give.key) < give.count then
    return nil, "not_enough", "You don't have enough items."
  end
  return { id = newId("sw"), from = from, to = to, give = give, want = want }
end

return trade
