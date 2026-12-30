-- Trunkline: items and chests, with no idea of money or accounts. An item is known by its name plus the
-- inventory's nbt hash, "mod:name" or "mod:name@hash", so an enchanted or named thing stays that thing; two of
-- the same key are interchangeable. Also the names of items as people saw them, and moves measured by what the
-- chests really held. docs/LUA_API.md.
local store = require("trunkline.store")

local items = {}

items.MAX_COUNT = 100000 -- of one kind in one move
items.MAX_NAMES = 1500   -- names of items remembered

---------------------------------------------------------------------------- names
function items.key(name, nbt)
  if nbt and nbt ~= "" then return name .. "@" .. nbt end
  return name
end

function items.split(key)
  local name, nbt = key:match("^([^@]+)@(.+)$")
  if name then return name, nbt end
  return key
end

function items.valid(key)
  if type(key) ~= "string" or #key > 160 then return false end
  local name, nbt = items.split(key)
  return name:match("^[%w_%.%-]+:[%w_%./%-]+$") ~= nil and (not nbt or nbt:match("^%x+$") ~= nil)
end

--- "minecraft:diamond_sword" as "Diamond sword", for an item the chest did not name.
function items.pretty(key)
  local name = items.split(key)
  local word = (name:match(":(.+)$") or name):gsub("[_/]", " ")
  return word:sub(1, 1):upper() .. word:sub(2)
end

local function plain(text, most)
  return (tostring(text):gsub("\194\167.", ""):gsub("\167.", ""):gsub("[^ -~]", "?"):sub(1, most))
end

