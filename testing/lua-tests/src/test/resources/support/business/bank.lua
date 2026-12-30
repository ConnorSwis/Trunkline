local store = require("trunkline.store")
local web = require("trunkline.web")
host("bank.craft")
chest("top")
chest("back")
-- Data as version 1.1 left it: an account, its journal line and no settings.
local users = web.users("/srv/bank/users")
assert(users:register("old", "old-secret"))
store.writeAtomic("/srv/bank/journal", textutils.serialiseJSON({ id = "in-0011223344556677", from = "cash",
  to = "old", amount = 10, memo = "deposit", at = os.epoch("utc") - 90000000 }) .. "\n")
chests.top.add("minecraft:emerald", 10)
-- Many customers, so that the desk has to turn pages.
local record = textutils.unserialise(store.read("/srv/bank/users/old"))
for i = 1, 64 do store.writeAtomic("/srv/bank/users/zz" .. ("%02d"):format(i), textutils.serialise(record)) end
store.writeTable("/etc/bank.cfg", { domain = "bank.craft", name = "The Bank", owner = "sam", coin = "minecraft:emerald",
  vault = "top", counter = "back", accounts = { sam = "sam-secret" },
  peers = { ["other.craft"] = { ours = "bankcraft", theirs = "othercraft" } } })
parallel.waitForAll(control, function() tab("/rom/examples/business/bank/bank.lua") end, function()
  os.pullEvent("start_agent")
  shell.run("desk", "agent")
end)
