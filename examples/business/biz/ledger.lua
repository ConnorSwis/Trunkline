-- Trunkline: the books of a bank. One journal line per movement of money, written before anyone is told it
-- happened; "cash" stands for the world outside, so the vault must hold minus the balance of "cash". Around the
-- journal: frozen accounts, business accounts, standing orders, fees, corrections and payments to other banks.
-- Whole numbers only. A repeated id does nothing the second time. A line may also move items between accounts
-- (items = { {from, to, key, count} }): biz.holdings is the second ledger made from those, so money and
-- goods change hands in one line or not at all. docs/BUSINESS.md.
-- A payment made by a link which names its last moment (exp) is refused after it, so its line may be forgotten
-- a week later: a late retry is refused by the date, not by memory. Mandates (a seller takes up to an agreed
-- amount each period) are kept in the settings; what was taken is kept in the journal, in the same line as the
-- money. Folding old lines away must not change what is asked of them later, so the snapshot also carries today's
-- figures and spending, and for a month what each name received and paid on each day.
local store = require("trunkline.store")
local holdings = require("biz.holdings")
local staff = require("biz.staff")

local ledger = {}

ledger.MAX = 1000000
ledger.FEES = "#fees"
-- The journal is folded into a snapshot past this size (bytes) or three times this many movements.
ledger.COMPACT, ledger.KEEP, ledger.MIN_FREE = 131072, 200, 32768
-- What the bank itself buys and sells out of: a real account, funded by the owner.
ledger.TILL = "#till"
ledger.MAX_PEOPLE, ledger.MAX_BUSINESSES, ledger.MAX_STANDING, ledger.PER_STANDING = 20, 100, 200, 10
ledger.MAX_OFFERS, ledger.PER_OFFERS, ledger.OFFERS_TO = 200, 5, 10
ledger.MAX_MANDATES, ledger.PER_MANDATES = 200, 10
ledger.MIN_EVERY, ledger.MAX_EVERY = 3600000, 366 * 86400000 -- ms, the period of a mandate
ledger.CHARGE_GAP = 60000 -- ms between two charges of one mandate
ledger.MAX_EXPIRES = 30 * 86400 -- seconds a payment may lie ahead
-- A line with an exp may go FORGET ms after it; the newest OLD_KEEP such lines stay all the same, so that
-- receipts and refunds stay possible for as long as there is no need for the room.
ledger.FORGET, ledger.OLD_KEEP = 7 * 86400000, 300
-- Days, and day-and-name records, of folded movements kept for balance(name, at) and heldBefore. Older than that
-- is counted as held before, which refuses rather than gives.
ledger.DAYS, ledger.MAX_DAYS = 31, 500
-- Item kinds kept in those records altogether, the newest first. A record without its items counts them as held
-- before, which refuses too.
ledger.MAX_DAY_ITEMS = 1000

local DAY = 86400000
local function now() return os.epoch("utc") end
-- When today began. The clock is read once: two readings may differ, and the result would not be a midnight.
local function midnight()
  local at = now()
  return at - at % DAY
end

-- Add a movement to a day's figures.
local function tally(s, entry)
  local function add(key, n) s[key] = (s[key] or 0) + n end
  if entry.memo == "fee" then add("fees", entry.amount)
  elseif entry.amount == 0 then add("items", 1)
  elseif entry.from == "cash" then add("deposits", entry.amount)
  elseif entry.to == "cash" then add("withdrawals", entry.amount)
  else
    add("transfers", 1) add("moved", entry.amount)
  end
end

local function nothingYet(day) return { day = day, sum = {}, spent = {} } end

-- Note in today's figures and the day records what a line about to be folded away did.
local function remember(today, days, entry)
  if entry.at >= today.day then
    tally(today.sum, entry)
    if entry.by then
      local mine = today.spent[entry.from] or {}
      today.spent[entry.from] = mine
      mine[entry.by] = (mine[entry.by] or 0) + entry.amount
    end
  end
  local day = entry.at - entry.at % DAY
  local function of(name)
    if name == "cash" or name:sub(1, 1) == "#" then return nil end
    local key = day .. "/" .. name
    local one = days[key] or { name = name, first = entry.at, last = entry.at, n = 0 }
    days[key] = one
    one.first, one.last = math.min(one.first, entry.at), math.max(one.last, entry.at)
    return one
  end
  local from, to = of(entry.from), of(entry.to)
  if from then from.n = from.n - entry.amount end
  if to then to.n = to.n + entry.amount end
  for _, move in ipairs(entry.items or {}) do
    local one = of(move.to)
    if one then
      one.i = one.i or {}
      one.i[move.key] = (one.i[move.key] or 0) + move.count
    end
  end
end

