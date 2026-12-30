local store = require("trunkline.store")
host("other.craft")
chest("top")
chest("back")
store.writeTable("/etc/bank.cfg", { domain = "other.craft", name = "Other Bank", owner = "olga",
  coin = "minecraft:emerald", vault = "top", counter = "back",
  accounts = { olga = "olga-secret", carl = "carl-secret", bankcraft = "bankcraft-secret" },
  peers = { ["bank.craft"] = { ours = "othercraft", theirs = "bankcraft" } } })
parallel.waitForAll(control, function() tab("/rom/examples/business/bank/bank.lua") end)
