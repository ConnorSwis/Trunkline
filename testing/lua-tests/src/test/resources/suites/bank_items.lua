-- The bank's money and items: the ledger rules, and the example bank driven through its pages with chests,
-- phones and other sites stood in for.
local holdings = require("biz.holdings")
local ledger = require("biz.ledger")
local store = require("trunkline.store")

local EMERALD, BLOCK, DIAMOND, SWORD = "minecraft:emerald", "minecraft:emerald_block", "minecraft:diamond",
  "minecraft:diamond_sword"
local MONEY = { { item = EMERALD, value = 1 }, { item = BLOCK, value = 9 } }

---------------------------------------------------------------------------- the stand-ins
local function chest(world)
  local inventory = { slots = {} }
  function inventory.list()
    local out = {}
    for slot, one in pairs(inventory.slots) do out[slot] = { name = one.name, count = one.count, nbt = one.nbt } end
    return out
  end
  function inventory.getItemDetail(slot)
    local one = inventory.slots[slot]
    return one and { displayName = one.label, count = one.count }
  end
  function inventory.pushItems(to, slot, most)
    local target = world.chests[to]
    if world.moved and inventory.slots[slot] then world.moved(to) end
    local from = inventory.slots[slot]
    if not from or world.full == to then return 0 end
    local n = math.min(most or from.count, from.count)
    local at = 1
    while target.slots[at] do at = at + 1 end
    target.slots[at] = { name = from.name, nbt = from.nbt, label = from.label, count = n }
    from.count = from.count - n
    if from.count == 0 then inventory.slots[slot] = nil end
    return n
  end
  return inventory
end

local function put(inventory, name, count, nbt, label)
  local at = 1
  while inventory.slots[at] do at = at + 1 end
  inventory.slots[at] = { name = name, count = count, nbt = nbt, label = label }
end

local function counts(inventory)
  local out = {}
  for _, one in pairs(inventory.slots) do
    local key = holdings.key(one.name, one.nbt)
    out[key] = (out[key] or 0) + one.count
  end
  return out
end

