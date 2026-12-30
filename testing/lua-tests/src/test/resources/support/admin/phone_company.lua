-- Another computer: a phone company for its own domain, open for sign-up.
local net = require("trunkline.net")
waitUntil("an address", function() return net.localAddress() ~= nil end)
local registry = require("trunkline.registry")
assert(registry.register("phone.craft"))
assert(registry.setRecords("phone.craft", { { n = "phone.craft", t = "A", ttl = 60, a = net.localAddress() } }))
shell.run("pbxd", "init", "phone.craft", "--signup", "on", "--cert", "off")
shell.run("pbxd")
