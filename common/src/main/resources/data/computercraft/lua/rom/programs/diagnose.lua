-- diagnose: say step by step why something on the network does not work.
local ui = require("trunkline.ui")

local argv, flags = ui.args({ ... })
if flags.help then
  print("Usage:")
  print(" diagnose [host] [port]")
  print("Checks this computer's")
  print("network, then the host,")
  print("and says what to do.")
  return
end
if not ui.requireNetwork() then return end

for _, check in ipairs(require("trunkline.diagnose").run(argv[1], tonumber(argv[2]))) do
  ui.print((check.ok and "ok   " or "FAIL ") .. check.title, check.ok and colours.lime or colours.red)
  if check.detail then ui.print("     " .. check.detail) end
  if check.fix then ui.print("     Do: " .. check.fix, colours.yellow) end
end
