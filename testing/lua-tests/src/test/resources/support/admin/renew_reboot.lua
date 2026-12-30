-- Registers a domain, sits out most of the lease and reboots: the boot must renew it.
local registry = require("trunkline.registry")
waitUntil("an address", function() return require("trunkline.net").localAddress() ~= nil end)
if not fs.exists("/rebooting") then
  assert(registry.register("boot.craft"))
  waitUntil("the last third", function() return assert(registry.info("boot.craft")).expiresIn < LEASE / 3 - 1 end, LEASE)
  fs.open("/rebooting", "w").close()
  os.reboot()
else
  harness.put("expiresIn", assert(registry.info("boot.craft")).expiresIn)
end
