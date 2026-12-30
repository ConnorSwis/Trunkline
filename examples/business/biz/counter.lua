-- Trunkline: real things over a real counter, for banks, shops, pawn shops and storage rooms. A VAULT (one or
-- more inventories) holds what is yours to look after, the COUNTER is where people put things in and take them
-- out. A number on this computer's screen proves that somebody stands there. Every move is written down first and
-- looked at again after a stop. The counter tells you what moved; whose it is, is your business (book, settle).
-- Failures return nil, code, message; the message is for the person. docs/LUA_API.md, docs/BUSINESS.md.
local holdings = require("biz.holdings")
local store = require("trunkline.store")

local counter = {}

counter.LEASE = 90000       -- ms the counter is one person's after the number
counter.LIFE = 600000       -- ms one number lasts
counter.TRIES = 5           -- wrong tries of one account or address within PAUSE
counter.PAUSE = 60000
counter.FULL = "Nothing came out. The counter is full: empty it and try again."
counter.KEPT = 600          -- bytes of warnings kept, the newest

-- The number is short, so guessing from afar is slowed for everybody together. After 6 wrong tries in an hour,
-- whoever made them, the number has 6 digits and each account has 2 wrong tries an hour, until fewer than 6 lie
-- in the last hour. An hour's chance of a hit is then at most 6 in 10,000 and 2 per guessing account in
-- 1,000,000: below 1 in 1000 for up to 200 such accounts. Nobody who types it right first is held up by it.
local HOUR, CALM, EACH = 3600000, 6, 2
local SIDES = { top = true, bottom = true, left = true, right = true, front = true, back = true }

local function now() return os.epoch("utc") end

local Counter = {}
Counter.__index = Counter

local function random(n) return _G.trunkline.crypto.randomBytes(n) end

--- options:
--   dir        data folder (required): the note of a move, the number and the item names
--   booked(id) whether your books have the move `id` (required); asked after a stop
--   vault      side or name, or a list of them ("top"); counter: side or name ("back"), or all on one cable
--   money      list {{item, value}} or a function returning holdings.money(list); left out: no money
--   unit       word for the money, or a function returning it ("coins")
--   names      holdings.names() if you have one already
--   problem(text)  told what a person should look at. Left out: printed, kept in dir/warning and shown with the
--                  number until dismiss(), or until Enter is pressed at the computer while run() works
--   place      "the bank", for messages ("the counter")
--   heading    lines above the number; warning() -> a line printed below it, or nil
--   screen     terminal for the number (the one this program started on); wrap: peripheral.wrap
function counter.new(options)
  local dir, booked = options and options.dir, options and options.booked
  if type(dir) ~= "string" or type(booked) ~= "function" then return nil, "invalid", "dir and booked(id)" end
  local wrap = options.wrap or peripheral.wrap
  local name = options.counter or "back"
  local vault = options.vault or "top"
  -- A chest beside the computer cannot pass things to one on a cable: all are named one way or the other.
  local beside, cabled
  for _, one in ipairs({ name, table.unpack(type(vault) == "table" and vault or { vault }) }) do
    if SIDES[one] then beside = true else cabled = true end
  end
  if beside and cabled then
    return nil, "invalid", "Vault and counter must all be beside the computer, or all on the cable: "
      .. "name each by its name on the network."
  end
  local box = wrap(name)
  if not box then return nil, "not_found", "no counter inventory" end
  if not fs.exists(dir) then fs.makeDir(dir) end
  local money = options.money
  if type(money) ~= "function" then
    local made, why = holdings.money(money or {})
    if not made then return nil, "invalid", why end
    money = function() return made end
  end
  local unit = options.unit or "coins"
  local self = setmetatable({
    name = name, box = box, vault = holdings.chests(vault, wrap), money = money,
    unit = type(unit) == "function" and unit or function() return unit end,
    names = options.names or holdings.names(dir .. "/names"),
    booked = booked, place = options.place or "the counter", heading = options.heading or {},
    warning = options.warning, problem = options.problem, keptFile = dir .. "/warning",
    screen = options.screen or term.current and term.current(),
    moving = false, note = dir .. "/moving", codeFile = dir .. "/counter",
    wrong = {}, wrongCount = 0, lately = {}, mine = {},
  }, Counter)
  if not self.problem then
    self.kept = store.read(self.keptFile)
    self.problem = function(text) self:_keep(text) end
  end
  self:recover()
  return self
