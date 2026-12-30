-- trunkline.locker against a locker's book at 10.0.0.9, whose slot 1 holds three apples.
assert(trunkline.configure("eth0", { mode = "static", address = "10.0.0.1/24" }))

local lockers = require("trunkline.locker")
local KEY = "ABCDEFGH23456789JKMNPQRS"
local l = assert(lockers.connect("10.0.0.9", KEY))

test("six slots, all free", function()
  local slots = assert(l.slots())
  eq(#slots, 6, "slots")
  eq(slots[1].slot, 1)
  eq(slots[1].used, false)
  eq(slots[1].items[1].name, "minecraft:apple")
  eq(slots[1].items[1].count, 3)
end)

test("a slot says what it holds in words", function()
  local slots = assert(l.slots())
  eq(lockers.contents(slots[1]), "3 Apple")
  eq(lockers.contents(slots[2]), "Empty")
  eq(lockers.contents({ items = { { name = "minecraft:iron_ingot", count = 1 } }, more = 2 }), "1 Iron ingot, 2 more")
end)

test("a code is set, found and not given twice", function()
  eq(l.setCode(1, "4321"), "4321")
  eq(l.find("4321"), 1)
  eq(l.find("0000"), nil)
  local code, why = l.setCode(2, "4321")
  eq(code, nil)
  eq(why, "taken")
end)

test("a random code is four digits and takes the slot", function()
  local code = assert(l.setCode(3))
  truthy(code:match("^%d%d%d%d$"), "four digits")
  local slots = assert(l.slots())
  eq(slots[3].used, true)
  eq(slots[3].code, nil, "a listing gives no codes")
  eq(l.find(code), 3)
end)

test("only an empty slot is made free", function()
  local ok, why = l.clearCode(1)
  eq(ok, nil)
  eq(why, "not_empty")
  eq(l.clearCode(3), true)
end)

test("keep code is switched", function()
  eq(l.keepCode(1, true), true)
  eq(assert(l.slots())[1].keep, true)
end)

test("a bad slot and loading from afar are refused", function()
  local ok, why = l.setCode(9, "1111")
  eq(ok, nil)
  eq(why, "invalid")
  ok, why = l.load(1, "left", 1)
  eq(ok, nil)
  eq(why, "unsupported")
end)

test("a key typed in small letters and groups is the same key", function()
  local typed = lockers.connect("10.0.0.9", "abcdefgh-23456789 jkmnpqrs")
  eq(typed.find("4321"), 1)
end)

test("a wrong key is refused and changes nothing", function()
  local stranger = assert(lockers.connect("10.0.0.9", "WRONGWRONGWRONGWRONG2345"))
  local ok, why = stranger.setCode(1, "9999")
  eq(ok, nil)
  eq(why, "denied")
  eq(l.find("4321"), 1)
end)

test("a guesser is soon answered no more", function()
  local stranger = assert(lockers.connect("10.0.0.9", "WRONGWRONGWRONGWRONG2345"))
  lockers.TIMEOUT, lockers.TRIES = 0.5, 1
  local why
  for _ = 1, 6 do
    local _, code = stranger.slots()
    why = code
  end
  eq(why, "timeout")
end)

test("nothing to wrap where there is no locker", function()
  local found, why = lockers.wrap("left")
  eq(found, nil)
  eq(why, "not_found")
end)
