local net = require("trunkline.net")

local address, interface = net.localAddress()
if not address then
  print("No network.")
  return
end
print("This computer is " .. address .. " on " .. interface)
