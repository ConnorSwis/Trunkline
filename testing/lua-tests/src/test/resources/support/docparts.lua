-- Runs a program printed in examples/business/PARTS.md with pretend chests, phone, server and keyboard. What it printed last is
-- put under out<n> for DocsTest.
local chests = {}
local function chest()
  local box = { slots = {} }
  function box.list() return textutils.unserialise(textutils.serialise(box.slots)) end
  function box.pushItems(to, slot, most)
    local from, target, at = box.slots[slot], chests[to], 1
    if not from then return 0 end
    local n = math.min(most or from.count, from.count)
    while target.slots[at] do at = at + 1 end
    target.slots[at], from.count = { name = from.name, count = n }, from.count - n
    if from.count == 0 then box.slots[slot] = nil end
    return n
  end
  return box
end
chests.top, chests.back = chest(), chest()
chests.back.slots[1] = { name = "minecraft:emerald", count = 3 }

local door, last = {}, {}

-- A phone which is linked once the program has looked for it, and says yes.
local phone, looked = {}, 0
function phone.links() looked = looked + 1 return looked > 1 and { {} } or {} end
function phone.link() return "trunkline:confirm?id=" .. ("0"):rep(32) end
function phone.mount(_, handlers) return handlers end
function phone.ask() os.queueEvent("trunkline_approval", "a1") return "a1" end
function phone.result() return "approved" end

local fakes = {
  ["biz.approve"] = { new = function() return phone end },
  ["trunkline.secure"] = { loadCert = function() return true end },
  ["trunkline.http"] = setmetatable({ server = function()
    return { start = function() return true end }
  end }, { __index = require("trunkline.http") }),
  -- The real scheduler, stopped when the door has closed again (or at once where there is no door).
  ["trunkline.net"] = { scheduler = function()
    local scheduler = require("trunkline.net").scheduler()
    local real = scheduler.run
    function scheduler:run()
      if last.door then
        self:spawn(function()
          while not (#door == 2) do sleep(0.05) end
          self:stop()
        end)
        real(self)
      end
    end
    return scheduler
  end },
}

function example(n, source)
  last.door = source:find("redstone", 1, true) ~= nil
  local said = "served"
  local env = setmetatable({
    peripheral = { wrap = function(name) return chests[name] end },
    redstone = { setOutput = function(_, on) door[#door + 1] = tostring(on) end },
    sleep = sleep,
    read = function()
      return "Ann " .. assert(require("trunkline.store").read("/srv/arcade/counter"))
    end,
    write = function() end,
    print = function(...)
      local parts = { ... }
      for i = 1, #parts do parts[i] = tostring(parts[i]) end
      said = table.concat(parts, " ")
      if said == "Now approve it on the phone." then said = "asked" end
    end,
  }, { __index = _ENV })
  env.require = function(module)
    if fakes[module] then return fakes[module] end
    if module == "biz.counter" or module == "biz.agree" then
      -- With the pretend chests and redstone.
      local file = assert(fs.open("/rom/modules/main/" .. module:gsub("%.", "/") .. ".lua", "r"))
      local made = assert(load(file.readAll(), "@" .. module, "t", env))()
      file.close()
      return made
    end
    return require(module)
  end
  local ran, problem = pcall(assert(load(source, "@example" .. n, "t", env)))
  harness.put("out" .. n, ran and said or tostring(problem))
  if last.door then harness.put("door", table.concat(door, ",")) end
end
