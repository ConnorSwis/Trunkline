-- The bank: money, the names of things, and who may do what.
local B = ...
local ledger = require("biz.ledger")
local holdings = require("biz.holdings")
local config, owner, DATA, books, settings = B.config, B.owner, B.DATA, B.books, B.settings

---------------------------------------------------------------------------- money and the names of things
-- The owner's list, from the desk or the settings. Nothing said means emeralds, which is saved once so that it
-- stays what is owed.
if not settings.money and not config.money then
  settings.money = { { item = "minecraft:emerald", value = 1 } }
  settings.unit = settings.unit or (not config.unit and "emerald" or nil)
  books:save()
end

local moneyNow
local function money()
  if not moneyNow then
    local list = settings.money or config.money
    local made, why = holdings.money(list or {})
    if not made then error("money in the settings: " .. why, 0) end
    moneyNow = made
  end
  return moneyNow
end

local function unit()
  return settings.unit or config.unit or "coins"
end

local function setList(new)
  settings.money, moneyNow = new.list, new
end

local function sign() return settings.sign or config.sign or "" end

-- "1 emerald", not "1 emeralds".
local function cash(amount) return amount .. " " .. (amount == 1 and unit():gsub("s$", "") or unit()) end

-- What people saw of an item when it came in.
local names = holdings.names(DATA .. "/names", function() return books.items:held() end)
local function itemName(key) return names:name(key) end
local function itemNote(key) return names:note(key) end
local function things(count, key) return names:things(count, key) end
local function trueName(key) return names:trueName(key) end
local function exactly(count, key) return names:exactly(count, key) end
local function remember(inventory, slot, key) names:remember(inventory, slot, key) end

---------------------------------------------------------------------------- who is who
local function known(name) return B.site:known(name) end

local function isOwner(name) return owner ~= nil and name == owner end
local function isStaff(name) return isOwner(name) or settings.staff[name] == true end

local function mayOpen() if settings.open ~= nil then return settings.open end return config.open ~= false end

-- May this person act for that account?
local function actsFor(who, account)
  local business = settings.business[account]
  if business then return business.people[who] ~= nil end
  return who == account
end

local function label(account)
  if account == "cash" then return "counter" end
  if account == ledger.FEES then return "bank fees" end
  if account == ledger.TILL then return "the bank" end
  return (account:gsub("^#peer:", "bank "))
end

-- Items leave a business account only by a manager: a limit on money must not be walked around with goods.
local function mayMoveItems(name, account)
  local business = settings.business[account]
  if not business then return name == account end
  return business.people[name] ~= nil and business.people[name].manager == true
end

local function shopFor(account)
  local set = settings.shops[account]
  if set ~= nil then return set or nil end
  return (config.shops or {})[account]
end

---------------------------------------------------------------------------- the vault
-- nil when the books and the vault agree, or a sentence saying how they differ.
local function mismatch()
  local counts, out = B.counter:counts(), {}
  local owed, held = books:owed(), holdings.cash(money(), counts, books.items:held())
  if held ~= owed then out[#out + 1] = ("The vault holds %d but the books say %d."):format(held, owed) end
  local short = books.items:shortfall(counts)
  if #short > 0 then
    out[#out + 1] = "The vault is short of items which customers own. No items are handed out."
  end
  return out[1] and table.concat(out, " ") or nil
end

local function problem(text)
  local list = settings.problems or {}
  list[#list + 1] = { at = os.epoch("utc"), text = text }
  while #list > 20 do table.remove(list, 1) end
  settings.problems = list
  books:save()
  books:log("bank", text)
  if printError then printError(text) end
end

-- One move of real things at a time, written down first so that a stop in the middle is noticed at the next start.

B.money, B.unit, B.sign, B.cash, B.names, B.itemName = money, unit, sign, cash, names, itemName
B.itemNote, B.things, B.trueName, B.exactly, B.remember, B.known = itemNote, things, trueName, exactly, remember, known
B.isOwner, B.isStaff, B.mayOpen, B.actsFor, B.label, B.mayMoveItems = isOwner, isStaff, mayOpen, actsFor, label, mayMoveItems
B.shopFor, B.mismatch, B.problem, B.setList = shopFor, mismatch, problem, setList
