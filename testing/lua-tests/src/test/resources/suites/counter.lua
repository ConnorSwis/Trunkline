-- biz.counter on pretend chests, with no bank: the books are a table of the test.
local counter = require("biz.counter")
local store = require("trunkline.store")

local EMERALD, BLOCK, DIAMOND = "minecraft:emerald", "minecraft:emerald_block", "minecraft:diamond"
local world

local function chest()
  local inventory = { slots = {} }
  function inventory.list()
    local out = {}
    for slot, one in pairs(inventory.slots) do out[slot] = { name = one.name, count = one.count, nbt = one.nbt } end
    return out
  end
  function inventory.pushItems(to, slot, most)
    local from, target = inventory.slots[slot], world.chests[to]
    if not from or world.full == to then return 0 end
    local n = math.min(most or from.count, from.count)
    local at = 1
    while target.slots[at] do at = at + 1 end
    target.slots[at] = { name = from.name, nbt = from.nbt, count = n }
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
  for _, one in pairs(inventory.slots) do
    if one.name == name then n = n + one.count end
  end
  return n
end

local function open(keep)
  if not keep then fs.delete("/srv/t-counter") end
  world = { chests = { top = chest(), back = chest() }, booked = {}, problems = {} }
  world.vault, world.box = world.chests.top, world.chests.back
  world.counter = assert(counter.new({ dir = "/srv/t-counter", booked = function(id) return world.booked[id] end,
    money = { { item = EMERALD, value = 1 }, { item = BLOCK, value = 9 } }, unit = "coins",
    place = "the shop", problem = function(text) world.problems[#world.problems + 1] = text end,
    screen = window.create(term.current(), 1, 1, 30, 8, false),
    wrap = function(name) return world.chests[name] end }))
  return world.counter
end

local function takeIn(c, id, more)
  local options = { book = function(value, items) world.booked[id] = { value = value, items = items } return true end }
  for key, value in pairs(more or {}) do options[key] = value end
  return c:takeIn(id, "alex", options)
end

test("settings: a dir, a way to ask the books, and all chests named one way", function()
  eq(select(2, counter.new({ dir = "/srv/t-counter" })), "invalid")
  eq(select(2, counter.new({ dir = "/srv/t-counter", booked = function() end, vault = "minecraft:chest_1",
    wrap = function() return {} end })), "invalid")
  eq(select(2, counter.new({ dir = "/srv/t-counter", booked = function() end, wrap = function() end })), "not_found")
end)

test("what lies there goes in and is told by what arrived", function()
  local c = open()
  eq(select(2, takeIn(c, "in-0")), "empty")
  put(world.box, BLOCK, 2) put(world.box, DIAMOND, 3)
  local value, items, stacks, seen = c:lying()
  eq(value, 18) eq(items[DIAMOND], 3) eq(#stacks, 2)
  put(world.box, EMERALD, 1)
  eq(select(2, takeIn(c, "in-1", { seen = seen })), "changed")
  eq(count(world.vault, BLOCK), 0, "nothing moved")
  local got = assert(takeIn(c, "in-2"))
  eq(got.value, 19) eq(got.items[DIAMOND], 3) eq(got.left, 0)
  eq(world.booked["in-2"].value, 19) eq(fs.exists("/srv/t-counter/moving"), false)
end)

test("a kind there is no room for stays, money is always taken", function()
  local c = open()
  put(world.box, DIAMOND, 3)
  local no = function() return nil, "No room." end
  local _, code, message = takeIn(c, "in-1", { accept = no })
  eq(code, "refused") eq(message, "No room.")
  put(world.box, EMERALD, 2)
  local got = assert(takeIn(c, "in-2", { accept = no }))
  eq(got.value, 2) eq(got.left, 1) eq(got.refused, "No room.")
  eq(select(2, takeIn(c, "in-3", { ready = function() return nil, "Disk full." end })), "limit")
  world.full = "top"
  eq(select(2, takeIn(c, "in-4")), "full")
  eq(world.booked["in-4"], nil)
end)

test("coins come out in the largest pieces, or nothing when there is no exact change", function()
  local c = open()
  put(world.vault, BLOCK, 2) put(world.vault, EMERALD, 5)
  eq(c:cash(), 23)
  local plan = assert(c:coins(20))
  eq(plan[BLOCK], 2) eq(plan[EMERALD], 2) eq(c:value(plan), 20)
  local none, code, message = c:coins(30)
  eq(none, nil) eq(code, "no_change") truthy(message:find("It can give 23 coins", 1, true), message)
  eq(c:coins(5, { [EMERALD] = 1 }), nil, "items which are people's are not money")
end)

test("handing out: books first, what did not come out is told, an id is done once", function()
  local c = open()
  put(world.vault, DIAMOND, 4)
  local order, back = {}, nil
  local options = {
    book = function() order[#order + 1] = { count(world.box, DIAMOND), fs.exists("/srv/t-counter/moving") }
      world.booked["out-1"] = true return true end,
    settle = function(took) back = 3 - (took[DIAMOND] or 0) end,
  }
  local took = assert(c:handOut("out-1", "alex", { [DIAMOND] = 3 }, options))
  eq(took[DIAMOND], 3) eq(back, 0) eq(order[1][1], 0, "booked before it moved") eq(order[1][2], true)
  eq(next(assert(c:handOut("out-1", "alex", { [DIAMOND] = 3 }, options))), nil)
  eq(count(world.box, DIAMOND), 3)
  world.full = "back"
  local _, code, message = c:handOut("out-2", "alex", { [DIAMOND] = 1 }, options)
  eq(code, "full") eq(message, counter.FULL) eq(back, 3)
  local _, refused, why = c:handOut("out-3", "alex", { [DIAMOND] = 1 },
    { book = function() return nil, "Not yours." end })
  eq(refused, "denied") eq(why, "Not yours.")
  eq(select(2, c:handOut("out-4", "alex", { [DIAMOND] = 0 }, options)), "invalid")
end)

test("a stop in the middle is noticed at the next start", function()
  open()
  store.writeTable("/srv/t-counter/moving", { id = "out-9", kind = "out", account = "alex", want = { [DIAMOND] = 3 },
    before = { [DIAMOND] = 0 } })
  local c = open(true)
  eq(#world.problems, 0, "not booked: nothing to look for")
  put(world.vault, DIAMOND, 4)
  world.booked["out-9"] = true
  store.writeTable("/srv/t-counter/moving", { id = "out-9", kind = "out", account = "alex", want = { [DIAMOND] = 3 },
    before = { [DIAMOND] = 4 } })
  c:recover()
  truthy(world.problems[1]:find("The shop stopped while handing out to alex", 1, true), world.problems[1])
end)

test("without problem() the warning is kept, shown with the number, and dismissed", function()
  open()
  local window_ = window.create(term.current(), 1, 1, 60, 30, false)
  local function shown()
    local out = {}
    for y = 1, 30 do out[#out + 1] = (window_.getLine(y)) end
    return table.concat(out):gsub("%s+", " ")
  end
  local function again()
    return assert(counter.new({ dir = "/srv/t-counter", booked = function() return true end, place = "the shop",
      screen = window_, wrap = function(name) return world.chests[name] end }))
  end
  put(world.vault, DIAMOND, 4)
  store.writeTable("/srv/t-counter/moving", { id = "out-9", kind = "out", account = "alex", want = { [DIAMOND] = 3 },
    before = { [DIAMOND] = 4 } })
  local printer = printError
  _G.printError = function() end
  local ran, c = pcall(again)
  _G.printError = printer
  truthy(ran, tostring(c))
  eq(fs.exists("/srv/t-counter/moving"), false)
  c = again() -- a second restart
  c:show()
  truthy(shown():find("stopped while handing out", 1, true), shown())
  c:dismiss()
  eq(fs.exists("/srv/t-counter/warning"), false)
  eq(shown():find("stopped while", 1, true), nil)
  truthy(shown():find("Counter number", 1, true))
end)

test("the number proves somebody is there, guessing is slowed and the claim is short", function()
  local c = open()
  c:freshen()
  local number = store.read("/srv/t-counter/counter")
  eq(#number, 4)
  local wrong = number == "0000" and "1111" or "0000"
  for _ = 1, counter.TRIES do eq(select(2, c:check("bob", wrong, "10.0.0.9")), "denied") end
  eq(select(3, c:check("bob", number, "10.0.0.9")), "Too many tries. Wait a minute.")
  eq((c:check("alex", c.code)), true)
  local token = c:claim("alex")
  truthy(c:claimed(token, "alex")) eq(c:claimed(token, "bob"), false)
  c:release()
  eq(c:claimed(token, "alex"), false)
  c:check("carl", "x")
  eq(#store.read("/srv/t-counter/counter"), 6, "longer after six wrong tries")
end)
