-- Trunkline: the things a bank holds for people as themselves (the second ledger) and which items are money.
-- The ledger here is filled from the bank's journal only (biz.ledger): a line which moves money and items
-- does both or neither. Items, their names and the chests are trunkline.items, also offered here under the old
-- names. docs/BUSINESS.md, docs/LUA_API.md.
local items = require("trunkline.items")

local holdings = {}

for _, name in ipairs({ "key", "split", "valid", "pretty", "describe", "names", "chests", "Chests", "stacks",
    "MAX_COUNT", "MAX_NAMES" }) do
  holdings[name] = items[name]
end

holdings.MAX_KINDS = 64     -- kinds of item in one account
holdings.MAX_ACCOUNTS = 200 -- accounts which hold items
holdings.MAX_HOLDINGS = 1000 -- kinds over all accounts
holdings.RESERVE = 4        -- kinds every account may hold however full the bank is
holdings.MAX_MONEY = 16     -- items which count as money
holdings.MAX_VALUE = 100000

--- "1 emerald", "5 emeralds".
function holdings.amount(n, unit)
  return n .. " " .. (n == 1 and unit:gsub("s$", "") or unit)
end

---------------------------------------------------------------------------- the second ledger
local Book = {}
Book.__index = Book

function holdings.new() return setmetatable({ accounts = {} }, Book) end

function Book:count(account, key) return (self.accounts[account] or {})[key] or 0 end

function Book:_add(account, key, change)
  if account == "cash" then return end -- the world outside
  local mine = self.accounts[account] or {}
  local after = (mine[key] or 0) + change
  mine[key] = after ~= 0 and after or nil
  self.accounts[account] = next(mine) and mine or nil
end

--- moves: { {from, to, key, count} }. From the journal, so they are not questioned.
function Book:apply(moves)
  for _, move in ipairs(moves) do
    self:_add(move.from, move.key, -move.count)
    self:_add(move.to, move.key, move.count)
  end
end

--- true, or nil and why these moves may not happen together.
function Book:check(moves)
  if type(moves) ~= "table" or #moves > 128 then return nil, "That is too much at once." end
  local change = {}
  for _, move in ipairs(moves) do
    local count = move.count
    if type(count) ~= "number" or count % 1 ~= 0 or count < 1 or count > holdings.MAX_COUNT then
      return nil, "That is not a whole number of items."
    end
    if not holdings.valid(move.key) then return nil, "That is not an item." end
    if type(move.from) ~= "string" or type(move.to) ~= "string" or move.from == move.to then
      return nil, "That is the same account."
    end
    for account, sign in pairs({ [move.from] = -1, [move.to] = 1 }) do
      if account ~= "cash" then
        change[account] = change[account] or {}
        change[account][move.key] = (change[account][move.key] or 0) + sign * count
      end
    end
  end
  local accounts, all = 0, 0
  for account, mine in pairs(self.accounts) do
    accounts = accounts + 1
    for _ in pairs(mine) do all = all + 1 end
  end
  for account, keys in pairs(change) do
    local kinds, added = 0, 0
    for _ in pairs(self.accounts[account] or {}) do kinds = kinds + 1 end
    for key, by in pairs(keys) do
      local have = self:count(account, key)
      if have + by < 0 then return nil, "Not enough items in this account." end
      if by > 0 and have + by > holdings.MAX_COUNT then return nil, "That is too many of one item." end
      if have == 0 and by > 0 then added = added + 1 end
      if have > 0 and have + by == 0 then kinds, all = kinds - 1, all - 1 end
    end
    if added > 0 then
      if kinds + added > holdings.MAX_KINDS then return nil, "The account has no room for another kind of item." end
      if not self.accounts[account] then accounts = accounts + 1 end
      all = all + added
      if accounts > holdings.MAX_ACCOUNTS or all > holdings.MAX_HOLDINGS and kinds + added > holdings.RESERVE then
        return nil, "The bank has no room for more items."
      end
    end
  end
  return true
end

--- key -> count, a copy.
function Book:of(account)
  local out = {}
  for key, count in pairs(self.accounts[account] or {}) do out[key] = count end
  return out
end

--- key -> count over all accounts: what the vault must hold.
function Book:held()
  local out = {}
  for _, mine in pairs(self.accounts) do
    for key, count in pairs(mine) do out[key] = (out[key] or 0) + count end
  end
  return out
end

