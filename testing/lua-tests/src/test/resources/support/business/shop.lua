local store = require("trunkline.store")
host("shop.craft")
chest("top")
chest("back")
chests.top.add("minecraft:diamond", 5)
-- The settings and the orders of a version 1.1 shop.
store.writeTable("/etc/shop.cfg", { domain = "shop.craft", name = "My Shop", bank = "bank.craft", account = "shop",
  stock = "top", pickup = "back", owner = "sam",
  goods = { { item = "minecraft:diamond", name = "Diamond", count = 1, price = 2 } } })
store.writeTable("/srv/shop/orders", { aaaa1111 = { item = "minecraft:diamond", name = "Diamond", count = 1,
  price = 2, state = "done", at = os.epoch("utc") - 90000000 } })
local web = require("trunkline.web")
assert(web.users("/srv/shop/staff"):register("sam", "sam-secret"))
parallel.waitForAll(control, function() tab("/rom/examples/business/shop/shop.lua") end, function()
  os.pullEvent("start_agent")
  shell.run("desk", "agent")
end)
