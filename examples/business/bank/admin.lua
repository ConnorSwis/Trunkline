-- The bank: what staff and the owner can do. The pages and the desk both call these.
local B = ...
local limit = require("trunkline.limit")
local ledger = require("biz.ledger")
local holdings = require("biz.holdings")
local owner, peers, users, books, settings, newId = B.owner, B.peers, B.users, B.books, B.settings, B.newId
local money, unit, cash, names, itemNote, things = B.money, B.unit, B.cash, B.names, B.itemNote, B.things
local remember, known, isStaff, setList, counter, vault = B.remember, B.known, B.isStaff, B.setList, B.counter, B.vault
local atCounter, deposit, TILL, market, site, ask = B.atCounter, B.deposit, B.TILL, B.market, B.site, B.ask

---------------------------------------------------------------------------- what staff and the owner can do
-- The bank's own pages and the owner's desk (docs/DESK.md) both call these, so the money rules are in one place.
-- me is the name written in the journal; boss says that it is the owner asking.
local admin = {}

function admin.open(me, name, password)
  local new = (name or ""):lower()
  if new == "cash" or new == owner or known(new) or site.members:taken(new) then return nil, "That name is taken." end
  local ok, _, why = users:register(new, password or "")
  if not ok then return nil, why end
  books:log(me, "opened an account for " .. new)
  return new
end

function admin.freeze(me, who, reason, boss)
  if not known(who) then return nil, "No such customer." end
  if isStaff(who) and not boss then return nil, "Only the owner can freeze staff." end
  if not reason or #reason < 3 then return nil, "Say why." end
  local old = settings.frozen[who]
  if old and old.owner and not boss then return nil, "The owner froze this account." end
  books:freeze(who, me, reason, boss)
  return "Frozen."
end

function admin.unfreeze(me, who, boss)
  if not known(who) then return nil, "No such customer." end
  if isStaff(who) and not boss then return nil, "Only the owner can unfreeze staff." end
  local old = settings.frozen[who]
  if old and old.owner and not boss then return nil, "The owner froze this account. Only the owner lifts it." end
  books:freeze(who, me, nil)
  return "Unfrozen."
end

function admin.deposit(me, who, code)
  if not known(who) then return nil, "No such customer." end
  local wrong = atCounter(me, code)
  if wrong then return nil, wrong end
  -- A customer's claim ends before the chests are looked at, which takes a moment.
  counter.lease = nil
  local said = deposit(who)
  books:log(me, "at the counter for " .. who .. ": " .. tostring(said))
  counter:release()
  return said
end

-- The customer agrees on their own phone: staff never take anything on their word alone. With item (a name or
-- id of something they hold) it hands out that, else money.
function admin.payOut(me, who, amount, code, item, count)
  if not known(who) then return nil, "No such customer." end
  local wrong = atCounter(me, code)
  if wrong then return nil, wrong end
  counter:release()
  local p = { id = newId("out"), kind = "cashout", payer = who, from = who, to = "cash",
    memo = "Withdrawal at the counter", other = true, by = me }
  if item and item ~= "" then
    p.key = books.items:count(who, item) > 0 and item or names:find(books.items:of(who), item)
    if not p.key or not count or books.items:count(who, p.key) < count then
      return nil, "They do not have that many of it."
    end
    p.count, p.amount, p.show = count, 0, things(count, p.key)
    return ask(p, "Take out items", { p.show, itemNote(p.key) and itemNote(p.key):sub(1, 60) or nil })
  end
  if not amount then return nil, "How much?" end
  p.amount = amount
  return ask(p, "Take out cash")
end

function admin.rules(me, fee, open)
  if not fee then return nil, "The fee is a whole number from 0 to 100." end
  settings.fee, settings.open = fee, open
  books:save()
  books:log(me, "set the fee to " .. fee .. (open and ", sign-up open" or ", sign-up closed"))
  return "Saved."
end

function admin.takeFees(me, to)
  local amount = books:balance(ledger.FEES)
  if amount <= 0 then return nil, "No fees to take." end
  if not to then return nil, "The settings name no owner account." end
  local ok, why = books:post(newId("fees"), ledger.FEES, to, amount, "fees taken", { by = me })
  if not ok then return nil, why end
  books:log(me, "took " .. amount .. " in fees")
  return "Took " .. cash(amount) .. " to " .. to .. "."
end

function admin.correct(me, from, to, amount, reason)
  from, to = (from or ""):lower(), (to or ""):lower()
  local function side(a) return a == "cash" or a == ledger.FEES or a == TILL or known(a) or peers[a:sub(7)] ~= nil end
  if not amount or not side(from) or not side(to) then return nil, "Check the two accounts and the amount." end
  local ok, why = books:correct(newId("fix"), from, to, amount, me, reason,
    holdings.cash(money(), vault:counts(), books.items:held()))
  if not ok then return nil, why end
  return "Corrected. Both sides see it."
