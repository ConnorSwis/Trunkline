-- host.craft: rented web space with members of its own domain.
local store = require("trunkline.store")
local registry = require("trunkline.registry")
local secure = require("trunkline.secure")
local net = require("trunkline.net")
waitUntil("an address", function() return net.localAddress() ~= nil end, 60)
assert(registry.register("host.craft"))
local records = {}
for _, name in ipairs({ "host.craft", "*.host.craft" }) do
  records[#records + 1] = { n = name, t = "A", ttl = 60, a = net.localAddress() }
end
assert(registry.setRecords("host.craft", records))
assert(secure.newCert("*.host.craft"))
store.writeTable("/etc/membersd.cfg", { domain = "host.craft", host = "members.host.craft" })
store.writeTable("/etc/hostd.cfg", { domain = "host.craft" })
parallel.waitForAll(control, function() tab("/rom/programs/hostd.lua") end)