--- What a person should see of a stack: {label, note?}, from getItemDetail where the chest offers it.
function items.describe(inventory, slot, key)
  local ok, detail = pcall(function() return inventory.getItemDetail and inventory.getItemDetail(slot) end)
  if not ok or type(detail) ~= "table" then detail = {} end
  local label = plain(detail.displayName or items.pretty(key), 40)
  local notes = {}
  for _, one in ipairs(type(detail.enchantments) == "table" and detail.enchantments or {}) do
    if #notes >= 4 then break end
    notes[#notes + 1] = tostring(one.displayName or one.name)
  end
  if tonumber(detail.damage) and tonumber(detail.maxDamage) and detail.damage > 0 and detail.maxDamage > 0 then
    notes[#notes + 1] = "worn " .. math.floor(100 * detail.damage / detail.maxDamage) .. "%"
  end
  return { label = label, note = #notes > 0 and plain(table.concat(notes, ", "), 80) or nil }
end

---------------------------------------------------------------------------- what people call things
local Names = {}
Names.__index = Names

--- What people saw of items when they came in, kept in the file `path` (nil: until the computer stops). At
-- MAX_NAMES, names of things which keep() (-> set of keys) no longer lists are dropped.
function items.names(path, keep)
  return setmetatable({ path = path, keep = keep, known = path and store.readTable(path, {}) or {} }, Names)
end

function Names:name(key) return self.known[key] and self.known[key].label or items.pretty(key) end

function Names:note(key)
  local one = self.known[key]
  return one and one.note or key:find("@", 1, true) and "special (" .. key:sub(-4) .. ")" or nil
end

function Names:things(count, key) return count .. " x " .. self:name(key) end

-- A name can be given in an anvil: where it is not the item's own, this is the id to show next to it.
function Names:trueName(key)
  if self:name(key) == items.pretty(key) and not key:find("@", 1, true) then return nil end
  return (items.split(key))
end

function Names:exactly(count, key)
  local id = self:trueName(key)
  return self:things(count, key) .. (id and " (" .. id .. ")" or "")
end

--- Note what a stack is called, the first time its key is seen.
function Names:remember(inventory, slot, key)
  if self.known[key] then return end
  local size = 0
  for _ in pairs(self.known) do size = size + 1 end
  if size >= items.MAX_NAMES then
    local held = self.keep and self.keep() or {}
    for old in pairs(self.known) do
      if not held[old] then self.known[old] = nil end
    end
  end
  self.known[key] = items.describe(inventory, slot, key)
  if self.path then assert(store.writeTable(self.path, self.known)) end
end

--- The key among `keys` (key -> anything) which someone means by a word: the key or the name. nil when none or
-- several.
function Names:find(keys, text)
  text = (text or ""):lower()
  local found
  for key in pairs(keys) do
    if key == text then return key end
    if self:name(key):lower() == text then
      if found then return nil end
      found = key
    end
  end
  return found
end

--- The plain item a word means, for "what I want": nothing is said about who has one.
function Names:meant(text)
  text = (text or ""):lower()
  if text == "" or #text > 80 then return nil end
  if not text:find(":", 1, true) then
    for key, info in pairs(self.known) do
      if not key:find("@", 1, true) and info.label:lower() == text then return key end
    end
    text = "minecraft:" .. text:gsub(" ", "_")
  end
  if items.valid(text) and not text:find("@", 1, true) then return text end
end

--- Sort a list of keys by name, in place, and return it.
function Names:sort(keys)
  table.sort(keys, function(a, b)
    local x, y = self:name(a), self:name(b)
    if x ~= y then return x < y end
    return a < b
  end)
  return keys
end

---------------------------------------------------------------------------- the chests
--- One vault made of one or more inventories. names: a peripheral name or side, or a list of them.
function items.chests(names, wrap)
  if type(names) ~= "table" then names = { names } end
  local self = { names = {}, invs = {} }
  for i, name in ipairs(names) do
    self.names[i] = name
    self.invs[i] = assert((wrap or peripheral.wrap)(name), "no inventory " .. tostring(name))
  end
  return setmetatable(self, items.Chests)
end

items.Chests = {}
items.Chests.__index = items.Chests

--- The stacks in one inventory, in slot order: { {slot, key, name, count} }.
function items.stacks(inventory)
  local out = {}
  for slot, item in pairs(inventory.list()) do
    out[#out + 1] = { slot = slot, key = items.key(item.name, item.nbt), name = item.name, count = item.count }
  end
  table.sort(out, function(a, b) return a.slot < b.slot end)
  return out
end

--- key -> count over all the chests.
function items.Chests:counts()
  local out = {}
  for _, inventory in ipairs(self.invs) do
    for _, stack in ipairs(items.stacks(inventory)) do out[stack.key] = (out[stack.key] or 0) + stack.count end
  end
  return out
end

-- One push, measured by what the chests held before and after it: a chest's answer says how many, not what,
-- and a slot can be swapped under our feet. sign 1: what arrived, -1: what left. Never more in all than the
-- push says it moved; `expect` is counted first.
function items.Chests:_push(sign, expect, push)
  local before = self:counts()
  local ok, n = pcall(push)
  n = ok and tonumber(n) or 0
  local after, got, keys = self:counts(), {}, {}
  for key, count in pairs(after) do
    if (count - (before[key] or 0)) * sign > 0 then keys[#keys + 1] = key end
  end
  for key in pairs(before) do
    if not after[key] and sign < 0 then keys[#keys + 1] = key end
  end
  table.sort(keys, function(a, b)
    if (a == expect) ~= (b == expect) then return a == expect end
    return a < b
  end)
  local left = n
  for _, key in ipairs(keys) do
    local by = math.min(left, ((after[key] or 0) - (before[key] or 0)) * sign)
    if by > 0 then got[key], left = by, left - by end
  end
  return n, got
end

--- Move up to `count` of one slot of `inventory` into the first of the chests which takes it. Returns how many
-- the inventory says it moved, and key -> count of what really arrived.
function items.Chests:put(inventory, slot, count, expect)
  local moved, got = 0, {}
  for _, name in ipairs(self.names) do
    if moved >= count then break end
    local n, came = self:_push(1, expect, function() return inventory.pushItems(name, slot, count - moved) end)
    moved = moved + n
    for key, by in pairs(came) do got[key] = (got[key] or 0) + by end
  end
  return moved, got
end

--- Move what `want` (key -> count) asks for out of the chests into `target`. Returns key -> count of those
-- which really left, and key -> count of anything else which left instead.
function items.Chests:take(target, want)
  local moved, stray = {}, {}
  for _, inventory in ipairs(self.invs) do
    for _, stack in ipairs(items.stacks(inventory)) do
      local left = (want[stack.key] or 0) - (moved[stack.key] or 0)
      if left > 0 then
        local _, went = self:_push(-1, stack.key, function()
          return inventory.pushItems(target, stack.slot, math.min(left, stack.count))
        end)
        for key, by in pairs(went) do
          local into = key == stack.key and moved or stray
          into[key] = (into[key] or 0) + by
        end
      end
    end
  end
  return moved, stray
end

return items
