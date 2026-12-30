-- The bank: what goes over the counter.
local B = ...
local ledger = require("biz.ledger")
local counters = require("biz.counter")
local config, domain, counterName, DATA, books, newId = B.config, B.domain, B.counterName, B.DATA, B.books, B.newId
local money, unit, cash, names, things, mismatch = B.money, B.unit, B.cash, B.names, B.things, B.mismatch
local problem = B.problem

-- The vault and the counter are biz.counter's: the number on the screen, taking in, handing out.
local counter, _, broken = counters.new({ dir = DATA, vault = config.vault or "top", counter = counterName,
  money = money, unit = unit, names = names, place = "the bank",
  heading = { config.name or domain, "https://" .. domain }, warning = function() return mismatch() end,
  problem = problem, booked = function(id) return books.done[id] ~= nil end })
assert(counter, broken)
local vault = counter.vault

-- Books first, then the coins: what could not be handed out goes back on the account.
local function payOut(id, account, amount, memo, by)
  if books.done[id] then return 0 end
  if books:balance(account) < amount then return nil, "Not enough money." end
  local held = books.items:held()
  if counter:cash(held) < books:owed() then
    return nil, "The vault holds fewer coins than the bank owes, so no money is paid out. Ask the owner."
  end
  local plan, _, why = counter:coins(amount, held)
  if not plan then return nil, why end
  local paid = 0
  local took, _, message = counter:handOut(id, account, plan, {
    book = function() return books:post(id, account, "cash", amount, memo, { by = by }) end,
    settle = function(moved)
      paid = math.min(amount, counter:value(moved))
      if paid < amount then
        books:post(id .. "-back", "cash", account, amount - paid, "not paid out", { restore = true })
      end
    end })
  if not took then return nil, message end
  if paid == 0 then return nil, counters.FULL end
  return paid
end

local function handOut(id, account, key, count, memo, by)
  if books.done[id] then return 0 end
  if not count or count < 1 then return nil, "How many?" end
  if books.items:count(account, key) < count then return nil, "Not enough items in this account." end
  if #books.items:shortfall(vault:counts()) > 0 then
    return nil, "The vault does not match the books, so no items are handed out. Ask the owner."
  end
  local moved = 0
  local took, _, message = counter:handOut(id, account, { [key] = count }, {
    book = function()
      return books:post(id, account, "cash", 0, memo,
        { by = by, items = { { from = account, to = "cash", key = key, count = count } } })
    end,
    settle = function(left)
      moved = math.min(count, left[key] or 0)
      if moved < count then
        books:post(id .. "-back", "cash", account, 0, "not handed out",
          { restore = true, items = { { from = "cash", to = account, key = key, count = count - moved } } })
      end
    end })
  if not took then return nil, message end
  if moved == 0 then return nil, counters.FULL end
  return moved
end

-- nil when the number is right, else what to say.
local function atCounter(who, code, address)
  local ok, _, why = counter:check(who, code, address)
  if not ok then return why end
end

local function leased(session) return counter:claimed(session.data.lease, session.data.name) end

-- Everything in the counter goes into the account. seen: the signature of what the person looked at. What is
-- credited is what arrived in the vault. Returns a sentence (and true when anything went in), or nil when the
-- counter changed.
local function deposit(account, seen)
  local id, moves = newId("in"), {}
  local done, code, message = counter:takeIn(id, account, {
    seen = seen,
    ready = function()
      if books:room() then return true end
      return nil, "The bank's disk is nearly full. Ask the owner."
    end,
    -- Which kinds there is room for, before anything moves.
    accept = function(key, count)
      moves[#moves + 1] = { from = "cash", to = account, key = key, count = count }
      local ok, why = books.items:check(moves)
      if not ok then moves[#moves] = nil end
      return ok, why
    end,
    book = function(value, got)
      local list = {}
      for key, count in pairs(got) do list[#list + 1] = { from = "cash", to = account, key = key, count = count } end
      local first = math.min(value, ledger.MAX)
      books:post(id, "cash", account, first, "deposit", { restore = true, items = list })
      local rest, n = value - first, 1
      while rest > 0 do
        n = n + 1
        books:post(id .. "-" .. n, "cash", account, math.min(rest, ledger.MAX), "deposit", { restore = true })
        rest = rest - ledger.MAX
      end
      return true
    end })
  if not done then
    if code == "changed" then return nil end
    return message, false
  end
  local parts = {}
  for key, count in pairs(done.items) do parts[#parts + 1] = things(count, key) end
  table.sort(parts)
  if done.value > 0 then table.insert(parts, 1, cash(done.value)) end
  local text = "Deposited " .. table.concat(parts, ", ") .. "."
  if #text > 200 then text = "Deposited " .. #parts .. " things." end
  if done.left > 0 then
    text = text .. " Some things stayed in the counter." .. (done.refused and " " .. done.refused or "")
  end
  return text, true
end

B.counter, B.vault, B.payOut, B.handOut, B.atCounter, B.leased = counter, vault, payOut, handOut, atCounter, leased
B.deposit = deposit
