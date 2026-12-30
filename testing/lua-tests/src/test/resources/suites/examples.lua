-- The money-handling corners of the example programs. Each runs with its server, bank and blocks stood in for,
-- and its page handlers are called directly.
local store = require("trunkline.store")

local function load_program(name, config, extra)
  local world = { receipts = {}, written = {} }
  local fakes = {
    ["trunkline.http"] = setmetatable({
      server = function(sites)
        world.handlers = sites.default.handlers
        return { start = function() return true end }
      end,
      get = function(url) return world.receipts[url:match("order=(%x+)")] or { status = 404 } end,
    }, { __index = require("trunkline.http") }),
    ["trunkline.net"] = { scheduler = function() return { spawn = function() end, run = function() end } end },
    ["trunkline.secure"] = { loadCert = function() return true end },
    ["trunkline.registry"] = {},
    ["trunkline.store"] = setmetatable({
      readTable = function(path, default) if path == "/cfg" then return config end return default end,
      writeTable = function(_, value) world.orders = value return true end,
      writeAtomic = function(path, text) world.written[path] = text return true end,
    }, { __index = store }),
  }
  for module, fake in pairs(extra or {}) do fakes[module] = fake end
  local env = setmetatable({
    require = function(module) return fakes[module] or require(module) end,
    print = function() end, printError = function() end,
    term = { clear = function() end, setCursorPos = function() end },
    peripheral = { wrap = function() return { list = function() return { { name = "a:b", count = 64 } } end } end,
      find = function()
        return { device = function(address) return { deviceId = address } end }
      end },
  }, { __index = _ENV })
  if name == "bank" then
    -- The bank's library modules get the same pretend web, network and chests.
    for _, name in ipairs({ "biz.counter", "accounts.portal", "biz.site", "biz.agree", "biz.trade", "biz.checkout" }) do
      local module = assert(fs.open("/rom/modules/main/" .. name:gsub("%.", "/") .. ".lua", "r"))
      fakes[name] = assert(load(module.readAll(), "@" .. name, "t", env))()
      module.close()
    end
end
  local path = "/rom/examples/business/" .. name .. "/" .. name .. ".lua"
  local file = assert(fs.open(path, "r"))
  local source = file.readAll()
  file.close()
  assert(load(source, "@" .. path, "t", env))("/cfg")
  return world
end

-- Posts the first thing for sale and returns the order made, or nil.
local function buy(world, address)
  local response = { write = function() end, redirect = function(self, url) self.order = url:match("order=(%x+)") end }
  world.handlers["/"]({ method = "POST", form = { good = "1", plan = "1" }, remoteAddress = address }, response)
  return response.order
end

local configs = {
  shop = { domain = "shop.craft", bank = "bank.craft", account = "shop",
    goods = { { item = "a:b", name = "B", count = 1, price = 5 } } },
  isp = { domain = "net.craft", bank = "bank.craft", account = "net",
    plans = { { name = "Small", price = 2, allowance = 1000, minutes = 1 } } },
}

for name, config in pairs(configs) do
  test(name .. ": a flood of orders never drops somebody else's", function()
    local world = load_program(name, config)
    local victim = truthy(buy(world, "10.0.0.2"), "the victim's order")
    for _ = 1, 150 do buy(world, "10.0.0.66") end
    truthy(world.orders[victim], "still there")
    local count = 0
    for _ in pairs(world.orders) do count = count + 1 end
    eq(count, 6, "one address keeps only a few waiting")
  end)

  test(name .. ": an old order goes only when the bank has no payment for it", function()
    local world = load_program(name, config)
    local paid, unpaid = buy(world, "10.0.0.2"), buy(world, "10.0.0.3")
    world.receipts[paid] = { status = 200 }
    world.orders[paid].at, world.orders[unpaid].at = 0, 0
    truthy(buy(world, "10.0.0.4"))
    truthy(world.orders[paid], "the paid one is kept")
    eq(world.orders[unpaid], nil, "the unpaid one is gone")
  end)
end

test("bank: the counter number has four digits, leading zeros kept", function()
  local world = load_program("bank", { domain = "bank.craft" }, {
    ["trunkline.web"] = { users = function() return { exists = function() return true end } end,
      sessions = function() return {} end },
    ["biz.approve"] = { new = function() return {} end },
  })
  truthy(world.written["/srv/bank/counter"]:match("^%d%d%d%d$"), "four digits")
end)

test("bank: requests from others never use up the customer's own", function()
  local asked, redirected, said = {}, nil, {}
  local session = { token = "t", data = { name = "mallory" } }
  local phone = {
    ask = function(_, account)
      local waiting = 0
      for _, one in ipairs(asked) do if one == account then waiting = waiting + 1 end end
      if waiting >= 8 then return nil, "limit", "too many requests are waiting" end
      asked[#asked + 1] = account
      return "a" .. #asked
    end,
    result = function() return "pending" end,
  }
  local world = load_program("bank", { domain = "bank.craft" }, {
    ["trunkline.web"] = { users = function() return { exists = function() return true end } end,
      sessions = function() return { get = function() return session end } end,
      checkToken = function() return true end },
    ["biz.approve"] = { new = function() return phone end },
  })
  local response = {
    write = function(_, ...) said[#said + 1] = table.concat({ ... }) end,
    redirect = function(_, url) redirected = url end,
  }
  local function call(path, who, form)
    session.data.name = who
    said, redirected = {}, nil
    world.handlers[path]({ method = "POST", path = path, queryString = "", form = form }, response)
  end
  for _ = 1, 10 do call("/request", "mallory", { from = "alex", amount = "1" }) end
  call("/request", "eve", { from = "alex", amount = "1" })
  eq(#asked, 2, "others share two places")
  truthy(table.concat(said):find("already have requests waiting", 1, true), "and are told")
  for _ = 1, 6 do
    call("/send", "alex", { to = "mallory", amount = "1" })
    truthy(redirected, "the customer's own payment is asked")
  end
  eq(#asked, 8)
end)