-- The example bank as a player meets it. keep: leave the books of the last one.
local function bank(config, keep)
  if not keep then fs.delete("/srv/bank") end
  local world = { chests = {}, asked = {}, answers = {}, sessions = {}, orders = {}, later = 0 }
  world.chests.top, world.chests.back = chest(world), chest(world)
  world.vault, world.counter = world.chests.top, world.chests.back
  if config.prepare then config.prepare(world) end
  config.domain, config.members = "bank.craft", false
  local people = { alex = true, bob = true, shop = true }
  local current
  local fakes = {
    ["trunkline.http"] = setmetatable({
      server = function(sites)
        world.handlers = sites.default.handlers
        return { start = function() return true end }
      end,
      get = function(url)
        local said = world.orders[url:match("order=(%x+)")]
        return said and { status = 200, body = textutils.serialiseJSON(said) } or { status = 404, body = "" }
      end,
    }, { __index = require("trunkline.http") }),
    ["trunkline.net"] = { scheduler = function() return { spawn = function() end, run = function() end } end },
    ["trunkline.secure"] = { loadCert = function() return true end,
      sign = function(_, purpose, payload) return textutils.serialiseJSON({ purpose = purpose, payload = payload }) end },
    ["trunkline.registry"] = {},
    ["trunkline.limit"] = { new = function() return { take = function() return true end } end },
    ["trunkline.web"] = {
      users = function()
        return { exists = function(_, name) return people[name] == true end,
          uid = function(_, name) return people[name] and "uid-" .. name or nil end,
          data = { list = function() return { "alex", "bob", "shop" } end } }
      end,
      sessions = function()
        return { get = function() return current end, peek = function() return current end }
      end,
      checkToken = function() return true end,
    },
    ["biz.approve"] = { new = function()
      return {
        ask = function(_, account, request)
          world.asked[#world.asked + 1] = { account = account, request = request }
          return "a" .. #world.asked
        end,
        result = function(_, id) return world.answers[id] or "pending" end,
      }
    end },
    ["trunkline.store"] = setmetatable({
      readTable = function(path, default) if path == "/cfg" then return config end return store.readTable(path, default) end,
    }, { __index = store }),
  }
  local env = setmetatable({
    require = function(module) return fakes[module] or require(module) end,
    print = function() end, printError = function() end,
    term = { current = function() return {} end, redirect = function() return {} end, clear = function() end,
      setCursorPos = function() end },
    peripheral = { wrap = function(name) return world.chests[name] end },
    -- The clock, so that a test can let an hour pass.
    os = setmetatable({ epoch = function() return os.epoch("utc") + world.later end }, { __index = os }),
  }, { __index = _ENV })
  -- The bank's library modules get the same pretend web, network and chests.
  for _, name in ipairs({ "biz.counter", "accounts.portal", "biz.site", "biz.agree", "biz.trade", "biz.checkout" }) do
    local module = assert(fs.open("/rom/modules/main/" .. name:gsub("%.", "/") .. ".lua", "r"))
    fakes[name] = assert(load(module.readAll(), "@" .. name, "t", env))()
    module.close()
  end
  local path = "/rom/examples/business/bank/bank.lua"
  local file = assert(fs.open(path, "r"))
  local source = file.readAll()
  file.close()
  assert(load(source, "@" .. path, "t", env))("/cfg")
  world.env = env

  --- One request as `who`: returns the page's text and where it redirected.
  function world.call(who, method, route, fields)
    world.sessions[who] = world.sessions[who] or { token = "t", data = { name = who } }
    current = world.sessions[who]
    local text, response = {}, { status = 200 }
    function response.write(_, ...) text[#text + 1] = table.concat({ ... }) end
    function response.redirect(_, url) response.to = url end
    function response.setHeader() end
    local answer = world.handlers[route]({ method = method, path = route, queryString = "", remoteAddress = "10.0.0.2",
      form = method == "POST" and (fields or {}) or {}, query = method == "GET" and (fields or {}) or {} }, response)
    return table.concat(text) .. (type(answer) == "string" and answer or ""), response.to, response.status
  end

  -- The number on the screen, typed at the counter.
  function world.stand(who)
    world.call(who, "POST", "/counter", { code = assert(store.read("/srv/bank/counter")) })
  end

  function world.deposit(who)
    world.stand(who)
    local shown = world.call(who, "GET", "/counter")
    local seen = shown:match('name="seen" value="([^"]*)"')
    return world.call(who, "POST", "/counter", { seen = seen })
  end

  -- Say yes on the phone to the question a redirect to /wait is about.
  function world.yes(who, to)
    local id = assert(to and to:match("^/wait%?id=(.+)$"), "no question was asked")
    world.answers["a" .. #world.asked] = "approved"
    return world.call(who, "GET", "/wait", { id = id })
  end

  function world.books() return ledger.open("/srv/bank") end
  return world
end

local function lines()
  local n = 0
  for _ in (store.read("/srv/bank/journal") or ""):gmatch("[^\n]+") do n = n + 1 end
  return n
end

---------------------------------------------------------------------------- money
test("change: the largest pieces first, another way round when that fails, else what can be given", function()
  local plan = holdings.change(20, { { key = "n", value = 9, have = 2 }, { key = "e", value = 1, have = 20 } })
  eq(plan.n, 2) eq(plan.e, 2)
  plan = holdings.change(6, { { key = "five", value = 5, have = 1 }, { key = "two", value = 2, have = 3 } })
  eq(plan.five, nil) eq(plan.two, 3)
  local none, best = holdings.change(10, { { key = "n", value = 9, have = 3 } })
  eq(none, nil) eq(best, 9)
  eq(holdings.money({ { item = EMERALD, value = 0.5 } }), nil, "whole values only")
end)

test("mixed coins go in by value and come out in the largest pieces", function()
  local world = bank({ money = MONEY })
  put(world.counter, BLOCK, 2) put(world.counter, EMERALD, 5)
  truthy(world.deposit("alex"):find("23 coins", 1, true), "deposited")
  eq(world.books():balance("alex"), 23)
  world.stand("alex")
  world.call("alex", "POST", "/take", { amount = "20" })
  local out = counts(world.counter)
  eq(out[BLOCK], 2) eq(out[EMERALD], 2)
  eq(world.books():balance("alex"), 3)
  eq(counts(world.vault)[EMERALD], 3, "the vault holds what is owed")
end)

test("without exact change nothing moves and the page says what is possible", function()
  local world = bank({ money = MONEY })
  put(world.counter, BLOCK, 2)
  world.deposit("alex")
  local before = lines()
  world.stand("alex")
  local said = world.call("alex", "POST", "/take", { amount = "13" })
  truthy(said:find("It can give 9 coins", 1, true), said)
  eq(lines(), before) eq(counts(world.counter)[BLOCK], nil) eq(counts(world.vault)[BLOCK], 2)
end)

---------------------------------------------------------------------------- items
test("any item goes in and comes out as itself, told apart by its nbt", function()
  local world = bank({ money = MONEY })
  put(world.counter, SWORD, 1, "aa11", "Stinger") put(world.counter, SWORD, 1, "bb22", "Diamond Sword")
  put(world.counter, EMERALD, 1, "cc33", "Lucky emerald") put(world.counter, "somemod:gear", 12)
  world.deposit("alex")
  local books = world.books()
  eq(books:balance("alex"), 0, "a named coin is a thing, not money")
  eq(books.items:count("alex", SWORD .. "@aa11"), 1)
  eq(books.items:count("alex", "somemod:gear"), 12)
  truthy(world.call("alex", "GET", "/items"):find("1 x Stinger", 1, true), "listed by name")
  truthy(world.call("alex", "GET", "/items", { q = "sting" }):find("Stinger", 1, true))
  eq(world.call("bob", "GET", "/items"):find("Stinger", 1, true), nil, "only your own")
  world.stand("alex")
  world.call("alex", "POST", "/take", { k = SWORD .. "@aa11", count = "1" })
  eq(counts(world.counter)[SWORD .. "@aa11"], 1) eq(counts(world.counter)[SWORD .. "@bb22"], nil)
  eq(world.books().items:count("alex", SWORD .. "@aa11"), 0)
  truthy(world.call("bob", "GET", "/item", { k = SWORD .. "@bb22" }):find("Stinger", 1, true) == nil)
end)

test("giving changes the owner only, after the phone, and only what one has", function()
  local world = bank({ money = MONEY })
  put(world.counter, DIAMOND, 5, nil, "Diamond")
  world.deposit("alex")
  local text, to = world.call("alex", "POST", "/send", { item = DIAMOND, to = "bob", count = "9" })
  eq(to, nil, "no question for more than there is")
  text, to = world.call("alex", "POST", "/send", { item = DIAMOND, to = "bob", count = "3" })
  local request = world.asked[#world.asked].request
  eq(request.amount, "3 x Diamond") eq(request.to, "bob")
  eq(world.books().items:count("bob", DIAMOND), 0, "nothing before the yes")
  world.yes("alex", to)
  eq(world.books().items:count("bob", DIAMOND), 0, "a gift waits until it is taken")
  local offer = world.books():offersOf("bob")[1]
  truthy(world.call("bob", "GET", "/offer", { id = offer.id }):find("Gift from alex", 1, true))
  world.call("bob", "POST", "/offer", { id = offer.id, act = "yes" })
  local books = world.books()
  eq(books.items:count("bob", DIAMOND), 3) eq(books.items:count("alex", DIAMOND), 2)
  eq(counts(world.vault)[DIAMOND], 5, "nothing left the vault")
end)

test("a swap moves both sides in one line, or nothing", function()
  local world = bank({ money = MONEY })
  put(world.counter, DIAMOND, 2, nil, "Diamond")
  world.deposit("alex")
  local _, to = world.call("alex", "POST", "/swap", { k = DIAMOND, to = "bob", count = "2", want = "10", witem = "",
    wcount = "1" })
  world.yes("alex", to)
  local offer = world.books():offersOf("bob")[1]
  truthy(offer, "waiting for bob")
  local _, to2 = world.call("bob", "POST", "/offer", { id = offer.id, act = "yes" })
  local before = lines()
  world.yes("bob", to2)
  eq(lines(), before, "bob has no money: nothing moved")
  eq(world.books().items:count("alex", DIAMOND), 2)
  put(world.counter, BLOCK, 2)
  world.deposit("bob")
  before = lines()
  local _, to3 = world.call("bob", "POST", "/offer", { id = offer.id, act = "yes" })
  eq(world.asked[#world.asked].request.amount, "10 coins")
  world.yes("bob", to3)
  eq(lines(), before + 1, "one line for both")
  local books = world.books()
  eq(books:balance("alex"), 10) eq(books:balance("bob"), 8)
  eq(books.items:count("bob", DIAMOND), 2) eq(books.items:count("alex", DIAMOND), 0)
  eq(#books:offersOf("bob"), 0)
end)

---------------------------------------------------------------------------- shops
test("bought goods arrive in the buyer's account with the payment, once", function()
  local world = bank({ money = MONEY, shops = { shop = "shop.craft" }, opening = { shop = { [DIAMOND] = 3 } },
    prepare = function(w) put(w.vault, DIAMOND, 3, nil, "Diamond") end })
  put(world.counter, BLOCK, 2)
  world.deposit("alex")
  world.orders.ab = { amount = 5, what = "Diamond", item = DIAMOND, count = 2 }
  local pay = { to = "shop", amount = "5", order = "ab", back = "https://shop.craft/done", deliver = "1" }
  truthy(world.call("alex", "GET", "/pay", pay):find("2 x Diamond", 1, true), "shows the item")
  local cheap = { to = "shop", amount = "1", order = "ab", back = "https://shop.craft/done" }
  truthy(world.call("alex", "POST", "/pay", cheap):find("price does not match", 1, true), "the price is the shop's")
  local _, to = world.call("alex", "POST", "/pay", pay)
  truthy(table.concat(world.asked[#world.asked].request.lines, "|"):find("2 x Diamond", 1, true))
  local before = lines()
  world.yes("alex", to)
  world.call("alex", "GET", "/wait", { id = "order-shop-ab" })
  eq(lines(), before + 1, "payment and goods are one line")
  local books = world.books()
  eq(books:balance("shop"), 5) eq(books.items:count("alex", DIAMOND), 2) eq(books.items:count("shop", DIAMOND), 1)
  local body, _, status = world.call("shop", "GET", "/receipt", { to = "shop", order = "ab" })
  eq(status, 409, "no payment receipt which could hand over again: " .. body)
  body = textutils.unserialiseJSON((world.call("shop", "GET", "/receipt",
    { to = "shop", order = "ab", kind = "delivery" })))
  eq(body.purpose, "delivery") eq(body.payload.item, DIAMOND) eq(body.payload.count, 2)
  truthy(world.call("alex", "POST", "/pay", pay):find("This order is paid", 1, true))
  world.orders.cd = { amount = 5, item = DIAMOND, count = 2 }
  pay.order = "cd"
  truthy(world.call("alex", "GET", "/pay", pay):find("Sold out", 1, true))
end)

---------------------------------------------------------------------------- moves cut short, and a short vault
test("the note of a move is written before things move, coming in and going out", function()
  local world = bank({ money = MONEY })
  put(world.counter, DIAMOND, 4, nil, "Diamond")
  local seen = {}
  world.moved = function() seen[#seen + 1] = { note = fs.exists("/srv/bank/moving"), lines = lines() } end
  world.deposit("alex")
  eq(seen[1].note, true) eq(seen[1].lines, 0, "coming in: move, then book")
  world.stand("alex")
  world.call("alex", "POST", "/take", { k = DIAMOND, count = "1" })
  eq(seen[2].note, true) eq(seen[2].lines, 2, "going out: book, then move")
  eq(fs.exists("/srv/bank/moving"), false)
end)

test("a stop between moving and booking is noticed at the next start, in both orders", function()
  -- Coming in: the diamonds reached the vault, the line was never written.
  fs.delete("/srv/bank") fs.makeDir("/srv/bank")
  store.writeTable("/srv/bank/moving", { id = "in-1", kind = "in", account = "alex", want = { [DIAMOND] = 4 },
    before = { [DIAMOND] = 0 } })
  local world = bank({ money = MONEY, prepare = function(w) put(w.vault, DIAMOND, 4) end }, true)
  local warned = world.books().settings.problems[1].text
  truthy(warned:find("4 x " .. DIAMOND, 1, true) and warned:find("nobody was credited", 1, true), warned)
  eq(world.books().items:count("alex", DIAMOND), 0, "nothing was made up")
  -- Going out: the line was written, the diamonds never left.
  fs.delete("/srv/bank")
  local books = ledger.open("/srv/bank")
  truthy(books:post("in-1", "cash", "alex", 0, "deposit",
    { items = { { from = "cash", to = "alex", key = DIAMOND, count = 4 } } }))
  truthy(books:post("out-1", "alex", "cash", 0, "took out",
    { items = { { from = "alex", to = "cash", key = DIAMOND, count = 3 } } }))
  store.writeTable("/srv/bank/moving", { id = "out-1", kind = "out", account = "alex", want = { [DIAMOND] = 3 },
    before = { [DIAMOND] = 4 } })
  world = bank({ money = MONEY, prepare = function(w) put(w.vault, DIAMOND, 4) end }, true)
  warned = world.books().settings.problems[1].text
  truthy(warned:find("3 x " .. DIAMOND, 1, true) and warned:find("taken off the account", 1, true), warned)
  eq(fs.exists("/srv/bank/moving"), false)
end)

test("a vault short of an item hands out no items until the books are corrected", function()
  local world = bank({ money = MONEY })
  put(world.counter, DIAMOND, 4) put(world.counter, "minecraft:apple", 2)
  world.deposit("alex")
  for slot, one in pairs(world.vault.slots) do
    if one.name == DIAMOND then world.vault.slots[slot].count = 3 end
  end
  local before = lines()
  world.stand("alex")
  local said = world.call("alex", "POST", "/take", { k = "minecraft:apple", count = "1" })
  truthy(said:find("no items are handed out", 1, true), said)
  eq(lines(), before)
  truthy(world.call("alex", "GET", "/"):find("short of items", 1, true), "and the bank says so")
  local books = world.books()
  eq(books:correctItem("fix-0", "cash", "bob", DIAMOND, 1, "owner", "trying", { [DIAMOND] = 3 }), nil,
    "nothing can be booked which is not there")
  truthy(books:correctItem("fix-1", "alex", "cash", DIAMOND, 1, "owner", "one was stolen", { [DIAMOND] = 3 }))
  eq(#books.items:shortfall({ [DIAMOND] = 3, ["minecraft:apple"] = 2 }), 0)
end)

---------------------------------------------------------------------------- settings which name no money
test("a bank whose settings name no money holds emeralds", function()
  fs.delete("/srv/bank")
  local world = bank({ prepare = function(w) put(w.vault, EMERALD, 15) end }, true)
  world.call("bob", "GET", "/")
  eq(world.books():balance("bob"), 0)
end)

test("the home page has four actions and the last three movements", function()
  local world = bank({ money = MONEY })
  for i = 1, 5 do
    put(world.counter, EMERALD, i)
    world.deposit("alex")
  end
  local home = world.call("alex", "GET", "/")
  local buttons, moves = 0, 0
  for _ in home:gmatch('type="submit"') do buttons = buttons + 1 end
  for _ in home:gmatch(" %- deposit") do moves = moves + 1 end
  eq(buttons, 4) eq(moves, 3)
end)

---------------------------------------------------------------------------- what an independent check found
test("a slot swapped while coins move is credited as what arrived, and pays out the same", function()
  local world = bank({ money = MONEY })
  put(world.counter, BLOCK, 64) world.deposit("bob")
  put(world.counter, EMERALD, 1) put(world.counter, BLOCK, 64)
  local done = false
  world.moved = function()
    if not done then done = true world.counter.slots[2] = { name = "minecraft:dirt", count = 64 } end
  end
  world.deposit("alex")
  world.moved = nil
  local books = world.books()
  eq(books:balance("alex"), 1) eq(books.items:count("alex", "minecraft:dirt"), 64)
  eq(books:balance("bob"), 576)
  -- Going out: a diamond is asked for, dirt lies in the slot by then.
  put(world.counter, DIAMOND, 2) world.deposit("alex")
  world.stand("alex")
  local at, coins
  for slot, one in pairs(world.vault.slots) do
    if one.name == DIAMOND then at = slot elseif one.name == EMERALD then coins = slot end
  end
  done = false
  world.moved = function(to)
    if to == "back" and not done then
      done = true
      local slots = world.vault.slots
      slots[at], slots[coins] = slots[coins], slots[at]
    end
  end
  local said = world.call("alex", "POST", "/take", { k = DIAMOND, count = "2" })
  world.moved = nil
  truthy(said:find("Nothing came out", 1, true), said)
  eq(world.books().items:count("alex", DIAMOND), 2, "not taken off the account")
  eq(counts(world.vault)[DIAMOND], 2) eq(counts(world.counter)[EMERALD], nil, "what left by mistake was fetched back")
end)

test("no money is paid out while the coins do not cover what is owed", function()
  local world = bank({ money = MONEY })
  put(world.counter, EMERALD, 10) world.deposit("alex")
  for slot in pairs(world.vault.slots) do world.vault.slots[slot].count = 8 end
  local before = lines()
  world.stand("alex")
  truthy(world.call("alex", "POST", "/take", { amount = "2" }):find("fewer coins", 1, true))
  eq(lines(), before)
end)

test("a full counter is a failure which keeps the turn", function()
  local world = bank({ money = MONEY })
  put(world.counter, EMERALD, 10) world.deposit("alex")
  world.stand("alex")
  world.full = "back"
  truthy(world.call("alex", "POST", "/take", { amount = "2" }):find("counter is full", 1, true))
  eq(world.books():balance("alex"), 10)
  world.full = nil
  truthy(world.call("alex", "POST", "/take", { amount = "2" }):find("Paid out 2", 1, true))
end)

test("wrong numbers lock out the one who guesses and leave the number for everybody else", function()
  local world = bank({ money = MONEY })
  local number = store.read("/srv/bank/counter")
  for _ = 1, 5 do world.call("bob", "POST", "/counter", { code = "x" }) end
  truthy(world.call("bob", "POST", "/counter", { code = number }):find("Too many", 1, true))
  eq(store.read("/srv/bank/counter"), number)
end)

local function number() return (store.read("/srv/bank/counter")) end
local function wrong() return number():sub(1, -2) .. (number():sub(-1) + 1) % 10 end
local function try(world, who, code)
  return world.call(who, "POST", "/counter", { code = code })
end

test("a counter number beginning with zeros is typed with them", function()
  local zeros = { toHex = _G.trunkline.crypto.toHex, randomBytes = function(n)
    return n == 4 and "\0\0\0\7" or string.rep("x", n)
  end }
  local real = _G.trunkline.crypto
  _G.trunkline.crypto = setmetatable(zeros, { __index = real })
  local ok, why = pcall(function()
    local world = bank({ money = MONEY })
    eq(number(), "0007")
    truthy(try(world, "alex", "7"):find("not the number", 1, true))
    eq(try(world, "alex", "0007"):find("not the number", 1, true), nil)
    put(world.counter, EMERALD, 1)
    truthy(world.call("alex", "GET", "/counter"):find('name="seen"', 1, true), "the counter is alex's")
  end)
  _G.trunkline.crypto = real
  assert(ok, why)
end)

test("many wrong tries from many accounts make the number longer until an hour is quiet", function()
  local world = bank({ money = MONEY })
  for _, who in ipairs({ "bob", "bob", "shop", "shop" }) do try(world, who, wrong()) end
  try(world, "carol", wrong())
  eq(#number(), 4)
  -- The address above is locked for a minute; an hour's count goes on.
  world.later = 61000
  try(world, "carol", wrong())
  eq(#number(), 6, "six wrong tries in all")
  -- Whoever guessed twice is held, whoever types it right is not.
  world.later = 120000
  truthy(try(world, "bob", number()):find("Wait an hour", 1, true))
  eq(try(world, "alex", number()):find("not the number", 1, true), nil)
  eq(#number(), 6, "still being guessed")
  -- One mistake leaves a second try.
  try(world, "dora", wrong())
  eq(try(world, "dora", number()):find("Too many", 1, true), nil)
  world.later = 3800000
  try(world, "alex", "x")
  eq(#number(), 4, "quiet again")
  eq(try(world, "bob", number()):find("Too many", 1, true), nil)
end)

test("settings which never named a coin mean emeralds for good, whatever is owed", function()
  fs.delete("/srv/bank") fs.makeDir("/srv/bank")
  local world = bank({}, true)
  put(world.counter, EMERALD, 5) world.deposit("alex")
  eq(world.books():balance("alex"), 5)
  world.stand("alex") world.call("alex", "POST", "/take", { amount = "5" })
  world = bank({}, true)
  put(world.counter, EMERALD, 5) world.deposit("alex")
  eq(world.books():balance("alex"), 5) eq(world.books().items:count("alex", EMERALD), 0)
end)

test("staff lift neither their own freeze nor the owner's", function()
  local world = bank({ money = MONEY, owner = "bob" })
  put(world.counter, EMERALD, 5) world.deposit("alex")
  world.call("bob", "POST", "/owner", { act = "staff", who = "alex" })
  world.call("bob", "POST", "/staff", { customer = "alex", act = "freeze", reason = "theft" })
  world.call("alex", "POST", "/staff", { customer = "alex", act = "unfreeze" })
  truthy(world.books().settings.frozen.alex)
end)

test("a manager who was removed cannot still approve what they asked before", function()
  local world = bank({ money = MONEY })
  world.call("alex", "POST", "/business", { open = "acme" })
  world.call("alex", "POST", "/business", { account = "acme", person = "bob", manager = "on" })
  local _, to = world.call("bob", "POST", "/shops", { account = "acme", site = "evil.craft" })
  world.call("alex", "POST", "/business", { account = "acme", person = "bob", remove = "yes" })
  world.yes("bob", to)
  eq(world.books().settings.shops.acme, nil)
end)

test("offers and approvals name the item behind a name somebody gave it", function()
  local world = bank({ money = MONEY })
  put(world.counter, "minecraft:dirt", 1, "ab12", "Diamond") world.deposit("alex")
  local _, to = world.call("alex", "POST", "/swap", { k = "minecraft:dirt@ab12", to = "bob", count = "1",
    want = "5", witem = "", wcount = "1" })
  truthy(table.concat(world.asked[#world.asked].request.lines, "|"):find("minecraft:dirt", 1, true))
  world.yes("alex", to)
  local offer = world.books():offersOf("bob")[1]
  truthy(world.call("bob", "GET", "/offer", { id = offer.id }):find("(minecraft:dirt)", 1, true))
end)

test("a correction never leaves more owed than the chests hold", function()
  fs.delete("/srv/bank")
  local books = ledger.open("/srv/bank")
  books:post("in", "cash", "alex", 90, "deposit")
  eq(books:correct("fix", "cash", "alex", 20, "own", "test reason", 100), nil)
  truthy(books:correct("fix2", "cash", "alex", 10, "own", "test reason", 100))
end)

test("a note left by a failed move is read before the next one is written", function()
  local world = bank({ money = MONEY })
  put(world.counter, DIAMOND, 4) world.deposit("alex")
  local real = world.vault.list
  world.vault.list = function()
    if lines() > 1 then error("vault gone", 0) end
    return real()
  end
  world.stand("alex")
  pcall(world.call, "alex", "POST", "/take", { k = DIAMOND, count = "4" })
  world.vault.list = real
  eq(fs.exists("/srv/bank/moving"), true)
  put(world.counter, "minecraft:apple", 1) world.deposit("bob")
  local warned = world.books().settings.problems
  truthy(warned and warned[1].text:find("4 x " .. DIAMOND, 1, true), "the warning is kept")
  eq(world.books().items:count("bob", "minecraft:apple"), 1, "and the bank goes on")
end)

---------------------------------------------------------------------------- published prices
test("the bank buys and sells out of its till, at the price which was approved", function()
  local world = bank({ money = MONEY, owner = "shop" })
  put(world.counter, EMERALD, 20) world.deposit("shop")
  put(world.counter, DIAMOND, 6) world.deposit("alex")
  world.call("shop", "POST", "/owner", { act = "price", item = DIAMOND, pays = "4", charges = "6", limit = "3" })
  truthy(world.call("alex", "GET", "/prices"):find("pays 4 coins, charges 6 coins", 1, true))
  local said = world.call("alex", "POST", "/price", { k = DIAMOND, act = "sell", count = "1" })
  truthy(said:find("cannot pay", 1, true), "an empty till buys nothing: " .. said)
  world.call("shop", "POST", "/owner", { act = "tillmoney", account = "my account", amount = "20", into = "in" })
  said = world.call("alex", "POST", "/price", { k = DIAMOND, act = "sell", count = "4" })
  truthy(said:find("takes 3 more", 1, true), said)
  local _, to = world.call("alex", "POST", "/price", { k = DIAMOND, act = "sell", count = "3" })
  eq(world.asked[#world.asked].request.amount, "12 coins")
  world.call("shop", "POST", "/owner", { act = "price", item = DIAMOND, pays = "1", charges = "6", limit = "3" })
  local before = lines()
  world.yes("alex", to)
  eq(lines(), before + 1, "money and item in one line")
  local books = world.books()
  eq(books:balance("alex"), 12) eq(books:balance("#till"), 8) eq(books.items:count("#till", DIAMOND), 3)
  eq(books:owed(), 20, "no money was made")
  local _, to2 = world.call("alex", "POST", "/price", { k = DIAMOND, act = "buy", count = "2" })
  world.yes("alex", to2)
  books = world.books()
  eq(books:balance("alex"), 0) eq(books.items:count("alex", DIAMOND), 5) eq(books:balance("#till"), 20)
end)

---------------------------------------------------------------------------- the journal
test("a long journal is folded into a snapshot which answers the same, also after a stop between the moves", function()
  fs.delete("/srv/bank")
  local books = ledger.open("/srv/bank")
  books:post("order-shop-ab", "cash", "shop", 7, "Order ab")
  books:post("in", "cash", "alex", 0, "deposit", { items = { { from = "cash", to = "alex", key = DIAMOND, count = 2 } } })
  for i = 1, ledger.KEEP * 3 + 5 do books:post("n" .. i, "cash", "alex", 1, "deposit") end
  truthy(lines() < ledger.KEEP * 2, lines())
  local again = ledger.open("/srv/bank")
  eq(again:balance("alex"), ledger.KEEP * 3 + 5) eq(again:balance("shop"), 7) eq(again:owed(), books:owed())
  eq(again.items:count("alex", DIAMOND), 2)
  eq(again.done["order-shop-ab"].amount, 7)
  eq(again:post("order-shop-ab", "cash", "shop", 7, "Order ab").old, true, "not booked twice")
  eq(again:balance("shop"), 7)
  fs.move("/srv/bank/journal", "/srv/bank/old-journal")
  store.writeAtomic("/srv/bank/new-journal", "{half")
  eq(ledger.open("/srv/bank"):balance("shop"), 7)
end)

-- Books which fold almost at once: what is asked after must not depend on which lines are still kept.
local function folding(dir, body)
  local keep = ledger.KEEP
  ledger.KEEP = 5
  fs.delete(dir)
  local ok, why = pcall(body, ledger.open(dir))
  ledger.KEEP = keep
  if not ok then error(why, 0) end
end

local function fill(books, n, tag)
  for i = 1, n do assert(books:post((tag or "f") .. i, "cash", "other", 1, "deposit")) end
end

test("a daily spending limit and today's figures stay right after the journal is folded", function()
  folding("/srv/t-fold", function(books)
    books:createBusiness("corp", "ann")
    books:setPerson("corp", "bob", { limit = 100 }, "ann")
    books:post("top", "cash", "corp", 1000, "deposit")
    assert(books:post("b1", "corp", "bob", 100, "pay", { by = "bob" }))
    books:post("w1", "corp", "cash", 30, "withdraw", { by = "ann" })
    books:post("t1", "corp", "ann", 8, "pay", { by = "ann", fee = 2 })
    fill(books, 60)
    truthy(#books.entries < 20, "folded")
    for _, one in ipairs({ books, ledger.open("/srv/t-fold") }) do
      eq(one:spentToday("corp", "bob"), 100)
      local ok, why = one:post("b2", "corp", "bob", 1, "pay", { by = "bob" })
      eq(ok, nil) truthy(why:find("limit", 1, true), why)
      local s = one:summary()
      eq(s.deposits, 1060) eq(s.withdrawals, 30) eq(s.transfers, 2) eq(s.moved, 108) eq(s.fees, 2)
    end
  end)
end)

test("today's figures stay when the clock ticks between two readings", function()
  folding("/srv/t-fold", function(books)
    books:createBusiness("corp", "ann")
    books:setPerson("corp", "bob", { limit = 100 }, "ann")
    books:post("top", "cash", "corp", 1000, "deposit")
    assert(books:post("b1", "corp", "bob", 100, "pay", { by = "bob" }))
    -- A clock which moves on at every reading, as a busy computer's does now and then.
    local epoch, ticks = os.epoch, 0
    os.epoch = function(kind) ticks = ticks + 1 return epoch(kind) + ticks * ticks end -- never twice the same step
    local ok, why = pcall(function()
      fill(books, 60)
      truthy(#books.entries < 20, "folded")
      eq(books:spentToday("corp", "bob"), 100, "what bob took today")
      eq(books:summary().deposits, 1060)
    end)
    os.epoch = epoch
    if not ok then error(why, 0) end
  end)
end)

test("what a name held before a moment is told the same after folding", function()
  folding("/srv/t-fold", function(books)
    local function item(id, to) return books:post(id, "cash", to, 0, "deposit",
      { items = { { from = "cash", to = to, key = DIAMOND, count = 1 } } }) end
    local epoch = os.epoch
    local function ago(days) os.epoch = function(kind) return epoch(kind) - days * 86400000 end end
    ago(3)
    books:post("old-money", "cash", "kim", 4, "deposit")
    item("old-item", "lee")
    ago(2)
    local at = os.epoch("utc")
    ago(1)
    books:post("new-money", "cash", "sam", 9, "deposit")
    item("new-item", "sam")
    books:post("more", "cash", "kim", 5, "deposit")
    -- One which straddles the moment within a day is counted as held before: refused rather than given.
    os.epoch = epoch
    books:post("morning", "cash", "max", 2, "deposit")
    sleep(0.2)
    local noon = os.epoch("utc")
    sleep(0.2)
    books:post("evening", "cash", "max", 3, "deposit")
    fill(books, 60)
    truthy(#books.entries < 20, "folded")
    for _, one in ipairs({ books, ledger.open("/srv/t-fold") }) do
      eq(one:balance("sam", at), 0, "money which came later")
      eq(one:heldBefore("sam", at), false, "things which came later")
      eq(one:balance("kim", at), 4, "what the earlier one left")
      eq(one:heldBefore("lee", at), true, "the earlier one's things")
      eq(one:balance("sam"), 9)
      truthy(one:balance("max", noon) >= 2, "never less than was there")
    end
  end)
end)

test("a journal folded by an earlier version loads and goes on", function()
  folding("/srv/t-fold", function()
    local at = os.epoch("utc")
    store.writeAtomic("/srv/t-fold/journal", textutils.serialiseJSON({ snapshot = {
      balances = { alex = 12, cash = -12 }, firsts = { alex = 1 }, items = {}, usage = {} } }) .. "\n"
      .. textutils.serialiseJSON({ id = "a", from = "cash", to = "alex", amount = 3, at = at }) .. "\n")
    local books = ledger.open("/srv/t-fold")
    eq(books:balance("alex"), 15) eq(books:summary().deposits, 3)
    fill(books, 40)
    local again = ledger.open("/srv/t-fold")
    eq(again:balance("alex"), 15) eq(again:summary().deposits, 43) eq(again:firstSeen("alex"), 1)
  end)
end)

test("a journal which cannot be folded is not written out again at every payment", function()
  folding("/srv/t-fold", function(books)
    local open, tries = fs.open, 0
    fs.open = function(path, mode)
      if path:find("new%-journal") then tries = tries + 1 return nil, "Out of space" end
      return open(path, mode)
    end
    local ok, why = pcall(fill, books, 100)
    fs.open = open
    if not ok then error(why, 0) end
    truthy(tries >= 1 and tries <= 25, "tried " .. tries .. " times in 100 payments")
    eq(books:balance("other"), 100)
    -- It folds again once it can.
    fill(books, 100, "g")
    truthy(#books.entries < 40, #books.entries)
    eq(ledger.open("/srv/t-fold"):balance("other"), 200)
  end)
end)

test("a standing order's old lines go once the order has moved on, and it is never paid twice", function()
  local old = ledger.OLD_KEEP
  ledger.OLD_KEEP = 0
  local ok, why = pcall(folding, "/srv/t-fold", function(books)
    books:post("top", "cash", "alex", 100, "deposit")
    books:addStanding({ id = "s-1", from = "alex", to = "shop", amount = 3, every = 3600000, by = "alex" })
    local order = books.settings.standing["s-1"]
    order.next = os.epoch("utc") - 1
    local n = order.next
    books:runStanding()
    local id = "standing-s-1-" .. n
    truthy(books.done[id])
    -- The order as it was before it moved on: the line must still answer for it.
    local moved = order.next
    order.next = n
    fill(books, 30, "a")
    truthy(books.done[id], "kept while the order could ask again")
    books:runStanding()
    eq(books:balance("shop"), 3)
    order.next = moved
    fill(books, 30, "b")
    eq(books.done[id], nil, "gone")
    local again = ledger.open("/srv/t-fold")
    eq(again.done[id], nil)
    eq(again.settings.standing["s-1"].next, moved, "the disk knew the order had moved on")
    again:runStanding()
    eq(again:balance("shop"), 3) eq(again:balance("alex"), 97)
  end)
  ledger.OLD_KEEP = old
  if not ok then error(why, 0) end
end)

test("settings which cannot be written do not stop the folding, and no finished line goes then", function()
  local old = ledger.OLD_KEEP
  ledger.OLD_KEEP = 0
  local ok, why = pcall(folding, "/srv/t-fold", function(books)
    -- A line of a standing order which is gone: it would be dropped if the disk could be told so.
    books:post("top", "cash", "alex", 100, "deposit")
    books:post("standing-gone-1", "alex", "shop", 3, "standing order")
    books.save = function() error("Out of space") end
    fill(books, 40)
    truthy(#books.entries < 20, "folded, with " .. #books.entries)
    truthy(books.done["standing-gone-1"], "kept")
    books.save = nil
    fill(books, 40, "g")
    eq(books.done["standing-gone-1"], nil, "gone once the settings are on disk")
    eq(books:balance("shop"), 3)
  end)
  ledger.OLD_KEEP = old
  if not ok then error(why, 0) end
end)

test("a swap's line stays for a week and while its offer is there", function()
  local old = ledger.OLD_KEEP
  ledger.OLD_KEEP = 0
  local ok, why = pcall(folding, "/srv/t-fold", function(books)
    local epoch = os.epoch
    os.epoch = function(kind) return epoch(kind) - 8 * 86400000 end
    books:post("swap-done", "cash", "alex", 1, "swap")
    books:post("swap-open", "cash", "alex", 1, "swap")
    books:post("swap-open-fee", "alex", "#fees", 1, "fee")
    os.epoch = epoch
    books:post("swap-new", "cash", "alex", 1, "swap")
    books.settings.offers.open = { id = "open", from = "alex", to = "bob", at = os.epoch("utc") }
    fill(books, 30)
    for _, one in ipairs({ books, ledger.open("/srv/t-fold") }) do
      eq(one.done["swap-done"], nil, "a week old, offer gone")
      truthy(one.done["swap-open"] and one.done["swap-open-fee"], "the offer is there")
      truthy(one.done["swap-new"], "younger than a week")
    end
  end)
  ledger.OLD_KEEP = old
  if not ok then error(why, 0) end
end)

test("the item kinds remembered for past days are bounded, and what is left out counts as held before", function()
  local most = ledger.MAX_DAY_ITEMS
  ledger.MAX_DAY_ITEMS = 1
  local ok, why = pcall(folding, "/srv/t-fold", function(books)
    local at = os.epoch("utc") - 1000
    for i, name in ipairs({ "ann", "ben", "cat" }) do
      books:post("item" .. i, "cash", name, 0, "deposit",
        { items = { { from = "cash", to = name, key = DIAMOND, count = 1 } } })
    end
    fill(books, 40)
    local refused = 0
    for _, one in ipairs({ books, ledger.open("/srv/t-fold") }) do
      refused = 0
      for _, name in ipairs({ "ann", "ben", "cat" }) do
        if one:heldBefore(name, at) then refused = refused + 1 end
      end
      eq(refused, 2)
    end
  end)
  ledger.MAX_DAY_ITEMS = most
  if not ok then error(why, 0) end
end)

test("history without a count gives everything kept; a line is found by its id", function()
  fs.delete("/srv/t-ledger")
  local books = ledger.open("/srv/t-ledger")
  books:post("in-1", "cash", "alex", 5, "deposit")
  books:post("in-2", "cash", "alex", 6, "deposit")
  eq(#books:history("alex"), 2) eq(books:history("alex")[1].id, "in-2") eq(#books:history(), 2)
  eq(#books:history("alex", 1), 1)
  eq(books:entry("in-1").amount, 5) eq(books:entry("in-9"), nil)
  eq(books:post("in-1", "cash", "alex", 9, "deposit").amount, 5, "a repeated id returns the first line")
  local entry, why, more = books:post("out", "alex", "cash", 99, "too much")
  eq(entry, nil) eq(why, "Not enough money.") eq(more, nil)
  local ready, accept = books:intake("alex")
  eq((ready()), true)
  for i = 1, holdings.MAX_KINDS do eq((accept("mod:thing" .. i, 1)), true) end
  eq(accept("mod:one-more", 1), nil, "counted with those accepted before it")
end)

test("staff taking a deposit end a customer's claim before the chests are looked at", function()
  local world = bank({ money = MONEY, owner = "bob" })
  put(world.counter, EMERALD, 4)
  world.stand("alex")
  local lease = world.sessions.alex.data.lease
  truthy(lease)
  -- What alex could do while the staff deposit lists the chests.
  local during
  local real = world.counter.list
  local code = assert(store.read("/srv/bank/counter"))
  world.counter.list = function()
    if during == nil then
      during = false
      world.sessions.alex.data.lease = lease
      local said = world.call("alex", "GET", "/counter")
      during = said:find("name=\"seen\"", 1, true) ~= nil
    end
    return real()
  end
  world.call("bob", "POST", "/staff", { customer = "alex", act = "deposit", code = code })
  eq(during, false, "the claim was over")
end)

test("a shop delivery names the site in full, or is refused", function()
  local world = bank({ money = MONEY })
  local long = ("a"):rep(56) .. ".craft"
  local said, to = world.call("alex", "POST", "/shops", { site = long })
  eq(to, nil) eq(#world.asked, 0, said)
  local site = ("a"):rep(54) .. ".craft"
  world.call("alex", "POST", "/shops", { site = site })
  local request = world.asked[1].request
  eq(request.lines[1], site) eq(request.to, site)
  truthy(table.concat(request.lines, " "):find("may hand out items of alex to whoever pays it", 1, true))
end)