-- The day records as a list, the newest first, without those too old or too many.
local function recent(days)
  local list = {}
  for _, one in pairs(days) do
    if one.last >= now() - ledger.DAYS * DAY then list[#list + 1] = one end
  end
  table.sort(list, function(a, b)
    if a.last ~= b.last then return a.last > b.last end
    return a.name < b.name
  end)
  while #list > ledger.MAX_DAYS do list[#list] = nil end
  return list
end

local function keyed(list)
  local days = {}
  for _, one in ipairs(list) do days[(one.first - one.first % DAY) .. "/" .. one.name] = one end
  return days
end

local Ledger = {}
Ledger.__index = Ledger

local function apply(self, entry)
  self.balances[entry.from] = (self.balances[entry.from] or 0) - entry.amount
  self.balances[entry.to] = (self.balances[entry.to] or 0) + entry.amount
  if entry.items then self.items:apply(entry.items) end
  if entry.mandate then
    self.usage[entry.mandate] = { period = entry.period, used = entry.used, at = entry.at }
  end
  self.done[entry.id] = entry
  self.entries[#self.entries + 1] = entry
end

-- Ids which may be asked for again after a restart (receipts, refunds, other banks, standing orders, swaps).
-- The others are random and never come back, so a snapshot may forget them.
local function lasting(id)
  return id:match("^order%-") or id:match("^refund%-") or id:match("^settle%-") or id:match("^open%-")
    or id:match("^swap%-") or id:match("^standing%-") or id:match("^peer%-") or id:match("^so%-")
end

-- True for a line whose date is long past: asking for it again is refused by the date.
local function lapsed(entry)
  return type(entry.exp) == "number" and now() > entry.exp * 1000 + ledger.FORGET
end

-- True for a line of a standing order which has moved on or is gone, or of a swap a week old whose offer is gone:
-- nothing asks for that id again. settings must be what is on disk (compact saves them first).
local function spent(entry, settings)
  local order, due = entry.id:gsub("%-fee$", ""):match("^standing%-(.+)%-(%d+)$")
  if order then
    local one = settings.standing[order]
    return not one or one.next > tonumber(due)
  end
  local offer = entry.id:match("^swap%-(.+)$")
  if offer then
    return not settings.offers[(offer:gsub("%-fee$", ""))] and now() - entry.at > ledger.FORGET
  end
  return false
end

local function slim(entry)
  return { id = entry.id, old = true, from = entry.from, to = entry.to, amount = entry.amount, at = entry.at,
    items = entry.items, exp = entry.exp, mandate = entry.mandate }
end

-- A journal is lines of movements. A compacted one starts with a snapshot (balances and holdings), then the
-- old entries which must still be answered for, then the newest movements.
local function load(dir, path, text)
  local self = setmetatable({ dir = dir, path = path, balances = {}, done = {}, entries = {}, old = {},
    firsts = {}, items = holdings.new(), usage = {}, today = nothingYet(0), days = {}, size = #text }, Ledger)
  local number = 0
  for line in text:gmatch("[^\n]+") do
    number = number + 1
    local entry = textutils.unserialiseJSON(line)
    local damaged = "the journal is damaged at line " .. number
    if type(entry) == "table" and entry.snapshot then
      for name, balance in pairs(entry.snapshot.balances) do self.balances[name] = balance end
      for name, at in pairs(entry.snapshot.firsts) do self.firsts[name] = at end
      for id, used in pairs(entry.snapshot.usage or {}) do self.usage[id] = used end
      self.today = entry.snapshot.today or self.today
      self.days = keyed(entry.snapshot.days or {})
      for name, mine in pairs(entry.snapshot.items) do
        for key, count in pairs(mine) do self.items:_add(name, key, count) end ---@diagnostic disable-line: invisible
      end
    else
      assert(type(entry) == "table" and entry.id and entry.from and entry.to and entry.amount, damaged)
      if entry.old then
        self.done[entry.id] = entry
        self.old[#self.old + 1] = entry
      elseif not self.done[entry.id] then
        apply(self, entry)
      end
    end
  end
  return self
end

local function same(a, b)
  for key, value in pairs(a) do
    if type(value) == "table" then
      if type(b[key]) ~= "table" or not same(value, b[key]) then return false end
    elseif b[key] ~= value then return false end
  end
  for key in pairs(b) do
    if a[key] == nil then return false end
  end
  return true
end

local function free(dir)
  local space = fs.getFreeSpace(dir)
  return type(space) == "number" and space or math.huge
end

--- Whether there is disk left for new business.
function Ledger:room()
  if free(self.dir) >= ledger.MIN_FREE then return true end
  self:compact()
  return free(self.dir) >= ledger.MIN_FREE
end

--- Fold all but the newest movements into a snapshot. The new journal is written beside the old one, read back
-- and compared before it takes its place, so a stop at any moment leaves one whole journal.
function Ledger:compact()
  local keep = math.min(ledger.KEEP, #self.entries)
  local first = #self.entries - keep + 1
  if first <= 1 then return false end
  -- After a failure, not again at every payment: only when the books have grown by a step, or room was made.
  local failed = self.failed
  if failed and self.size < failed.size + ledger.COMPACT / 4 and #self.entries < failed.entries + ledger.KEEP
      and free(self.dir) <= failed.free then
    return false
  end
  local function fail()
    self.failed = { size = self.size, entries = #self.entries, free = free(self.dir) }
    return false
  end
  -- What lines may go depends on the standing orders and offers, so those must be on disk as they are now. If
  -- they cannot be written, those lines stay; the rest is folded all the same (that may be what makes the room).
  local saved = pcall(self.save, self)
  local function over(entry) return saved and spent(entry, self.settings) end
  -- What the accounts were before the kept movements: undo those from what they are now.
  local balances, firsts, items = {}, {}, holdings.new()
  for name, balance in pairs(self.balances) do balances[name] = balance end
  for name, mine in pairs(self.items.accounts) do
    for key, count in pairs(mine) do items:_add(name, key, count) end ---@diagnostic disable-line: invisible
  end
  for i = #self.entries, first, -1 do
    local entry = self.entries[i]
    balances[entry.from] = (balances[entry.from] or 0) + entry.amount
    balances[entry.to] = (balances[entry.to] or 0) - entry.amount
    for _, move in ipairs(entry.items or {}) do
      items:_add(move.from, move.key, move.count) ---@diagnostic disable-line: invisible
      items:_add(move.to, move.key, -move.count) ---@diagnostic disable-line: invisible
    end
  end
  for name, balance in pairs(balances) do
    if balance == 0 then balances[name] = nil end
  end
  for name, at in pairs(self.firsts) do firsts[name] = at end
  local old = {}
  for _, entry in ipairs(self.old) do old[#old + 1] = entry end
  local day = midnight()
  local today = self.today.day == day and textutils.unserialise(textutils.serialise(self.today))
    or nothingYet(day)
  local days = keyed(textutils.unserialise(textutils.serialise(recent(self.days))))
  for i = 1, first - 1 do
    local entry = self.entries[i]
    firsts[entry.from] = firsts[entry.from] or entry.at
    firsts[entry.to] = firsts[entry.to] or entry.at
    remember(today, days, entry)
    if lasting(entry.id) then old[#old + 1] = slim(entry) end
  end
  local list = recent(days)
  local kinds = 0
  for _, one in ipairs(list) do
    for _ in pairs(one.i or {}) do kinds = kinds + 1 end
    if kinds > ledger.MAX_DAY_ITEMS then one.i = nil end
  end
  days = keyed(list)
  -- Lines past their date, and lines nothing will ask for: only the newest OLD_KEEP of each stay.
  local dated, finished, kept = 0, 0, {}
  for i = #old, 1, -1 do
    local drop = false
    if lapsed(old[i]) then
      dated = dated + 1
      drop = dated > ledger.OLD_KEEP
    elseif over(old[i]) then
      finished = finished + 1
      drop = finished > ledger.OLD_KEEP
    end
    if not drop then kept[#kept + 1] = old[i] end
  end
  old = {}
  for i = #kept, 1, -1 do old[#old + 1] = kept[i] end
  -- What mandates used up in their period lives on without the lines, while the mandate does.
  local usage = {}
  for id, used in pairs(self.usage) do
    if self.settings.mandates[id] then usage[id] = used end
  end
  local lines = { textutils.serialiseJSON({ snapshot = { balances = balances, firsts = firsts,
    items = items.accounts, usage = usage, today = today, days = list } }) }
  for _, entry in ipairs(old) do lines[#lines + 1] = textutils.serialiseJSON(entry) end
  for i = first, #self.entries do lines[#lines + 1] = textutils.serialiseJSON(self.entries[i]) end
  -- (Not journal.new: CC refuses to move a file onto a path which starts with its own.)
  local text, new, before = table.concat(lines, "\n") .. "\n", self.dir .. "/new-journal", self.dir .. "/old-journal"
  if fs.exists(before) then fs.delete(before) end
  local read
  -- Fails when there is no space for both.
  local ok = pcall(function()
    local file = assert(fs.open(new, "w"))
    file.write(text)
    file.close()
    read = load(self.dir, self.path, assert(store.read(new)))
    local function totals(one)
      local out = {}
      for name, balance in pairs(one.balances) do if balance ~= 0 then out[name] = balance end end
      return out
    end
    assert(same(totals(read), totals(self)) and same(read.items.accounts, self.items.accounts), "snapshot differs")
    for id, used in pairs(usage) do assert(read.usage[id] and read.usage[id].used == used.used, "usage lost") end
    assert(same(read.today, today) and same(read.days, days), "today's figures differ")
    for id, entry in pairs(self.done) do
      assert(read.done[id] or not lasting(entry.id) or lapsed(entry) or over(entry),
        "snapshot lost " .. id)
    end
  end)
  if not ok then
    if fs.exists(new) then fs.delete(new) end
    return fail()
  end
  fs.move(self.path, before)
  fs.move(new, self.path)
  fs.delete(before)
  -- The one read back and checked is the books now.
  self.balances, self.done, self.entries, self.old, self.firsts, self.items, self.usage, self.size =
    read.balances, read.done, read.entries, read.old, read.firsts, read.items, read.usage, read.size
  self.today, self.days, self.failed = read.today, read.days, nil
  self.compactAt = self.size + ledger.COMPACT
  return true
end

--- Read the journal (the form of version 1.1 is the same) and the settings beside it.
function ledger.open(dir)
  if not fs.exists(dir) then fs.makeDir(dir) end
  local path = dir .. "/journal"
  -- Stopped between the two moves of a compaction: the old journal is whole.
  local old = dir .. "/old-journal"
  if not fs.exists(path) and fs.exists(old) then fs.move(old, path) end
  for _, left in ipairs({ dir .. "/new-journal", old }) do
    if fs.exists(left) then fs.delete(left) end
  end
  local text = store.read(path) or ""
  -- A half written last line was never acknowledged: drop it. Damage anywhere else must be looked at.
  if text ~= "" and text:sub(-1) ~= "\n" then
    text = text:match("^(.*\n)[^\n]*$") or ""
    assert(store.writeAtomic(path, text))
  end
  local self = load(dir, path, text)
  self.compactAt = ledger.COMPACT
  local settings = assert(store.readTable(dir .. "/settings", {}))
  for _, key in ipairs({ "frozen", "staff", "business", "standing", "outbox", "seen", "offers", "shops",
    "mandates", "holders" }) do
    settings[key] = settings[key] or {}
  end
  settings.fee = settings.fee or 0
  self.settings = settings
  return self
end

function Ledger:save() assert(store.writeTable(self.dir .. "/settings", self.settings)) end

function Ledger:log(who, what) staff.log(self.dir .. "/audit", who, what) end

--- {bytes, entries, old}: the size of the books.
function Ledger:stats() return { bytes = self.size, entries = #self.entries, old = #self.old } end

--- What the account holds, or held just before the time `at` (ms).
function Ledger:balance(name, at)
  local total = self.balances[name] or 0
  for i = #self.entries, 1, -1 do
    local entry = self.entries[i]
    if not at or entry.at < at then break end
    if entry.to == name then total = total - entry.amount end
    if entry.from == name then total = total + entry.amount end
  end
  if at then
    -- Folded days wholly after the time; one which straddles it stays counted.
    for _, one in pairs(self.days) do
      if one.name == name and one.first >= at then total = total - one.n end
    end
  end
  return total
end

function Ledger:owed() return -self:balance("cash") end

---------------------------------------------------------------------------- moving money
--- post(id, from, to, amount, memo, {by?, reason?, fee?, force?, items?, restore?, expires?, exp?,
-- mandate?}) -> entry, or nil and why. amount is money from `from` to `to`; it may be 0 when items move.
-- expires (seconds since 1970): the payment must be made before then, and the line keeps the date. exp: keep a
-- date without refusing (a refund takes the date of its order).
function Ledger:post(id, from, to, amount, memo, options)
  options = options or {}
  -- Whose the names are now, before anything moves. First: looking a name up may take a moment.
  if not self.done[id] then
    self:holds(from)
    self:holds(to)
    self:holds(options.by)
  end
  if self.done[id] then return self.done[id] end
  local items = options.items and options.items[1] and options.items or nil
  if type(amount) ~= "number" or amount % 1 ~= 0 or amount < (items and 0 or 1) or amount > ledger.MAX then
    return nil, "That is not a whole number of coins."
  end
  if from == to then return nil, "That is the same account." end
  local expires = options.expires
  if expires then
    if type(expires) ~= "number" or expires > now() / 1000 + ledger.MAX_EXPIRES + 60 then
      return nil, "That payment is dated too far ahead."
    end
    if now() > expires * 1000 then return nil, "That payment link has expired." end
  end
  -- Moves which finish or correct what already happened are always written down.
  if not options.restore and not options.force and not self:room() then
    return nil, "The bank's disk is nearly full. Ask the owner."
  end
  local fee = options.fee or 0
  if from ~= "cash" and amount + fee > 0 then
    if self:balance(from) < amount + fee then return nil, "Not enough money." end
    if self.settings.frozen[from] and not options.force then return nil, "That account is frozen." end
    if options.by and self.settings.business[from] and not options.force then
      local ok, why = self:canSpend(from, options.by, amount)
      if not ok then return nil, why end
    end
  end
  if items then
    for _, move in ipairs(items) do
      if self.settings.frozen[move.from] and not options.force then return nil, "That account is frozen." end
    end
    -- restore: things which are physically there already (put back, or taken in after checking) are recorded
    -- whatever the limits say by now.
    if not options.restore then
      local ok, why = self.items:check(items)
      if not ok then return nil, why end
    end
  end
  local entry = { id = id, from = from, to = to, amount = amount, memo = memo, at = now(),
    by = options.by, reason = options.reason, items = items, exp = expires or options.exp }
  if options.mandate then
    entry.mandate, entry.period, entry.used = options.mandate.id, options.mandate.period, options.mandate.used
  end
  local lines = { textutils.serialiseJSON(entry) .. "\n" }
  local charge
  if fee > 0 then
    charge = { id = id .. "-fee", from = from, to = ledger.FEES, amount = fee, memo = "fee", at = entry.at, exp = entry.exp }
    lines[2] = textutils.serialiseJSON(charge) .. "\n"
  end
  local file = assert(fs.open(self.path, "a"))
  file.write(table.concat(lines))
  file.close()
  apply(self, entry)
  if charge then apply(self, charge) end
  self.size = self.size + #lines[1] + #(lines[2] or "")
  if self.size > self.compactAt or #self.entries > ledger.KEEP * 3 then self:compact() end
  return entry
end

---------------------------------------------------------------------------- offers to swap
-- settings.offers[id] = {id, from, to, give, want, at}; give and want are {amount = n} or {key = k, count = n}.
-- Nothing is set aside: the swap happens, both sides in one line, or it does not.
local OFFER_AGE = DAY

local function side(value)
  if type(value) ~= "table" then return false end
  if value.amount then
    return type(value.amount) == "number" and value.amount % 1 == 0 and value.amount >= 1
      and value.amount <= ledger.MAX and value.key == nil
  end
  return holdings.valid(value.key) and type(value.count) == "number" and value.count % 1 == 0 and value.count >= 1
    and value.count <= holdings.MAX_COUNT
end

function Ledger:_sweepOffers()
  for id, offer in pairs(self.settings.offers) do
    if now() - offer.at >= OFFER_AGE then self.settings.offers[id] = nil end
  end
end

function Ledger:addOffer(offer)
  self:_sweepOffers()
  if self.settings.offers[offer.id] or self.done["swap-" .. offer.id] then return true end
  -- No wanted side: a gift of an item, waiting for the receiver to take it.
  if not side(offer.give) or offer.want == nil and not offer.give.key
      or offer.want ~= nil and (not side(offer.want) or offer.give.amount and offer.want.amount) then
    return nil, "One side of a swap is an item."
  end
  if offer.from == offer.to then return nil, "That is the same account." end
  if offer.give.amount and self:balance(offer.from) < offer.give.amount then return nil, "Not enough money." end
  if offer.give.key and self.items:count(offer.from, offer.give.key) < offer.give.count then
    return nil, "Not enough items in this account."
  end
  local all, mine, theirs = 0, 0, 0
  for _, one in pairs(self.settings.offers) do
    all = all + 1
    if one.from == offer.from then mine = mine + 1 end
    if one.to == offer.to then theirs = theirs + 1 end
  end
  if all >= ledger.MAX_OFFERS or mine >= ledger.PER_OFFERS or theirs >= ledger.OFFERS_TO then
    return nil, "Too many offers are waiting."
  end
  offer.at = now()
  self.settings.offers[offer.id] = offer
  self:save()
  return true
end

--- The open offers made by or to a name, oldest first.
function Ledger:offersOf(name)
  self:_sweepOffers()
  local out = {}
  for _, offer in pairs(self.settings.offers) do
    if offer.from == name or offer.to == name then out[#out + 1] = offer end
  end
  table.sort(out, function(a, b) return a.at < b.at end)
  return out
end

function Ledger:dropOffer(id)
  if not self.settings.offers[id] then return end
  self.settings.offers[id] = nil
  self:save()
end

--- The other side says yes: both halves in one line.
function Ledger:acceptOffer(id, who)
  if self.done["swap-" .. id] then return self.done["swap-" .. id] end
  self:_sweepOffers()
  local offer = self.settings.offers[id]
  if not offer then return nil, "That offer is gone." end
  if offer.to ~= who then return nil, "That offer is not for you." end
  local from, to, amount, items = offer.from, offer.to, 0, {}
  if offer.give.amount then amount = offer.give.amount
  elseif offer.want and offer.want.amount then from, to, amount = offer.to, offer.from, offer.want.amount end
  if offer.give.key then
    items[#items + 1] = { from = offer.from, to = offer.to, key = offer.give.key, count = offer.give.count }
  end
  if offer.want and offer.want.key then
    items[#items + 1] = { from = offer.to, to = offer.from, key = offer.want.key, count = offer.want.count }
  end
  -- Money does not leave a frozen account, and neither does anything else.
  if self.settings.frozen[offer.from] or self.settings.frozen[offer.to] then return nil, "That account is frozen." end
  local entry, why = self:post("swap-" .. id, from, to, amount, offer.want and "swap" or "gift", { items = items })
  if entry then self:dropOffer(id) end
  return entry, why
end

--- A correction of the items ledger by the owner, visible with a name and a reason. Against "cash" (the vault's
-- side) only when it brings the ledger no further from what the chests hold. counts: key -> count in the vault.
function Ledger:correctItem(id, from, to, key, count, by, reason, counts)
  if type(reason) ~= "string" or #reason < 3 then return nil, "Say why. Customers can read it." end
  local held, have = self.items:held()[key] or 0, counts[key] or 0
  if from == "cash" and held + count > have then return nil, "The vault does not hold that many unclaimed." end
  if to == "cash" and held - count < have then return nil, "The vault still holds them. Hand them out instead." end
  local entry, why = self:post(id, from, to, 0, "correction",
    { by = by, reason = reason:sub(1, 80), force = true, items = { { from = from, to = to, key = key, count = count } } })
  if entry then self:log(by, ("corrected %d x %s from %s to %s: %s"):format(count, key, from, to, reason)) end
  return entry, why
end

--- The line with this id, or nil. A compacted line has old = true and no memo.
function Ledger:entry(id) return self.done[id] end

--- For biz.counter's takeIn into an account. ready(): whether the disk has room for new business.
-- accept(key, count): whether the item books have room for this kind, with those accepted before it.
function Ledger:intake(account)
  local moves = {}
  local function ready()
    if self:room() then return true end
    return nil, "The disk is nearly full. Ask the owner."
  end
  local function accept(key, count)
    moves[#moves + 1] = { from = "cash", to = account, key = key, count = count }
    local ok, why = self.items:check(moves)
    if not ok then moves[#moves] = nil end
    return ok, why
  end
  return ready, accept
end

--- The newest `count` movements of an account (left out: all which are kept), newest first; name nil: of
-- everybody. since (ms) leaves older ones out.
function Ledger:history(name, count, since)
  count = count or math.huge
  local out = {}
  for i = #self.entries, 1, -1 do
    local entry = self.entries[i]
    if since and entry.at < since then break end
    if not name or entry.from == name or entry.to == name then
      out[#out + 1] = entry
      if #out >= count then break end
    end
  end
  return out
end

--- A correction by the owner: a visible entry with a name and a reason, never a changed number. It may touch
-- the vault's side ("cash") only when that brings the books no further from what the vault really holds.
function Ledger:correct(id, from, to, amount, by, reason, held)
  if type(reason) ~= "string" or #reason < 3 then return nil, "Say why. Customers can read it." end
  if from == "cash" or to == "cash" then
    local after = self:owed() + (from == "cash" and amount or -amount)
    local before = self:owed()
    if math.abs(held - after) > math.abs(held - before) or after - held > math.max(0, before - held) then
      return nil, "The vault would no longer match the books."
    end
  end
  local entry, why = self:post(id, from, to, amount, "correction", { by = by, reason = reason:sub(1, 80), force = true })
  if entry then self:log(by, ("corrected %d from %s to %s: %s"):format(amount, from, to, reason)) end
  return entry, why
end

function Ledger:freeze(name, by, reason, owners)
  -- Lifting a freeze over a new holder is the decision that the account is theirs now.
  local old = self.settings.frozen[name]
  if not reason and old and old.holder then self.settings.holders[name] = old.holder end
  self.settings.frozen[name] = reason and { by = by, reason = reason:sub(1, 80), at = now(),
    owner = owners or nil } or nil
  self:save()
  self:log(by, (reason and "froze " or "unfroze ") .. name .. (reason and ": " .. reason or ""))
end

--- Whether the account still holds an item it had before the time `at` (ms).
function Ledger:heldBefore(name, at)
  local mine = self.items:of(name)
  for i = #self.entries, 1, -1 do
    local entry = self.entries[i]
    if entry.at < at then break end
    for _, move in ipairs(entry.items or {}) do
      if move.to == name then mine[move.key] = (mine[move.key] or 0) - move.count end
    end
  end
  for _, one in pairs(self.days) do
    if one.name == name and one.first >= at then
      for key, count in pairs(one.i or {}) do mine[key] = (mine[key] or 0) - count end
    end
  end
  for _, count in pairs(mine) do
    if count > 0 then return true end
  end
  return false
end

--- When money or goods first moved to or from a name (ms), or nil.
function Ledger:firstSeen(name)
  if self.firsts[name] then return self.firsts[name] end
  for _, entry in ipairs(self.entries) do
    if entry.from == name or entry.to == name then return entry.at end
  end
end

--- Take from a name everything which lets somebody act: staff, business accounts and standing orders. The money
-- and its history stay.
function Ledger:forget(name)
  local settings = self.settings
  settings.staff[name], settings.frozen[name] = nil, nil
  if settings.shops[name] ~= nil then settings.shops[name] = false end
  for id, offer in pairs(settings.offers) do
    if offer.from == name or offer.to == name then settings.offers[id] = nil end
  end
  for _, business in pairs(settings.business) do business.people[name] = nil end
  for id, order in pairs(settings.standing) do
    if order.from == name or order.by == name then settings.standing[id] = nil end
  end
  for _, mandate in pairs(settings.mandates) do
    if mandate.from == name or mandate.by == name or mandate.to == name then
      mandate.cancelled = mandate.cancelled or now()
    end
  end
  self:save()
  self:log("bank", "a new member has the name " .. name .. ": took away the earlier one's roles and orders")
end

---------------------------------------------------------------------------- business accounts
--- A shared account. people[name] = {manager?, limit?}: limit is what they may spend in a day (nil: any).
function Ledger:createBusiness(name, manager)
  local count = 0
  for _ in pairs(self.settings.business) do count = count + 1 end
  if count >= ledger.MAX_BUSINESSES then return nil, "This bank has no room for more." end
  self.settings.business[name] = { people = { [manager] = { manager = true } } }
  self:save()
  self:log(manager, "opened the business account " .. name)
  return true
end

--- Add, change or (person = nil) remove someone. There is always a manager left.
function Ledger:setPerson(name, who, person, by)
  local business = self.settings.business[name]
  if not business or not (business.people[by] and business.people[by].manager) then return nil, "Managers only." end
  local managers, count = 0, 0
  for other, one in pairs(business.people) do
    count = count + 1
    if other ~= who and one.manager then managers = managers + 1 end
  end
  if managers == 0 and not (person and person.manager) then return nil, "Someone has to manage it." end
  if person and not business.people[who] and count >= ledger.MAX_PEOPLE then return nil, "That is too many people." end
  business.people[who] = person
  self:save()
  self:log(by, (person and "set " or "removed ") .. who .. " on " .. name
    .. (person and person.limit and ", limit " .. person.limit or ""))
  return true
end

function Ledger:spentToday(name, who)
  local from = midnight()
  local total = self.today.day == from and (self.today.spent[name] or {})[who] or 0
  for i = #self.entries, 1, -1 do
    local entry = self.entries[i]
    if entry.at < from then break end
    if entry.from == name and entry.by == who then total = total + entry.amount end
  end
  return total
end

function Ledger:canSpend(name, who, amount)
  local business = self.settings.business[name]
  local person = business and business.people[who]
  if not person then return nil, "You may not spend from " .. name .. "." end
  if person.limit and self:spentToday(name, who) + amount > person.limit then
    return nil, "That is over your limit of " .. person.limit .. " a day."
  end
  return true
end

function Ledger:businessesOf(who)
  local out = {}
  for name, business in pairs(self.settings.business) do
    if business.people[who] then out[#out + 1] = name end
  end
  table.sort(out)
  return out
end

---------------------------------------------------------------------------- standing orders
--- {id, from, to, amount, every (ms), by}. The first payment is one period from now.
function Ledger:addStanding(order)
  local all, mine = 0, 0
  for _, one in pairs(self.settings.standing) do
    all = all + 1
    if one.from == order.from then mine = mine + 1 end
  end
  if self.settings.standing[order.id] then return true end
  if all >= ledger.MAX_STANDING or mine >= ledger.PER_STANDING then return nil, "Too many standing orders." end
  order.next = now() + order.every
  self.settings.standing[order.id] = order
  self:save()
  self:log(order.by, ("standing order %s to %s, %d"):format(order.from, order.to, order.amount))
  return true
end

function Ledger:standingOf(name)
  local out = {}
  for _, order in pairs(self.settings.standing) do
    if order.from == name then out[#out + 1] = order end
  end
  table.sort(out, function(a, b) return a.id < b.id end)
  return out
end

function Ledger:cancelStanding(id, by)
  local order = self.settings.standing[id]
  if not order then return end
  self.settings.standing[id] = nil
  self:save()
  self:log(by, "stopped the standing order " .. order.from .. " to " .. order.to)
end

--- Pay what is due. A missed period is not made up twice; a failure is noted and tried again next period.
function Ledger:runStanding()
  local changed = false
  for id, order in pairs(self.settings.standing) do
    if order.next <= now() then
      local _, why = self:post("standing-" .. id .. "-" .. order.next, order.from, order.to, order.amount,
        "standing order",
        { by = self.settings.business[order.from] and order.by or nil, fee = self.settings.fee })
      order.failed = why
      repeat order.next = order.next + order.every until order.next > now()
      changed = true
    end
  end
  if changed then self:save() end
end

---------------------------------------------------------------------------- mandates
-- settings.mandates[id] = {id, from, to, cap, every (ms), start, by, iss, ref, what, cancelled?}: the payee's
-- site (iss) may take up to cap from `from` in each period of `every`, counted from start.

-- Ones which ended a month ago are forgotten.
function Ledger:_sweepMandates()
  for id, mandate in pairs(self.settings.mandates) do
    if mandate.cancelled and now() - mandate.cancelled > 30 * DAY then
      self.settings.mandates[id], self.usage[id] = nil, nil
    end
  end
end

--- The mandate agreed for this payee's ref by this account, or the newest for the ref when from is nil.
function Ledger:findMandate(to, ref, from)
  local found
  for _, mandate in pairs(self.settings.mandates) do
    if mandate.to == to and mandate.ref == ref and (not from or mandate.from == from)
        and (not found or mandate.start > found.start) then
      found = mandate
    end
  end
  return found
end

--- {id, from, to, cap, every, by, iss, ref, what}. The same id, or a live one for the same payer, payee and
-- ref, is returned instead of making a second.
function Ledger:addMandate(mandate)
  self:_sweepMandates()
  local same_ = self.settings.mandates[mandate.id] or self:findMandate(mandate.to, mandate.ref, mandate.from)
  if same_ and not same_.cancelled then
    if same_.cap == mandate.cap and same_.every == mandate.every and same_.iss == mandate.iss then
      return same_
    end
    return nil, "There is an agreement with that reference already. Cancel it first."
  end
  local cap, every = mandate.cap, mandate.every
  if type(cap) ~= "number" or cap % 1 ~= 0 or cap < 1 or cap > ledger.MAX or type(every) ~= "number"
      or every % 1 ~= 0 or every < ledger.MIN_EVERY or every > ledger.MAX_EVERY or mandate.from == mandate.to then
    return nil, "That is not an agreement this bank can make."
  end
  local all, mine = 0, 0
  for _, one in pairs(self.settings.mandates) do
    if not one.cancelled then
      all = all + 1
      if one.from == mandate.from then mine = mine + 1 end
    end
  end
  if all >= ledger.MAX_MANDATES or mine >= ledger.PER_MANDATES then return nil, "Too many agreements." end
  mandate.start = now()
  -- Who agreed to this, so that a later holder of the name is not charged.
  if not self.settings.business[mandate.from] then
    mandate.uid = self.findHolder and self.findHolder(mandate.from) or self.settings.holders[mandate.from]
  end
  self.settings.mandates[mandate.id] = mandate
  self:save()
  self:log(mandate.by, ("agreed that %s may take up to %d from %s"):format(mandate.to, cap, mandate.from))
  return mandate
end

-- What was taken in the period running now, and when that period began.
function Ledger:_period(mandate)
  local period = mandate.start + math.floor((now() - mandate.start) / mandate.every) * mandate.every
  local used = self.usage[mandate.id]
  if used and used.period == period then return period, used.used, used.at end
  return period, 0, used and used.at
end

--- The mandate, what is used of its cap in this period, and "live" or "cancelled".
function Ledger:mandate(id)
  local mandate = self.settings.mandates[id]
  if not mandate then return nil end
  local _, used = self:_period(mandate)
  return mandate, used, mandate.cancelled and "cancelled" or "live"
end

--- The mandates which take from an account, by id.
function Ledger:mandatesOf(name)
  local out = {}
  for _, mandate in pairs(self.settings.mandates) do
    if mandate.from == name and not mandate.cancelled then out[#out + 1] = mandate end
  end
  table.sort(out, function(a, b) return a.id < b.id end)
  return out
end

--- Take amount under a mandate, as the journal line "order-<to>-<ref>", so receipts, refunds and checks work as
-- for any order. exp: seconds, the last moment the charge may be made. Returns the line and whether it is new,
-- or nil, a word ("cap", "cancelled", "funds", "frozen", "expired", "rate_limited", "conflict", "limit") and
-- why. A ref which was taken before is answered with that line, whatever has happened since.
function Ledger:charge(id, ref, amount, exp)
  local mandate = self.settings.mandates[id]
  if not mandate then return nil, "cancelled", "There is no such agreement." end
  local entryId = "order-" .. mandate.to .. "-" .. ref
  local before = self.done[entryId]
  if before then
    if before.mandate == id and before.amount == amount then return before, false end
    return nil, "conflict", "That reference has been used for something else."
  end
  if not mandate.cancelled then
    self:holds(mandate.from)
    self:holds(mandate.to)
    self:holds(mandate.by)
    local current = mandate.uid
      and (self.findHolder and self.findHolder(mandate.from) or self.settings.holders[mandate.from])
    if current and current ~= mandate.uid then
      mandate.cancelled = now()
      self:save()
    end
  end
  if mandate.cancelled then return nil, "cancelled", "That agreement is cancelled." end
  if type(amount) ~= "number" or amount % 1 ~= 0 or amount < 1 or amount > ledger.MAX then
    return nil, "cap", "That is not a whole number of coins."
  end
  if type(exp) ~= "number" or now() > exp * 1000 or exp > now() / 1000 + ledger.MAX_EXPIRES + 60 then
    return nil, "expired", "That charge is out of date."
  end
  local period, used, last = self:_period(mandate)
  if last and now() - last < ledger.CHARGE_GAP then return nil, "rate_limited", "Charged a moment ago." end
  if used + amount > mandate.cap then return nil, "cap", "That is over the agreed amount." end
  if self.settings.frozen[mandate.from] then return nil, "frozen", "That account is frozen." end
  if self:balance(mandate.from) < amount + self.settings.fee then return nil, "funds", "Not enough money." end
  -- Who agreed for a business may no longer spend this much: that is an answer, not a bank which is busy.
  if self.settings.business[mandate.from] and mandate.by then
    local ok, why = self:canSpend(mandate.from, mandate.by, amount)
    if not ok then return nil, "cap", why end
  end
  local entry, why = self:post(entryId, mandate.from, mandate.to, amount, "Charge " .. ref:sub(1, 8),
    { by = self.settings.business[mandate.from] and mandate.by or nil, fee = self.settings.fee, expires = exp,
      mandate = { id = id, period = period, used = used + amount } })
  if not entry then return nil, "limit", why end
  return entry, true
end

function Ledger:cancelMandate(id, by)
  local mandate = self.settings.mandates[id]
  if not mandate then return nil, "There is no such agreement." end
  if mandate.cancelled then return mandate, false end
  mandate.cancelled = now()
  self:save()
  self:log(by, "stopped the agreement letting " .. mandate.to .. " take from " .. mandate.from)
  return mandate, true
end

---------------------------------------------------------------------------- whose account
--- Note who holds an account name (an account id). Another id at the name takes its rights away and freezes it
-- until the owner decides. true, or nil and why.
function Ledger:bind(name, uid)
  local holder = self.settings.holders[name]
  if holder == uid then return true end
  if not holder then
    self.settings.holders[name] = uid
    self:save()
    return true
  end
  local frozen = self.settings.frozen[name]
  if frozen and frozen.holder == uid then return nil, frozen.reason end
  self:forget(name)
  self:freeze(name, "bank", "someone else has this name now", true)
  self.settings.frozen[name].holder = uid
  self:save()
  return nil, "someone else has this name now"
end

--- The owner's decision: the account belongs to uid from now on, and is unfrozen.
function Ledger:rebind(name, uid, by)
  self:freeze(name, by)
  self.settings.holders[name] = uid
  self:save()
  return true
end

--- Tell the books how to ask who has a name now: find(name) -> account id, or nil when nobody has it or it cannot
-- be told. Names are then bound at every movement and before every agreed charge.
function Ledger:identify(find) self.findHolder = find end

--- Bind a name to whoever has it now (bind). Business accounts, "cash" and the bank's own have no holder.
function Ledger:holds(name)
  if not self.findHolder or type(name) ~= "string" or name == "cash" or name:sub(1, 1) == "#"
      or self.settings.business[name] then
    return true
  end
  local uid = self.findHolder(name)
  if not uid then return true end
  return self:bind(name, uid)
end

---------------------------------------------------------------------------- figures
--- Today's movements, and what is held for whom.
function Ledger:summary()
  local from = midnight()
  local s = { deposits = 0, withdrawals = 0, transfers = 0, moved = 0, fees = 0, accounts = 0 }
  if self.today.day == from then
    for key, n in pairs(self.today.sum) do s[key] = n + (s[key] or 0) end
  end
  for i = #self.entries, 1, -1 do
    local entry = self.entries[i]
    if entry.at < from then break end
    tally(s, entry)
  end
  for name, balance in pairs(self.balances) do
    if name ~= "cash" and balance ~= 0 then s.accounts = s.accounts + 1 end
  end
  s.owed, s.earned = self:owed(), self:balance(ledger.FEES)
  return s
end

return ledger