end

-- Written before the note of the move goes, so that a restart cannot lose it.
function Counter:_keep(text)
  self.kept = ((self.kept and self.kept .. "\n" or "") .. text):sub(-counter.KEPT)
  store.writeAtomic(self.keptFile, self.kept)
  if printError then printError(text) end
end

--- The warnings have been seen: forget them.
function Counter:dismiss()
  if not self.kept then return end
  self.kept = nil
  fs.delete(self.keptFile)
  if self.code then self:show() end
end

---------------------------------------------------------------------------- what is there
--- key -> count in the vault.
function Counter:counts() return self.vault:counts() end

--- The value of the money in the vault. held: key -> count which belong to people as items, never counted.
function Counter:cash(held) return holdings.cash(self.money(), self.vault:counts(), held) end

--- The value of key -> count as money.
function Counter:value(plan)
  local total, values = 0, self.money().value
  for key, count in pairs(plan) do total = total + (values[(holdings.split(key))] or 0) * count end
  return total
end

--- The coins which make `amount`, the largest first: key -> count, or nil, "no_change", message.
function Counter:coins(amount, held)
  local pieces, values = {}, self.money().value
  for key, count in pairs(self.vault:counts()) do
    local value = values[(holdings.split(key))]
    if value then
      pieces[#pieces + 1] = { key = key, value = value, have = math.max(0, count - ((held or {})[key] or 0)) }
    end
  end
  local plan, best = holdings.change(amount, pieces)
  if plan then return plan end
  ---@cast best integer
  if best > 0 then
    return nil, "no_change", "The vault cannot make " .. holdings.amount(amount, self.unit())
      .. " exactly. It can give " .. holdings.amount(best, self.unit()) .. " now."
  end
  return nil, "no_change", "The vault cannot pay that out now."
end

local function signature(stacks)
  local out = {}
  for _, stack in ipairs(stacks) do out[#out + 1] = stack.slot .. ":" .. stack.key .. ":" .. stack.count end
  return table.concat(out, ",")
end

--- What lies in the counter: its value as money, key -> count of the rest, the stacks, and a signature of what
-- was seen, for takeIn.
function Counter:lying()
  local value, items, stacks = 0, {}, holdings.stacks(self.box)
  local values = self.money().value
  for _, stack in ipairs(stacks) do
    local worth = stack.key == stack.name and values[stack.name]
    if worth then value = value + worth * stack.count
    else
      self.names:remember(self.box, stack.slot, stack.key)
      items[stack.key] = (items[stack.key] or 0) + stack.count
    end
  end
  return value, items, stacks, signature(stacks)
end

---------------------------------------------------------------------------- moves
-- One move of real things at a time, written down first so that a stop in the middle is noticed at the next start.
function Counter:_carry(intent, work)
  if self.moving then return nil, "busy", "The counter is busy. Try again in a moment." end
  self.moving = true
  local ran = table.pack(pcall(function()
    -- A note left by a move which failed is looked at before it is written over.
    self:recover()
    local counts, before = self.vault:counts(), {}
    for key in pairs(intent.want) do before[key] = counts[key] or 0 end
    intent.before = before
    assert(store.writeTable(self.note, intent))
    return work()
  end))
  self.moving = false
  if not ran[1] then error(ran[2], 0) end -- the note stays: the next start looks at it
  fs.delete(self.note)
  return table.unpack(ran, 2, ran.n)
end

--- Look at the note of a move which was cut short and tell problem() what to look for. new() and every move do
-- this by themselves.
function Counter:recover()
  local intent = store.readTable(self.note)
  if not intent then return end
  local place = self.place:sub(1, 1):upper() .. self.place:sub(2)
  local said = holdings.recover(intent, self.booked(intent.id) and true or false, self.vault:counts(), place)
  if said then self.problem(said) end
  fs.delete(self.note)
end

--- Everything in the counter goes into the vault. who: whose it is to be, for the note. options:
--   book(value, items)  write it down as theirs: the money's value and key -> count of the rest, both as they
--                       really arrived. It must succeed: return true, or raise an error.
--   seen                the signature lying() gave when the person looked
--   ready()             true, or nil and why nothing may be taken now
--   accept(key, count)  true, or nil and why that kind of thing stays in the counter (money is always taken)
-- -> {value, items, left (stacks still in the counter), refused (why some stayed)}, or nil, code, message with
-- code "changed", "empty", "limit", "refused", "full" or "busy".
function Counter:takeIn(id, who, options)
  local _, items, stacks, seen = self:lying()
  if options.seen and seen ~= options.seen then return nil, "changed", "The counter changed. Look again." end
  if #stacks == 0 then return nil, "empty", "The counter is empty." end
  if options.ready then
    local ok, why = options.ready()
    if not ok then return nil, "limit", why end
  end
  -- Which kinds there is room for, before anything moves.
  local accepted, refused = {}, nil
  for key, count in pairs(items) do
    local ok, why = true, nil
    if options.accept then ok, why = options.accept(key, count) end
    if ok then accepted[key] = true else refused = why end
  end
  local values = self.money().value
  local take, want = {}, {}
  for _, stack in ipairs(stacks) do
    if accepted[stack.key] or stack.key == stack.name and values[stack.name] then
      take[#take + 1], want[stack.key] = stack, (want[stack.key] or 0) + stack.count
    end
  end
  if #take == 0 then return nil, "refused", refused or "Nothing could be taken." end
  return self:_carry({ id = id, kind = "in", account = who, want = want }, function()
    local value, got = 0, {}
    for _, stack in ipairs(take) do
      local _, came = self.vault:put(self.box, stack.slot, stack.count, stack.key)
      for key, n in pairs(came) do
        local worth = values[key] -- plain items only: a key with nbt is never money
        if worth then value = value + worth * n
        else got[key] = (got[key] or 0) + n end
      end
    end
    if value == 0 and not next(got) then return nil, "full", "The vault is full." end
    assert(options.book(value, got))
    return { value = value, items = got, left = #holdings.stacks(self.box), refused = refused }
  end)
end

-- Something else than asked for left the vault (a slot was swapped under the move): fetch it back from the counter.
function Counter:_putBack(stray)
  if not next(stray) then return end
  local lost = {}
  for _, stack in ipairs(holdings.stacks(self.box)) do
    local n = math.min(stray[stack.key] or 0, stack.count)
    if n > 0 then stray[stack.key] = stray[stack.key] - self.vault:put(self.box, stack.slot, n, stack.key) end
  end
  for key, count in pairs(stray) do
    if count > 0 then lost[#lost + 1] = count .. " x " .. key end
  end
  if #lost > 0 then
    self.problem("These left the vault by mistake and lie at the counter: " .. table.concat(lost, ", "))
  end
end

--- Hand out exactly `want` (key -> count) into the counter. Your books first, then the things. options:
--   book()        take them off the person's account: true, or nil and why
--   settle(took)  what really left the vault, key -> count: give back what did not
-- -> took, or nil, code, message with code "denied", "full" or "busy". An id which is booked does nothing: {}.
function Counter:handOut(id, who, want, options)
  local asked = {}
  for key, count in pairs(want) do
    if not holdings.valid(key) or type(count) ~= "number" or count % 1 ~= 0 or count < 1 then
      return nil, "invalid", "How many?"
    end
    asked[key] = count
  end
  if not next(asked) then return nil, "invalid", "How many?" end
  if self.booked(id) then return {} end
  return self:_carry({ id = id, kind = "out", account = who, want = asked }, function()
    local ok, why = options.book()
    if not ok then return nil, "denied", why end
    local took, stray = self.vault:take(self.name, asked)
    if options.settle then options.settle(took) end
    self:_putBack(stray)
    if not next(took) then return nil, "full", counter.FULL end
    return took
  end)
end

---------------------------------------------------------------------------- who stands there
function Counter:_guessed(at) return #self.lately == CALM and at - self.lately[1] < HOUR end

function Counter:_digits() return self:_guessed(now()) and 6 or 4 end

local function keep(list, most, at)
  list[#list + 1] = at
  if #list > most then table.remove(list, 1) end
end

--- Make a new number and show it on the computer's screen.
function Counter:show()
  local length = self:_digits()
  local a, b, c, d = random(4):byte(1, 4)
  -- Text, not a number: it may begin with zeros.
  self.code = ("%0" .. length .. "d"):format((a * 16777216 + b * 65536 + c * 256 + d) % 10 ^ length)
  self.codeTill = now() + counter.LIFE
  store.writeAtomic(self.codeFile, self.code)
  -- A request may come while another tab is in front: the number belongs on this computer's own screen.
  local before = self.screen and term.redirect(self.screen)
  term.clear()
  term.setCursorPos(1, 1)
  for _, line in ipairs(self.heading) do print(line) end
  print("")
  print("Counter number: " .. self.code)
  if length > 4 then print("Extra digits added after incorrect attempts.") end
  if self.lease and now() < self.lease.till then print("The counter is in use by " .. self.lease.name) end
  local wrong = self.warning and self.warning()
  if wrong then printError(wrong) end
  if self.kept then
    printError(self.kept)
    if self.watching then print("Press Enter here once you have looked.") end
  end
  if before then term.redirect(before) end
end

--- A new number when this one is old, or when it should be longer or shorter.
function Counter:freshen()
  if not self.code or now() >= self.codeTill or #self.code ~= self:_digits() then self:show() end
end

--- true when the number is right, else nil, "denied", what to say. Wrong tries are counted for the account and
-- for the address they came from, and do not change the number: that would stop everybody else at the counter.
function Counter:check(who, code, address)
  local at = now()
  self:freshen()
  local keys = { "a:" .. who, address and "ip:" .. address or nil }
  for _, key in ipairs(keys) do
    local one = self.wrong[key]
    if one and at >= one.till then self.wrong[key], self.wrongCount = nil, self.wrongCount - 1
    elseif one and one.n >= counter.TRIES then return nil, "denied", "Too many tries. Wait a minute." end
  end
  local own = self.mine[who]
  if self:_guessed(at) and own and #own == EACH and at - own[1] < HOUR then
    return nil, "denied", "Too many tries. Wait an hour."
  end
  if code == self.code then return true end
  self.mine[who] = own or {}
  keep(self.mine[who], EACH, at)
  keep(self.lately, CALM, at)
  if self.wrongCount > 200 then self.wrong, self.wrongCount = {}, 0 end
  for _, key in ipairs(keys) do
    if not self.wrong[key] then
      self.wrong[key], self.wrongCount = { n = 0, till = at + counter.PAUSE }, self.wrongCount + 1
    end
    self.wrong[key].n = self.wrong[key].n + 1
  end
  self:freshen()
  return nil, "denied", "That is not the number on " .. self.place .. "'s screen."
end

--- The counter is this person's for LEASE ms. Returns a token for claimed(). The number changes at once.
function Counter:claim(who)
  local token = _G.trunkline.crypto.toHex(random(8))
  self.lease = { token = token, name = who, till = now() + counter.LEASE }
  self:show()
  return token
end

function Counter:claimed(token, who)
  local lease = self.lease
  return lease ~= nil and lease.token == token and lease.name == who and now() < lease.till
end

--- The counter was for one action: end the claim and show a new number.
function Counter:release()
  self.lease = nil
  self:show()
end

--- Show the number now and keep it fresh: the screen never shows one which would be refused.
function Counter:run(scheduler)
  self.watching = true
  self:show()
  scheduler:spawn(function()
    while true do
      local _, key = os.pullEvent("key")
      if key == keys.enter then self:dismiss() end
    end
  end)
  scheduler:spawn(function()
    while true do
      sleep(5)
      self:freshen()
    end
  end)
end

return counter
