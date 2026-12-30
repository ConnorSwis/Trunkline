-- The two small packages made of the parts, "tokens" and "swapshop", driven through their pages with chests
-- stood in for.
local holdings = require("biz.holdings")
local ledger = require("biz.ledger")
local store = require("trunkline.store")

local IRON, EMERALD, DIAMOND = "minecraft:iron_ingot", "minecraft:emerald", "minecraft:diamond"

local function chest(world)
  local inventory = { slots = {} }
  function inventory.list()
    local out = {}
    for slot, one in pairs(inventory.slots) do out[slot] = { name = one.name, count = one.count } end
    return out
  end
  function inventory.getItemDetail(slot)
    local one = inventory.slots[slot]
    return one and { displayName = one.name, count = one.count }
  end
  function inventory.pushItems(to, slot, most)
    local from, target = inventory.slots[slot], world.chests[to]
    if not from or world.full == to then return 0 end
    local n = math.min(most or from.count, from.count)
    local at = 1
    while target.slots[at] do at = at + 1 end
    target.slots[at] = { name = from.name, count = n }
    from.count = from.count - n
    if from.count == 0 then inventory.slots[slot] = nil end
    return n
  end
  return inventory
end

local function put(inventory, name, count)
  local at = 1
  while inventory.slots[at] do at = at + 1 end
  inventory.slots[at] = { name = name, count = count }
end

local function count(inventory, name)
  local n = 0
  for _, one in pairs(inventory.slots) do if one.name == name then n = n + one.count end end
  return n
end

