-- What every computer of the business world shares: its name, pretend chests and a control port which lets the
-- visitor look at and change this computer (test only).
local net = require("trunkline.net")
local dns = require("trunkline.dns")
local json = require("trunkline.json")
local registry = require("trunkline.registry")
local secure = require("trunkline.secure")
local store = require("trunkline.store")

function host(domain)
  waitUntil("an address", function() return net.localAddress() ~= nil end, 60)
  assert(registry.register(domain))
  assert(registry.setRecords(domain, { { n = domain, t = "A", ttl = 60, a = net.localAddress() } }))
  assert(secure.newCert(domain))
end

-- Inventories by side, as the programs see them.
chests = {}
function chest(side)
  local box = { slots = {} }
  function box.list()
    local out = {}
    for slot, item in pairs(box.slots) do out[slot] = { name = item.name, count = item.count } end
    return out
  end
  function box.pushItems(to, slot, limit)
    local item, target = box.slots[slot], chests[to]
    if not item or not target then return 0 end
    local n = math.min(item.count, limit or item.count)
    target.add(item.name, n)
    item.count = item.count - n
    if item.count == 0 then box.slots[slot] = nil end
    return n
  end
  function box.add(name, n)
    for _, item in pairs(box.slots) do
      if item.name == name then item.count = item.count + n return end
    end
    local free = 1
    while box.slots[free] do free = free + 1 end
    box.slots[free] = { name = name, count = n }
  end
  function box.count(name)
    local total = 0
    for _, item in pairs(box.slots) do
      if item.name == name then total = total + item.count end
    end
    return total
  end
  chests[side] = box
  return box
end
local wrap = peripheral.wrap
peripheral.wrap = function(side) return chests[side] or wrap(side) end

local ctlEnv = setmetatable({ require = require, package = package, shell = shell }, { __index = _ENV })
function control()
  net.serve(9000, function(conn)
    local request = json.decode(conn:readLine(30, 65536), 65536)
    local reply
    local work, problem = load(request.code, "=ctl", "t", ctlEnv)
    if work then
      local results = { pcall(work) }
      reply = { ok = results[1], value = results[2], more = results[3] }
      if not results[1] then reply = { ok = false, problem = tostring(results[2]) } end
    else
      reply = { ok = false, problem = problem }
    end
    conn:send((json.encode(reply) or '{"ok":false,"problem":"cannot say that"}') .. "\n", 30)
  end)
  -- Events are what keeps the port open; nothing else to do here.
  while true do os.pullEvent("never") end
end

--- Run a program in a tab of its own, as a player would, once the visitor says so.
function tab(...)
  local args = { ... }
  os.pullEvent("start_program")
  assert(shell.openTab(table.unpack(args)), "no tab")
end