end

function admin.correctItem(me, from, to, key, count, reason)
  from, to = (from or ""):lower(), (to or ""):lower()
  local function side(a) return a == "cash" or a == TILL or known(a) end
  if not count or not holdings.valid(key) or not side(from) or not side(to) then
    return nil, "Check the two accounts, the item and the number."
  end
  local ok, why = books:correctItem(newId("fix"), from, to, key, count, me, reason, vault:counts())
  if not ok then return nil, why end
  return "Corrected. Both sides see it."
end

-- A new list of money items. Refused when it would change what the vault is worth against what is owed.
local function setMoney(me, list, what)
  local new, why = holdings.money(list)
  if not new then return nil, why end
  local counts, held, owed = vault:counts(), books.items:held(), books:owed()
  local before, after = holdings.cash(money(), counts, held), holdings.cash(new, counts, held)
  if math.abs(after - owed) > math.abs(before - owed) or owed - after > math.max(0, owed - before) then
    return nil, "That would change what the coins in the vault are worth. Pay them out first."
  end
  setList(new)
  books:save()
  books:log(me, what)
  return "Saved."
end

local function moneyWithout(item)
  local list = {}
  for _, one in ipairs(money().list) do
    if one.item ~= item then list[#list + 1] = one end
  end
  return list
end

function admin.addMoney(me, item, value)
  if not item or not value then return nil, "Choose an item and a value." end
  local list = moneyWithout(item)
  list[#list + 1] = { item = item, value = value }
  -- A bank which had no unit of its own keeps the name it showed.
  settings.unit = settings.unit or unit()
  return setMoney(me, list, "made " .. item .. " money, worth " .. value)
end

function admin.dropMoney(me, item)
  settings.unit = settings.unit or unit()
  return setMoney(me, moneyWithout(item), "stopped taking " .. tostring(item) .. " as money")
end

function admin.unit(me, name, short)
  name, short = (name or ""):gsub("[^ -~]", ""):sub(1, 16), (short or ""):gsub("[^ -~]", ""):sub(1, 3)
  if name == "" then return nil, "Give the unit a name." end
  settings.unit, settings.sign = name, short
  books:save()
  books:log(me, "named the unit " .. name)
  return "Saved."
end

-- What lies in the counter and could become money: plain items which are not money yet.
local function candidates()
  local out, seen = {}, {}
  for _, stack in ipairs(holdings.stacks(counter.box)) do
    if stack.key == stack.name and not money().value[stack.name] and not seen[stack.name] then
      seen[stack.name] = true
      remember(counter.box, stack.slot, stack.key)
      out[#out + 1] = stack.name
    end
  end
  table.sort(out)
  return out
end

function admin.dismiss(me)
  settings.problems = {}
  books:save()
  books:log(me, "read the warnings")
  return "Cleared."
end

-- Every item: what people hold, what the vault holds.
local function vaultItems()
  local held, counts, keys = books.items:held(), vault:counts(), {}
  for key, count in pairs(counts) do
    if not money().value[key] and count > 0 then keys[key] = true end
  end
  for key in pairs(held) do keys[key] = true end
  local out = {}
  for key in pairs(keys) do out[#out + 1] = { key = key, held = held[key] or 0, have = counts[key] or 0 } end
  table.sort(out, function(a, b) return a.key < b.key end)
  return out
end

function admin.setPrice(me, key, pays, charges, limit)
  local ok, _, why = market:setPrice(key, pays, charges, limit, me)
  if not ok then return nil, why end
  return "Saved."
end

function admin.dropPrice(me, key)
  local ok, _, why = market:dropPrice(key, me)
  if not ok then return nil, why end
  return "Removed."
end

-- Money into the till from the fees or the owner's account, or out again to the owner's.
function admin.tillMoney(me, account, amount, into)
  if not amount or not account or account ~= ledger.FEES and account ~= owner then
    return nil, "Check the account and the amount."
  end
  local held, _, why = market:fund(account, amount, into, me)
  if not held then return nil, why end
  return "Till: " .. cash(held) .. "."
end

-- Stock between the owner's account and the till.
function admin.tillItems(me, key, count, into)
  if not owner then return nil, "The settings name no owner account." end
  local held, _, why = market:stock(owner, key, count, into, me)
  if not held then return nil, why end
  return "The till holds " .. held .. "."
end

B.admin, B.candidates, B.vaultItems = admin, candidates, vaultItems
