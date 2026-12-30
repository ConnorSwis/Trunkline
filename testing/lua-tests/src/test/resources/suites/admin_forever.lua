-- Against a registry whose leases never end (registry.leaseDays = 0).
local registry = require("trunkline.registry")

test("a name which never expires is not shown with an expiry date", function()
  truthy(registry.register("own.craft"))
  local text = output("netadmin", "domain", "own.craft")
  contains(text, "own.craft does not expire")
end)