local function start(program, config, old)
  if not old then fs.delete("/srv/" .. program) end
  local world = { chests = {}, sessions = {}, door = {}, spawned = {}, screen = {} }
  if old then world.chests.top, world.chests.back = old.chests.top, old.chests.back
  else world.chests.top, world.chests.back = chest(world), chest(world) end
  world.vault, world.counter = world.chests.top, world.chests.back
  if old then
    -- The chests push into the world they were made in.
    old.chests = world.chests
  end
  local people = { sam = true, alex = true }
  local current
  local fakes = {
    ["trunkline.http"] = setmetatable({ server = function(sites)
      world.handlers = sites.default.handlers
      return { start = function() return true end }
    end }, { __index = require("trunkline.http") }),
    ["trunkline.net"] = { scheduler = function()
      return { run = function() end, spawn = function(_, fn, ...)
        world.spawned[#world.spawned + 1] = { fn = fn, args = table.pack(...) }
      end }
    end },
    ["trunkline.secure"] = { loadCert = function() return true end },
    ["trunkline.limit"] = { new = function() return { take = function() return true end } end },
    ["trunkline.web"] = {
      users = function()
        return { exists = function(_, name) return people[name] == true end,
          uid = function(_, name) return people[name] and "uid-" .. name or nil end }
      end,
      sessions = function() return { get = function() return current end } end,
      checkToken = function() return true end },
    ["trunkline.store"] = setmetatable({
      readTable = function(path, default) if path == "/cfg" then return config end return store.readTable(path, default) end,
    }, { __index = store }),
  }
  local env = setmetatable({
    require = function(module) return fakes[module] or require(module) end,
    print = function(...) world.screen[#world.screen + 1] = table.concat({ ... }) end,
    printError = function(...) world.screen[#world.screen + 1] = table.concat({ ... }) end,
    sleep = function() end,
    term = { current = function() return {} end, redirect = function() return {} end,
      clear = function() world.screen = {} end, setCursorPos = function() end },
    peripheral = { wrap = function(name) return world.chests[name] end },
    redstone = { setOutput = function(side, on) world.door[#world.door + 1] = side .. "=" .. tostring(on) end },
  }, { __index = _ENV })
  for _, name in ipairs({ "biz.counter", "accounts.portal", "biz.site", "biz.trade" }) do
    local module = assert(fs.open("/rom/modules/main/" .. name:gsub("%.", "/") .. ".lua", "r"))
    fakes[name] = assert(load(module.readAll(), "@" .. name, "t", env))()
    module.close()
  end
  local path = "/rom/examples/business/" .. program .. "/" .. program .. ".lua"
  local file = assert(fs.open(path, "r"))
  local source = file.readAll()
  file.close()
  assert(load(source, "@" .. path, "t", env))("/cfg")

  function world.call(who, route, fields, method)
    world.sessions[who] = world.sessions[who] or { token = "t", data = { name = who } }
    current = world.sessions[who]
    local text, response = {}, {}
    function response.write(_, ...) text[#text + 1] = table.concat({ ... }) end
    function response.redirect() end
    world.handlers[route]({ method = method or "POST", path = route, queryString = "", remoteAddress = "10.0.0.2",
      form = fields or {}, query = {} }, response)
    return table.concat(text)
  end
  function world.stand(who)
    world.call(who, "/counter", { code = assert(store.read("/srv/" .. program .. "/counter")) })
  end
  function world.seen(who)
    return world.call(who, "/counter", nil, "GET"):match('name="seen" value="([^"]*)"')
  end
  function world.books() return ledger.open("/srv/" .. program) end
  return world
end

test("tokens: coins buy tokens, a token opens the door, the owner collects", function()
  local world = start("tokens", { domain = "arcade.craft", owner = "sam", price = "2" })
  put(world.counter, IRON, 5) put(world.counter, DIAMOND, 1)
  world.call("alex", "/counter", { act = "buy" })
  eq(world.books():balance("alex"), 0, "not without the number on the screen")
  world.stand("alex")
  world.call("alex", "/counter", { act = "buy", seen = world.seen("alex") })
  eq(world.books():balance("alex"), 5)
  eq(count(world.counter, DIAMOND), 1, "only coins are taken")
  eq(count(world.vault, IRON), 5)
  world.call("alex", "/door") world.call("alex", "/door")
  eq(world.books():balance("alex"), 1) eq(world.door[1], "left=true") eq(#world.door, 2)
  truthy(world.call("alex", "/door"):find("Buy more tokens", 1, true))
  eq(#world.door, 2)
  world.stand("alex")
  world.call("alex", "/counter", { act = "collect" })
  eq(count(world.vault, IRON), 5, "only the owner collects")
  world.stand("sam")
  truthy(world.call("sam", "/counter", { act = "collect" }):find("Collected 4", 1, true))
  eq(count(world.counter, IRON), 4) eq(count(world.vault, IRON), 1)
  eq(world.books():balance(ledger.FEES), 0)
  eq(world.books():owed(), 1, "the vault holds what is owed")
end)

local function pawn()
  return start("swapshop", { domain = "pawn.craft", owner = "sam",
    prices = { [DIAMOND] = { pays = 4, charges = 6, limit = 10 } } })
end

test("swapshop: the owner fills the till, a customer sells, another buys, both take out", function()
  local world = pawn()
  local function move(who, fields)
    world.stand(who)
    if fields.act == "in" then fields.seen = world.seen(who) end
    return world.call(who, "/counter", fields)
  end
  put(world.counter, EMERALD, 10)
  move("sam", { act = "in" })
  move("sam", { act = "till", k = "", count = "10" })
  eq(world.books():balance(ledger.TILL), 10)
  put(world.counter, DIAMOND, 2)
  move("alex", { act = "in" })
  eq(world.books().items:count("alex", DIAMOND), 2)
  truthy(world.call("alex", "/trade", { k = DIAMOND, act = "sell" }):find("Done", 1, true))
  eq(world.books():balance("alex"), 4) eq(world.books():balance(ledger.TILL), 6)
  truthy(world.call("alex", "/trade", { k = DIAMOND, act = "buy" }):find("Not enough money", 1, true))
  move("alex", { act = "out", k = "", count = "3" })
  eq(count(world.counter, EMERALD), 3) eq(world.books():balance("alex"), 1)
  move("alex", { act = "out", k = DIAMOND, count = "5" })
  eq(count(world.counter, DIAMOND), 0, "no more than one has")
  world.full = "back"
  move("alex", { act = "out", k = DIAMOND, count = "1" })
  eq(world.books().items:count("alex", DIAMOND), 1, "nothing came out, so nothing is taken off")
  world.full = nil
  move("alex", { act = "out", k = DIAMOND, count = "1" })
  eq(count(world.counter, DIAMOND), 1) eq(world.books().items:count("alex", DIAMOND), 0)
  eq(count(world.vault, EMERALD), world.books():owed())
end)

test("swapshop: only the owner moves the till, and only from their own account", function()
  local world = pawn()
  put(world.counter, EMERALD, 3)
  world.stand("alex")
  world.call("alex", "/counter", { act = "in", seen = world.seen("alex") })
  world.stand("alex")
  world.call("alex", "/counter", { act = "till", k = "", count = "3" })
  eq(world.books():balance(ledger.TILL), 0) eq(world.books():balance("alex"), 3)
end)

test("tokens and swapshop: what a stop left is still on the screen after the start", function()
  for program, config in pairs({ tokens = { domain = "arcade.craft", owner = "sam" },
      swapshop = { domain = "pawn.craft", owner = "sam" } }) do
    local coin = program == "tokens" and IRON or EMERALD
    local world = start(program, config)
    put(world.vault, coin, 5)
    assert(store.writeTable("/srv/" .. program .. "/moving",
      { id = "buy-1", kind = "in", account = "alex", want = { [coin] = 5 }, before = { [coin] = 0 } }))
    world = start(program, config, world)
    local shown = table.concat(world.screen, "\n")
    truthy(shown:find("nobody was credited", 1, true), program .. ": " .. shown)
    truthy(shown:find("Counter number", 1, true), "below the number")
  end
end)

test("swapshop: a kind the books have no room for stays in the counter", function()
  local world = pawn()
  local books, moves = world.books(), {}
  for i = 1, holdings.MAX_KINDS do
    moves[i] = { from = "cash", to = "alex", key = "mod:thing" .. i, count = 1 }
  end
  assert(books:post("in-full", "cash", "alex", 0, "put in", { items = moves }))
  world = start("swapshop", { domain = "pawn.craft", owner = "sam" }, world)
  put(world.counter, "mod:one-more", 1) put(world.counter, EMERALD, 2)
  world.stand("alex")
  world.call("alex", "/counter", { act = "in", seen = world.seen("alex") })
  eq(world.books():balance("alex"), 2)
  eq(world.books().items:count("alex", "mod:one-more"), 0)
  eq(count(world.counter, "mod:one-more"), 1)
end)

test("tokens and swapshop: with a full disk nothing is taken in", function()
  for program, config in pairs({ tokens = { domain = "arcade.craft", owner = "sam" },
      swapshop = { domain = "pawn.craft", owner = "sam" } }) do
    local world = start(program, config)
    local coin = program == "tokens" and IRON or EMERALD
    put(world.counter, coin, 2)
    world.stand("alex")
    local seen = world.seen("alex")
    local real = ledger.MIN_FREE
    ledger.MIN_FREE = math.huge
    local ran, said = pcall(world.call, "alex", "/counter", { act = program == "tokens" and "buy" or "in", seen = seen })
    ledger.MIN_FREE = real
    truthy(ran, tostring(said))
    truthy(said:find("nearly full", 1, true), said)
    eq(count(world.counter, coin), 2) eq(count(world.vault, coin), 0)
  end
end)

test("tokens: a second entry keeps the door open for its own time", function()
  local world = start("tokens", { domain = "arcade.craft", owner = "sam" })
  put(world.counter, IRON, 3)
  world.stand("alex")
  world.call("alex", "/counter", { act = "buy", seen = world.seen("alex") })
  world.spawned = {}
  world.call("alex", "/door") world.call("alex", "/door")
  eq(#world.spawned, 2)
  local function close(timer) timer.fn(table.unpack(timer.args, 1, timer.args.n)) end
  close(world.spawned[1])
  eq(world.door[#world.door], "left=true", "the first timer leaves the second entry alone")
  close(world.spawned[2])
  eq(world.door[#world.door], "left=false")
end)

test("the bank of the example is made of files of at most 16 kB", function()
  local files = require("trunkline.pkg").sources("rom/examples/business/bank")
  truthy(#files > 1)
  for _, file in ipairs(files) do
    local size = fs.getSize(file.from)
    truthy(size <= 16384, file.path .. " is " .. size)
  end
end)