--- What the vault is short of: { {key, need, have} }. counts is key -> count of what is really there.
function Book:shortfall(counts)
  local out = {}
  for key, need in pairs(self:held()) do
    if (counts[key] or 0) < need then out[#out + 1] = { key = key, need = need, have = counts[key] or 0 } end
  end
  table.sort(out, function(a, b) return a.key < b.key end)
  return out
end

---------------------------------------------------------------------------- money
--- The owner's list { {item, value} } as { list = largest first, value = item name -> value }, or nil and why.
function holdings.money(list)
  local out = { list = {}, value = {} }
  for _, one in ipairs(type(list) == "table" and list or {}) do
    local item, value = one.item, tonumber(one.value)
    if not holdings.valid(item) or item:find("@", 1, true) then return nil, "That is not an item: " .. tostring(item) end
    if not value or value % 1 ~= 0 or value < 1 or value > holdings.MAX_VALUE then
      return nil, "A value is a whole number from 1 to " .. holdings.MAX_VALUE .. "."
    end
    if out.value[item] then return nil, item .. " is listed twice." end
    out.value[item] = value
    out.list[#out.list + 1] = { item = item, value = value }
  end
  if #out.list > holdings.MAX_MONEY then return nil, "At most " .. holdings.MAX_MONEY .. " money items." end
  table.sort(out.list, function(a, b)
    if a.value ~= b.value then return a.value > b.value end
    return a.item < b.item
  end)
  return out
end

--- The value of the money in the vault. counts: key -> count; held: the items ledger's key -> count, which belong
-- to people as items and are never counted as money.
function holdings.cash(money, counts, held)
  local total = 0
  for key, count in pairs(counts) do
    local value = money.value[(holdings.split(key))]
    if value then total = total + value * math.max(0, count - ((held or {})[key] or 0)) end
  end
  return total
end

--- Make `amount` out of pieces { {key, value, have} }, the largest first. Returns plan key -> count, or nil and
-- the largest amount below `amount` which can be made exactly (0: nothing).
function holdings.change(amount, pieces)
  local list = {}
  for _, piece in ipairs(pieces) do
    if piece.have > 0 then list[#list + 1] = piece end
  end
  table.sort(list, function(a, b)
    if a.value ~= b.value then return a.value > b.value end
    return a.key < b.key
  end)
  local rest = {} -- the most the pieces from i on can add
  rest[#list + 1] = 0
  for i = #list, 1, -1 do rest[i] = rest[i + 1] + list[i].value * list[i].have end
  local best, bestPlan, used, nodes = 0, {}, {}, 0
  local function try(i, sum)
    if sum > best then
      best, bestPlan = sum, {}
      for key, n in pairs(used) do bestPlan[key] = n end
    end
    local piece = list[i]
    if best == amount or not piece or sum + rest[i] <= best then return end
    for n = math.min(piece.have, math.floor((amount - sum) / piece.value)), 0, -1 do
      nodes = nodes + 1
      if nodes > 20000 or best == amount or sum + n * piece.value + rest[i + 1] <= best then return end
      used[piece.key] = n > 0 and n or nil
      try(i + 1, sum + n * piece.value)
      used[piece.key] = nil
    end
  end
  try(1, 0)
  if best == amount then return bestPlan end
  return nil, best
end

---------------------------------------------------------------------------- a move cut short
-- Before real things move, whoever holds the chests writes down {id, kind = "in" or "out", account, want = key -> count,
-- before = key -> count in the vault}. "in" moves first and books afterwards; "out" books first and moves
-- afterwards. booked says whether the journal has the id. Returns what to tell the owner after a restart, or nil.
-- place: who stopped ("The bank" when left out).
function holdings.recover(intent, booked, counts, place)
  if type(intent) ~= "table" or type(intent.before) ~= "table" then return nil end
  local found = {}
  for key, before in pairs(intent.before) do
    local now = counts[key] or 0
    if intent.kind == "in" and not booked and now > before then
      found[#found + 1] = (now - before) .. " x " .. key
    elseif intent.kind == "out" and booked then
      local missing = ((intent.want or {})[key] or 0) - (before - now)
      if missing > 0 then found[#found + 1] = missing .. " x " .. key end
    end
  end
  if #found == 0 then return nil end
  table.sort(found)
  local list, who = table.concat(found, ", "):sub(1, 200), tostring(intent.account)
  if intent.kind == "in" then
    return (place or "The bank") .. " stopped while taking in from " .. who .. ": the vault has " .. list .. " which nobody was credited."
  end
  return (place or "The bank") .. " stopped while handing out to " .. who .. ": " .. list
    .. " were taken off the account but seem to be in the vault still."
end

return holdings
