-- traceroute: show the routers on the way to a host.
local ui = require("trunkline.ui")
local net = require("trunkline.net")

local argv, flags = ui.args({ ... })
if flags.help or not argv[1] then
  print("Usage: traceroute <host>")
  return
end
if not ui.requireNetwork() then return end

local host = argv[1]
local address, code, message = net.resolve(host)
if not address then
  ui.fail("cannot resolve " .. host .. ": " .. tostring(message), code)
  return
end
print("trace to " .. address)
local hops, failure, _, partial = net.trace(address)
for i, hop in ipairs(hops or partial or {}) do
  print(("%2d %s %dms"):format(i, hop.address, hop.rttMs or 0))
end
if not hops then ui.fail("the trace did not reach " .. host, failure) end
